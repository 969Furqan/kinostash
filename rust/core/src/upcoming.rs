//! Release calendar for the series in your library (`series_schedule.json`). Episode schedules come
//! from the series metadata (Cinemeta and other meta addons publish future episodes with release
//! times). Metadata is cached and refreshed at most every [MAX_AGE_MS].

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use futures::future::join_all;
use serde_json::{json, Map, Value};
use tokio::sync::Semaphore;

use crate::addons::AddonRepository;
use crate::library::Library;
use crate::state::State;
use crate::util::{now_ms, opt_i64, opt_int, opt_str, opt_string, read_json, write_json};

pub const DAY: i64 = 24 * 60 * 60 * 1000;
pub const MAX_AGE_MS: i64 = 12 * 60 * 60 * 1000;

/// An episode of a series in your library, with its release time.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EpisodeRelease {
    pub meta_id: String,
    pub show_name: String,
    pub poster: Option<String>,
    pub video_id: String,
    pub season: Option<i64>,
    pub episode: Option<i64>,
    pub title: String,
    pub released_at: i64,
}

impl EpisodeRelease {
    pub fn code(&self) -> String {
        match (self.season, self.episode) {
            (Some(s), Some(e)) => format!("S{s}E{e}"),
            _ => String::new(),
        }
    }
}

#[derive(Clone)]
struct Cached {
    fetched_at: i64,
    status: Option<String>,
    releases: Vec<EpisodeRelease>,
}

pub struct Upcoming {
    file: PathBuf,
    addons: Arc<AddonRepository>,
    library: Arc<Library>,
    cache: Mutex<HashMap<String, Cached>>,
    /// All known episode releases of library series, sorted by time.
    pub releases: State<Vec<EpisodeRelease>>,
}

impl Upcoming {
    pub fn new(files_dir: &Path, addons: Arc<AddonRepository>, library: Arc<Library>) -> Self {
        let file = files_dir.join("series_schedule.json");
        let cache = load(&file);
        let me = Self {
            file,
            addons,
            library,
            cache: Mutex::new(cache),
            releases: State::new(Vec::new()),
        };
        me.releases.set(me.all());
        me
    }

    pub fn upcoming(&self, now: i64) -> Vec<EpisodeRelease> {
        self.releases
            .with(|r| r.iter().filter(|x| x.released_at > now).cloned().collect())
    }

    pub fn recent(&self, days: i64, now: i64) -> Vec<EpisodeRelease> {
        let mut v: Vec<_> = self.releases.with(|r| {
            r.iter()
                .filter(|x| x.released_at >= now - days * DAY && x.released_at <= now)
                .cloned()
                .collect()
        });
        v.sort_by_key(|x| std::cmp::Reverse(x.released_at));
        v
    }

    pub fn next_for(&self, meta_id: &str, now: i64) -> Option<EpisodeRelease> {
        self.releases
            .with(|r| r.iter().find(|x| x.meta_id == meta_id && x.released_at > now).cloned())
    }

