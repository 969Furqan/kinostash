//! Streams for one movie or episode: play or download the best one, or pick from the list.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};

use kinostash_core::downloads::store::DownloadStatus;
use kinostash_core::downloads::DownloadMeta;
use kinostash_core::player::PlayRequest;
use kinostash_core::title_actions as ta;
use kinostash_core::{picker, MetaDetail, StreamItem};
use slint::{ComponentHandle, Model, ModelRc, VecModel};

use super::{on_ui, App};
use crate::{ChipData, StreamData, StreamsState};

const QUALITY_ORDER: [&str; 4] = ["2160p", "1080p", "720p", "480p"];

fn quality_rank(s: &StreamItem) -> usize {
    s.quality()
        .and_then(|q| QUALITY_ORDER.iter().position(|x| *x == q))
        .unwrap_or(99)
}

#[derive(Default)]
pub struct Streams {
    app: RefCell<Weak<App>>,
    screen: RefCell<Option<(String, String, String)>>,
    meta: RefCell<Option<MetaDetail>>,
    all: RefCell<Option<Vec<StreamItem>>>,
    quality: RefCell<Option<String>>,
    qualities: RefCell<Vec<String>>,
    shown: RefCell<Vec<StreamItem>>,
    generation: Cell<u64>,
    /// The rows on screen, and the rest, added as you scroll (hundreds of rows at once take
    /// seconds to lay out).
    rows: Rc<VecModel<StreamData>>,
    pending: RefCell<std::collections::VecDeque<StreamData>>,
}

/// Rows added at a time.
const PAGE: usize = 40;

