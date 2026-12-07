//! Title details: info, library and categories, the movie entry or a series' seasons and episodes
//! (filters, sort, watched marks, downloads, multi-select).

use std::cell::{Cell, RefCell};
use std::collections::HashSet;
use std::rc::{Rc, Weak};

use kinostash_core::library::LibraryItem;
use kinostash_core::title_actions::{self as ta, EpisodeFilter, EpisodeSort, Episodes};
use kinostash_core::util::{day_label, format_release, now_ms};
use kinostash_core::{MetaDetail, Video};
use slint::{ComponentHandle, Image, Model, ModelRc, VecModel};

use super::menus::{CountTexts, Item};
use super::{on_ui, App, Screen};
use crate::{ChipData, DetailState, EntryData};

/// Episode rows added at a time.
const EPISODE_PAGE: usize = 30;

#[derive(Default)]
pub struct Detail {
    app: RefCell<Weak<App>>,
    screen: RefCell<Option<(String, String)>>,
    meta: RefCell<Option<MetaDetail>>,
    season: Cell<i64>,
    seasons: RefCell<Vec<i64>>,
    filter: Cell<Option<EpisodeFilter>>,
    sort: Cell<Option<EpisodeSort>>,
    selected: RefCell<HashSet<String>>,
    /// The episodes listed, in order (for the row callbacks).
    shown: RefCell<Vec<Video>>,
    episodes: Rc<VecModel<EntryData>>,
    /// Episode rows not shown yet: added as you scroll (a long season at once is slow).
    pending: RefCell<std::collections::VecDeque<EntryData>>,
    generation: Cell<u64>,
}

fn opt(s: &Option<String>) -> String {
    s.clone().unwrap_or_default()
}