    /// Refresh schedules of library series (skips fresh cache entries and ended shows unless `force`).
    pub async fn refresh(&self, force: bool) {
        let now = now_ms();
        let series: Vec<_> = self
            .library
            .items
            .with(|l| l.iter().filter(|i| i.r#type == "series").cloned().collect());
        let gate = Semaphore::new(4);
        join_all(series.iter().map(|item| async {
            let stale = {
                let cache = self.cache.lock().unwrap();
                match cache.get(&item.id) {
                    None => true,
                    Some(c) => {
                        let ended = c.status.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("ended"));
                        now - c.fetched_at > if ended { 7 * DAY } else { MAX_AGE_MS }
                    }
                }
            };
            if !force && !stale {
                return;
            }
            let _p = gate.acquire().await;
            let Some(meta) = self.addons.meta("series", &item.id).await else {
                return;
            };
            let show = if meta.name.trim().is_empty() {
                item.name.clone()
            } else {
                meta.name.clone()
            };
            let poster = meta.poster.clone().or_else(|| item.poster.clone());
            let rel: Vec<EpisodeRelease> = meta
                .videos
                .iter()
                .filter_map(|v| {
                    Some(EpisodeRelease {
                        meta_id: item.id.clone(),
                        show_name: show.clone(),
                        poster: poster.clone(),
                        video_id: v.id.clone(),
                        season: v.season,
                        episode: v.episode,
                        title: v.title.clone(),
                        released_at: v.released_at()?,
                    })
                })
                .filter(|r| r.season.unwrap_or(1) > 0) // skip specials
                .collect();
            self.cache.lock().unwrap().insert(
                item.id.clone(),
                Cached {
                    fetched_at: now,
                    status: meta.status,
                    releases: rel,
                },
            );
        }))
        .await;
        // Forget series no longer in the library.
        let ids: Vec<String> = series.iter().map(|s| s.id.clone()).collect();
        self.cache.lock().unwrap().retain(|k, _| ids.contains(k));
        self.save();
        self.releases.set(self.all());
    }

    /// Recompute from cache (e.g. after the library changed).
    pub fn reindex(&self) {
        let ids: Vec<String> = self.library.items.with(|l| l.iter().map(|i| i.id.clone()).collect());
        self.cache.lock().unwrap().retain(|k, _| ids.contains(k));
        self.releases.set(self.all());
    }

    fn all(&self) -> Vec<EpisodeRelease> {
        let mut v: Vec<EpisodeRelease> = self
            .cache
            .lock()
            .unwrap()
            .values()
            .flat_map(|c| c.releases.clone())
            .collect();
        v.sort_by_key(|r| r.released_at);
        v
    }

    fn save(&self) {
        let mut o = Map::new();
        for (id, c) in self.cache.lock().unwrap().iter() {
            let arr: Vec<Value> = c
                .releases
                .iter()
                .map(|r| {
                    json!({"showName": r.show_name, "poster": r.poster, "videoId": r.video_id, "season": r.season,
                        "episode": r.episode, "title": r.title, "releasedAt": r.released_at})
                })
                .collect();
            o.insert(
                id.clone(),
                json!({"fetchedAt": c.fetched_at, "status": c.status, "releases": arr}),
            );
        }
        let _ = write_json(&self.file, &Value::Object(o));
    }
}

fn load(file: &Path) -> HashMap<String, Cached> {
    let Some(Value::Object(o)) = read_json(file) else {
        return HashMap::new();
    };
    o.iter()
        .map(|(id, e)| {
            let releases = e
                .get("releases")
                .and_then(|a| a.as_array())
                .map(|a| {
                    a.iter()
                        .map(|r| EpisodeRelease {
                            meta_id: id.clone(),
                            show_name: opt_string(r, "showName"),
                            poster: opt_str(r, "poster"),
                            video_id: opt_string(r, "videoId"),
                            season: opt_int(r, "season"),
                            episode: opt_int(r, "episode"),
                            title: opt_string(r, "title"),
                            released_at: opt_i64(r, "releasedAt"),
                        })
                        .collect()
                })
                .unwrap_or_default();
            (
                id.clone(),
                Cached {
                    fetched_at: opt_i64(e, "fetchedAt"),
                    status: opt_str(e, "status"),
                    releases,
                },
            )
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_kotlin_cache() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("series_schedule.json"),
            r#"{"tt1":{"fetchedAt":5,"status":"Continuing","releases":[
                {"showName":"Show","videoId":"tt1:1:2","season":1,"episode":2,"title":"Two","releasedAt":2000},
                {"showName":"Show","videoId":"tt1:1:1","season":1,"episode":1,"title":"One","releasedAt":1000}]}}"#,
        )
        .unwrap();
        let addons = Arc::new(AddonRepository::new(dir.path()));
        let library = Arc::new(Library::new(dir.path()));
        let up = Upcoming::new(dir.path(), addons, library);
        assert_eq!(up.releases.get()[0].code(), "S1E1");
        assert_eq!(up.upcoming(1500).len(), 1);
        assert_eq!(up.next_for("tt1", 0).unwrap().video_id, "tt1:1:1");
        up.reindex(); // tt1 isn't in the (empty) library
        assert!(up.releases.get().is_empty());
    }
}
