//! Offline downloads. Torrents are downloaded through Stremio's streaming server: it already turns
//! any torrent file into an HTTP stream, so a download reads that stream from start to finish into
//! a file on the device. Direct HTTP streams (e.g. debrid links) are fetched the same way.

pub mod autoclean;
pub mod engine;
pub mod store;
pub mod subtitles;

use std::path::PathBuf;
use std::sync::Arc;

pub use store::{format_bytes, DownloadItem, DownloadStatus, DownloadStore};

use crate::models::StreamItem;
use crate::platform::Platform;
use crate::prefs::Prefs;
use crate::server::urls::BASE_URL;
use crate::state::State;

/// At most this many downloads run at once.
pub const MAX_ACTIVE: usize = 2;

/// Info about what is being downloaded, for naming and grouping.
#[derive(Clone, Debug, PartialEq, Default)]
pub struct DownloadMeta {
    pub title: String,
    pub poster: Option<String>,
    pub meta_type: String,
    pub meta_id: String,
    pub video_id: String,
    pub show_name: String,
    pub season: Option<i64>,
    pub episode: Option<i64>,
    pub episode_title: Option<String>,
}

/// Random lowercase hex, for ids.
pub fn random_id(chars: usize) -> String {
    let mut b = vec![0u8; chars.div_ceil(2)];
    let _ = getrandom::fill(&mut b);
    crate::util::hex(&b)[..chars].to_string()
}

pub struct Downloads {
    platform: Arc<dyn Platform>,
    prefs: Arc<Prefs>,
    pub store: DownloadStore,
    /// Download only on Wi-Fi/Ethernet.
    pub wifi_only: State<bool>,
    /// True while an online stream plays: downloads step aside so playback gets the bandwidth.
    pub streaming: State<bool>,
}

fn source_url_of(s: &StreamItem) -> Option<String> {
    match (&s.info_hash, &s.url) {
        (Some(h), _) => Some(format!("{BASE_URL}/{h}/{}", s.file_idx.unwrap_or(-1))),
        (None, Some(u)) if u.starts_with("http") => Some(u.clone()),
        _ => None,
    }
}

impl Downloads {
    /// `prefs`: the "downloads" prefs.
    pub fn new(platform: Arc<dyn Platform>, prefs: Arc<Prefs>) -> Self {
        let store = DownloadStore::new(&platform.files_dir());
        let wifi_only = State::new(prefs.get_bool("wifi_only", true));
        Self {
            platform,
            prefs,
            store,
            wifi_only,
            streaming: State::new(false),
        }
    }

    pub fn set_wifi_only(&self, value: bool) {
        self.prefs.set_bool("wifi_only", value);
        self.wifi_only.set(value);
        self.kick();
    }

    pub fn set_streaming(&self, value: bool) {
        if self.streaming.get() == value {
            return;
        }
        self.streaming.set(value);
        if !value {
            self.kick();
        }
    }

    pub fn root_dir(&self) -> PathBuf {
        self.platform.downloads_dir()
    }
    pub fn item_dir(&self, id: &str) -> PathBuf {
        self.root_dir().join(id)
    }

    /// Whether downloading is allowed on the current network (Wi-Fi-only setting etc.).
    pub fn network_allowed(&self) -> bool {
        self.platform.is_online() && (!self.wifi_only.get() || self.platform.is_unmetered())
    }

