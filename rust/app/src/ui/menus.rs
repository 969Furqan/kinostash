//! Menus and dialogs over the window: a list of actions, library categories, a number picker,
//! picking a group; and the menu for a whole title (right-click on a poster).

use std::cell::RefCell;
use std::rc::Rc;

use kinostash_core::groups::Group;
use kinostash_core::library::LibraryItem;
use kinostash_core::title_actions as ta;
use kinostash_core::util::now_ms;
use slint::{ComponentHandle, ModelRc, VecModel};

use super::{on_ui, App};
use crate::{CategoriesState, ChipData, CountState, MenuEntry, MenuState, PromptState};

pub type Action = Box<dyn FnOnce(&Rc<App>)>;

/// One line of a menu.
pub struct Item {
    label: String,
    enabled: bool,
    current: bool,
    action: Action,
}

impl Item {
    pub fn new(label: impl Into<String>, action: impl FnOnce(&Rc<App>) + 'static) -> Self {
        Item {
            label: label.into(),
            enabled: true,
            current: false,
            action: Box::new(action),
        }
    }
    pub fn enabled(mut self, on: bool) -> Self {
        self.enabled = on;
        self
    }
    pub fn current(mut self, on: bool) -> Self {
        self.current = on;
        self
    }
}

type CountFn = Box<dyn Fn(i32) -> String>;
type ConfirmFn = Box<dyn FnOnce(&Rc<App>, i32)>;
type TextFn = Box<dyn FnOnce(&Rc<App>, String)>;

/// The words of a [App::count_dialog].
pub struct CountTexts<'a> {
    pub title: &'a str,
    pub description: &'a str,
    pub confirm: &'a str,
}

#[derive(Default)]
pub struct Menus {
    actions: RefCell<Vec<Option<Action>>>,
    categories: RefCell<Option<(LibraryItem, Vec<String>)>>,
    count_summary: RefCell<Option<CountFn>>,
    count_confirm: RefCell<Option<ConfirmFn>>,
    prompt_ok: RefCell<Option<TextFn>>,
    prompt_delete: RefCell<Option<Action>>,
}

