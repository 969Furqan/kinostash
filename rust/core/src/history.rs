//! One entry per video watched: powers resume, "Continue watching" and watched marks
//! (`watch_history.json`, stored on the device; synced with Stremio by `watch_sync`).

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde_json::{json, Value};

use crate::state::State;
use crate::util::{now_ms, opt_i64, opt_str, opt_string, read_json, write_json};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WatchEntry {
    pub video_id: String,
    pub meta_id: String,
    pub r#type: String,
    pub name: String,
    pub poster: Option<String>,
    pub label: Option<String>,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub updated_at: i64,
}

impl WatchEntry {
    pub fn progress(&self) -> f32 {
        if self.duration_ms > 0 {
            (self.position_ms as f32 / self.duration_ms as f32).clamp(0.0, 1.0)
        } else {
            0.0
        }
    }
    /// Within 3 minutes of the end counts as watched.
    pub fn finished(&self) -> bool {
        self.duration_ms > 0
            && (self.duration_ms - self.position_ms < 3 * 60_000 || self.position_ms >= self.duration_ms)
    }
}

type ChangeFn = Box<dyn Fn(&str) + Send + Sync>;

pub struct WatchHistory {
    file: PathBuf,
    lock: Mutex<i64>, // last save time
    pub entries: State<Vec<WatchEntry>>,
    /// Called with a title's id when its watched state or resume point changes here (for Stremio sync).
    on_change: Mutex<Option<ChangeFn>>,
}

impl WatchHistory {
    pub fn new(files_dir: &Path) -> Self {
        let file = files_dir.join("watch_history.json");
        let entries = match read_json(&file) {
            Some(Value::Array(a)) => a
                .iter()
                .filter_map(|o| {
                    Some(WatchEntry {
                        video_id: o.get("videoId")?.as_str()?.to_string(),
                        meta_id: o.get("metaId")?.as_str()?.to_string(),
                        r#type: o.get("type")?.as_str()?.to_string(),
                        name: opt_string(o, "name"),
                        poster: opt_str(o, "poster"),
                        label: opt_str(o, "label"),
                        position_ms: opt_i64(o, "positionMs"),
                        duration_ms: opt_i64(o, "durationMs"),
                        updated_at: opt_i64(o, "updatedAt"),
                    })
                })
                .collect(),
            _ => Vec::new(),
        };
        Self {
            file,
            lock: Mutex::new(0),
            entries: State::new(entries),
            on_change: Mutex::new(None),
        }
    }

    pub fn set_on_change(&self, f: impl Fn(&str) + Send + Sync + 'static) {
        *self.on_change.lock().unwrap() = Some(Box::new(f));
    }

    fn notify(&self, meta_id: &str) {
        if let Some(f) = self.on_change.lock().unwrap().as_ref() {
            f(meta_id);
        }
    }

    /// Where to resume a video (0 if new or finished).
    pub fn position_for(&self, video_id: &str) -> i64 {
        self.entries.with(|l| {
            l.iter()
                .find(|e| e.video_id == video_id)
                .filter(|e| !e.finished())
                .map(|e| e.position_ms)
                .unwrap_or(0)
        })
    }

    pub fn entry(&self, video_id: &str) -> Option<WatchEntry> {
        self.entries
            .with(|l| l.iter().find(|e| e.video_id == video_id).cloned())
    }

    /// Most recent unfinished item per title.
    pub fn continue_watching(&self) -> Vec<WatchEntry> {
        let mut list = self.entries.get();
        list.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
        let mut seen = HashSet::new();
        list.into_iter()
            .filter(|e| seen.insert(e.meta_id.clone()))
            .filter(|e| !e.finished() && e.position_ms > 30_000)
            .collect()
    }

    pub fn update(&self, entry: WatchEntry, force: bool, notify: bool) {
        let changed = {
            let mut last_save = self.lock.lock().unwrap();
            let before = self.entry(&entry.video_id);
            let mut list = self.entries.get();
            list.retain(|e| e.video_id != entry.video_id);
            list.push(entry.clone());
            self.entries.set(trim(list));
            let now = now_ms();
            if force || now - *last_save > 10_000 {
                *last_save = now;
                self.save();
            }
            // Sync on player exit (force) and when an episode becomes watched, not on every progress tick.
            force || before.map(|b| b.finished()) != Some(entry.finished())
        };
        if notify && changed {
            self.notify(&entry.meta_id);
        }
    }

    pub fn is_watched(&self, video_id: &str) -> bool {
        self.entries
            .with(|l| l.iter().any(|e| e.video_id == video_id && e.finished()))
    }

