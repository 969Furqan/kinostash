//! Two-way sync of watched episodes/movies and resume points with your Stremio account, using the
//! same library-item fields Stremio itself uses (state.watched bitfield, timesWatched, video_id,
//! timeOffset). Per title, whichever side changed last wins; titles never synced before are merged
//! (nothing is unmarked) so existing marks on either side are kept.

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures::future::join_all;
use serde_json::{json, Value};
use tokio::runtime::Handle;
use tokio::sync::Semaphore;
use tokio::task::JoinHandle;

use crate::account::{new_library_item, StremioAccount};
use crate::addons::AddonRepository;
use crate::bitfield;
use crate::history::{WatchEntry, WatchHistory};
use crate::library::{Library, LibraryItem};
use crate::models::Video;
use crate::prefs::Prefs;
use crate::util::{iso_from_ms, now_ms, opt_i64, opt_str, opt_string, parse_iso_ms};

pub struct WatchSync {
    prefs: Arc<Prefs>,
    history: Arc<WatchHistory>,
    account: Arc<StremioAccount>,
    addons: Arc<AddonRepository>,
    library: Arc<Library>,
    rt: Handle,
    pending: Mutex<HashMap<String, JoinHandle<()>>>,
}

/// A JSON string field that isn't blank or "null".
fn real_str(o: &Value, key: &str) -> Option<String> {
    opt_str(o, key).filter(|s| s != "null")
}

fn parse_time(s: Option<String>) -> i64 {
    s.and_then(|s| parse_iso_ms(&s)).unwrap_or(0)
}

impl WatchSync {
    pub fn new(
        prefs: Arc<Prefs>,
        history: Arc<WatchHistory>,
        account: Arc<StremioAccount>,
        addons: Arc<AddonRepository>,
        library: Arc<Library>,
        rt: Handle,
    ) -> Arc<Self> {
        Arc::new(Self {
            prefs,
            history,
            account,
            addons,
            library,
            rt,
            pending: Mutex::new(HashMap::new()),
        })
    }

    /// When watched state of a title last changed here (0 = never synced).
    fn local_change(&self, meta_id: &str) -> i64 {
        self.prefs.get_long(meta_id, 0)
    }
    fn set_local_change(&self, meta_id: &str, t: i64) {
        self.prefs.set_long(meta_id, t)
    }
    /// Synced with Stremio at least once (before that, both sides are merged instead of overwritten).
    fn synced(&self, meta_id: &str) -> bool {
        self.prefs.get_bool(&format!("synced:{meta_id}"), false)
    }
    fn set_synced(&self, meta_id: &str) {
        self.prefs.set_bool(&format!("synced:{meta_id}"), true)
    }

    /// Called by WatchHistory after a local change: push it (debounced per title).
    pub fn on_local_change(self: &Arc<Self>, meta_id: &str) {
        self.set_local_change(meta_id, now_ms());
        if !self.account.is_signed_in() {
            return;
        }
        let mut pending = self.pending.lock().unwrap();
        if let Some(h) = pending.remove(meta_id) {
            h.abort();
        }
        let me = self.clone();
        let id = meta_id.to_string();
        let handle = self.rt.spawn(async move {
            tokio::time::sleep(Duration::from_secs(3)).await;
            if let Err(e) = me.push(&id).await {
                log::warn!("watch sync push {id}: {e}");
            }
            me.pending.lock().unwrap().remove(&id);
        });
        pending.insert(meta_id.to_string(), handle);
    }

    async fn videos_of(&self, r#type: &str, id: &str) -> Option<Vec<Video>> {
        if r#type == "movie" {
            Some(Vec::new())
        } else {
            self.addons.meta(r#type, id).await.map(|m| m.videos)
        }
    }