impl Menus {
    pub fn attach(app: &Rc<App>) {
        let m = app.window.global::<MenuState>();
        let w = Rc::downgrade(app);
        m.on_picked(move |i| {
            if let Some(app) = w.upgrade() {
                app.window.global::<MenuState>().set_open(false);
                let action = app
                    .menus
                    .actions
                    .borrow_mut()
                    .get_mut(i as usize)
                    .and_then(Option::take);
                app.menus.actions.borrow_mut().clear();
                if let Some(a) = action {
                    a(&app);
                }
            }
        });
        let w = Rc::downgrade(app);
        m.on_closed(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<MenuState>().set_open(false);
                app.menus.actions.borrow_mut().clear();
            }
        });

        let c = app.window.global::<CategoriesState>();
        let w = Rc::downgrade(app);
        c.on_toggled(move |i| {
            if let Some(app) = w.upgrade() {
                let names = app
                    .core
                    .library
                    .categories
                    .with(|c| c.iter().map(|(n, _)| n.clone()).collect::<Vec<_>>());
                if let Some(name) = names.get(i as usize) {
                    if let Some((_, chosen)) = app.menus.categories.borrow_mut().as_mut() {
                        if let Some(p) = chosen.iter().position(|c| c == name) {
                            chosen.remove(p);
                        } else {
                            chosen.push(name.clone());
                        }
                    }
                }
                app.menus.show_categories(&app);
            }
        });
        let w = Rc::downgrade(app);
        c.on_add(move |name| {
            if let Some(app) = w.upgrade() {
                let name = name.trim().to_string();
                if name.is_empty() {
                    return;
                }
                app.core.library.create_category(&name);
                if let Some((_, chosen)) = app.menus.categories.borrow_mut().as_mut() {
                    if !chosen.contains(&name) {
                        chosen.push(name);
                    }
                }
                app.window.global::<CategoriesState>().set_new_name("".into());
                app.menus.show_categories(&app);
            }
        });
        let w = Rc::downgrade(app);
        c.on_save(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<CategoriesState>().set_open(false);
                if let Some((item, chosen)) = app.menus.categories.borrow_mut().take() {
                    app.core.library.set_categories(&item, &chosen);
                }
            }
        });
        let w = Rc::downgrade(app);
        c.on_cancel(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<CategoriesState>().set_open(false);
                app.menus.categories.borrow_mut().take();
            }
        });

        let p = app.window.global::<PromptState>();
        let w = Rc::downgrade(app);
        p.on_confirmed(move |text| {
            if let Some(app) = w.upgrade() {
                let text = text.trim().to_string();
                if text.is_empty() {
                    return;
                }
                app.window.global::<PromptState>().set_open(false);
                app.menus.prompt_delete.borrow_mut().take();
                let f = app.menus.prompt_ok.borrow_mut().take();
                if let Some(f) = f {
                    f(&app, text);
                }
            }
        });
        let w = Rc::downgrade(app);
        p.on_deleted(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<PromptState>().set_open(false);
                app.menus.prompt_ok.borrow_mut().take();
                let f = app.menus.prompt_delete.borrow_mut().take();
                if let Some(f) = f {
                    f(&app);
                }
            }
        });
        let w = Rc::downgrade(app);
        p.on_cancel(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<PromptState>().set_open(false);
                app.menus.prompt_ok.borrow_mut().take();
                app.menus.prompt_delete.borrow_mut().take();
            }
        });

        let n = app.window.global::<CountState>();
        let w = Rc::downgrade(app);
        n.on_changed(move |v| {
            if let Some(app) = w.upgrade() {
                let s = app.window.global::<CountState>();
                let v = v.clamp(1, s.get_max().max(1));
                s.set_count(v);
                if let Some(f) = &*app.menus.count_summary.borrow() {
                    s.set_summary(f(v).into());
                }
            }
        });
        let w = Rc::downgrade(app);
        n.on_confirmed(move || {
            if let Some(app) = w.upgrade() {
                let s = app.window.global::<CountState>();
                s.set_open(false);
                let v = s.get_count();
                app.menus.count_summary.borrow_mut().take();
                let f = app.menus.count_confirm.borrow_mut().take();
                if let Some(f) = f {
                    f(&app, v);
                }
            }
        });
        let w = Rc::downgrade(app);
        n.on_cancel(move || {
            if let Some(app) = w.upgrade() {
                app.window.global::<CountState>().set_open(false);
                app.menus.count_summary.borrow_mut().take();
                app.menus.count_confirm.borrow_mut().take();
            }
        });
    }

    fn show_categories(&self, app: &App) {
        let chosen = self
            .categories
            .borrow()
            .as_ref()
            .map(|(_, c)| c.clone())
            .unwrap_or_default();
        let chips: Vec<ChipData> = app.core.library.categories.with(|c| {
            c.iter()
                .map(|(n, _)| ChipData {
                    key: n.into(),
                    label: n.into(),
                    selected: chosen.contains(n),
                })
                .collect()
        });
        let s = app.window.global::<CategoriesState>();
        s.set_items(ModelRc::new(VecModel::from(chips)));
        s.set_open(true);
    }
}

impl App {
    /// Show a menu; picking a line runs its action.
    pub fn menu(&self, title: &str, items: Vec<Item>) {
        let entries: Vec<MenuEntry> = items
            .iter()
            .map(|i| MenuEntry {
                label: i.label.clone().into(),
                enabled: i.enabled,
                current: i.current,
            })
            .collect();
        *self.menus.actions.borrow_mut() = items.into_iter().map(|i| Some(i.action)).collect();
        let s = self.window.global::<MenuState>();
        s.set_title(title.into());
        s.set_items(ModelRc::new(VecModel::from(entries)));
        s.set_open(true);
    }

    /// Choose which library categories a title is in (and create new ones).
    pub fn categories_dialog(&self, item: LibraryItem) {
        let chosen = self.core.library.categories_of(&item.id);
        *self.menus.categories.borrow_mut() = Some((item, chosen));
        self.window.global::<CategoriesState>().set_new_name("".into());
        self.menus.show_categories(self);
    }

    /// Pick a number from 1 to `max`.
    pub fn count_dialog(
        &self,
        texts: CountTexts,
        start: i32,
        max: i32,
        summary: impl Fn(i32) -> String + 'static,
        on_confirm: impl FnOnce(&Rc<App>, i32) + 'static,
    ) {
        let s = self.window.global::<CountState>();
        let start = start.clamp(1, max.max(1));
        s.set_title(texts.title.into());
        s.set_description(texts.description.into());
        s.set_confirm(texts.confirm.into());
        s.set_max(max);
        s.set_count(start);
        s.set_summary(summary(start).into());
        *self.menus.count_summary.borrow_mut() = Some(Box::new(summary));
        *self.menus.count_confirm.borrow_mut() = Some(Box::new(on_confirm));
        s.set_open(true);
    }