    pub fn enqueue(&self, stream: &StreamItem, meta: &DownloadMeta) -> Option<DownloadItem> {
        let url = source_url_of(stream)?;
        if let Some(existing) = self.store.items.with(|l| {
            l.iter()
                .find(|d| d.source_url == url && d.status != DownloadStatus::Failed)
                .cloned()
        }) {
            return Some(existing);
        }
        let subtitle = [
            stream.quality().map(|q| q.to_uppercase()),
            stream.size_label(),
            Some(stream.addon_name.clone()),
        ]
        .into_iter()
        .flatten()
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" · ");
        let item = DownloadItem {
            id: random_id(12),
            title: meta.title.clone(),
            subtitle,
            poster: meta.poster.clone(),
            meta_type: Some(meta.meta_type.clone()),
            meta_id: Some(meta.meta_id.clone()),
            video_id: Some(meta.video_id.clone()),
            source_url: url,
            info_hash: stream.info_hash.clone(),
            file_idx: stream.file_idx,
            filename: stream.filename.clone(),
            trackers: stream.trackers.clone(),
            show_name: Some(meta.show_name.clone()),
            season: meta.season,
            episode: meta.episode,
            episode_title: meta.episode_title.clone(),
            ..Default::default()
        };
        self.store.add(item.clone());
        self.kick();
        Some(item)
    }

    /// A finished download of exactly this stream, if any.
    pub fn completed_file_for(&self, stream: &StreamItem) -> Option<PathBuf> {
        let url = source_url_of(stream)?;
        let item = self.store.items.with(|l| {
            l.iter()
                .find(|d| d.source_url == url && d.status == DownloadStatus::Completed)
                .cloned()
        })?;
        item.file_path.map(PathBuf::from).filter(|p| p.exists())
    }

    /// A finished download of this video (any stream), if any.
    pub fn completed_for_video(&self, video_id: &str) -> Option<DownloadItem> {
        self.store.items.with(|l| {
            l.iter()
                .find(|d| {
                    d.video_id.as_deref() == Some(video_id)
                        && d.status == DownloadStatus::Completed
                        && d.file_path.as_deref().is_some_and(|f| std::path::Path::new(f).exists())
                })
                .cloned()
        })
    }

    pub fn pause(&self, id: &str) {
        self.store.update(id, true, |d| {
            d.status = DownloadStatus::Paused;
            d.speed = 0;
        });
        self.kick();
    }

    pub fn resume(&self, id: &str) {
        self.store.update(id, true, |d| {
            d.status = DownloadStatus::Queued;
            d.error = None;
        });
        self.kick();
    }

    pub fn save_position(&self, id: &str, position_ms: i64) {
        self.store.update(id, false, |d| d.position_ms = position_ms);
    }

    pub fn delete(&self, id: &str) {
        self.store.remove(id);
        let dir = self.item_dir(id);
        std::thread::spawn(move || {
            let _ = std::fs::remove_dir_all(dir);
        });
    }

    /// Make sure the downloader runs when there's work.
    pub fn kick(&self) {
        if self.store.items.with(|l| l.iter().any(|d| d.status.is_active())) {
            self.platform.start_downloads();
        }
    }

    /// Completed downloads, one per title, newest first (Home's "Downloaded" row).
    pub fn home_items(&self) -> Vec<crate::home::Item> {
        let mut list: Vec<DownloadItem> = self.store.items.with(|l| {
            l.iter()
                .filter(|d| d.status == DownloadStatus::Completed && d.meta_id.is_some())
                .cloned()
                .collect()
        });
        list.sort_by_key(|d| std::cmp::Reverse(d.added_at));
        let mut seen = std::collections::HashSet::new();
        list.into_iter()
            .filter(|d| seen.insert(d.meta_id.clone()))
            .map(|d| {
                let name = d.show_name.clone().unwrap_or_else(|| d.title.clone());
                crate::home::Item::new(
                    d.meta_type.as_deref().unwrap_or("movie"),
                    d.meta_id.as_deref().unwrap_or(""),
                    &name,
                    d.poster.clone(),
                    None,
                )
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::platform::TestPlatform;

    #[test]
    fn enqueue_and_dedupe() {
        let dir = tempfile::tempdir().unwrap();
        let platform: Arc<dyn Platform> = Arc::new(TestPlatform::new(dir.path()));
        let d = Downloads::new(platform, Arc::new(Prefs::open(dir.path().join("d.properties"))));
        let s = StreamItem {
            addon_name: "Torrentio".into(),
            name: "1080p".into(),
            description: "💾 1.2 GB".into(),
            info_hash: Some("abc".into()),
            file_idx: Some(1),
            ..Default::default()
        };
        let meta = DownloadMeta {
            title: "Dune".into(),
            meta_type: "movie".into(),
            meta_id: "tt1".into(),
            video_id: "tt1".into(),
            show_name: "Dune".into(),
            ..Default::default()
        };
        let a = d.enqueue(&s, &meta).unwrap();
        assert_eq!(a.source_url, "http://127.0.0.1:11470/abc/1");
        assert_eq!(a.subtitle, "1080P · 1.2 GB · Torrentio");
        assert_eq!(a.id.len(), 12);
        let b = d.enqueue(&s, &meta).unwrap();
        assert_eq!(a.id, b.id);
        assert!(d.completed_file_for(&s).is_none());
        d.pause(&a.id);
        assert_eq!(d.store.get(&a.id).unwrap().status, DownloadStatus::Paused);
        d.delete(&a.id);
        assert!(d.store.items.get().is_empty());
    }
}
