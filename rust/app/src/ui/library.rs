//! Library: your saved titles (with categories), the release calendar of your series, recently
//! released episodes, and your watch and search history.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};

use kinostash_core::history::WatchEntry;
use kinostash_core::upcoming::EpisodeRelease;
use kinostash_core::util::{day_label, now_ms, time_label};
use slint::{ComponentHandle, Image, ModelRc, SharedString, VecModel};

use super::home::poster_of;
use super::{App, Screen};
use crate::{ChipData, HomeState, LibraryState, ListRowData, PosterData};

const TABS: [&str; 4] = ["Library", "Upcoming", "New episodes", "History"];

/// What a list row does when clicked or removed.
enum RowAction {
    None,
    Open(String, String),
    Watched(WatchEntry),
    Search(String),
    ClearSearches,
}

#[derive(Default)]
pub struct Library {
    app: RefCell<Weak<App>>,
    tab: Cell<usize>,
    /// None = all; "movie", "series", or "cat:<name>".
    filter: RefCell<Option<String>>,
    filters: RefCell<Vec<Option<String>>>,
    items: Rc<VecModel<PosterData>>,
    rows: Rc<VecModel<ListRowData>>,
    actions: RefCell<Vec<RowAction>>,
    refreshing: Cell<bool>,
    shown_once: Cell<bool>,
}

fn row(kind: &str, title: impl Into<SharedString>) -> ListRowData {
    ListRowData {
        kind: kind.into(),
        title: title.into(),
        ..Default::default()
    }
}

