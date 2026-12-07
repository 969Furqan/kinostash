//! One playing video on libmpv: what to play (local copy, torrent through the streaming server or a
//! direct link), resume point, tracks and subtitles, progress saving, torrent status, switching
//! source, and watch parties. Shared by the desktop and Android players; the UI draws the frames
//! (see [Mpv::software_renderer]) and the controls.

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::Result;
use tokio::task::JoinHandle;

use super::mpv::{EndReason, Event, Format, Mpv, Value};
use super::{subtitles, PlayRequest};
use crate::core::Core;
use crate::downloads::store::{format_bytes, DownloadItem, DownloadStatus};
use crate::groups::party::{self, PartyPlayer, PartyRef, PartySession};
use crate::history::WatchEntry;
use crate::lang::{display_name, same_language};
use crate::models::{StreamItem, SubtitleItem};
use crate::server::urls::{torrent_url, BASE_URL};
use crate::state::State;
use crate::util::now_ms;

pub const ERR_PLAYBACK: &str = "This video couldn't be played. Try another source.";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TrackKind {
    Video,
    Audio,
    Sub,
}

/// An audio or subtitle track the user can pick.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Track {
    pub id: i64,
    pub kind: TrackKind,
    pub label: String,
    pub lang: Option<String>,
    pub selected: bool,
    /// A subtitle file from an addon (or saved with a download).
    pub addon: Option<SubtitleItem>,
}

/// The local file, streaming-server URL (torrents; starts the server) or direct link to play.
pub async fn resolve_url(core: &Arc<Core>, req: &PlayRequest) -> Result<Option<String>> {
    if let Some(f) = req.file_path.as_deref().filter(|f| Path::new(f).exists()) {
        return Ok(Some(f.to_string()));
    }
    let Some(s) = &req.stream else { return Ok(None) };
    if let Some(f) = core.downloads.completed_file_for(s) {
        return Ok(Some(f.to_string_lossy().into_owned()));
    }
    if let Some(hash) = &s.info_hash {
        core.server.ensure_running().await?;
        return Ok(Some(torrent_url(hash, s.file_idx, &s.trackers, false)));
    }
    Ok(s.url.clone())
}

/// Playing a download: the finished file, or (still downloading) the very source being downloaded.
pub fn request_for_download(d: &DownloadItem) -> PlayRequest {
    let base = PlayRequest {
        title: d.title.clone(),
        meta_type: d.meta_type.clone().unwrap_or_else(|| "movie".into()),
        meta_id: d.meta_id.clone().unwrap_or_else(|| d.id.clone()),
        video_id: d.video_id.clone().unwrap_or_else(|| d.id.clone()),
        meta_name: d.show_name.clone().unwrap_or_else(|| d.title.clone()),
        poster: d.poster.clone(),
        label: d.episode_title.clone(),
        download_id: Some(d.id.clone()),
        ..Default::default()
    };
    if d.status == DownloadStatus::Completed {
        return PlayRequest {
            file_path: d.file_path.clone(),
            ..base
        };
    }
    PlayRequest {
        stream: Some(StreamItem {
            addon_name: "Download".into(),
            name: d.subtitle.clone(),
            info_hash: d.info_hash.clone(),
            file_idx: d.file_idx,
            url: d.info_hash.is_none().then(|| d.source_url.clone()),
            trackers: d.trackers.clone(),
            filename: d.filename.clone(),
            ..Default::default()
        }),
        ..base
    }
}

/// Streams for "switch source", best first.
pub fn sort_alternatives(mut list: Vec<StreamItem>) -> Vec<StreamItem> {
    list.retain(StreamItem::is_playable);
    let rank = |s: &StreamItem| {
        ["2160p", "1080p", "720p", "480p"]
            .iter()
            .position(|q| Some(*q) == s.quality().as_deref())
            .unwrap_or(99)
    };
    list.sort_by_key(|s| (rank(s), -s.seeders().unwrap_or(0)));
    list
}

/// mpv options for the subtitle style settings (text subtitles: addon files and SRT tracks).
pub fn subtitle_style(core: &Core) -> Vec<(&'static str, String)> {
    let st = &core.settings;
    let color = |argb: i32| format!("#{:08X}", argb as u32);
    vec![
        (
            "sub-font-size",
            (55 * st.subtitle_size_percent().clamp(50, 250) / 100).to_string(),
        ),
        ("sub-color", color(st.subtitle_text_color())),
        ("sub-back-color", color(st.subtitle_background_color())),
        (
            "sub-border-size",
            if st.subtitle_outline() { "3" } else { "0" }.to_string(),
        ),
        (
            "sub-margin-y",
            (720 * st.subtitle_position_percent().clamp(0, 50) / 100).to_string(),
        ),
    ]
}

