//! One offline download, and the persisted list of them (`offline_downloads.json`).

use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde_json::{json, Map, Value};

use crate::re;
use crate::state::State;
use crate::util::{now_ms, opt_i64, opt_int, opt_string, read_json, strings, write_json};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DownloadStatus {
    Queued,
    Downloading,
    WaitingForWifi,
    Paused,
    Completed,
    Failed,
}

impl DownloadStatus {
    /// Statuses the downloader keeps working on.
    pub fn is_active(self) -> bool {
        matches!(self, Self::Queued | Self::Downloading | Self::WaitingForWifi)
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Queued => "QUEUED",
            Self::Downloading => "DOWNLOADING",
            Self::WaitingForWifi => "WAITING_FOR_WIFI",
            Self::Paused => "PAUSED",
            Self::Completed => "COMPLETED",
            Self::Failed => "FAILED",
        }
    }
    pub fn from_name(s: &str) -> Option<Self> {
        [
            Self::Queued,
            Self::Downloading,
            Self::WaitingForWifi,
            Self::Paused,
            Self::Completed,
            Self::Failed,
        ]
        .into_iter()
        .find(|x| x.name() == s)
    }
}

/// One offline download. `source_url` is either a local streaming-server URL
/// (`http://127.0.0.1:11470/<infoHash>/<fileIdx>`, for torrents) or a direct HTTP(S) link.
#[derive(Clone, Debug, PartialEq)]
pub struct DownloadItem {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub poster: Option<String>,
    pub meta_type: Option<String>,
    pub meta_id: Option<String>,
    pub video_id: Option<String>,
    pub source_url: String,
    pub info_hash: Option<String>,
    pub file_idx: Option<i64>,
    pub filename: Option<String>,
    pub trackers: Vec<String>,
    /// Series/movie name and episode info, for grouping in the Downloads tab.
    pub show_name: Option<String>,
    pub season: Option<i64>,
    pub episode: Option<i64>,
    pub episode_title: Option<String>,
    pub status: DownloadStatus,
    pub bytes_done: i64,
    pub bytes_total: i64,
    pub speed: i64,
    /// Live torrent info from the streaming server (not persisted).
    pub peers: i64,
    pub torrent_speed: i64,
    pub file_path: Option<String>,
    pub error: Option<String>,
    pub position_ms: i64,
    pub added_at: i64,
}

impl Default for DownloadItem {
    fn default() -> Self {
        DownloadItem {
            id: String::new(),
            title: String::new(),
            subtitle: String::new(),
            poster: None,
            meta_type: None,
            meta_id: None,
            video_id: None,
            source_url: String::new(),
            info_hash: None,
            file_idx: None,
            filename: None,
            trackers: Vec::new(),
            show_name: None,
            season: None,
            episode: None,
            episode_title: None,
            status: DownloadStatus::Queued,
            bytes_done: 0,
            bytes_total: 0,
            speed: 0,
            peers: -1,
            torrent_speed: 0,
            file_path: None,
            error: None,
            position_ms: 0,
            added_at: now_ms(),
        }
    }
}

fn str_or_none(o: &Value, k: &str) -> Option<String> {
    match o.get(k) {
        Some(Value::String(s)) => Some(s.clone()),
        _ => None,
    }
}

impl DownloadItem {
    pub fn progress(&self) -> f32 {
        if self.bytes_total > 0 {
            (self.bytes_done as f32 / self.bytes_total as f32).clamp(0.0, 1.0)
        } else {
            0.0
        }
    }
    pub fn is_torrent(&self) -> bool {
        self.info_hash.is_some()
    }
    /// Key used to group downloads of the same series/movie in the Downloads tab.
    pub fn group_key(&self) -> String {
        self.meta_id
            .clone()
            .or_else(|| self.show_name.clone())
            .unwrap_or_else(|| self.title.clone())
    }
    pub fn group_name(&self) -> String {
        self.show_name
            .clone()
            .unwrap_or_else(|| self.title.split(" · ").next().unwrap_or("").to_string())
    }

    pub fn to_json(&self) -> Value {
        let mut o = Map::new();
        let mut put = |k: &str, v: Value| {
            if !v.is_null() {
                o.insert(k.to_string(), v);
            }
        };
        put("id", json!(self.id));
        put("title", json!(self.title));
        put("subtitle", json!(self.subtitle));
        put("poster", json!(self.poster));
        put("metaType", json!(self.meta_type));
        put("metaId", json!(self.meta_id));
        put("videoId", json!(self.video_id));
        put("sourceUrl", json!(self.source_url));
        put("infoHash", json!(self.info_hash));
        put("fileIdx", json!(self.file_idx));
        put("filename", json!(self.filename));
        put("trackers", json!(self.trackers));
        put("showName", json!(self.show_name));
        put("season", json!(self.season));
        put("episode", json!(self.episode));
        put("episodeTitle", json!(self.episode_title));
        put("status", json!(self.status.name()));
        put("bytesDone", json!(self.bytes_done));
        put("bytesTotal", json!(self.bytes_total));
        put("filePath", json!(self.file_path));
        put("error", json!(self.error));
        put("positionMs", json!(self.position_ms));
        put("addedAt", json!(self.added_at));
        Value::Object(o)
    }