impl Streams {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<StreamsState>();
        s.set_streams(ModelRc::from(self.rows.clone()));
        let w = Rc::downgrade(self);
        s.on_more(move || {
            if let Some(st) = w.upgrade() {
                st.more();
            }
        });
        macro_rules! on {
            ($setter:ident, |$d:ident, $a:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |$($arg),*| {
                    if let Some($d) = w.upgrade() {
                        if let Some($a) = $d.app() {
                            $body;
                        }
                    }
                });
            }};
        }
        on!(on_back, |_d, a| a.back());
        on!(on_play_best, |d, a| {
            if let Some(b) = d.best() {
                a.play(d.request(&b));
            }
        });
        on!(on_download_best, |d, a| {
            if let Some(b) = d.best() {
                d.download(&a, &b);
            }
        });
        on!(on_best_for_group, |d, a| {
            if let Some(b) = d.best() {
                d.share(&a, b);
            }
        });
        on!(on_quality_picked, |d, _a, i| {
            let q = if i == 0 {
                None
            } else {
                d.qualities.borrow().get(i as usize - 1).cloned()
            };
            *d.quality.borrow_mut() = q;
            d.rows.set_vec(Vec::new());
            d.render();
        });
        on!(on_play, |d, a, i| {
            let s = d.shown.borrow().get(i as usize).cloned();
            if let Some(s) = s {
                a.play(d.request(&s));
            }
        });
        on!(on_download, |d, a, i| {
            let s = d.shown.borrow().get(i as usize).cloned();
            if let Some(s) = s {
                d.download(&a, &s);
            }
        });
        on!(on_share, |d, a, i| {
            let s = d.shown.borrow().get(i as usize).cloned();
            if let Some(s) = s {
                d.share(&a, s);
            }
        });
        let core = &app.core;
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| l.iter().map(|d| (d.id.clone(), d.status as u8)).collect::<Vec<_>>(),
            |app| app.streams.render(),
        );
    }

    pub fn show(self: &Rc<Self>, t: &str, id: &str, video_id: &str) {
        let Some(app) = self.app() else { return };
        let key = (t.to_string(), id.to_string(), video_id.to_string());
        if self.screen.borrow().as_ref() == Some(&key) && self.all.borrow().is_some() {
            self.render();
            return;
        }
        *self.screen.borrow_mut() = Some(key);
        *self.meta.borrow_mut() = app.core.meta_cache.get(t, id);
        self.all.borrow_mut().take();
        self.quality.borrow_mut().take();
        self.rows.set_vec(Vec::new());
        self.generation.set(self.generation.get() + 1);
        let gen = self.generation.get();
        let s = app.window.global::<StreamsState>();
        s.set_title(self.title().into());
        s.set_loading(true);
        s.set_message("".into());
        // Start the streaming server now: by the time a stream is picked it's ready.
        let server = app.core.server.clone();
        app.core.rt.spawn(async move {
            let _ = server.ensure_running().await;
        });
        let core = app.core.clone();
        let (t, video_id) = (t.to_string(), video_id.to_string());
        app.core.rt.spawn(async move {
            let mut list: Vec<StreamItem> = core
                .addons
                .streams(&t, &video_id)
                .await
                .into_iter()
                .filter(StreamItem::is_playable)
                .collect();
            list.sort_by_key(|s| (quality_rank(s), -s.seeders().unwrap_or(0)));
            on_ui(move |app| {
                if app.streams.generation.get() == gen {
                    *app.streams.all.borrow_mut() = Some(list);
                    app.streams.render();
                }
            });
        });
    }

    fn video(&self) -> Option<kinostash_core::Video> {
        let (_, _, video_id) = self.screen.borrow().clone()?;
        self.meta
            .borrow()
            .as_ref()?
            .videos
            .iter()
            .find(|v| v.id == video_id)
            .cloned()
    }

    fn label(&self) -> Option<String> {
        self.video().map(|v| ta::label(&v))
    }

    fn title(&self) -> String {
        let name = self.meta.borrow().as_ref().map(|m| m.name.clone());
        let parts: Vec<String> = name.into_iter().chain(self.label()).collect();
        if parts.is_empty() {
            self.screen.borrow().as_ref().map(|s| s.2.clone()).unwrap_or_default()
        } else {
            parts.join(" · ")
        }
    }

    fn best(&self) -> Option<StreamItem> {
        let app = self.app()?;
        picker::pick(self.all.borrow().as_ref()?, app.core.settings.quality())
    }

    fn request(&self, s: &StreamItem) -> PlayRequest {
        let (t, id, video_id) = self.screen.borrow().clone().unwrap_or_default();
        let title = self.title();
        let meta = self.meta.borrow().clone();
        PlayRequest {
            stream: Some(s.clone()),
            meta_name: meta.as_ref().map_or_else(|| title.clone(), |m| m.name.clone()),
            poster: meta.and_then(|m| m.poster),
            label: self.label(),
            title,
            meta_type: t,
            meta_id: id,
            video_id,
            ..Default::default()
        }
    }

    fn download_meta(&self) -> DownloadMeta {
        let (t, id, video_id) = self.screen.borrow().clone().unwrap_or_default();
        let title = self.title();
        let meta = self.meta.borrow().clone();
        let v = self.video();
        DownloadMeta {
            show_name: meta.as_ref().map_or_else(|| title.clone(), |m| m.name.clone()),
            poster: meta.and_then(|m| m.poster),
            title,
            meta_type: t,
            meta_id: id,
            video_id,
            season: v.as_ref().and_then(|v| v.season),
            episode: v.as_ref().and_then(|v| v.episode),
            episode_title: v.map(|v| v.title),
        }
    }

    fn download(&self, app: &Rc<App>, s: &StreamItem) {
        let msg = match app.core.downloads.enqueue(s, &self.download_meta()) {
            Some(_) => format!(
                "Downloading {} · {} seeders",
                s.quality().unwrap_or_default(),
                s.seeders().unwrap_or(0)
            ),
            None => "This stream can't be downloaded".into(),
        };
        app.show_snackbar(&msg, "", 3);
    }

    fn share(&self, app: &Rc<App>, s: StreamItem) {
        let meta = self.download_meta();
        let share = move |app: &Rc<App>, g: kinostash_core::groups::Group| {
            app.core.groups.share_download(&g.id, &s, &meta);
            app.show_snackbar(&format!("Downloading for {}", g.name), "", 3);
        };
        let hosted = app.core.groups.hosted_groups();
        if hosted.len() == 1 {
            share(app, hosted.into_iter().next().unwrap());
        } else {
            app.pick_group("Download for which group?", true, share);
        }
    }

    fn render(&self) {
        let Some(app) = self.app() else { return };
        let s = app.window.global::<StreamsState>();
        let Some(all) = self.all.borrow().clone() else { return };
        s.set_loading(false);
        if all.is_empty() {
            s.set_message("No streams found. Add a stream addon (e.g. Torrentio) in Settings.".into());
            return;
        }
        s.set_message("".into());
        s.set_best_label(
            self.best()
                .map(|b| format!("Play best · {}", b.quality().unwrap_or_else(|| "auto".into())))
                .unwrap_or_default()
                .into(),
        );
        s.set_can_share(!app.core.groups.hosted_groups().is_empty());
        let qualities: Vec<String> = QUALITY_ORDER
            .iter()
            .filter(|q| all.iter().any(|s| s.quality().as_deref() == Some(**q)))
            .map(|q| q.to_string())
            .collect();
        let current = self.quality.borrow().clone();
        let chips: Vec<ChipData> = std::iter::once(None)
            .chain(qualities.iter().cloned().map(Some))
            .map(|q| ChipData {
                key: q.clone().unwrap_or_default().into(),
                label: q.clone().unwrap_or_else(|| "All".into()).into(),
                selected: q == current,
            })
            .collect();
        s.set_qualities(ModelRc::new(VecModel::from(chips)));
        *self.qualities.borrow_mut() = qualities;
        let shown: Vec<StreamItem> = all
            .into_iter()
            .filter(|s| current.is_none() || s.quality() == current)
            .collect();
        let downloads = app.core.downloads.store.items.get();
        let rows: Vec<StreamData> = shown
            .iter()
            .map(|st| {
                let downloaded = app.core.downloads.completed_file_for(st).is_some();
                let in_queue = !downloaded
                    && st.info_hash.is_some()
                    && downloads.iter().any(|d| {
                        d.info_hash == st.info_hash && d.file_idx == st.file_idx && d.status != DownloadStatus::Failed
                    });
                let mut header: Vec<String> = Vec::new();
                header.extend(st.quality().map(|q| q.to_uppercase()));
                header.push(st.addon_name.clone());
                let mut header = header.join(" · ");
                if downloaded {
                    header += " · on this computer";
                }
                StreamData {
                    header: header.into(),
                    name: st.name.clone().into(),
                    description: st.description.clone().into(),
                    taken: downloaded || in_queue,
                }
            })
            .collect();
        let mut rows: std::collections::VecDeque<StreamData> = rows.into();
        // Keep what was already scrolled into view when the list is redrawn.
        let keep = self.rows.row_count().max(PAGE);
        let first: Vec<StreamData> = rows.drain(..rows.len().min(keep)).collect();
        self.rows.set_vec(first);
        *self.pending.borrow_mut() = rows;
        *self.shown.borrow_mut() = shown;
    }

    /// Scrolled near the end: add the next rows.
    fn more(&self) {
        let mut pending = self.pending.borrow_mut();
        for _ in 0..PAGE {
            let Some(r) = pending.pop_front() else { break };
            self.rows.push(r);
        }
    }
}
