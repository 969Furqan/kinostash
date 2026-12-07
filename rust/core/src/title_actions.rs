//! Shared logic for titles and episodes: watched marks, downloads, finding local copies
//! (the Kotlin app's `TitleActions`).

use std::collections::HashSet;
use std::path::Path;
use std::sync::{Arc, OnceLock};

use crate::downloads::store::{DownloadItem, DownloadStatus};
use crate::downloads::DownloadMeta;
use crate::history::WatchEntry;
use crate::models::{MetaDetail, StreamItem, Video};
use crate::util::now_ms;
use crate::{picker, Core, State};

/// A finished download of this video (movie id or episode id) whose file is still there.
pub fn downloaded<'a>(video_id: &str, items: &'a [DownloadItem]) -> Option<&'a DownloadItem> {
    items.iter().find(|d| {
        d.video_id.as_deref() == Some(video_id)
            && d.status == DownloadStatus::Completed
            && d.file_path.as_deref().is_some_and(|p| Path::new(p).exists())
    })
}

/// A download of this video that is queued or running.
pub fn downloading<'a>(video_id: &str, items: &'a [DownloadItem]) -> Option<&'a DownloadItem> {
    items
        .iter()
        .find(|d| d.video_id.as_deref() == Some(video_id) && d.status.is_active())
}

pub fn has_downloads(meta_id: &str, items: &[DownloadItem]) -> bool {
    items
        .iter()
        .any(|d| d.meta_id.as_deref() == Some(meta_id) && d.status == DownloadStatus::Completed)
}

/// "S1E2 · Title".
pub fn label(v: &Video) -> String {
    let mut parts = Vec::new();
    if let (Some(s), Some(e)) = (v.season, v.episode) {
        parts.push(format!("S{s}E{e}"));
    }
    if !v.title.is_empty() {
        parts.push(v.title.clone());
    }
    parts.join(" · ")
}

fn entry(meta: &MetaDetail, video_id: &str, label: Option<String>) -> WatchEntry {
    WatchEntry {
        video_id: video_id.into(),
        meta_id: meta.id.clone(),
        r#type: meta.r#type.clone(),
        name: meta.name.clone(),
        poster: meta.poster.clone(),
        label,
        position_ms: 1,
        duration_ms: 1,
        updated_at: now_ms(),
    }
}

pub fn set_watched(core: &Core, meta: &MetaDetail, videos: &[Video], watched: bool) {
    let entries: Vec<WatchEntry> = videos.iter().map(|v| entry(meta, &v.id, Some(label(v)))).collect();
    core.history.set_watched(&entries, watched, true);
}

pub fn set_movie_watched(core: &Core, meta: &MetaDetail, watched: bool) {
    core.history.set_watched(&[entry(meta, &meta.id, None)], watched, true);
}

/// Episodes that have aired (marking a whole series watched shouldn't include future ones).
pub fn aired(meta: &MetaDetail) -> Vec<Video> {
    let now = now_ms();
    meta.videos
        .iter()
        .filter(|v| v.season.unwrap_or(1) > 0 && v.released_at().unwrap_or(0) <= now)
        .cloned()
        .collect()
}

/// What to play instead of streaming: the downloaded copy, or an unfinished download (from its
/// own source). None when there's no download (show the streams).
pub fn playable_download(core: &Core, video_id: &str) -> Option<DownloadItem> {
    core.downloads.store.items.with(|items| {
        downloaded(video_id, items)
            .or_else(|| {
                items.iter().find(|d| {
                    d.video_id.as_deref() == Some(video_id)
                        && d.status != DownloadStatus::Failed
                        && d.status != DownloadStatus::Completed
                })
            })
            .cloned()
    })
}

/// Episodes whose stream is being looked up before they join the download queue.
pub fn preparing() -> &'static State<HashSet<String>> {
    static P: OnceLock<State<HashSet<String>>> = OnceLock::new();
    P.get_or_init(Default::default)
}

