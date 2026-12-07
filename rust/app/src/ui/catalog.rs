//! A whole catalog as an endless grid ("See all" and the genre chips on Home).

use std::cell::{Cell, RefCell};
use std::collections::HashSet;
use std::rc::{Rc, Weak};

use kinostash_core::home::{self, ANIME};
use kinostash_core::{addon_client, Addon, CatalogDef, MetaPreview};
use slint::{ComponentHandle, ModelRc, VecModel};

use super::home::poster_of_meta;
use super::{on_ui, App, Screen};
use crate::{CatalogState, ChipData};

/// Pages tried in a row when filtering leaves a page empty.
const ATTEMPTS: usize = 4;

#[derive(Default)]
pub struct Catalog {
    app: RefCell<Weak<App>>,
    /// The screen shown (link and genre as opened), to keep the grid when coming back to it.
    opened: RefCell<Option<(String, String)>>,
    source: RefCell<Option<(Addon, CatalogDef)>>,
    filter: RefCell<String>,
    /// None = "All".
    genre: RefCell<Option<String>>,
    options: RefCell<Vec<Option<String>>>,
    items: Rc<VecModel<crate::PosterData>>,
    ids: RefCell<HashSet<String>>,
    fetched: Cell<u32>,
    loading: Cell<bool>,
    end: Cell<bool>,
    generation: Cell<u64>,
}

impl Catalog {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<CatalogState>();
        s.set_items(ModelRc::from(self.items.clone()));
        let w = Rc::downgrade(app);
        s.on_back(move || {
            if let Some(a) = w.upgrade() {
                a.back();
            }
        });
        let w = Rc::downgrade(self);
        s.on_genre_picked(move |i| {
            if let Some(c) = w.upgrade() {
                let g = c.options.borrow().get(i as usize).cloned();
                if let Some(g) = g {
                    if g != *c.genre.borrow() {
                        *c.genre.borrow_mut() = g;
                        c.restart();
                    }
                }
            }
        });
        let w = Rc::downgrade(app);
        s.on_open(move |p| {
            if let Some(a) = w.upgrade() {
                a.push(Screen::Detail {
                    r#type: p.r#type.to_string(),
                    id: p.id.to_string(),
                });
            }
        });
        let w = Rc::downgrade(app);
        s.on_menu(move |p| {
            if let Some(a) = w.upgrade() {
                a.title_menu(&p.r#type, &p.id, &p.title, &p.poster_url);
            }
        });
        let w = Rc::downgrade(self);
        s.on_more(move || {
            if let Some(c) = w.upgrade() {
                c.more();
            }
        });
    }

    /// The page became visible for `link` ("rowKey" or "rowKey#filter") and `genre` ("" = none).
    pub fn show(self: &Rc<Self>, link: &str, genre: &str) {
        let Some(app) = self.app() else { return };
        let opened = (link.to_string(), genre.to_string());
        if self.opened.borrow().as_ref() == Some(&opened) {
            return;
        }
        *self.opened.borrow_mut() = Some(opened);
        let (key, filter) = link.split_once('#').unwrap_or((link, ""));
        let source = app
            .core
            .addons
            .list()
            .into_iter()
            .flat_map(|a| a.catalogs.clone().into_iter().map(move |c| (a.clone(), c)))
            .find(|(a, c)| home::row_key(a, c) == key);
        *self.source.borrow_mut() = source;
        *self.filter.borrow_mut() = filter.to_string();
        *self.genre.borrow_mut() = (!genre.is_empty()).then(|| genre.to_string());
        self.restart();
    }

    /// Forget the page (it was popped), so opening it again starts at the top.
    pub fn forget(&self) {
        self.opened.borrow_mut().take();
    }