    /// Mark videos as watched (a finished history entry) or not watched (entry removed).
    pub fn set_watched(&self, items: &[WatchEntry], watched: bool, notify: bool) {
        {
            let _g = self.lock.lock().unwrap();
            let ids: HashSet<&str> = items.iter().map(|e| e.video_id.as_str()).collect();
            let now = now_ms();
            let mut rest: Vec<WatchEntry> = self
                .entries
                .get()
                .into_iter()
                .filter(|e| !ids.contains(e.video_id.as_str()))
                .collect();
            if watched {
                rest.extend(items.iter().enumerate().map(|(i, e)| WatchEntry {
                    position_ms: 1,
                    duration_ms: 1,
                    updated_at: now - i as i64,
                    ..e.clone()
                }));
                rest.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
            }
            self.entries.set(rest);
            self.save();
        }
        if notify {
            let mut seen = HashSet::new();
            for e in items {
                if seen.insert(e.meta_id.as_str()) {
                    self.notify(&e.meta_id);
                }
            }
        }
    }

    pub fn remove(&self, meta_id: &str) {
        let _g = self.lock.lock().unwrap();
        self.entries.update(|l| l.retain(|e| e.meta_id != meta_id));
        self.save();
    }

    /// Write now (e.g. when the app goes to the background).
    pub fn flush(&self) {
        let _g = self.lock.lock().unwrap();
        self.save();
    }

    fn save(&self) {
        let arr: Vec<Value> = self.entries.with(|l| {
            l.iter()
                .map(|e| {
                    let mut o = json!({"videoId": e.video_id, "metaId": e.meta_id, "type": e.r#type, "name": e.name,
                        "positionMs": e.position_ms, "durationMs": e.duration_ms, "updatedAt": e.updated_at});
                    if let Some(p) = &e.poster {
                        o["poster"] = json!(p);
                    }
                    if let Some(l) = &e.label {
                        o["label"] = json!(l);
                    }
                    o
                })
                .collect()
        });
        if let Err(err) = write_json(&self.file, &Value::Array(arr)) {
            log::warn!("couldn't save watch history: {err}");
        }
    }
}

/// Keep every watched mark (long series can have 1000+ episodes), and only cap the in-progress
/// entries used for resume positions.
fn trim(mut list: Vec<WatchEntry>) -> Vec<WatchEntry> {
    list.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
    let mut unfinished = 0;
    list.retain(|e| {
        if e.finished() {
            true
        } else {
            unfinished += 1;
            unfinished <= 500
        }
    });
    list
}

#[cfg(test)]
mod tests {
    use super::*;

    fn e(id: &str, pos: i64, dur: i64) -> WatchEntry {
        WatchEntry {
            video_id: id.into(),
            meta_id: "tt-op".into(),
            r#type: "series".into(),
            name: "One Piece".into(),
            poster: None,
            label: Some(id.into()),
            position_ms: pos,
            duration_ms: dur,
            updated_at: now_ms(),
        }
    }

    #[test]
    fn playing_an_episode_keeps_hundreds_of_watched_marks() {
        let dir = tempfile::tempdir().unwrap();
        let h = WatchHistory::new(dir.path());
        let marks: Vec<_> = (1..=1100).map(|i| e(&format!("ep{i}"), 1, 1)).collect();
        h.set_watched(&marks, true, true);
        h.update(e("ep1101", 60_000, 24 * 60_000), true, true);
        assert!((1..=1100).all(|i| h.is_watched(&format!("ep{i}"))));
        assert_eq!(h.entries.get().len(), 1101);
        assert_eq!(WatchHistory::new(dir.path()).entries.get().len(), 1101);
    }

    #[test]
    fn resume_and_continue_watching() {
        let dir = tempfile::tempdir().unwrap();
        let h = WatchHistory::new(dir.path());
        h.update(e("a", 120_000, 1_200_000), true, false);
        h.update(
            WatchEntry {
                updated_at: now_ms() + 1,
                ..e("b", 1_150_000, 1_200_000)
            },
            true,
            false,
        );
        assert_eq!(h.position_for("a"), 120_000);
        assert_eq!(h.position_for("b"), 0);
        assert!(h.is_watched("b"));
        assert!(h.continue_watching().is_empty()); // "b" is the title's most recent entry, and finished
        h.update(
            WatchEntry {
                updated_at: now_ms() + 5,
                ..e("a", 130_000, 1_200_000)
            },
            false,
            false,
        );
        assert_eq!(h.continue_watching()[0].video_id, "a");
        h.set_watched(&[e("a", 0, 0)], false, false);
        assert_eq!(h.position_for("a"), 0);
    }
}