// Observed property ids.
const P_TIME: u64 = 1;
const P_DURATION: u64 = 2;
const P_PAUSE: u64 = 3;
const P_CACHE: u64 = 4;
const P_SEEKING: u64 = 5;
const P_TRACKS: u64 = 6;
const P_SUB_DELAY: u64 = 7;

#[derive(Default)]
struct Inner {
    /// Subtitle files added to mpv: (subtitle, local file).
    attached: Vec<(SubtitleItem, String)>,
    current_url: Option<String>,
    online: bool,
    /// Between "loadfile" and the first frame.
    loading: bool,
    cache_wait: bool,
    seeking: bool,
    tasks: Vec<JoinHandle<()>>,
    torrent_watch: Option<JoinHandle<()>>,
}

pub struct PlayerSession {
    core: Arc<Core>,
    pub mpv: Arc<Mpv>,
    req: Mutex<PlayRequest>,
    inner: Mutex<Inner>,
    closed: AtomicBool,

    pub title: State<String>,
    /// "Loading…", "Finding peers…", "12 peers · 2.1 MB/s"…
    pub status: State<Option<String>>,
    pub error: State<Option<String>>,
    /// What the user wants: playing or paused (true while buffering too).
    pub wants_play: State<bool>,
    pub is_buffering: State<bool>,
    pub position_ms: State<i64>,
    pub duration_ms: State<i64>,
    pub volume: State<i32>,
    pub muted: State<bool>,
    pub speed: State<f64>,
    /// Where playback resumed (shows "Resumed from…" with Start over); 0 when not resumed.
    pub resumed_from: State<i64>,
    pub subtitle_delay_ms: State<i64>,
    pub tracks: State<Vec<Track>>,
    /// Subtitles the addons offer for this video.
    pub available_subs: State<Vec<SubtitleItem>>,
    pub loading_subs: State<bool>,
    /// Played to the end.
    pub finished: State<bool>,
    pub party: State<Option<Arc<PartySession>>>,
    /// The video output exists (see [VideoAttach::Later]); nothing loads before.
    video_ready: State<bool>,
}

/// What `attach` did about the video output.
pub enum VideoAttach {
    /// It exists (or isn't needed).
    Ready,
    /// It's made later (e.g. on the UI's next frame): call [PlayerSession::video_attached] then.
    Later,
}

impl PlayerSession {
    /// Create mpv (`configure` sets platform options such as `vo`), and start playing `req`.
    pub fn open(core: Arc<Core>, req: PlayRequest, configure: impl FnOnce(&Mpv) -> Result<()>) -> Result<Arc<Self>> {
        Self::open_with(core, req, configure, |_| Ok(VideoAttach::Ready))
    }