    fn restart(self: &Rc<Self>) {
        let Some(app) = self.app() else { return };
        self.generation.set(self.generation.get() + 1);
        self.items.set_vec(Vec::new());
        self.ids.borrow_mut().clear();
        self.fetched.set(0);
        self.loading.set(false);
        self.end.set(false);
        let s = app.window.global::<CatalogState>();
        let filter = self.filter.borrow().clone();
        let genre = self.genre.borrow().clone();
        match &*self.source.borrow() {
            Some((a, c)) => {
                let t = if filter == ANIME {
                    "Anime".to_string()
                } else {
                    home::type_label(&home::effective_type(c))
                };
                match &genre {
                    Some(g) => {
                        s.set_title(format!("{g} · {t}").into());
                        s.set_subtitle(format!("{} · {}", c.name, a.name).into());
                    }
                    None => {
                        s.set_title(c.name.clone().into());
                        s.set_subtitle(format!("{t} · {}", a.name).into());
                    }
                }
                // "All" only when the catalog works without a genre.
                let mut options: Vec<Option<String>> = Vec::new();
                if !c.genres.is_empty() {
                    if !c.requires_extra {
                        options.push(None);
                    }
                    options.extend(home::visible_genres(c).into_iter().map(Some));
                }
                let chips: Vec<ChipData> = options
                    .iter()
                    .map(|g| ChipData {
                        key: g.clone().unwrap_or_default().into(),
                        label: g.clone().unwrap_or_else(|| "All".into()).into(),
                        selected: *g == genre,
                    })
                    .collect();
                s.set_genres(ModelRc::new(VecModel::from(chips)));
                *self.options.borrow_mut() = options;
            }
            None => {
                s.set_title("Catalog".into());
                s.set_subtitle("".into());
                s.set_genres(ModelRc::default());
                self.options.borrow_mut().clear();
                self.end.set(true);
            }
        }
        s.set_loading(false);
        self.more();
    }

    /// Load the next page (if not loading or at the end).
    fn more(self: &Rc<Self>) {
        if self.loading.get() || self.end.get() {
            return;
        }
        let Some(app) = self.app() else { return };
        let Some((a, c)) = self.source.borrow().clone() else {
            return;
        };
        self.loading.set(true);
        app.window.global::<CatalogState>().set_loading(true);
        let gen = self.generation.get();
        let filter = self.filter.borrow().clone();
        let genre = self.genre.borrow().clone();
        let mut skip = self.fetched.get();
        let mut known = self.ids.borrow().clone();
        app.core.rt.spawn(async move {
            if filter == ANIME {
                kinostash_core::anime_ids::ensure().await;
            }
            let mut kept: Vec<MetaPreview> = Vec::new();
            let mut end = false;
            // A filtered page can come back empty while later pages still have matches: try a few.
            for _ in 0..ATTEMPTS {
                let page = addon_client::catalog(&a, &c, None, skip, genre.as_deref())
                    .await
                    .unwrap_or_default();
                // Anime addons list each season separately; with IMDb ids several become one title.
                let fresh: Vec<MetaPreview> = page.iter().filter(|p| known.insert(p.id.clone())).cloned().collect();
                if fresh.is_empty() {
                    end = true;
                    break;
                }
                skip += page.len() as u32;
                kept.extend(fresh.into_iter().filter(|m| {
                    filter.is_empty() || home::accepts(&filter, &m.r#type, &m.id) || (filter == ANIME && m.anime)
                }));
                if !kept.is_empty() {
                    break;
                }
            }
            on_ui(move |app| app.catalog.page_loaded(gen, kept, known, skip, end));
        });
    }

    fn page_loaded(self: &Rc<Self>, gen: u64, kept: Vec<MetaPreview>, known: HashSet<String>, skip: u32, end: bool) {
        if gen != self.generation.get() {
            return;
        }
        let Some(app) = self.app() else { return };
        self.loading.set(false);
        self.end.set(end);
        self.fetched.set(skip);
        *self.ids.borrow_mut() = known;
        for m in &kept {
            self.items.push(poster_of_meta(&app.core, m));
        }
        app.images.fill(&self.items);
        app.window.global::<CatalogState>().set_loading(false);
    }
}