fn download_meta(meta: &MetaDetail, video: Option<&Video>) -> DownloadMeta {
    let mut title = meta.name.clone();
    if let Some(v) = video {
        title = format!("{title} · {}", label(v));
    }
    DownloadMeta {
        title,
        poster: meta.poster.clone(),
        meta_type: meta.r#type.clone(),
        meta_id: meta.id.clone(),
        video_id: video.map_or_else(|| meta.id.clone(), |v| v.id.clone()),
        show_name: meta.name.clone(),
        season: video.and_then(|v| v.season),
        episode: video.and_then(|v| v.episode),
        episode_title: video.map(|v| v.title.clone()),
    }
}

/// Download the best stream for a movie or episode (by the quality setting), or share it with a
/// group. Returns the message to show.
pub async fn auto_download(core: &Core, meta: &MetaDetail, video: Option<&Video>, group_id: Option<&str>) -> String {
    let video_id = video.map_or(meta.id.as_str(), |v| v.id.as_str());
    let dmeta = download_meta(meta, video);
    let items = core.downloads.store.items.get();
    if let Some(gid) = group_id {
        // For a group: share what's already here (same file for everyone), or pick the best stream.
        let existing = downloaded(video_id, &items).or_else(|| downloading(video_id, &items));
        let stream = match existing {
            Some(d) => StreamItem {
                addon_name: "Download".into(),
                name: d.subtitle.clone(),
                description: String::new(),
                info_hash: d.info_hash.clone(),
                file_idx: d.file_idx,
                url: d.info_hash.is_none().then(|| d.source_url.clone()),
                trackers: d.trackers.clone(),
                filename: d.filename.clone(),
            },
            None => {
                let streams = core.addons.streams(&meta.r#type, video_id).await;
                match picker::pick(&streams, core.settings.quality()) {
                    Some(s) => s,
                    None => return "No streams found".into(),
                }
            }
        };
        core.groups.share_download(gid, &stream, &dmeta);
        return "Downloading for the group".into();
    }
    if downloaded(video_id, &items).is_some() {
        return "Already downloaded".into();
    }
    if downloading(video_id, &items).is_some() {
        return "Already downloading".into();
    }
    let streams = core.addons.streams(&meta.r#type, video_id).await;
    let Some(best) = picker::pick(&streams, core.settings.quality()) else {
        return "No streams found".into();
    };
    if core.downloads.enqueue(&best, &dmeta).is_none() {
        return "This stream can't be downloaded".into();
    }
    let text = format!(
        "Downloading {} {}",
        best.quality().unwrap_or_default(),
        best.size_label().unwrap_or_default()
    );
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Queue several episodes at once: finds the best stream for each in turn (in the background,
/// carrying on if the screen closes), then the downloader works through the queue.
pub fn queue_downloads(core: &Arc<Core>, meta: &MetaDetail, videos: &[Video], group_id: Option<&str>) {
    let items = core.downloads.store.items.get();
    let busy = preparing().get();
    let todo: Vec<Video> = videos
        .iter()
        .filter(|v| {
            (group_id.is_some() || downloaded(&v.id, &items).is_none() && downloading(&v.id, &items).is_none())
                && !busy.contains(&v.id)
        })
        .cloned()
        .collect();
    if todo.is_empty() {
        core.platform.toast("Already downloaded or in the queue", false);
        return;
    }
    preparing().update(|p| p.extend(todo.iter().map(|v| v.id.clone())));
    let n = todo.len();
    core.platform.toast(
        &format!(
            "Adding {n} episode{} to the download queue…",
            if n == 1 { "" } else { "s" }
        ),
        false,
    );
    let meta = meta.clone();
    let group_id = group_id.map(str::to_string);
    let core = core.clone();
    core.rt.clone().spawn(async move {
        let mut queued = 0;
        let mut failed: Vec<String> = Vec::new();
        for v in &todo {
            let msg = auto_download(&core, &meta, Some(v), group_id.as_deref()).await;
            if msg.starts_with("Downloading") || msg.starts_with("Already") {
                queued += 1;
            } else {
                failed.push(label(v).split(" · ").next().unwrap_or_default().to_string());
            }
            preparing().update(|p| {
                p.remove(&v.id);
            });
        }
        let mut text = format!("Queued {queued} of {n}");
        if !failed.is_empty() {
            let more = if failed.len() > 4 { "…" } else { "" };
            text += &format!(" · no stream for {}{more}", failed[..failed.len().min(4)].join(", "));
        }
        core.platform.toast(&text, true);
    });
}

/// The episode list filter on the title page.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EpisodeFilter {
    All,
    Unwatched,
    Watched,
    Downloaded,
    NotDownloaded,
}

impl EpisodeFilter {
    pub const ALL: [EpisodeFilter; 5] = [
        Self::All,
        Self::Unwatched,
        Self::Watched,
        Self::Downloaded,
        Self::NotDownloaded,
    ];
    /// The name stored in settings (same as Kotlin's enum names).
    pub fn name(self) -> &'static str {
        match self {
            Self::All => "ALL",
            Self::Unwatched => "UNWATCHED",
            Self::Watched => "WATCHED",
            Self::Downloaded => "DOWNLOADED",
            Self::NotDownloaded => "NOT_DOWNLOADED",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::All => "All",
            Self::Unwatched => "Not watched",
            Self::Watched => "Watched",
            Self::Downloaded => "Downloaded",
            Self::NotDownloaded => "Not downloaded",
        }
    }
    pub fn from_name(s: &str) -> Self {
        Self::ALL.into_iter().find(|f| f.name() == s).unwrap_or(Self::All)
    }
}

/// The episode list order on the title page.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EpisodeSort {
    NumberAsc,
    NumberDesc,
    DateNewest,
    DateOldest,
    UnwatchedFirst,
    Title,
}

impl EpisodeSort {
    pub const ALL: [EpisodeSort; 6] = [
        Self::NumberAsc,
        Self::NumberDesc,
        Self::DateNewest,
        Self::DateOldest,
        Self::UnwatchedFirst,
        Self::Title,
    ];
    pub fn name(self) -> &'static str {
        match self {
            Self::NumberAsc => "NUMBER_ASC",
            Self::NumberDesc => "NUMBER_DESC",
            Self::DateNewest => "DATE_NEWEST",
            Self::DateOldest => "DATE_OLDEST",
            Self::UnwatchedFirst => "UNWATCHED_FIRST",
            Self::Title => "TITLE",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::NumberAsc => "Episode 1 → last",
            Self::NumberDesc => "Last → episode 1",
            Self::DateNewest => "Newest first",
            Self::DateOldest => "Oldest first",
            Self::UnwatchedFirst => "Unwatched first",
            Self::Title => "Title A–Z",
        }
    }
    pub fn from_name(s: &str) -> Self {
        Self::ALL.into_iter().find(|f| f.name() == s).unwrap_or(Self::NumberAsc)
    }
}