impl Detail {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<DetailState>();
        s.set_episodes(ModelRc::from(self.episodes.clone()));
        let w = Rc::downgrade(self);
        s.on_more(move || {
            if let Some(d) = w.upgrade() {
                d.more();
            }
        });
        macro_rules! on {
            ($setter:ident, |$d:ident, $a:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |$($arg),*| {
                    if let Some($d) = w.upgrade() {
                        if let Some($a) = $d.app() {
                            let _ = &$a;
                            $body;
                        }
                    }
                });
            }};
        }
        on!(on_back, |_d, a| a.back());
        on!(on_title_menu, |d, a| d.title_menu(&a));
        on!(on_toggle_library, |d, a| d.toggle_library(&a));
        on!(on_categories, |d, a| {
            if let Some(item) = d.library_item() {
                a.categories_dialog(item);
            }
        });
        on!(on_play_movie, |d, a| {
            if let Some(m) = d.meta.borrow().clone() {
                d.open(&a, &m.id);
            }
        });
        on!(on_download_movie, |d, a| {
            if let Some(m) = d.meta.borrow().clone() {
                download_one(&a, m, None, None);
            }
        });
        on!(on_season_picked, |d, a, i| {
            if let Some(s) = d.seasons.borrow().get(i as usize).copied() {
                d.season.set(s);
            }
            d.episodes.set_vec(Vec::new());
            d.render();
        });
        on!(on_download_menu, |d, a| d.download_menu(&a));
        on!(on_season_menu, |d, a| d.season_menu(&a));
        on!(on_filter_menu, |d, a| d.filter_menu(&a));
        on!(on_sort_menu, |d, a| d.sort_menu(&a));
        on!(on_episode_clicked, |d, a, i| {
            let v = d.shown.borrow().get(i as usize).cloned();
            if let Some(v) = v {
                if d.selecting() {
                    d.toggle(&v.id);
                } else {
                    d.open(&a, &v.id);
                }
            }
        });
        on!(on_episode_menu, |d, a, i| {
            let v = d.shown.borrow().get(i as usize).cloned();
            if let Some(v) = v {
                if d.selecting() {
                    d.toggle(&v.id);
                } else {
                    d.episode_menu(&a, v);
                }
            }
        });
        on!(on_select_season, |d, a| d.select_season());
        on!(on_cancel_select, |d, a| {
            d.selected.borrow_mut().clear();
            d.render();
        });
        on!(on_download_selected, |d, a| {
            let Some(m) = d.meta.borrow().clone() else { return };
            let sel = std::mem::take(&mut *d.selected.borrow_mut());
            let videos: Vec<Video> = m.videos.iter().filter(|v| sel.contains(&v.id)).cloned().collect();
            ta::queue_downloads(&a.core, &m, &videos, None);
            d.render();
        });

        let core = &app.core;
        let refresh = |app: &Rc<App>| app.detail.render();
        super::watch_state(
            core,
            core.history.entries.subscribe(),
            |l| l.iter().map(|e| e.updated_at).fold(l.len() as i64, i64::wrapping_add),
            refresh,
        );
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| {
                l.iter()
                    .map(|d| (d.id.clone(), d.status as u8, (d.progress() * 100.0) as i32))
                    .collect::<Vec<_>>()
            },
            refresh,
        );
        super::watch_state(core, core.library.items.subscribe(), |l| l.len(), refresh);
        super::watch_state(core, ta::preparing().subscribe(), |p| p.len(), refresh);
    }

    /// The page became visible for this title.
    pub fn show(self: &Rc<Self>, t: &str, id: &str) {
        let Some(app) = self.app() else { return };
        let key = (t.to_string(), id.to_string());
        if self.screen.borrow().as_ref() == Some(&key) && self.meta.borrow().is_some() {
            self.render();
            return;
        }
        *self.screen.borrow_mut() = Some(key);
        self.generation.set(self.generation.get() + 1);
        self.meta.borrow_mut().take();
        self.selected.borrow_mut().clear();
        self.episodes.set_vec(Vec::new());
        let s = app.window.global::<DetailState>();
        s.set_error("".into());
        s.set_background(Image::default());
        if self.filter.get().is_none() {
            self.filter
                .set(Some(EpisodeFilter::from_name(&app.core.settings.episode_filter())));
            self.sort
                .set(Some(EpisodeSort::from_name(&app.core.settings.episode_sort())));
        }
        if let Some(m) = app.core.meta_cache.get(t, id) {
            self.loaded(m);
            return;
        }
        s.set_loading(true);
        let gen = self.generation.get();
        let core = app.core.clone();
        let (t, id) = (t.to_string(), id.to_string());
        app.core.rt.spawn(async move {
            let m = core.meta(&t, &id).await;
            on_ui(move |app| {
                if app.detail.generation.get() != gen {
                    return;
                }
                match m {
                    Some(m) => app.detail.loaded(m),
                    None => {
                        let s = app.window.global::<DetailState>();
                        s.set_loading(false);
                        s.set_error("Couldn't load details".into());
                    }
                }
            });
        });
    }

    fn loaded(self: &Rc<Self>, m: MetaDetail) {
        let Some(app) = self.app() else { return };
        let s = app.window.global::<DetailState>();
        s.set_loading(false);
        let last_watched = app.core.history.entries.with(|l| {
            l.iter()
                .filter(|e| e.meta_id == m.id)
                .max_by_key(|e| e.updated_at)
                .map(|e| e.video_id.clone())
        });
        let e = Episodes::new(&app.core, &m);
        self.season.set(e.start_season(last_watched.as_deref()));
        let gen = self.generation.get();
        let bg = m.background.clone().or_else(|| m.poster.clone()).unwrap_or_default();
        let w = Rc::downgrade(self);
        app.images.with(&bg, 1280, move |img| {
            if let Some(d) = w.upgrade() {
                if let (true, Some(app)) = (d.generation.get() == gen, d.app()) {
                    app.window.global::<DetailState>().set_background(img);
                }
            }
        });
        *self.meta.borrow_mut() = Some(m);
        self.render();
    }

    fn selecting(&self) -> bool {
        !self.selected.borrow().is_empty()
    }

    fn toggle(&self, id: &str) {
        {
            let mut sel = self.selected.borrow_mut();
            if !sel.remove(id) {
                sel.insert(id.to_string());
            }
        }
        self.render();
    }

    fn library_item(&self) -> Option<LibraryItem> {
        let (t, _) = self.screen.borrow().clone()?;
        let m = self.meta.borrow().clone()?;
        Some(LibraryItem {
            id: m.id,
            r#type: t,
            name: m.name,
            poster: m.poster,
            added_at: now_ms(),
        })
    }

    fn toggle_library(&self, app: &Rc<App>) {
        let Some(item) = self.library_item() else { return };
        if app.core.library.contains(&item.id) {
            app.core.library.remove(&item.id);
        } else {
            app.core.library.add(item);
        }
    }

    fn title_menu(&self, app: &Rc<App>) {
        let Some(item) = self.library_item() else { return };
        app.title_menu(&item.r#type, &item.id, &item.name, &item.poster.unwrap_or_default());
    }

    /// Play the downloaded copy, or pick a stream.
    fn open(&self, app: &Rc<App>, video_id: &str) {
        if let Some(d) = ta::playable_download(&app.core, video_id) {
            app.play_download(d);
            return;
        }
        let Some((t, id)) = self.screen.borrow().clone() else {
            return;
        };
        app.push(Screen::Streams {
            r#type: t,
            id,
            video_id: video_id.to_string(),
        });
    }

    /// Show everything for the current state.
    pub fn render(&self) {
        let Some(app) = self.app() else { return };
        let Some(m) = self.meta.borrow().clone() else { return };
        let core = &app.core;
        let s = app.window.global::<DetailState>();
        let e = Episodes::new(core, &m);
        let preparing = ta::preparing().get();
        let history = core.history.entries.get();
        let entry_of = |video_id: &str| history.iter().find(|h| h.video_id == video_id);
        let downloads = core.downloads.store.items.get();
        let progress_of =
            |video_id: &str| entry_of(video_id).map_or(-1.0, |h| if h.finished() { 1.0 } else { h.progress() });
        let downloading_of = |video_id: &str| {
            ta::downloading(video_id, &downloads)
                .map(|d| d.progress())
                .or_else(|| preparing.contains(video_id).then_some(0.0))
                .unwrap_or(-1.0)
        };

        s.set_title(m.name.clone().into());
        let mut info: Vec<String> = Vec::new();
        info.extend(m.release_info.clone());
        info.extend(m.runtime.clone());
        info.extend(m.imdb_rating.as_ref().map(|r| format!("★ {r} IMDb")));
        let genres = m.genres.iter().take(3).cloned().collect::<Vec<_>>().join(", ");
        if !genres.is_empty() {
            info.push(genres);
        }
        s.set_info(info.join("  ·  ").into());
        s.set_description(opt(&m.description).into());
        s.set_director(if m.director.is_empty() {
            "".into()
        } else {
            format!(
                "Director: {}",
                m.director.iter().take(3).cloned().collect::<Vec<_>>().join(", ")
            )
            .into()
        });
        s.set_cast(if m.cast.is_empty() {
            "".into()
        } else {
            format!(
                "Cast: {}",
                m.cast.iter().take(6).cloned().collect::<Vec<_>>().join(", ")
            )
            .into()
        });
        s.set_in_library(core.library.contains(&m.id));
        let is_series = e.is_series();
        s.set_is_series(is_series);
        s.set_next("".into());
        s.set_status("".into());

        if !is_series {
            let d = ta::downloaded(&m.id, &downloads).is_some();
            let busy = downloading_of(&m.id);
            let h = entry_of(&m.id);
            s.set_play_label(
                if d {
                    "Play downloaded copy"
                } else if h.is_some_and(|h| !h.finished() && h.position_ms > 30_000) {
                    "Resume · choose stream"
                } else {
                    "Watch · choose stream"
                }
                .into(),
            );
            let mut sub: Vec<String> = Vec::new();
            sub.extend(m.runtime.clone());
            sub.extend(m.release_info.clone());
            let thumb = m.background.clone().or_else(|| m.poster.clone()).unwrap_or_default();
            s.set_movie(EntryData {
                id: m.id.clone().into(),
                thumb: app.images.get(&thumb).unwrap_or_default(),
                thumb_url: thumb.into(),
                title: m.name.clone().into(),
                subtitle: sub.join(" · ").into(),
                subtitle_accent: false,
                progress: progress_of(&m.id),
                watched: h.is_some_and(|h| h.finished()),
                downloaded: d,
                downloading: busy,
                selected: false,
            });
            s.set_movie_can_download(!d && busy < 0.0);
            if s.get_movie().thumb.size().width == 0 {
                let w = self.app.borrow().clone();
                let url = s.get_movie().thumb_url.to_string();
                app.images.with(&url.clone(), 320, move |img| {
                    if let Some(app) = w.upgrade() {
                        let s = app.window.global::<DetailState>();
                        let mut m = s.get_movie();
                        if m.thumb_url == url.as_str() {
                            m.thumb = img;
                            s.set_movie(m);
                        }
                    }
                });
            }
            self.shown.borrow_mut().clear();
            self.episodes.set_vec(Vec::new());
            return;
        }

        match e.next_airing() {
            Some(next) => {
                let at = next.released_at().unwrap_or(0);
                s.set_next(
                    format!(
                        "Next episode: S{}E{} · {} · {}",
                        next.season.unwrap_or(0),
                        next.episode.unwrap_or(0),
                        day_label(at),
                        format_release(at)
                    )
                    .into(),
                );
            }
            None => s.set_status(
                m.status
                    .as_ref()
                    .map(|st| format!("Status: {st}"))
                    .unwrap_or_default()
                    .into(),
            ),
        }

        let seasons = e.seasons();
        let season = self.season.get();
        let chips: Vec<ChipData> = seasons
            .iter()
            .map(|&n| {
                let (done, total) = e.season_progress(n);
                let complete = total > 0 && done == total;
                let name = if n == 0 {
                    "Specials".to_string()
                } else {
                    format!("Season {n}")
                };
                let label = if complete {
                    format!("✓ {name}")
                } else if done > 0 {
                    format!("{name} · {done}/{total}")
                } else {
                    name
                };
                ChipData {
                    key: n.to_string().into(),
                    label: label.into(),
                    selected: n == season,
                }
            })
            .collect();
        s.set_seasons(ModelRc::new(VecModel::from(chips)));
        *self.seasons.borrow_mut() = seasons;

        let filter = self.filter.get().unwrap_or(EpisodeFilter::All);
        let sort = self.sort.get().unwrap_or(EpisodeSort::NumberAsc);
        let in_season = e.of_season(season);
        let shown = e.shown(&in_season, filter, sort);
        s.set_filter_label(filter.label().into());
        s.set_filter_active(filter != EpisodeFilter::All);
        s.set_sort_label(sort.label().into());
        s.set_count_label(
            if shown.len() == in_season.len() {
                format!("{} episodes", shown.len())
            } else {
                format!("{} of {}", shown.len(), in_season.len())
            }
            .into(),
        );
        s.set_empty_text(format!("No episodes match \"{}\" in this season.", filter.label()).into());
        let selected = self.selected.borrow().clone();
        let now = now_ms();
        let rows: Vec<EntryData> = shown
            .iter()
            .map(|v| {
                let thumb = v.thumbnail.clone().unwrap_or_default();
                let at = v.released_at();
                EntryData {
                    id: v.id.clone().into(),
                    thumb: app.images.get(&thumb).unwrap_or_default(),
                    thumb_url: thumb.into(),
                    title: format!("{}. {}", v.episode.map(|n| n.to_string()).unwrap_or_default(), v.title).into(),
                    subtitle: at.map(format_release).unwrap_or_default().into(),
                    subtitle_accent: at.unwrap_or(0) > now,
                    progress: progress_of(&v.id),
                    watched: e.watched.contains(&v.id),
                    downloaded: e.downloaded.contains(&v.id),
                    downloading: downloading_of(&v.id),
                    selected: selected.contains(&v.id),
                }
            })
            .collect();
        // Keep what was already scrolled into view when the list is redrawn.
        let keep = self.episodes.row_count().max(EPISODE_PAGE);
        let mut rows: std::collections::VecDeque<EntryData> = rows.into();
        let first: Vec<EntryData> = rows.drain(..rows.len().min(keep)).collect();
        self.fill_thumbs(&app, &first);
        self.episodes.set_vec(first);
        *self.pending.borrow_mut() = rows;
        *self.shown.borrow_mut() = shown;

        s.set_selecting(!selected.is_empty());
        s.set_selected_label(format!("{} selected", selected.len()).into());
        let aired_here = e.aired_of(&in_season);
        let all_here = !aired_here.is_empty() && aired_here.iter().all(|v| selected.contains(&v.id));
        s.set_select_season_label(if all_here { "Clear season" } else { "Select season" }.into());
    }

    /// Load the thumbnails not in memory yet; each fills in the rows showing it when it arrives.
    /// Scrolled near the end: add the next episodes.
    pub fn more(&self) {
        let Some(app) = self.app() else { return };
        let next: Vec<EntryData> = {
            let mut p = self.pending.borrow_mut();
            let n = p.len().min(EPISODE_PAGE);
            p.drain(..n).collect()
        };
        if next.is_empty() {
            return;
        }
        for r in &next {
            self.episodes.push(r.clone());
        }
        self.fill_thumbs(&app, &next);
    }

    fn fill_thumbs(&self, app: &Rc<App>, rows: &[EntryData]) {
        for r in rows {
            if r.thumb_url.is_empty() || r.thumb.size().width > 0 {
                continue;
            }
            let url = r.thumb_url.to_string();
            let model = Rc::downgrade(&self.episodes);
            app.images.with(&url.clone(), 320, move |img| {
                let Some(model) = model.upgrade() else { return };
                for i in 0..model.row_count() {
                    if let Some(mut row) = model.row_data(i) {
                        if row.thumb_url == url.as_str() {
                            row.thumb = img.clone();
                            model.set_row_data(i, row);
                        }
                    }
                }
            });
        }
    }

    fn select_season(&self) {
        let Some(app) = self.app() else { return };
        let Some(m) = self.meta.borrow().clone() else { return };
        let e = Episodes::new(&app.core, &m);
        let in_season = e.of_season(self.season.get());
        let aired = e.aired_of(&in_season);
        {
            let mut sel = self.selected.borrow_mut();
            if !aired.is_empty() && aired.iter().all(|v| sel.contains(&v.id)) {
                for v in &in_season {
                    sel.remove(&v.id);
                }
            } else {
                sel.extend(aired.into_iter().map(|v| v.id));
            }
        }
        self.render();
    }

    fn start_selecting(&self, ids: impl IntoIterator<Item = String>) {
        *self.selected.borrow_mut() = ids.into_iter().collect();
        self.render();
    }

    fn filter_menu(&self, app: &Rc<App>) {
        let current = self.filter.get().unwrap_or(EpisodeFilter::All);
        let items = EpisodeFilter::ALL
            .into_iter()
            .map(|f| {
                Item::new(f.label(), move |app| {
                    app.detail.filter.set(Some(f));
                    app.core.settings.set_episode_filter(f.name());
                    app.detail.render();
                })
                .current(f == current)
            })
            .collect();
        app.menu("Show episodes", items);
    }

    fn sort_menu(&self, app: &Rc<App>) {
        let current = self.sort.get().unwrap_or(EpisodeSort::NumberAsc);
        let items = EpisodeSort::ALL
            .into_iter()
            .map(|o| {
                Item::new(o.label(), move |app| {
                    app.detail.sort.set(Some(o));
                    app.core.settings.set_episode_sort(o.name());
                    app.detail.render();
                })
                .current(o == current)
            })
            .collect();
        app.menu("Sort episodes", items);
    }

    fn season_name(&self) -> String {
        match self.season.get() {
            0 => "specials".into(),
            n => format!("season {n}"),
        }
    }

    fn download_menu(&self, app: &Rc<App>) {
        let Some(m) = self.meta.borrow().clone() else { return };
        let e = Episodes::new(&app.core, &m);
        let in_season = e.of_season(self.season.get());
        let unwatched = e.unwatched_of(&in_season);
        let aired = e.aired_of(&in_season);
        let next = e.next_unwatched();
        let label = self.season_name();
        let n_unwatched = unwatched.len();
        let n_aired = aired.len();
        let first = aired.first().map(|v| v.id.clone());
        let (m1, m2) = (m.clone(), m.clone());
        let items = vec![
            Item::new(
                format!(
                    "Next unwatched episodes…{}",
                    if next.is_empty() { " (none left)" } else { "" }
                ),
                |app| app.detail.next_count_dialog(app),
            )
            .enabled(!next.is_empty()),
            Item::new(format!("Unwatched in {label} ({n_unwatched})"), move |app| {
                ta::queue_downloads(&app.core, &m1, &unwatched, None)
            })
            .enabled(n_unwatched > 0),
            Item::new(format!("Whole {label} ({n_aired})"), move |app| {
                ta::queue_downloads(&app.core, &m2, &aired, None)
            }),
            Item::new("Select episodes…", move |app| app.detail.start_selecting(first)),
        ];
        app.menu("Download episodes", items);
    }

    fn next_count_dialog(&self, app: &Rc<App>) {
        let Some(m) = self.meta.borrow().clone() else { return };
        let next = Episodes::new(&app.core, &m).next_unwatched();
        if next.is_empty() {
            return;
        }
        let max = next.len() as i32;
        let short = |v: &Video| ta::label(v).split(" · ").next().unwrap_or_default().to_string();
        let list = next.clone();
        app.count_dialog(
            CountTexts {
                title: "Download next unwatched",
                description: &format!("Continues after your last watched episode, across seasons. {max} available."),
                confirm: "Download",
            },
            3,
            max,
            move |n| {
                let n = (n.max(1) as usize).min(list.len());
                format!("{} → {}", short(&list[0]), short(&list[n - 1]))
            },
            move |app, n| {
                let picked: Vec<Video> = next.into_iter().take(n.max(1) as usize).collect();
                ta::queue_downloads(&app.core, &m, &picked, None);
            },
        );
    }

    fn season_menu(&self, app: &Rc<App>) {
        let Some(m) = self.meta.borrow().clone() else { return };
        let e = Episodes::new(&app.core, &m);
        let season = self.season.get();
        let eps = e.of_season(season);
        let aired = e.aired_of(&eps);
        let unwatched = e.unwatched_of(&eps);
        let first = aired.first().map(|v| v.id.clone());
        let title = if season == 0 {
            "Specials".to_string()
        } else {
            format!("Season {season}")
        };
        let mut items = Vec::new();
        {
            let (m, a) = (m.clone(), aired.clone());
            items.push(Item::new("Mark season as watched", move |app| {
                ta::set_watched(&app.core, &m, &a, true)
            }));
        }
        {
            let (m, a) = (m.clone(), eps.clone());
            items.push(Item::new("Mark season as not watched", move |app| {
                ta::set_watched(&app.core, &m, &a, false)
            }));
        }
        if !app.core.groups.hosted_groups().is_empty() {
            let (m, a) = (m.clone(), aired.clone());
            items.push(Item::new("Download season for a group…", move |app| {
                app.pick_group("Download for which group?", true, move |app, g| {
                    ta::queue_downloads(&app.core, &m, &a, Some(&g.id))
                })
            }));
        }
        {
            let (m, a) = (m.clone(), aired.clone());
            items.push(Item::new(
                format!("Download season ({} episodes)", a.len()),
                move |app| ta::queue_downloads(&app.core, &m, &a, None),
            ));
        }
        {
            let m = m.clone();
            items.push(Item::new("Download unwatched in this season", move |app| {
                ta::queue_downloads(&app.core, &m, &unwatched, None)
            }));
        }
        items.push(Item::new("Download next unwatched…", |app| {
            app.detail.next_count_dialog(app)
        }));
        {
            let m = m.clone();
            items.push(Item::new("Download all seasons", move |app| {
                ta::queue_downloads(&app.core, &m, &ta::aired(&m), None)
            }));
        }
        items.push(Item::new("Select episodes…", move |app| {
            app.detail.start_selecting(first)
        }));
        app.menu(&title, items);
    }

    fn episode_menu(&self, app: &Rc<App>, v: Video) {
        let Some(m) = self.meta.borrow().clone() else { return };
        let watched = app
            .core
            .history
            .entries
            .with(|l| l.iter().any(|h| h.video_id == v.id && h.finished()));
        let d = app
            .core
            .downloads
            .store
            .items
            .with(|l| ta::downloaded(&v.id, l).cloned());
        let title = ta::label(&v);
        let mut items = Vec::new();
        if d.is_some() {
            let id = v.id.clone();
            items.push(Item::new("Play downloaded copy", move |app| {
                if let Some(d) = ta::playable_download(&app.core, &id) {
                    app.play_download(d);
                }
            }));
        }
        {
            let id = v.id.clone();
            items.push(Item::new("Choose a stream", move |app| {
                if let Some((t, mid)) = app.detail.screen.borrow().clone() {
                    app.push(Screen::Streams {
                        r#type: t,
                        id: mid,
                        video_id: id,
                    });
                }
            }));
        }
        {
            let id = v.id.clone();
            items.push(Item::new("Select (download several)", move |app| {
                app.detail.start_selecting([id])
            }));
        }
        {
            let (m, v) = (m.clone(), v.clone());
            items.push(Item::new(
                if watched {
                    "Mark as not watched"
                } else {
                    "Mark as watched"
                },
                move |app| ta::set_watched(&app.core, &m, &[v], !watched),
            ));
        }
        {
            let (m, v) = (m.clone(), v.clone());
            items.push(Item::new("Mark all before this as watched", move |app| {
                let idx = m.videos.iter().position(|x| x.id == v.id).unwrap_or(0);
                let before: Vec<Video> = m.videos[..=idx]
                    .iter()
                    .filter(|x| x.season.unwrap_or(1) > 0)
                    .cloned()
                    .collect();
                ta::set_watched(&app.core, &m, &before, true);
            }));
        }
        if !app.core.groups.hosted_groups().is_empty() {
            let (m, v) = (m.clone(), v.clone());
            items.push(Item::new("Download for a group…", move |app| {
                app.pick_group("Download for which group?", true, move |app, g| {
                    download_one(app, m.clone(), Some(v.clone()), Some(g.id));
                })
            }));
        }
        match d {
            None => {
                let label = format!("Download ({})", app.core.settings.quality().label().to_lowercase());
                items.push(Item::new(label, move |app| download_one(app, m, Some(v.clone()), None)));
            }
            Some(d) => items.push(Item::new("Delete download", move |app| {
                app.core.downloads.delete(&d.id)
            })),
        }
        app.menu(&title, items);
    }
}

/// Download the best stream for one movie or episode; tells you how it went.
fn download_one(app: &Rc<App>, m: MetaDetail, v: Option<Video>, group: Option<String>) {
    let core = app.core.clone();
    app.core.rt.spawn(async move {
        let msg = ta::auto_download(&core, &m, v.as_ref(), group.as_deref()).await;
        on_ui(move |app| app.show_snackbar(&msg, "", 3));
    });
}