    /// [Self::open], with `attach` called once mpv is initialized and before anything loads (to
    /// create a render context, which must exist before the video output starts).
    pub fn open_with(
        core: Arc<Core>,
        req: PlayRequest,
        configure: impl FnOnce(&Mpv) -> Result<()>,
        attach: impl FnOnce(&Arc<Mpv>) -> Result<VideoAttach>,
    ) -> Result<Arc<Self>> {
        let mpv = Mpv::create()?;
        for (k, v) in [
            ("terminal", "no"),
            ("config", "no"),
            ("idle", "yes"),
            ("input-default-bindings", "no"),
            ("input-vo-keyboard", "no"),
            ("osc", "no"),
            ("ytdl", "no"),
            // Android: the phone's decoders, frames kept on the GPU (copied back only where
            // that interop is missing, or for the software renderer).
            (
                "hwdec",
                if cfg!(target_os = "android") {
                    "mediacodec,mediacodec-copy"
                } else {
                    // Copied back: GPU interop decoding is fragile on some Windows drivers.
                    "auto-copy-safe"
                },
            ),
            ("volume-max", "200"),
            ("cache", "yes"),
            // The streaming server buffers on disk already: a minute or so ahead is plenty here.
            ("demuxer-max-bytes", "64MiB"),
            ("demuxer-max-back-bytes", "16MiB"),
            ("network-timeout", "60"),
            // No sound device (or a busy one): play the picture rather than fail.
            ("audio-fallback-to-null", "yes"),
        ] {
            mpv.set_option(k, v)?;
        }
        let lang = core.settings.subtitle_language();
        if lang.trim().is_empty() {
            mpv.set_option("sid", "no")?;
        } else {
            mpv.set_option("slang", &lang)?;
        }
        for (k, v) in subtitle_style(&core) {
            let _ = mpv.set_option(k, &v);
        }
        configure(&mpv)?;
        mpv.initialize()?;
        for (id, name, f) in [
            (P_TIME, "time-pos", Format::Double),
            (P_DURATION, "duration", Format::Double),
            (P_PAUSE, "pause", Format::Flag),
            (P_CACHE, "paused-for-cache", Format::Flag),
            (P_SEEKING, "seeking", Format::Flag),
            (P_TRACKS, "track-list/count", Format::Int),
            (P_SUB_DELAY, "sub-delay", Format::Double),
        ] {
            mpv.observe(id, name, f)?;
        }
        let delay = core.settings.subtitle_delay_ms() as i64;
        let _ = mpv.set_double("sub-delay", delay as f64 / 1000.0);
        let mpv = Arc::new(mpv);
        let video_now = matches!(attach(&mpv)?, VideoAttach::Ready);
        let s = Arc::new(Self {
            title: State::new(req.title.clone()),
            core,
            mpv,
            req: Mutex::new(req.clone()),
            inner: Mutex::new(Inner {
                loading: true,
                ..Default::default()
            }),
            closed: AtomicBool::new(false),
            status: State::new(Some("Loading…".into())),
            error: State::default(),
            wants_play: State::new(true),
            is_buffering: State::new(true),
            position_ms: State::default(),
            duration_ms: State::default(),
            volume: State::new(100),
            muted: State::default(),
            speed: State::new(1.0),
            resumed_from: State::default(),
            subtitle_delay_ms: State::new(delay),
            tracks: State::default(),
            available_subs: State::default(),
            loading_subs: State::default(),
            finished: State::default(),
            party: State::default(),
            video_ready: State::new(video_now),
        });
        s.spawn_event_loop();
        let me = s.clone();
        s.spawn(async move { me.start(None).await });
        let me = s.clone();
        s.spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_secs(5)).await;
                me.save_progress(false);
            }
        });
        if let Some(r) = req.party {
            s.attach_party(r);
        }
        Ok(s)
    }

    /// The video output promised by [VideoAttach::Later] exists now.
    pub fn video_attached(&self) {
        self.video_ready.set(true);
    }

    pub fn request(&self) -> PlayRequest {
        self.req.lock().unwrap().clone()
    }

    fn spawn(&self, f: impl std::future::Future<Output = ()> + Send + 'static) {
        let h = self.core.rt.spawn(f);
        self.inner.lock().unwrap().tasks.push(h);
    }

    fn update_buffering(&self) {
        let b = {
            let i = self.inner.lock().unwrap();
            i.loading || i.cache_wait || i.seeking
        };
        self.is_buffering.set(b);
    }

    /// mpv's events, on their own thread (only one thread may wait for them).
    fn spawn_event_loop(self: &Arc<Self>) {
        let weak = Arc::downgrade(self);
        let mpv = self.mpv.clone();
        std::thread::Builder::new()
            .name("mpv-events".into())
            .spawn(move || loop {
                let ev = mpv.wait_event(0.5);
                let Some(s) = weak.upgrade() else { return };
                if s.closed.load(Ordering::SeqCst) {
                    return;
                }
                if let Some(ev) = ev {
                    if ev == Event::Shutdown {
                        return;
                    }
                    s.on_event(ev);
                }
            })
            .expect("mpv event thread");
    }

    fn on_event(self: &Arc<Self>, ev: Event) {
        match ev {
            Event::StartFile => {
                self.inner.lock().unwrap().loading = true;
                self.update_buffering();
            }
            Event::FileLoaded => {
                // The resume point was only for this file.
                let _ = self.mpv.set_property("start", "none");
                self.refresh_tracks();
            }
            Event::PlaybackRestart => {
                self.inner.lock().unwrap().loading = false;
                self.update_buffering();
                self.status.set(None);
                self.error.set(None);
                self.core.platform.keep_awake(self.wants_play.get());
            }
            Event::EndFile(EndReason::Eof) => {
                self.save_progress(true);
                self.core.platform.keep_awake(false);
                self.finished.set(true);
            }
            Event::EndFile(EndReason::Error(e)) => {
                log::warn!("playback failed: {e}");
                self.inner.lock().unwrap().loading = false;
                self.update_buffering();
                self.error.set(Some(ERR_PLAYBACK.into()));
                self.core.platform.keep_awake(false);
            }
            Event::PropertyChange { id, value, .. } => match id {
                P_TIME => {
                    if let Some(t) = value.as_f64() {
                        self.position_ms.set((t * 1000.0) as i64);
                    }
                }
                P_DURATION => self.duration_ms.set(value.as_f64().map_or(0, |d| (d * 1000.0) as i64)),
                P_PAUSE => {
                    if let Some(p) = value.as_bool() {
                        // (Paused by the user or by us; wants_play follows what was asked.)
                        self.core.platform.keep_awake(!p);
                    }
                }
                P_CACHE => {
                    self.inner.lock().unwrap().cache_wait = value.as_bool().unwrap_or(false);
                    self.update_buffering();
                }
                P_SEEKING => {
                    self.inner.lock().unwrap().seeking = value.as_bool().unwrap_or(false);
                    self.update_buffering();
                }
                P_TRACKS => self.refresh_tracks(),
                P_SUB_DELAY => {
                    if let Value::Double(d) = value {
                        self.subtitle_delay_ms.set((d * 1000.0).round() as i64);
                    }
                }
                _ => {}
            },
            _ => {}
        }
    }

    async fn start(self: &Arc<Self>, resume_at: Option<i64>) {
        self.error.set(None);
        let core = self.core.clone();
        let req = self.request();
        let local = req.file_path.clone().filter(|f| Path::new(f).exists()).or_else(|| {
            req.stream
                .as_ref()
                .and_then(|s| core.downloads.completed_file_for(s))
                .map(|p| p.to_string_lossy().into_owned())
        });
        let torrent = req
            .stream
            .as_ref()
            .and_then(|s| s.info_hash.clone())
            .filter(|_| local.is_none());
        if torrent.is_some() {
            self.status.set(Some("Starting streaming server…".into()));
        }
        let url = match resolve_url(&core, &req).await {
            Ok(Some(u)) => u,
            Ok(None) => {
                self.error.set(Some("Nothing to play".into()));
                return;
            }
            Err(e) => {
                core.platform.toast(&format!("Streaming server failed: {e}"), true);
                self.error.set(Some(format!("Streaming server failed: {e}")));
                return;
            }
        };
        if self.closed.load(Ordering::SeqCst) {
            return;
        }
        let online = local.is_none();
        {
            let mut i = self.inner.lock().unwrap();
            i.current_url = Some(url.clone());
            i.online = online;
        }
        if online {
            core.downloads.set_streaming(true); // downloads step aside while you watch
        }
        let resume = resume_at
            .or_else(|| {
                req.download_id
                    .as_deref()
                    .and_then(|id| core.downloads.store.get(id))
                    .map(|d| d.position_ms)
                    .filter(|p| *p > 0)
            })
            .unwrap_or_else(|| {
                if core.settings.auto_resume() {
                    core.history.position_for(&req.video_id)
                } else {
                    0
                }
            });
        self.status.set(Some(
            if torrent.is_some() {
                "Finding peers…"
            } else {
                "Loading…"
            }
            .into(),
        ));
        if resume > 0 {
            let _ = self
                .mpv
                .set_property("start", &format!("{:.3}", resume as f64 / 1000.0));
        }
        let _ = self.mpv.set_flag("pause", !self.wants_play.get());
        // The video output must exist before the file loads, or mpv has nowhere to draw.
        if !self.video_ready.get() {
            let mut rx = self.video_ready.subscribe();
            let _ = tokio::time::timeout(Duration::from_secs(5), rx.wait_for(|r| *r)).await;
        }
        if let Err(e) = self.mpv.command(&["loadfile", &url, "replace"]) {
            log::warn!("loadfile: {e}");
            self.error.set(Some(ERR_PLAYBACK.into()));
            return;
        }
        let _ = self.mpv.set_double("volume", self.volume.get() as f64);
        let _ = self.mpv.set_double("speed", self.speed.get());
        if resume > 0 && resume_at.is_none() {
            self.resumed_from.set(resume);
        }
        if let Some(h) = torrent {
            self.watch_torrent(h);
        }
        if resume_at.is_none() {
            // Subtitles saved with a download work offline and are attached from the start.
            let download_id = req.download_id.clone().or_else(|| {
                let f = local.clone()?;
                core.downloads.store.items.with(|l| {
                    l.iter()
                        .find(|d| d.file_path.as_deref() == Some(f.as_str()))
                        .map(|d| d.id.clone())
                })
            });
            if let (Some(_), Some(id)) = (&local, &download_id) {
                let lang = core.settings.subtitle_language();
                for sub in crate::downloads::subtitles::saved(&core, id) {
                    let select = same_language(&sub.lang, &lang) && !self.has_attached_lang(&lang);
                    self.attach(sub, select).await;
                }
            }
            self.fetch_addon_subtitles().await;
        }
    }

    fn has_attached_lang(&self, lang: &str) -> bool {
        self.inner
            .lock()
            .unwrap()
            .attached
            .iter()
            .any(|(s, _)| same_language(&s.lang, lang))
    }

    fn watch_torrent(self: &Arc<Self>, hash: String) {
        let me = Arc::downgrade(self);
        let h = self.core.rt.spawn(async move {
            let client = reqwest::Client::builder().no_proxy().build().expect("client");
            loop {
                let Some(s) = me.upgrade() else { return };
                if s.is_buffering.get() && s.error.get().is_none() {
                    let stats = client
                        .get(format!("{BASE_URL}/{hash}/stats.json"))
                        .timeout(Duration::from_secs(2))
                        .send()
                        .await
                        .ok();
                    let stats = match stats {
                        Some(r) => r.json::<serde_json::Value>().await.ok(),
                        None => None,
                    };
                    if let Some(st) = stats {
                        let peers = st.get("peers").and_then(|p| p.as_i64()).unwrap_or(0);
                        let speed = st.get("downloadSpeed").and_then(|p| p.as_f64()).unwrap_or(0.0) as i64;
                        s.status.set(Some(if peers == 0 {
                            "Finding peers…".into()
                        } else {
                            format!("{peers} peers · {}/s", format_bytes(speed))
                        }));
                    }
                } else if !s.is_buffering.get() {
                    s.status.set(None);
                }
                drop(s);
                tokio::time::sleep(Duration::from_secs(1)).await;
            }
        });
        if let Some(old) = self.inner.lock().unwrap().torrent_watch.replace(h) {
            old.abort();
        }
    }

    // --- Subtitles ---------------------------------------------------------------------------------

    async fn fetch_addon_subtitles(self: &Arc<Self>) {
        let req = self.request();
        let core = self.core.clone();
        let mut list = tokio::time::timeout(
            Duration::from_secs(8),
            core.addons.subtitles(&req.meta_type, &req.video_id),
        )
        .await
        .unwrap_or_default();
        let mut seen = std::collections::HashSet::new();
        list.retain(|s| seen.insert(s.url.clone()));
        self.available_subs.set(list.clone());
        // Older downloads without saved subtitles: save them now that we're online.
        if let Some(item) = req.download_id.as_deref().and_then(|id| core.downloads.store.get(id)) {
            let c = core.clone();
            core.rt.spawn(async move {
                crate::downloads::subtitles::fetch(&c, &item).await;
            });
        }
        let lang = core.settings.subtitle_language();
        if lang.trim().is_empty() || list.is_empty() || self.has_attached_lang(&lang) {
            return;
        }
        tokio::time::sleep(Duration::from_millis(1500)).await; // let mpv report the file's own tracks
        let embedded = self.tracks.with(|t| {
            t.iter()
                .find(|t| {
                    t.kind == TrackKind::Sub
                        && t.addon.is_none()
                        && t.lang.as_deref().is_some_and(|l| same_language(l, &lang))
                })
                .map(|t| t.id)
        });
        if let Some(id) = embedded {
            let _ = self.mpv.set_property("sid", &id.to_string());
            return;
        }
        if let Some(s) = list.into_iter().find(|s| same_language(&s.lang, &lang)) {
            self.load_sub(s).await;
        }
    }

    /// Download a subtitle and add it to mpv (selected or not).
    async fn attach(&self, sub: SubtitleItem, select: bool) -> bool {
        let Some(file) = subtitles::shifted(&self.core.platform.cache_dir(), &sub.url, 0).await else {
            return false;
        };
        let path = file.to_string_lossy().into_owned();
        let title = format!("{} · addon", display_name(&sub.lang));
        let flag = if select { "select" } else { "auto" };
        if let Err(e) = self.mpv.command(&["sub-add", &path, flag, &title, &sub.lang]) {
            log::warn!("sub-add {path}: {e}");
            return false;
        }
        self.inner.lock().unwrap().attached.push((sub, path));
        self.refresh_tracks();
        true
    }

    async fn load_sub(&self, sub: SubtitleItem) -> bool {
        self.loading_subs.set(true);
        let ok = tokio::time::timeout(Duration::from_secs(10), self.attach(sub, true))
            .await
            .unwrap_or(false);
        self.loading_subs.set(false);
        if !ok {
            self.core.platform.toast("Couldn't download that subtitle", false);
        }
        ok
    }

    /// Load the next not-yet-attached addon subtitle in `lang` and switch to it.
    pub fn load_addon_subtitle(self: &Arc<Self>, lang: &str) {
        let attached: Vec<String> = self
            .inner
            .lock()
            .unwrap()
            .attached
            .iter()
            .map(|(s, _)| s.url.clone())
            .collect();
        let next = self
            .available_subs
            .with(|l| l.iter().find(|s| s.lang == lang && !attached.contains(&s.url)).cloned());
        if let Some(sub) = next {
            let me = self.clone();
            self.spawn(async move {
                me.load_sub(sub).await;
            });
        }
    }

    pub fn attached_addon_count(&self, lang: &str) -> usize {
        self.inner
            .lock()
            .unwrap()
            .attached
            .iter()
            .filter(|(s, _)| s.lang == lang)
            .count()
    }

    /// Re-read mpv's track list.
    pub fn refresh_tracks(&self) {
        let m = &self.mpv;
        let n = m.get_int("track-list/count").unwrap_or(0);
        let attached = self.inner.lock().unwrap().attached.clone();
        let mut out = Vec::new();
        let mut per_lang: std::collections::HashMap<String, usize> = Default::default();
        for i in 0..n {
            let p = |k: &str| m.get_string(&format!("track-list/{i}/{k}"));
            let kind = match p("type").as_deref() {
                Some("audio") => TrackKind::Audio,
                Some("sub") => TrackKind::Sub,
                _ => TrackKind::Video,
            };
            let id = p("id").and_then(|s| s.parse().ok()).unwrap_or(0);
            let lang = p("lang").filter(|l| !l.is_empty());
            let file = p("external-filename");
            let addon = file
                .as_ref()
                .and_then(|f| attached.iter().find(|(_, path)| path == f).map(|(s, _)| s.clone()));
            let label = match &addon {
                Some(s) => {
                    let k = per_lang.entry(s.lang.clone()).or_default();
                    *k += 1;
                    let total = attached.iter().filter(|(x, _)| x.lang == s.lang).count();
                    let n = if total > 1 { format!(" {k}") } else { String::new() };
                    format!("{} · addon{n}", display_name(&s.lang))
                }
                None => {
                    let title = p("title").filter(|t| !t.is_empty());
                    let lang_name = lang.as_deref().map(display_name);
                    match (title, lang_name) {
                        (Some(t), Some(l)) if !t.contains(&l) => format!("{t} [{l}]"),
                        (Some(t), _) => t,
                        (None, Some(l)) => l,
                        (None, None) => format!("Track {id}"),
                    }
                }
            };
            out.push(Track {
                id,
                kind,
                label,
                lang: lang.or_else(|| addon.as_ref().map(|s| s.lang.clone())),
                selected: p("selected").as_deref() == Some("yes"),
                addon,
            });
        }
        self.tracks.set(out);
    }

    pub fn subtitle_tracks(&self) -> Vec<Track> {
        self.tracks
            .with(|t| t.iter().filter(|t| t.kind == TrackKind::Sub).cloned().collect())
    }

    pub fn audio_tracks(&self) -> Vec<Track> {
        self.tracks
            .with(|t| t.iter().filter(|t| t.kind == TrackKind::Audio).cloned().collect())
    }

    /// Show a subtitle track (None: subtitles off).
    pub fn select_subtitle(&self, id: Option<i64>) {
        let v = id.map_or("no".to_string(), |i| i.to_string());
        let _ = self.mpv.set_property("sid", &v);
        self.refresh_tracks();
    }

    pub fn select_audio(&self, id: i64) {
        let _ = self.mpv.set_property("aid", &id.to_string());
        self.refresh_tracks();
    }

    pub fn change_subtitle_delay(&self, delta_ms: i64) {
        let d = self.subtitle_delay_ms.get() + delta_ms;
        self.subtitle_delay_ms.set(d);
        let _ = self.mpv.set_double("sub-delay", d as f64 / 1000.0);
    }

    /// Subtitle style settings changed: apply them now.
    pub fn style_changed(&self) {
        for (k, v) in subtitle_style(&self.core) {
            let _ = self.mpv.set_property(k, &v);
        }
    }

    // --- Playback ----------------------------------------------------------------------------------

    pub fn toggle_play(&self) {
        if self.wants_play.get() {
            self.pause()
        } else {
            self.play()
        }
    }

    pub fn play(&self) {
        self.wants_play.set(true);
        let _ = self.mpv.set_flag("pause", false);
    }

    pub fn pause(&self) {
        self.wants_play.set(false);
        let _ = self.mpv.set_flag("pause", true);
    }

    /// The exact playback position (the observed one can lag by a frame).
    pub fn current_position_ms(&self) -> i64 {
        self.mpv
            .get_double("time-pos")
            .map(|t| (t * 1000.0) as i64)
            .unwrap_or_else(|| self.position_ms.get())
            .max(0)
    }

    pub fn seek_to(&self, ms: i64) {
        let d = self.duration_ms.get();
        let ms = if d > 0 {
            ms.clamp(0, (d - 1000).max(0))
        } else {
            ms.max(0)
        };
        let _ = self
            .mpv
            .command(&["seek", &format!("{:.3}", ms as f64 / 1000.0), "absolute"]);
        self.position_ms.set(ms);
    }

    pub fn seek_by(&self, delta_ms: i64) {
        self.seek_to(self.current_position_ms() + delta_ms);
    }

    pub fn start_over(&self) {
        self.seek_to(0);
        self.resumed_from.set(0);
    }

    pub fn set_speed(&self, v: f64) {
        self.speed.set(v);
        let _ = self.mpv.set_double("speed", v);
    }

    pub fn set_volume(&self, v: i32) {
        let v = v.clamp(0, 200);
        if self.volume.get() == v {
            return;
        }
        self.volume.set(v);
        // Asynchronous: a drag sets it many times a second, and mpv may be busy (buffering, seeking).
        let _ = self.mpv.command_async(0, &["set", "volume", &v.to_string()]);
    }

    pub fn toggle_mute(&self) {
        let m = !self.muted.get();
        let _ = self.mpv.set_flag("mute", m);
        self.muted.set(m);
    }

    pub async fn alternative_streams(&self) -> Vec<StreamItem> {
        let req = self.request();
        sort_alternatives(self.core.addons.streams(&req.meta_type, &req.video_id).await)
    }

    /// Switch to another stream and continue from the same moment.
    pub fn switch_source(self: &Arc<Self>, stream: StreamItem) {
        let pos = self.current_position_ms();
        self.save_progress(true);
        let _ = self.mpv.command(&["stop"]);
        {
            let mut r = self.req.lock().unwrap();
            r.stream = Some(stream);
            r.file_path = None;
            r.download_id = None;
        }
        self.inner.lock().unwrap().loading = true;
        self.update_buffering();
        self.status.set(Some("Switching source…".into()));
        let me = self.clone();
        self.spawn(async move { me.start(Some(pos)).await });
    }

    /// The URL being played (to open it in another player).
    pub fn current_url(&self) -> Option<String> {
        self.inner.lock().unwrap().current_url.clone()
    }

    pub fn save_progress(&self, force: bool) {
        let dur = self.duration_ms.get();
        if dur <= 0 {
            return;
        }
        let pos = self.current_position_ms();
        let req = self.request();
        // A loose file (opened from the command line) has no title to remember it under.
        if !req.meta_id.is_empty() {
            self.core.history.update(
                WatchEntry {
                    video_id: req.video_id.clone(),
                    meta_id: req.meta_id.clone(),
                    r#type: req.meta_type.clone(),
                    name: req.meta_name.clone(),
                    poster: req.poster.clone(),
                    label: req.label.clone(),
                    position_ms: pos,
                    duration_ms: dur,
                    updated_at: now_ms(),
                },
                force,
                true,
            );
        }
        if let Some(id) = &req.download_id {
            self.core
                .downloads
                .save_position(id, if dur - pos < 60_000 { 0 } else { pos });
        }
    }

    // --- Watch party -------------------------------------------------------------------------------

    fn attach_party(self: &Arc<Self>, r: PartyRef) {
        if let Some(old) = self.party.get() {
            old.stop();
        }
        let player: Arc<dyn PartyPlayer> = Arc::new(SessionPlayer(Arc::downgrade(self)));
        let p = PartySession::new(r, player, self.core.groups.clone());
        p.start(&self.core.rt);
        self.party.set(Some(p));
    }

    /// Turn what's playing into a watch party in `group_id` (you host it).
    pub fn start_party(self: &Arc<Self>, group_id: &str) {
        let media = self.request().party_media();
        let r = party::start(
            &self.core.groups,
            group_id,
            &media,
            self.current_position_ms(),
            self.wants_play.get(),
        );
        self.req.lock().unwrap().party = Some(r.clone());
        self.attach_party(r);
    }

    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    pub fn close(&self) {
        if self.closed.swap(true, Ordering::SeqCst) {
            return;
        }
        self.core.platform.keep_awake(false);
        if let Some(p) = self.party.get() {
            p.stop();
        }
        self.party.set(None);
        self.save_progress(true);
        let (tasks, watch, online) = {
            let mut i = self.inner.lock().unwrap();
            (std::mem::take(&mut i.tasks), i.torrent_watch.take(), i.online)
        };
        tasks.into_iter().for_each(|t| t.abort());
        if let Some(w) = watch {
            w.abort();
        }
        if online {
            self.core.downloads.set_streaming(false);
        }
        let _ = self.mpv.command(&["stop"]);
        self.mpv.wakeup();
        let video = self.request().video_id;
        crate::downloads::autoclean::run(&self.core, Some(&video));
    }
}