/// Everything the title page needs to know about a series' episodes, computed from the meta,
/// history and downloads.
pub struct Episodes<'a> {
    pub meta: &'a MetaDetail,
    pub watched: HashSet<String>,
    pub downloaded: HashSet<String>,
    pub busy: HashSet<String>,
    pub now: i64,
}

impl<'a> Episodes<'a> {
    pub fn new(core: &Core, meta: &'a MetaDetail) -> Self {
        let watched = core.history.entries.with(|l| {
            l.iter()
                .filter(|e| e.meta_id == meta.id && e.finished())
                .map(|e| e.video_id.clone())
                .collect()
        });
        let (downloaded, busy) = core.downloads.store.items.with(|items| {
            let d = meta
                .videos
                .iter()
                .filter(|v| downloaded(&v.id, items).is_some())
                .map(|v| v.id.clone())
                .collect();
            let b = meta
                .videos
                .iter()
                .filter(|v| downloading(&v.id, items).is_some())
                .map(|v| v.id.clone())
                .collect();
            (d, b)
        });
        Episodes {
            meta,
            watched,
            downloaded,
            busy,
            now: now_ms(),
        }
    }

    pub fn is_series(&self) -> bool {
        self.meta.videos.iter().any(|v| v.season.is_some()) || self.meta.r#type == "series"
    }

    /// Seasons in order, specials (0) last.
    pub fn seasons(&self) -> Vec<i64> {
        let mut s: Vec<i64> = self.meta.videos.iter().filter_map(|v| v.season).collect();
        s.sort_by_key(|&x| if x == 0 { i64::MAX } else { x });
        s.dedup();
        s
    }