    pub fn from_json(o: &Value) -> Option<DownloadItem> {
        let mut status = DownloadStatus::from_name(&opt_string(o, "status")).unwrap_or(DownloadStatus::Queued);
        // Nothing is mid-transfer after a restart; re-queue so the downloader picks it up again.
        if status == DownloadStatus::Downloading {
            status = DownloadStatus::Queued;
        }
        let video_id = str_or_none(o, "videoId");
        // Older entries have no season/episode fields: recover them from the video id ("tt123:1:2").
        let ep = video_id
            .as_deref()
            .and_then(|v| re!(r":(\d+):(\d+)$").captures(v))
            .map(|c| (c[1].parse().ok(), c[2].parse().ok()));
        Some(DownloadItem {
            id: o.get("id")?.as_str()?.to_string(),
            title: opt_string(o, "title"),
            subtitle: opt_string(o, "subtitle"),
            poster: str_or_none(o, "poster"),
            meta_type: str_or_none(o, "metaType"),
            meta_id: str_or_none(o, "metaId"),
            video_id,
            source_url: o.get("sourceUrl")?.as_str()?.to_string(),
            info_hash: str_or_none(o, "infoHash"),
            file_idx: opt_int(o, "fileIdx"),
            filename: str_or_none(o, "filename"),
            trackers: strings(o.get("trackers")),
            show_name: str_or_none(o, "showName"),
            season: opt_int(o, "season").or(ep.and_then(|e| e.0)),
            episode: opt_int(o, "episode").or(ep.and_then(|e| e.1)),
            episode_title: str_or_none(o, "episodeTitle"),
            status,
            bytes_done: opt_i64(o, "bytesDone"),
            bytes_total: opt_i64(o, "bytesTotal"),
            file_path: str_or_none(o, "filePath"),
            error: str_or_none(o, "error"),
            position_ms: opt_i64(o, "positionMs"),
            added_at: o.get("addedAt").map(|_| opt_i64(o, "addedAt")).unwrap_or_else(now_ms),
            ..Default::default()
        })
    }
}

/// Thread-safe list of downloads, persisted as JSON in the app's private storage.
pub struct DownloadStore {
    file: PathBuf,
    lock: Mutex<bool>, // dirty
    pub items: State<Vec<DownloadItem>>,
}

impl DownloadStore {
    pub fn new(files_dir: &Path) -> Self {
        let file = files_dir.join("offline_downloads.json");
        let items = match read_json(&file) {
            Some(Value::Array(a)) => a.iter().filter_map(DownloadItem::from_json).collect(),
            _ => Vec::new(),
        };
        Self {
            file,
            lock: Mutex::new(false),
            items: State::new(items),
        }
    }

    pub fn get(&self, id: &str) -> Option<DownloadItem> {
        self.items.with(|l| l.iter().find(|d| d.id == id).cloned())
    }

    pub fn add(&self, item: DownloadItem) {
        let mut dirty = self.lock.lock().unwrap();
        self.items.update(|l| l.push(item));
        self.save(&mut dirty);
    }

    /// Update an item. Pass persist=false for frequent progress updates and call [flush] later.
    pub fn update(&self, id: &str, persist: bool, f: impl FnOnce(&mut DownloadItem)) {
        let mut dirty = self.lock.lock().unwrap();
        self.items.update(|l| {
            if let Some(d) = l.iter_mut().find(|d| d.id == id) {
                f(d);
            }
        });
        *dirty = true;
        if persist {
            self.save(&mut dirty);
        }
    }

    pub fn remove(&self, id: &str) {
        let mut dirty = self.lock.lock().unwrap();
        self.items.update(|l| l.retain(|d| d.id != id));
        self.save(&mut dirty);
    }

    pub fn flush(&self, force: bool) {
        let mut dirty = self.lock.lock().unwrap();
        if force || *dirty {
            self.save(&mut dirty);
        }
    }

    fn save(&self, dirty: &mut bool) {
        *dirty = false;
        let arr: Vec<Value> = self.items.with(|l| l.iter().map(DownloadItem::to_json).collect());
        if let Err(e) = write_json(&self.file, &Value::Array(arr)) {
            log::warn!("couldn't save downloads: {e}");
        }
    }
}

/// "1.5 GB", "512 B".
pub fn format_bytes(bytes: i64) -> String {
    if bytes < 1024 {
        return format!("{bytes} B");
    }
    let units = ["KB", "MB", "GB", "TB"];
    let mut v = bytes as f64 / 1024.0;
    let mut i = 0;
    while v >= 1024.0 && i < units.len() - 1 {
        v /= 1024.0;
        i += 1;
    }
    if v >= 100.0 {
        format!("{v:.0} {}", units[i])
    } else {
        format!("{v:.1} {}", units[i])
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bytes() {
        assert_eq!(format_bytes(512), "512 B");
        assert_eq!(format_bytes(1536), "1.5 KB");
        assert_eq!(format_bytes(150 * 1024 * 1024), "150 MB");
        assert_eq!(format_bytes(3 * 1024 * 1024 * 1024), "3.0 GB");
    }

    #[test]
    fn reads_kotlin_entries() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("offline_downloads.json"),
            r#"[{"id":"abc123","title":"Show · S1E2","subtitle":"1080P","metaType":"series","metaId":"tt1","videoId":"tt1:1:2",
                "sourceUrl":"http://127.0.0.1:11470/hash/3","infoHash":"hash","fileIdx":3,"trackers":["udp://x"],"status":"DOWNLOADING",
                "bytesDone":5,"bytesTotal":10,"positionMs":0,"addedAt":7}]"#,
        )
        .unwrap();
        let s = DownloadStore::new(dir.path());
        let d = s.get("abc123").unwrap();
        assert_eq!(d.status, DownloadStatus::Queued);
        assert_eq!((d.season, d.episode), (Some(1), Some(2)));
        assert_eq!(d.group_name(), "Show");
        assert_eq!(d.progress(), 0.5);
        s.update("abc123", true, |d| d.status = DownloadStatus::Paused);
        let again = DownloadStore::new(dir.path()).get("abc123").unwrap();
        assert_eq!(again.status, DownloadStatus::Paused);
        assert_eq!(again.trackers, vec!["udp://x"]);
        assert_eq!(again.file_idx, Some(3));
    }
}