    /// Ask for a line of text; `on_delete` adds a Delete button.
    pub fn prompt(
        &self,
        title: &str,
        initial: &str,
        placeholder: &str,
        on_ok: impl FnOnce(&Rc<App>, String) + 'static,
        on_delete: Option<Action>,
    ) {
        let s = self.window.global::<PromptState>();
        s.set_title(title.into());
        s.set_text(initial.into());
        s.set_placeholder(placeholder.into());
        s.set_can_delete(on_delete.is_some());
        *self.menus.prompt_ok.borrow_mut() = Some(Box::new(on_ok));
        *self.menus.prompt_delete.borrow_mut() = on_delete;
        s.set_open(true);
    }

    /// Pick one of your groups (only those you host, for sharing downloads).
    pub fn pick_group(&self, title: &str, only_hosted: bool, f: impl Fn(&Rc<App>, Group) + Clone + 'static) {
        let groups = if only_hosted {
            self.core.groups.hosted_groups()
        } else {
            self.core.groups.groups.get()
        };
        if groups.is_empty() {
            self.show_snackbar("You don't host any groups yet", "", 3);
            return;
        }
        let items = groups
            .into_iter()
            .map(|g| {
                let f = f.clone();
                Item::new(g.name.clone(), move |app| f(app, g))
            })
            .collect();
        self.menu(title, items);
    }

    /// The menu for a whole title (right-click on a poster).
    pub fn title_menu(&self, t: &str, id: &str, name: &str, poster: &str) {
        let core = self.core.clone();
        let in_library = core.library.contains(id);
        let item = LibraryItem {
            id: id.into(),
            r#type: t.into(),
            name: name.into(),
            poster: (!poster.is_empty()).then(|| poster.to_string()),
            added_at: now_ms(),
        };
        let (t, id) = (t.to_string(), id.to_string());
        let mut items = vec![
            {
                let item = item.clone();
                Item::new(
                    if in_library {
                        "Remove from library"
                    } else {
                        "Add to library"
                    },
                    move |app| {
                        if in_library {
                            app.core.library.remove(&item.id);
                        } else {
                            app.core.library.add(item);
                        }
                    },
                )
            },
            {
                let item = item.clone();
                Item::new("Add to category…", move |app| app.categories_dialog(item))
            },
        ];
        for watched in [true, false] {
            let (t, id) = (t.clone(), id.clone());
            items.push(Item::new(
                if watched {
                    "Mark as watched"
                } else {
                    "Mark as not watched"
                },
                move |app| {
                    let core = app.core.clone();
                    app.core.rt.spawn(async move {
                        match core.meta(&t, &id).await {
                            Some(meta) if t == "movie" || meta.videos.is_empty() => {
                                ta::set_movie_watched(&core, &meta, watched)
                            }
                            Some(meta) => {
                                let videos = if watched { ta::aired(&meta) } else { meta.videos.clone() };
                                ta::set_watched(&core, &meta, &videos, watched);
                            }
                            None => core.platform.toast("Couldn't load details", false),
                        }
                    });
                },
            ));
        }
        if t == "movie" {
            if !core.groups.hosted_groups().is_empty() {
                let (t, id) = (t.clone(), id.clone());
                items.push(Item::new("Download for a group…", move |app| {
                    app.pick_group("Download for which group?", true, move |app, g| {
                        download_title(app, &t, &id, Some(g.id));
                    });
                }));
            }
            let (t, id) = (t.clone(), id.clone());
            items.push(Item::new("Download (best quality)", move |app| {
                download_title(app, &t, &id, None)
            }));
        }
        self.menu(name, items);
    }
}

/// Download a movie (best stream), for yourself or a group; tells you how it went.
fn download_title(app: &Rc<App>, t: &str, id: &str, group: Option<String>) {
    let core = app.core.clone();
    let (t, id) = (t.to_string(), id.to_string());
    app.core.rt.spawn(async move {
        let msg = match core.meta(&t, &id).await {
            Some(meta) => ta::auto_download(&core, &meta, None, group.as_deref()).await,
            None => "Couldn't load details".into(),
        };
        on_ui(move |app| app.show_snackbar(&msg, "", 3));
    });
}
