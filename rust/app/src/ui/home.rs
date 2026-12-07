//! Home: search with history, tabs (All / Movies / Series / Anime / Upcoming), genre chips,
//! continue watching and the rows of the selected tab, or search results while searching.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};
use std::time::Duration;

use kinostash_core::downloads::store::DownloadStatus;
use kinostash_core::home::{self, Item, Loaded, Row, ANIME, UPCOMING};
use kinostash_core::{Core, MetaPreview};
use slint::{ComponentHandle, Image, Model, ModelRc, SharedString, VecModel};

use super::{on_ui, App, Screen};
use crate::{ChipData, HomeState, PosterData, RowData};

pub const KITSU_URL: &str = "https://anime-kitsu.strem.fun/manifest.json";

/// A catalog to open full screen, with what to filter it by.
pub fn catalog_link(row_key: &str, filter: &str) -> String {
    if filter.is_empty() {
        row_key.to_string()
    } else {
        format!("{row_key}#{filter}")
    }
}

/// A poster for the UI (the image is filled in by [crate::images::Images]).
pub fn poster_of(
    core: &Core,
    t: &str,
    id: &str,
    name: &str,
    poster: Option<&str>,
    subtitle: Option<&str>,
) -> PosterData {
    let downloaded = core.downloads.store.items.with(|l| {
        l.iter()
            .any(|d| d.meta_id.as_deref() == Some(id) && d.status == DownloadStatus::Completed)
    });
    PosterData {
        r#type: t.into(),
        id: id.into(),
        title: name.into(),
        subtitle: subtitle.unwrap_or("").into(),
        poster_url: poster.unwrap_or("").into(),
        poster: Image::default(),
        rating: SharedString::default(),
        progress: -1.0,
        downloaded,
        watched: t == "movie" && core.history.is_watched(id),
    }
}

fn poster_of_item(core: &Core, i: &Item) -> PosterData {
    let mut p = poster_of(
        core,
        &i.r#type,
        &i.id,
        &i.name,
        i.poster.as_deref(),
        i.subtitle.as_deref(),
    );
    p.rating = i.rating.clone().unwrap_or_default().into();
    if let Some(pr) = i.progress {
        p.progress = pr;
    }
    p
}

pub(super) fn poster_of_meta(core: &Core, m: &MetaPreview) -> PosterData {
    let mut p = poster_of(
        core,
        &m.r#type,
        &m.id,
        &m.name,
        m.poster.as_deref(),
        m.release_info.as_deref(),
    );
    p.rating = m.imdb_rating.clone().unwrap_or_default().into();
    p
}

fn chips(list: impl IntoIterator<Item = (String, String, bool)>) -> ModelRc<ChipData> {
    let v: Vec<ChipData> = list
        .into_iter()
        .map(|(key, label, selected)| ChipData {
            key: key.into(),
            label: label.into(),
            selected,
        })
        .collect();
    ModelRc::new(VecModel::from(v))
}

#[derive(Default)]
pub struct Home {
    app: RefCell<Weak<App>>,
    tab: RefCell<String>,
    query: RefCell<String>,
    rows: Rc<VecModel<RowData>>,
    /// The core rows behind `rows` (for "See all").
    core_rows: RefCell<Vec<Row>>,
    recent: RefCell<Vec<String>>,
    genres: RefCell<Vec<String>>,
    /// Bumped on every rebuild; results for an older one are dropped.
    generation: Cell<u64>,
    search_timer: slint::Timer,
    started: Cell<bool>,
}