impl Drop for PlayerSession {
    fn drop(&mut self) {
        self.close();
    }
}

/// The session as seen by a watch party (weak, so the party doesn't keep the player alive).
struct SessionPlayer(std::sync::Weak<PlayerSession>);

impl PartyPlayer for SessionPlayer {
    fn position_ms(&self) -> i64 {
        self.0.upgrade().map_or(0, |s| s.current_position_ms())
    }
    fn is_playing(&self) -> bool {
        self.0.upgrade().is_some_and(|s| s.wants_play.get())
    }
    fn is_buffering(&self) -> bool {
        self.0.upgrade().is_some_and(|s| s.is_buffering.get())
    }
    fn play(&self) {
        if let Some(s) = self.0.upgrade() {
            s.play()
        }
    }
    fn pause(&self) {
        if let Some(s) = self.0.upgrade() {
            s.pause()
        }
    }
    fn seek_to(&self, ms: i64) {
        if let Some(s) = self.0.upgrade() {
            s.seek_to(ms)
        }
    }
    fn set_rate(&self, rate: f32) {
        if let Some(s) = self.0.upgrade() {
            let _ = s.mpv.set_double("speed", rate as f64);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::platform::TestPlatform;

    async fn wait_for(what: &str, ms: u64, cond: impl Fn() -> bool) {
        let end = std::time::Instant::now() + Duration::from_millis(ms);
        while !cond() {
            assert!(std::time::Instant::now() < end, "timed out: {what}");
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn plays_a_video_with_resume_seek_subtitles_and_history() {
        if !super::super::mpv::available() {
            eprintln!("skipped: no libmpv");
            return;
        }
        let dir = tempfile::tempdir().unwrap();
        let Some(video) = super::super::test_video(dir.path()) else {
            eprintln!("skipped: no ffmpeg");
            return;
        };
        let core = Core::new(
            Arc::new(TestPlatform::new(dir.path())),
            tokio::runtime::Handle::current(),
        );
        core.settings.set_subtitle_language("en");
        // Resume from 2 s (as if watched before).
        core.history.update(
            WatchEntry {
                video_id: "tt1".into(),
                meta_id: "tt1".into(),
                r#type: "movie".into(),
                name: "Test".into(),
                poster: None,
                label: None,
                position_ms: 2_000,
                duration_ms: 3_600_000,
                updated_at: now_ms(),
            },
            true,
            false,
        );
        let req = PlayRequest {
            file_path: Some(video.to_string_lossy().into_owned()),
            title: "Test".into(),
            meta_type: "movie".into(),
            meta_id: "tt1".into(),
            video_id: "tt1".into(),
            meta_name: "Test".into(),
            ..Default::default()
        };
        let s = PlayerSession::open(core.clone(), req, |m| {
            m.set_option("vo", "null")?;
            m.set_option("ao", "null")
        })
        .unwrap();
        wait_for("playing", 10_000, || !s.is_buffering.get() && s.duration_ms.get() > 0).await;
        assert_eq!(s.resumed_from.get(), 2_000);
        assert!(s.current_position_ms() >= 1_900, "{}", s.current_position_ms());
        assert_eq!(s.status.get(), None);

        s.seek_to(6_000);
        wait_for("seeked", 5_000, || (s.current_position_ms() - 6_000).abs() < 600).await;
        s.pause();
        tokio::time::sleep(Duration::from_millis(300)).await;
        let p = s.current_position_ms();
        tokio::time::sleep(Duration::from_millis(400)).await;
        assert_eq!(s.current_position_ms(), p, "still moving while paused");
        s.set_speed(1.5);
        assert_eq!(s.mpv.get_double("speed"), Some(1.5));

        // An addon subtitle (here a local file) is downloaded, attached and selected.
        let srt = dir.path().join("en.srt");
        std::fs::write(&srt, "1\n00:00:01,000 --> 00:00:09,000\nHello\n").unwrap();
        let sub = SubtitleItem {
            id: "1".into(),
            url: crate::downloads::subtitles::file_url(&srt),
            lang: "eng".into(),
        };
        assert!(s.attach(sub.clone(), true).await);
        let subs = s.subtitle_tracks();
        assert_eq!(subs.len(), 1, "{subs:?}");
        assert_eq!(subs[0].label, "English · addon");
        assert_eq!(subs[0].addon.as_ref(), Some(&sub));
        assert!(subs[0].selected);
        assert_eq!(s.attached_addon_count("eng"), 1);
        s.change_subtitle_delay(500);
        assert_eq!(s.mpv.get_double("sub-delay"), Some(0.5));
        s.select_subtitle(None);
        assert!(!s.subtitle_tracks()[0].selected);
        assert!(s.audio_tracks().is_empty());

        // Progress goes to the watch history.
        s.close();
        let pos = core.history.entry("tt1").unwrap().position_ms;
        assert!((pos - 6_000).abs() < 1_000, "{pos}");
        assert!(s.is_closed());
    }

    #[test]
    fn helpers() {
        let d = DownloadItem::from_json(&serde_json::json!({
            "id": "d1", "title": "Show · S1E2", "subtitle": "1080p", "sourceUrl": "http://x/y.mkv",
            "status": "DOWNLOADING", "metaType": "series", "videoId": "tt9:1:2", "showName": "Show"
        }));
        let d = d.expect("download item");
        let r = request_for_download(&d);
        assert_eq!(r.stream.as_ref().and_then(|s| s.url.as_deref()), Some("http://x/y.mkv"));
        assert_eq!(r.video_id, "tt9:1:2");
        assert_eq!(r.meta_name, "Show");
        assert_eq!(r.download_id.as_deref(), Some("d1"));
        let mk = |n: &str, d: &str| StreamItem {
            name: n.into(),
            description: d.into(),
            info_hash: Some("h".into()),
            ..Default::default()
        };
        let sorted = sort_alternatives(vec![
            mk("720p", "👤 500"),
            mk("1080p", "👤 5"),
            mk("1080p", "👤 50"),
            mk("x", ""),
        ]);
        let names: Vec<_> = sorted.iter().map(|s| (s.name.as_str(), s.seeders())).collect();
        assert_eq!(
            names,
            [
                ("1080p", Some(50)),
                ("1080p", Some(5)),
                ("720p", Some(500)),
                ("x", None)
            ]
        );
    }
}