    /// Bring Stremio's watched state in. Returns how many titles changed here.
    pub async fn pull(self: &Arc<Self>) -> usize {
        if !self.account.is_signed_in() {
            return 0;
        }
        let Ok(all) = self.account.all_library_items().await else {
            return 0;
        };
        let items: Vec<Value> = all
            .into_iter()
            .filter(|o| {
                let t = opt_string(o, "type");
                let Some(st) = o.get("state").filter(|s| s.is_object()) else {
                    return false;
                };
                (t == "series" && real_str(st, "watched").is_some())
                    || (t == "movie" && (opt_i64(st, "timesWatched") > 0 || opt_i64(st, "flaggedWatched") > 0))
                    || opt_i64(st, "timeOffset") > 0
            })
            .collect();
        let limit = Semaphore::new(4);
        join_all(items.iter().map(|o| async {
            let _permit = limit.acquire().await;
            self.apply_remote(o).await
        }))
        .await
        .into_iter()
        .filter(|c| *c)
        .count()
    }

    async fn apply_remote(self: &Arc<Self>, o: &Value) -> bool {
        let id = opt_string(o, "_id");
        let t = opt_string(o, "type");
        let Some(st) = o.get("state").filter(|s| s.is_object()) else {
            return false;
        };
        let remote_time = parse_time(opt_str(o, "_mtime"));
        let local = self.local_change(&id);
        let first_sync = !self.synced(&id);
        if !first_sync && local > remote_time {
            self.on_local_change(&id); // ours is newer: send it instead
            return false;
        }
        let name = opt_string(o, "name");
        let poster = real_str(o, "poster");
        let local_watched: HashSet<String> = self.history.entries.with(|l| {
            l.iter()
                .filter(|e| e.meta_id == id && e.finished())
                .map(|e| e.video_id.clone())
                .collect()
        });
        let entry = |video_id: &str, label: Option<String>| WatchEntry {
            video_id: video_id.to_string(),
            meta_id: id.clone(),
            r#type: t.clone(),
            name: name.clone(),
            poster: poster.clone(),
            label,
            position_ms: 1,
            duration_ms: 1,
            updated_at: now_ms(),
        };
        let mut changed = false;

        if t == "movie" {
            let remote_watched = opt_i64(st, "timesWatched") > 0 || opt_i64(st, "flaggedWatched") > 0;
            if remote_watched && !local_watched.contains(&id) {
                self.history.set_watched(&[entry(&id, None)], true, false);
                changed = true;
            }
            if !remote_watched && local_watched.contains(&id) && !first_sync {
                self.history.set_watched(&[entry(&id, None)], false, false);
                changed = true;
            }
        } else {
            let Some(videos) = self.videos_of(&t, &id).await else {
                return false;
            };
            let ids = bitfield::stremio_order(&videos);
            let remote = real_str(st, "watched")
                .and_then(|w| bitfield::decode(&w, &ids))
                .unwrap_or_default();
            let by_id: HashMap<&str, &Video> = videos.iter().map(|v| (v.id.as_str(), v)).collect();
            let label = |v: &str| {
                by_id.get(v).map(|x| {
                    let mut parts = Vec::new();
                    if let (Some(s), Some(e)) = (x.season, x.episode) {
                        parts.push(format!("S{s}E{e}"));
                    }
                    parts.push(x.title.clone());
                    parts.join(" · ")
                })
            };
            let add: Vec<WatchEntry> = remote.difference(&local_watched).map(|v| entry(v, label(v))).collect();
            if !add.is_empty() {
                self.history.set_watched(&add, true, false);
                changed = true;
            }
            if !first_sync {
                let remove: Vec<WatchEntry> = local_watched.difference(&remote).map(|v| entry(v, label(v))).collect();
                if !remove.is_empty() {
                    self.history.set_watched(&remove, false, false);
                    changed = true;
                }
            }
            if first_sync && local_watched.difference(&remote).next().is_some() {
                self.on_local_change(&id); // send marks only we have
            }
        }

        // Resume point from Stremio, if it's more recent than ours.
        let video_id = real_str(st, "video_id");
        let offset = opt_i64(st, "timeOffset");
        let duration = opt_i64(st, "duration");
        let last_watched = parse_time(opt_str(st, "lastWatched"));
        if let Some(video_id) = video_id {
            if offset > 0 && duration > 0 {
                let mine = self.history.entry(&video_id);
                if mine
                    .as_ref()
                    .is_none_or(|m| m.updated_at < last_watched && !m.finished())
                {
                    self.history.update(
                        WatchEntry {
                            video_id: video_id.clone(),
                            meta_id: id.clone(),
                            r#type: t.clone(),
                            name: name.clone(),
                            poster: poster.clone(),
                            label: mine.and_then(|m| m.label),
                            position_ms: offset,
                            duration_ms: duration,
                            updated_at: if last_watched > 0 { last_watched } else { now_ms() },
                        },
                        true,
                        false,
                    );
                    changed = true;
                }
            }
        }
        if first_sync || changed {
            self.set_local_change(&id, remote_time.max(1));
        }
        self.set_synced(&id);
        changed
    }