impl Library {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<LibraryState>();
        s.set_items(ModelRc::from(self.items.clone()));
        s.set_rows(ModelRc::from(self.rows.clone()));
        macro_rules! on {
            ($setter:ident, |$l:ident, $a:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |$($arg),*| {
                    if let Some($l) = w.upgrade() {
                        if let Some($a) = $l.app() {
                            $body;
                        }
                    }
                });
            }};
        }
        on!(on_tab_picked, |l, _a, i| {
            l.tab.set(i as usize);
            l.render();
        });
        on!(on_filter_picked, |l, _a, i| {
            let f = l.filters.borrow().get(i as usize).cloned();
            if let Some(f) = f {
                *l.filter.borrow_mut() = f;
                l.render();
            }
        });
        on!(on_filter_menu, |l, a, i| {
            let f = l.filters.borrow().get(i as usize).cloned().flatten();
            if let Some(name) = f.and_then(|f| f.strip_prefix("cat:").map(str::to_string)) {
                l.edit_category(&a, name);
            }
        });
        on!(on_new_category, |_l, a| {
            a.prompt(
                "New category",
                "",
                "e.g. Anime, Watch later",
                |app, name| app.core.library.create_category(&name),
                None,
            )
        });
        on!(on_open, |_l, a, p| a.push(Screen::Detail {
            r#type: p.r#type.to_string(),
            id: p.id.to_string(),
        }));
        on!(on_menu, |_l, a, p| a.title_menu(
            &p.r#type,
            &p.id,
            &p.title,
            &p.poster_url
        ));
        on!(on_row_clicked, |l, a, i| l.row_clicked(&a, i as usize));
        on!(on_row_removed, |l, a, i| {
            match l.actions.borrow().get(i as usize) {
                Some(RowAction::Watched(e)) => a.core.history.set_watched(std::slice::from_ref(e), false, true),
                Some(RowAction::Search(q)) => a.core.searches.remove(q),
                _ => {}
            }
        });
        on!(on_row_action, |l, a, i| {
            if let Some(RowAction::ClearSearches) = l.actions.borrow().get(i as usize) {
                a.core.searches.clear();
            }
        });

        let core = &app.core;
        let refresh = |app: &Rc<App>| app.library.render();
        super::watch_state(
            core,
            core.library.items.subscribe(),
            |l| l.iter().map(|i| i.id.clone()).collect::<Vec<_>>(),
            |app: &Rc<App>| app.library.refresh_releases(),
        );
        super::watch_state(core, core.library.categories.subscribe(), |c| c.clone(), refresh);
        super::watch_state(core, core.upcoming.releases.subscribe(), |l| l.len(), refresh);
        super::watch_state(
            core,
            core.history.entries.subscribe(),
            |l| l.iter().map(|e| e.updated_at).fold(l.len() as i64, i64::wrapping_add),
            refresh,
        );
        super::watch_state(core, core.searches.items.subscribe(), |l| l.clone(), refresh);
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| l.iter().map(|d| (d.id.clone(), d.status as u8)).collect::<Vec<_>>(),
            refresh,
        );
    }

    /// The page became visible.
    pub fn shown(&self) {
        if !self.shown_once.replace(true) {
            self.refresh_releases();
        }
        self.render();
    }

    /// Re-read your series' release dates (after the library changed).
    fn refresh_releases(&self) {
        let Some(app) = self.app() else { return };
        app.core.upcoming.reindex();
        self.refreshing.set(true);
        self.render();
        let core = app.core.clone();
        app.core.rt.spawn(async move {
            core.upcoming.refresh(false).await;
            super::on_ui(|app| {
                app.library.refreshing.set(false);
                app.library.render();
            });
        });
    }

    fn edit_category(&self, app: &Rc<App>, name: String) {
        let old = name.clone();
        let title = format!("Rename or delete \"{name}\"");
        app.prompt(
            &title,
            &old.clone(),
            "e.g. Anime, Watch later",
            move |app, new| {
                if new != old {
                    app.core.library.rename_category(&old, &new);
                    *app.library.filter.borrow_mut() = Some(format!("cat:{new}"));
                }
            },
            Some(Box::new(move |app: &Rc<App>| {
                app.core.library.delete_category(&name);
                app.library.filter.borrow_mut().take();
                app.library.render();
            })),
        );
    }

    fn row_clicked(&self, app: &Rc<App>, i: usize) {
        let action = match self.actions.borrow().get(i) {
            Some(RowAction::Open(t, id)) => Some(Screen::Detail {
                r#type: t.clone(),
                id: id.clone(),
            }),
            Some(RowAction::Watched(e)) => Some(Screen::Detail {
                r#type: e.r#type.clone(),
                id: e.meta_id.clone(),
            }),
            Some(RowAction::Search(q)) => {
                // Search again on Home.
                let q = q.clone();
                app.select_tab(0);
                app.window.global::<HomeState>().set_query(q.clone().into());
                app.home.search(q);
                None
            }
            _ => None,
        };
        if let Some(s) = action {
            app.push(s);
        }
    }

    pub fn render(&self) {
        let Some(app) = self.app() else { return };
        let core = &app.core;
        let s = app.window.global::<LibraryState>();
        let tab = self.tab.get();
        s.set_tab(tab as i32);
        s.set_tabs(ModelRc::new(VecModel::from(
            TABS.iter()
                .enumerate()
                .map(|(i, t)| ChipData {
                    key: t.to_string().into(),
                    label: t.to_string().into(),
                    selected: i == tab,
                })
                .collect::<Vec<_>>(),
        )));
        s.set_message("".into());
        let now = now_ms();
        let mut rows: Vec<ListRowData> = Vec::new();
        let mut actions: Vec<RowAction> = Vec::new();
        match tab {
            0 => {
                let items = core.library.items.get();
                if items.is_empty() {
                    s.set_message(
                        "Your library is empty.\nOpen a movie or series and click \"Add to library\".".into(),
                    );
                    self.items.set_vec(Vec::new());
                } else {
                    let cats = core.library.categories.get();
                    let mut filters: Vec<(Option<String>, String)> = vec![
                        (None, "All".into()),
                        (Some("movie".into()), "Movies".into()),
                        (Some("series".into()), "Series".into()),
                    ];
                    filters.extend(cats.iter().map(|(n, _)| (Some(format!("cat:{n}")), n.clone())));
                    let current = self.filter.borrow().clone();
                    let current = if filters.iter().any(|f| f.0 == current) {
                        current
                    } else {
                        None
                    };
                    s.set_filters(ModelRc::new(VecModel::from(
                        filters
                            .iter()
                            .map(|(k, l)| ChipData {
                                key: k.clone().unwrap_or_default().into(),
                                label: l.clone().into(),
                                selected: *k == current,
                            })
                            .collect::<Vec<_>>(),
                    )));
                    *self.filters.borrow_mut() = filters.into_iter().map(|f| f.0).collect();
                    let shown: Vec<_> = items
                        .iter()
                        .filter(|i| match current.as_deref() {
                            None => true,
                            Some(f) => match f.strip_prefix("cat:") {
                                Some(c) => cats.iter().any(|(n, ids)| n == c && ids.contains(&i.id)),
                                None => i.r#type == f,
                            },
                        })
                        .collect();
                    let posters: Vec<PosterData> = shown
                        .iter()
                        .map(|i| {
                            let next = core.upcoming.next_for(&i.id, now);
                            let sub = next.map(|r| format!("Next: {} {}", r.code(), day_label(r.released_at)));
                            poster_of(core, &i.r#type, &i.id, &i.name, i.poster.as_deref(), sub.as_deref())
                        })
                        .collect();
                    self.items.set_vec(posters);
                    app.images.fill(&self.items);
                    if shown.is_empty() {
                        s.set_message("Nothing here yet.".into());
                    }
                }
            }
            1 => {
                let list = core.upcoming.upcoming(now);
                if list.is_empty() {
                    let has_series = core.library.items.with(|l| l.iter().any(|i| i.r#type == "series"));
                    s.set_message(
                        if self.refreshing.get() {
                            "Checking release dates…"
                        } else if !has_series {
                            "Add ongoing series to your library to see their upcoming episodes here."
                        } else {
                            "No upcoming episodes announced for the series in your library."
                        }
                        .into(),
                    );
                } else {
                    release_rows(&list, &mut rows, &mut actions);
                }
            }
            2 => {
                let list = core.upcoming.recent(14, now);
                if list.is_empty() {
                    s.set_message(
                        if self.refreshing.get() {
                            "Checking…"
                        } else {
                            "No new episodes in the last two weeks."
                        }
                        .into(),
                    );
                } else {
                    release_rows(&list, &mut rows, &mut actions);
                }
            }
            _ => {
                rows.push(row("header", "Watch history"));
                actions.push(RowAction::None);
                let mut watched = core.history.entries.get();
                if watched.is_empty() {
                    rows.push(row("empty", "Nothing watched yet."));
                    actions.push(RowAction::None);
                }
                watched.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
                for e in watched.into_iter().take(100) {
                    let state = if e.finished() {
                        "Watched".to_string()
                    } else {
                        format!("{}% watched", (e.progress() * 100.0) as i32)
                    };
                    rows.push(ListRowData {
                        kind: "item".into(),
                        title: e.name.clone().into(),
                        line2: e.label.clone().unwrap_or_default().into(),
                        line3: format!("{state} · {}", time_label(e.updated_at)).into(),
                        thumb_url: e.poster.clone().unwrap_or_default().into(),
                        removable: true,
                        ..Default::default()
                    });
                    actions.push(RowAction::Watched(e));
                }
                let searches = core.searches.items.get();
                let mut h = row("header", "Search history");
                if !searches.is_empty() {
                    h.action = "Clear".into();
                }
                rows.push(h);
                actions.push(RowAction::ClearSearches);
                if searches.is_empty() {
                    rows.push(row("empty", "No searches yet."));
                    actions.push(RowAction::None);
                }
                for q in searches {
                    rows.push(row("search", q.clone()));
                    actions.push(RowAction::Search(q));
                }
            }
        }
        self.rows.set_vec(rows);
        *self.actions.borrow_mut() = actions;
        app.images
            .fill_with(&self.rows, 160, |r| r.thumb_url.clone(), |r, img: Image| r.thumb = img);
    }
}

/// Episodes grouped by day, under "Today", "Tomorrow", "Mon 30 Nov"…
fn release_rows(list: &[EpisodeRelease], rows: &mut Vec<ListRowData>, actions: &mut Vec<RowAction>) {
    let mut last_day = String::new();
    for e in list {
        let day = day_label(e.released_at);
        if day != last_day {
            rows.push(row("day", day.clone()));
            actions.push(RowAction::None);
            last_day = day;
        }
        let line2: Vec<String> = [e.code(), e.title.clone()]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect();
        rows.push(ListRowData {
            kind: "item".into(),
            title: e.show_name.clone().into(),
            line2: line2.join(" · ").into(),
            line3: time_label(e.released_at).into(),
            thumb_url: e.poster.clone().unwrap_or_default().into(),
            ..Default::default()
        });
        actions.push(RowAction::Open("series".into(), e.meta_id.clone()));
    }
}