    fn is_aired(&self, v: &Video) -> bool {
        v.released_at().unwrap_or(0) <= self.now
    }

    /// (watched, aired) episodes in a season.
    pub fn season_progress(&self, season: i64) -> (usize, usize) {
        let aired: Vec<&Video> = self
            .meta
            .videos
            .iter()
            .filter(|v| v.season == Some(season) && self.is_aired(v))
            .collect();
        (
            aired.iter().filter(|v| self.watched.contains(&v.id)).count(),
            aired.len(),
        )
    }

    fn ordered(&self) -> Vec<&'a Video> {
        let mut o: Vec<&Video> = self.meta.videos.iter().filter(|v| v.season.unwrap_or(1) > 0).collect();
        o.sort_by_key(|v| (v.season.unwrap_or(1), v.episode.unwrap_or(0)));
        o
    }

    /// The season to open on: the one with your next unwatched episode.
    pub fn start_season(&self, last_watched_video: Option<&str>) -> i64 {
        let ordered = self.ordered();
        let last = ordered.iter().rposition(|v| self.watched.contains(&v.id));
        let next = ordered[last.map_or(0, |i| i + 1)..].iter().find(|v| self.is_aired(v));
        let seasons = self.seasons();
        next.and_then(|v| v.season)
            .or_else(|| {
                last_watched_video
                    .and_then(|id| self.meta.videos.iter().find(|v| v.id == id))
                    .and_then(|v| v.season)
            })
            .or_else(|| seasons.iter().copied().find(|&s| s > 0))
            .or_else(|| seasons.first().copied())
            .unwrap_or(1)
    }

    pub fn of_season(&self, season: i64) -> Vec<Video> {
        let no_seasons = self.seasons().is_empty();
        self.meta
            .videos
            .iter()
            .filter(|v| no_seasons || v.season == Some(season))
            .cloned()
            .collect()
    }

    pub fn aired_of(&self, list: &[Video]) -> Vec<Video> {
        list.iter().filter(|v| self.is_aired(v)).cloned().collect()
    }

    /// Aired, unwatched episodes not downloaded or queued yet, in viewing order (specials last).
    pub fn unwatched_of(&self, list: &[Video]) -> Vec<Video> {
        let mut l: Vec<Video> = list
            .iter()
            .filter(|v| {
                self.is_aired(v)
                    && !self.watched.contains(&v.id)
                    && !self.downloaded.contains(&v.id)
                    && !self.busy.contains(&v.id)
            })
            .cloned()
            .collect();
        l.sort_by_key(|v| {
            let s = v.season.unwrap_or(1);
            (if s == 0 { i64::MAX } else { s }, v.episode.unwrap_or(0))
        });
        l
    }

    /// Unwatched episodes from where you are in the series onwards.
    pub fn next_unwatched(&self) -> Vec<Video> {
        let ordered = self.ordered();
        let last = ordered.iter().rposition(|v| self.watched.contains(&v.id));
        let rest: Vec<Video> = ordered[last.map_or(0, |i| i + 1)..]
            .iter()
            .map(|v| (*v).clone())
            .collect();
        self.unwatched_of(&rest)
    }

    /// The next episode still to air.
    pub fn next_airing(&self) -> Option<&'a Video> {
        self.meta
            .videos
            .iter()
            .find(|v| v.released_at().unwrap_or(0) > self.now && v.season.unwrap_or(1) > 0)
    }

    /// A season's episodes as listed: filtered and sorted.
    pub fn shown(&self, list: &[Video], filter: EpisodeFilter, sort: EpisodeSort) -> Vec<Video> {
        let mut l: Vec<Video> = list
            .iter()
            .filter(|v| match filter {
                EpisodeFilter::All => true,
                EpisodeFilter::Unwatched => !self.watched.contains(&v.id),
                EpisodeFilter::Watched => self.watched.contains(&v.id),
                EpisodeFilter::Downloaded => self.downloaded.contains(&v.id),
                EpisodeFilter::NotDownloaded => !self.downloaded.contains(&v.id),
            })
            .cloned()
            .collect();
        match sort {
            EpisodeSort::NumberAsc => l.sort_by_key(|v| v.episode.unwrap_or(0)),
            EpisodeSort::NumberDesc => l.sort_by_key(|v| std::cmp::Reverse(v.episode.unwrap_or(0))),
            EpisodeSort::DateOldest => l.sort_by_key(|v| v.released_at().unwrap_or(i64::MAX)),
            EpisodeSort::DateNewest => l.sort_by_key(|v| std::cmp::Reverse(v.released_at().unwrap_or(0))),
            EpisodeSort::Title => l.sort_by_key(|v| v.title.to_lowercase()),
            EpisodeSort::UnwatchedFirst => l.sort_by_key(|v| (self.watched.contains(&v.id), v.episode.unwrap_or(0))),
        }
        l
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn video(id: &str, s: i64, e: i64, released: &str) -> Video {
        Video {
            id: id.into(),
            title: format!("Ep {e}"),
            season: Some(s),
            episode: Some(e),
            released: Some(released.into()),
            thumbnail: None,
        }
    }

    fn meta() -> MetaDetail {
        MetaDetail {
            id: "tt1".into(),
            r#type: "series".into(),
            name: "Show".into(),
            videos: vec![
                video("tt1:0:1", 0, 1, "2020-01-01T00:00:00Z"),
                video("tt1:1:1", 1, 1, "2020-01-01T00:00:00Z"),
                video("tt1:1:2", 1, 2, "2020-01-08T00:00:00Z"),
                video("tt1:2:1", 2, 1, "2021-01-01T00:00:00Z"),
                video("tt1:2:2", 2, 2, "2999-01-01T00:00:00Z"),
            ],
            ..Default::default()
        }
    }

    fn eps<'a>(m: &'a MetaDetail, watched: &[&str]) -> Episodes<'a> {
        Episodes {
            meta: m,
            watched: watched.iter().map(|s| s.to_string()).collect(),
            downloaded: HashSet::new(),
            busy: HashSet::new(),
            now: now_ms(),
        }
    }

    #[test]
    fn seasons_progress_and_next() {
        let m = meta();
        let e = eps(&m, &["tt1:1:1", "tt1:1:2"]);
        assert!(e.is_series());
        assert_eq!(e.seasons(), vec![1, 2, 0]);
        assert_eq!(e.season_progress(1), (2, 2));
        assert_eq!(e.season_progress(2), (0, 1));
        assert_eq!(e.start_season(None), 2);
        let next: Vec<String> = e.next_unwatched().into_iter().map(|v| v.id).collect();
        assert_eq!(next, vec!["tt1:2:1"]);
        assert_eq!(e.next_airing().unwrap().id, "tt1:2:2");
        let fresh = eps(&m, &[]);
        assert_eq!(fresh.start_season(None), 1);
        let un: Vec<String> = fresh.unwatched_of(&m.videos).into_iter().map(|v| v.id).collect();
        assert_eq!(un, vec!["tt1:1:1", "tt1:1:2", "tt1:2:1", "tt1:0:1"]);
    }

    #[test]
    fn filter_and_sort() {
        let m = meta();
        let e = eps(&m, &["tt1:1:1"]);
        let s1 = e.of_season(1);
        let ids = |l: Vec<Video>| l.into_iter().map(|v| v.id).collect::<Vec<_>>();
        assert_eq!(
            ids(e.shown(&s1, EpisodeFilter::Unwatched, EpisodeSort::NumberAsc)),
            vec!["tt1:1:2"]
        );
        assert_eq!(
            ids(e.shown(&s1, EpisodeFilter::All, EpisodeSort::NumberDesc)),
            vec!["tt1:1:2", "tt1:1:1"]
        );
        assert_eq!(
            ids(e.shown(&s1, EpisodeFilter::All, EpisodeSort::UnwatchedFirst)),
            vec!["tt1:1:2", "tt1:1:1"]
        );
        assert_eq!(EpisodeSort::from_name("DATE_NEWEST"), EpisodeSort::DateNewest);
        assert_eq!(EpisodeFilter::from_name("bogus"), EpisodeFilter::All);
        assert_eq!(label(&m.videos[1]), "S1E1 · Ep 1");
    }
}