impl Home {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<HomeState>();
        s.set_rows(ModelRc::from(self.rows.clone()));
        let w = Rc::downgrade(self);
        s.on_select_tab(move |i| {
            if let Some(h) = w.upgrade() {
                let t = home::TABS.get(i as usize).map_or("", |t| t.0);
                *h.tab.borrow_mut() = t.to_string();
                h.rebuild();
            }
        });
        let w = Rc::downgrade(self);
        s.on_query_edited(move |q| {
            if let Some(h) = w.upgrade() {
                h.query_changed(q.to_string());
            }
        });
        let w = Rc::downgrade(self);
        s.on_query_accepted(move |q| {
            if let Some(h) = w.upgrade() {
                if let Some(a) = h.app() {
                    a.core.searches.add(&q);
                }
            }
        });
        let w = Rc::downgrade(self);
        s.on_recent_picked(move |i| {
            if let Some(h) = w.upgrade() {
                let q = h.recent.borrow().get(i as usize).cloned().unwrap_or_default();
                if let Some(a) = h.app() {
                    a.window.global::<HomeState>().set_query(q.clone().into());
                }
                h.query_changed(q);
            }
        });
        let w = Rc::downgrade(self);
        s.on_recent_removed(move |i| {
            if let Some(h) = w.upgrade() {
                let q = h.recent.borrow().get(i as usize).cloned();
                if let (Some(q), Some(a)) = (q, h.app()) {
                    a.core.searches.remove(&q);
                }
            }
        });
        let w = Rc::downgrade(self);
        s.on_genre_picked(move |i| {
            if let Some(h) = w.upgrade() {
                h.open_genre(i as usize);
            }
        });
        let w = Rc::downgrade(self);
        s.on_open(move |p| {
            if let Some(a) = w.upgrade().and_then(|h| h.app()) {
                a.push(Screen::Detail {
                    r#type: p.r#type.to_string(),
                    id: p.id.to_string(),
                });
            }
        });
        let w = Rc::downgrade(self);
        s.on_menu(move |p| {
            if let Some(a) = w.upgrade().and_then(|h| h.app()) {
                a.title_menu(&p.r#type, &p.id, &p.title, &p.poster_url);
            }
        });
        let w = Rc::downgrade(self);
        s.on_see_all(move |key| {
            if let Some(h) = w.upgrade() {
                h.see_all(&key);
            }
        });
        let w = Rc::downgrade(self);
        s.on_install_anime(move || {
            if let Some(a) = w.upgrade().and_then(|h| h.app()) {
                let core = a.core.clone();
                a.core.rt.spawn(async move {
                    let msg = match core.addons.install(KITSU_URL).await {
                        Ok(addon) => format!("Installed {}", addon.name),
                        Err(e) => format!("Couldn't install Anime Kitsu: {e}"),
                    };
                    core.platform.toast(&msg, false);
                });
            }
        });
        self.watch(app);
    }