    /// Send this title's watched state and resume point to Stremio.
    pub async fn push(self: &Arc<Self>, meta_id: &str) -> anyhow::Result<()> {
        let mine: Vec<WatchEntry> = self
            .history
            .entries
            .with(|l| l.iter().filter(|e| e.meta_id == meta_id).cloned().collect());
        let reference = mine.iter().max_by_key(|e| e.updated_at).cloned();
        let lib_item = self.library.get(meta_id);
        let Some(t) = reference
            .as_ref()
            .map(|r| r.r#type.clone())
            .or_else(|| lib_item.as_ref().map(|l| l.r#type.clone()))
        else {
            return Ok(());
        };
        let existing = self.account.library_item(meta_id).await;
        let now_iso = iso_from_ms(now_ms());
        let mut obj = match &existing {
            Some(e) => e.clone(),
            None => {
                let item = LibraryItem {
                    id: meta_id.to_string(),
                    r#type: t.clone(),
                    name: reference
                        .as_ref()
                        .map(|r| r.name.clone())
                        .or_else(|| lib_item.as_ref().map(|l| l.name.clone()))
                        .unwrap_or_default(),
                    poster: reference
                        .as_ref()
                        .and_then(|r| r.poster.clone())
                        .or_else(|| lib_item.as_ref().and_then(|l| l.poster.clone())),
                    added_at: now_ms(),
                };
                let mut o = new_library_item(&item, &now_iso);
                // Like Stremio: watched but not in your library.
                o["removed"] = json!(true);
                o["temp"] = json!(true);
                o
            }
        };
        if !obj.get("state").is_some_and(|s| s.is_object()) {
            obj["state"] = json!({});
        }
        // Never synced: keep marks that only Stremio has (merge rather than overwrite).
        if let (false, Some(e)) = (self.synced(meta_id), &existing) {
            Box::pin(self.apply_remote(e)).await;
        }
        let watched: HashSet<String> = self.history.entries.with(|l| {
            l.iter()
                .filter(|e| e.meta_id == meta_id && e.finished())
                .map(|e| e.video_id.clone())
                .collect()
        });
        let st = obj.get_mut("state").unwrap();
        if t == "movie" {
            let w = watched.contains(meta_id);
            let times = opt_i64(st, "timesWatched");
            st["timesWatched"] = json!(if w { times.max(1) } else { 0 });
            st["flaggedWatched"] = json!(if w { 1 } else { 0 });
        } else {
            let Some(videos) = self.videos_of(&t, meta_id).await else {
                return Ok(());
            };
            st["watched"] = json!(bitfield::encode(&watched, &bitfield::stremio_order(&videos)));
        }
        if let Some(r) = &reference {
            let duration = if r.duration_ms > 1 {
                r.duration_ms
            } else {
                opt_i64(st, "duration")
            };
            st["lastWatched"] = json!(iso_from_ms(r.updated_at));
            st["video_id"] = json!(r.video_id);
            st["timeOffset"] = json!(if r.finished() { 0 } else { r.position_ms });
            st["duration"] = json!(duration);
        }
        obj["_mtime"] = json!(now_iso);
        self.account.put_library_item(obj).await?;
        self.set_local_change(meta_id, parse_iso_ms(&now_iso).unwrap_or_else(now_ms));
        self.set_synced(meta_id);
        Ok(())
    }
}