    /// Rebuild when what Home shows changes.
    fn watch(self: &Rc<Self>, app: &Rc<App>) {
        let core = &app.core;
        let refresh = |app: &Rc<App>| app.home.rebuild();
        super::watch_state(core, core.addons.addons.subscribe(), |a| a.len() as u64, refresh);
        super::watch_state(
            core,
            core.history.entries.subscribe(),
            |l| {
                l.iter()
                    .map(|e| e.updated_at as u64)
                    .fold(l.len() as u64, u64::wrapping_add)
            },
            refresh,
        );
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| {
                l.iter()
                    .filter(|d| d.status == DownloadStatus::Completed)
                    .fold(0u64, |h, d| {
                        h.wrapping_mul(31)
                            .wrapping_add(d.id.len() as u64 + d.id.bytes().map(u64::from).sum::<u64>())
                    })
            },
            refresh,
        );
        super::watch_state(core, home::version().subscribe(), |v| *v, refresh);
        super::watch_state(core, core.library.items.subscribe(), |l| l.len() as u64, refresh);
        super::watch_state(core, core.upcoming.releases.subscribe(), |l| l.len() as u64, refresh);
        super::watch_state(
            core,
            core.searches.items.subscribe(),
            |l| l.iter().map(|s| s.len() as u64).fold(l.len() as u64, u64::wrapping_add),
            |app| app.home.update_recent(),
        );
    }

    /// Home became visible.
    pub fn shown(self: &Rc<Self>) {
        let Some(app) = self.app() else { return };
        if !self.started.replace(true) {
            let core = app.core.clone();
            app.core.rt.spawn(async move {
                core.upcoming.refresh(false).await; // for "New episodes"
            });
            app.core.rt.spawn(async move {
                kinostash_core::anime_ids::ensure().await; // for the Anime tab
            });
            self.rebuild();
        }
    }

    /// Search for `q` (the query field already shows it).
    pub fn search(self: &Rc<Self>, q: String) {
        self.query_changed(q);
    }

    fn query_changed(self: &Rc<Self>, q: String) {
        *self.query.borrow_mut() = q.clone();
        if q.trim().is_empty() {
            self.search_timer.stop();
            self.rebuild();
            return;
        }
        // Debounce typing.
        let w = Rc::downgrade(self);
        self.search_timer
            .start(slint::TimerMode::SingleShot, Duration::from_millis(450), move || {
                if let Some(h) = w.upgrade() {
                    h.rebuild();
                }
            });
    }

    fn update_recent(&self) {
        let Some(app) = self.app() else { return };
        let list: Vec<String> = app.core.searches.items.get().into_iter().take(12).collect();
        let s = app.window.global::<HomeState>();
        s.set_recent(chips(list.iter().map(|q| (q.clone(), q.clone(), false))));
        *self.recent.borrow_mut() = list;
    }

    /// Everything Home shows, for the current tab and query.
    pub fn rebuild(self: &Rc<Self>) {
        let Some(app) = self.app() else { return };
        let core = app.core.clone();
        let gen = self.generation.get() + 1;
        self.generation.set(gen);
        let tab = self.tab.borrow().clone();
        let query = self.query.borrow().trim().to_string();
        let s = app.window.global::<HomeState>();
        s.set_tabs(chips(
            home::TABS
                .iter()
                .map(|(t, label)| (t.to_string(), label.to_string(), *t == tab)),
        ));
        s.set_search_hint(home::search_hint(&tab).into());
        self.update_recent();
        s.set_notice("".into());
        s.set_message("".into());
        self.rows.set_vec(Vec::new());
        self.core_rows.borrow_mut().clear();

        if !query.is_empty() {
            s.set_genres(chips([]));
            s.set_continue_watching(ModelRc::default());
            s.set_anime_prompt(false);
            s.set_loading(true);
            let t = home::search_type(&tab).map(str::to_string);
            let c = core.clone();
            let q = query.clone();
            core.rt.spawn(async move {
                let sections = c.addons.search(&q, t.as_deref()).await;
                let rows: Vec<(String, String, Vec<MetaPreview>)> =
                    sections.into_iter().map(|s| (s.key, s.title, s.items)).collect();
                on_ui(move |app| app.home.show_results(gen, rows));
                // Remember searches people actually looked at.
                tokio::time::sleep(Duration::from_millis(2500)).await;
                on_ui(move |app| {
                    if app.home.generation.get() == gen {
                        app.core.searches.add(&q);
                    }
                });
            });
            return;
        }

        let addons = core.addons.list();
        // Genre chips.
        let genre_source = home::genre_catalog(&addons, &tab).filter(|_| tab != UPCOMING);
        let genres = genre_source
            .as_ref()
            .map(|(_, c)| home::visible_genres(c))
            .unwrap_or_default();
        s.set_genres(chips(genres.iter().map(|g| (g.clone(), g.clone(), false))));
        *self.genres.borrow_mut() = genres;
        // Continue watching.
        let cw: Vec<PosterData> = home::continue_watching_for(&core.history.continue_watching(), &tab)
            .iter()
            .map(|e| {
                let mut p = poster_of(
                    &core,
                    &e.r#type,
                    &e.meta_id,
                    &e.name,
                    e.poster.as_deref(),
                    e.label.as_deref(),
                );
                p.progress = e.progress();
                p
            })
            .collect();
        let cw = Rc::new(VecModel::from(cw));
        app.images.fill(&cw);
        s.set_continue_watching(ModelRc::from(cw));
        s.set_anime_prompt(tab == ANIME && !addons.is_empty() && !home::has_anime_catalogs(&addons));
        s.set_loading(addons.is_empty());
        if addons.is_empty() {
            return;
        }
        if tab == UPCOMING {
            self.build_upcoming(&app, gen);
            return;
        }
        let rows = home::rows_for_tab(&core, &addons, &tab);
        if rows.is_empty() {
            s.set_message("No rows here. Switch some on in Settings → Home rows.".into());
            return;
        }
        for row in &rows {
            let initial = home::initial(&core, row).map(|l| home::filter_for_tab(row, &tab, l));
            match initial {
                Some(l) if l.items.is_empty() && !needs_load(row) => continue,
                Some(l) => {
                    self.push_row(&app, row, &tab, &l, false);
                    if needs_load(row) {
                        self.load_row(&app, gen, row.clone(), tab.clone());
                    }
                }
                None => {
                    self.push_row(&app, row, &tab, &Loaded::default(), true);
                    self.load_row(&app, gen, row.clone(), tab.clone());
                }
            }
        }
    }

    fn push_row(&self, app: &Rc<App>, row: &Row, tab: &str, l: &Loaded, loading: bool) {
        let model = Rc::new(VecModel::from(row_posters(app, row, l)));
        app.images.fill(&model);
        self.rows.push(RowData {
            key: row.key.clone().into(),
            title: l.title.clone().unwrap_or_else(|| row.title(tab)).into(),
            items: ModelRc::from(model),
            loading,
            browsable: row.browsable(),
        });
        self.core_rows.borrow_mut().push(row.clone());
    }

    fn load_row(&self, app: &Rc<App>, gen: u64, row: Row, tab: String) {
        let core = app.core.clone();
        app.core.rt.spawn(async move {
            let loaded = home::filter_for_tab(&row, &tab, home::load(&core, &row).await);
            on_ui(move |app| app.home.row_loaded(gen, &row, &tab, loaded));
        });
    }

    fn row_loaded(&self, gen: u64, row: &Row, _tab: &str, l: Loaded) {
        if gen != self.generation.get() {
            return;
        }
        let Some(app) = self.app() else { return };
        let Some(i) =
            (0..self.rows.row_count()).find(|&i| self.rows.row_data(i).is_some_and(|r| r.key == row.key.as_str()))
        else {
            return;
        };
        if l.items.is_empty() {
            // Empty or failed: hide the row.
            self.rows.remove(i);
            self.core_rows.borrow_mut().retain(|r| r.key != row.key);
            return;
        }
        let model = Rc::new(VecModel::from(row_posters(&app, row, &l)));
        app.images.fill(&model);
        let mut r = self.rows.row_data(i).unwrap();
        r.items = ModelRc::from(model);
        r.loading = false;
        if let Some(t) = l.title {
            r.title = t.into();
        }
        self.rows.set_row_data(i, r);
    }

    fn show_results(&self, gen: u64, sections: Vec<(String, String, Vec<MetaPreview>)>) {
        if gen != self.generation.get() {
            return;
        }
        let Some(app) = self.app() else { return };
        let s = app.window.global::<HomeState>();
        s.set_loading(false);
        if sections.is_empty() {
            s.set_message("Nothing found".into());
        }
        for (key, title, items) in sections {
            let model = Rc::new(VecModel::from(
                items.iter().map(|m| poster_of_meta(&app.core, m)).collect::<Vec<_>>(),
            ));
            app.images.fill(&model);
            self.rows.push(RowData {
                key: key.into(),
                title: title.into(),
                items: ModelRc::from(model),
                loading: false,
                browsable: false,
            });
        }
    }

    /// The Upcoming tab: your series' next episodes, then unreleased movies month by month.
    fn build_upcoming(&self, app: &Rc<App>, gen: u64) {
        let core = &app.core;
        let episodes = home::library_episodes(core, kinostash_core::util::now_ms());
        if !episodes.is_empty() {
            let model = Rc::new(VecModel::from(
                episodes.iter().map(|i| poster_of_item(core, i)).collect::<Vec<_>>(),
            ));
            app.images.fill(&model);
            self.rows.push(RowData {
                key: "up-lib".into(),
                title: "Coming up in your library".into(),
                items: ModelRc::from(model),
                loading: false,
                browsable: false,
            });
        }
        match home::cached_upcoming() {
            Some(u) => self.upcoming_loaded(gen, u),
            None => {
                app.window.global::<HomeState>().set_loading(true);
                let c = core.clone();
                core.rt.spawn(async move {
                    let u = home::load_upcoming(&c, kinostash_core::util::now_ms()).await;
                    on_ui(move |app| app.home.upcoming_loaded(gen, u));
                });
            }
        }
    }

    fn upcoming_loaded(&self, gen: u64, u: home::UpcomingMovies) {
        if gen != self.generation.get() {
            return;
        }
        let Some(app) = self.app() else { return };
        let s = app.window.global::<HomeState>();
        s.set_loading(false);
        if u.movies.is_empty() {
            s.set_message("No upcoming movies found.".into());
            return;
        }
        for (month, list) in home::by_month(&u.movies) {
            let model = Rc::new(VecModel::from(
                list.iter().map(|m| poster_of_meta(&app.core, m)).collect::<Vec<_>>(),
            ));
            app.images.fill(&model);
            self.rows.push(RowData {
                key: format!("up-{month}").into(),
                title: month.into(),
                items: ModelRc::from(model),
                loading: false,
                browsable: false,
            });
        }
        if u.from_tmdb {
            s.set_notice(home::TMDB_NOTICE.into());
        }
    }

    fn open_genre(&self, i: usize) {
        let Some(app) = self.app() else { return };
        let tab = self.tab.borrow().clone();
        let Some(genre) = self.genres.borrow().get(i).cloned() else {
            return;
        };
        let Some((a, c)) = home::genre_catalog(&app.core.addons.list(), &tab) else {
            return;
        };
        let filter = if tab == ANIME { "" } else { tab.as_str() };
        app.push(Screen::Catalog {
            key: catalog_link(&home::row_key(&a, &c), filter),
            genre,
        });
    }

    fn see_all(&self, key: &str) {
        let Some(app) = self.app() else { return };
        let tab = self.tab.borrow().clone();
        let Some(row) = self.core_rows.borrow().iter().find(|r| r.key == key).cloned() else {
            return;
        };
        let (Some(a), Some(c)) = (&row.addon, &row.catalog) else {
            return;
        };
        app.push(Screen::Catalog {
            key: catalog_link(&home::row_key(a, c), &row.see_all_filter(&tab)),
            genre: row.genre.clone().unwrap_or_default(),
        });
    }
}

/// Rows whose cached contents should still be refreshed from the network.
fn needs_load(row: &Row) -> bool {
    !matches!(
        row.kind,
        home::Kind::NewEpisodes | home::Kind::Library | home::Kind::Downloaded
    )
}

/// Posters shown in a Home row: catalog rows show their first ones ("See all" has the rest), as
/// every poster in a row stays decoded in memory while Home is built.
const ROW_POSTERS: usize = 24;

fn row_posters(app: &Rc<App>, row: &Row, l: &Loaded) -> Vec<PosterData> {
    let n = if row.browsable() { ROW_POSTERS } else { usize::MAX };
    l.items.iter().take(n).map(|i| poster_of_item(&app.core, i)).collect()
}
