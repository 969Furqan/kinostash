//! Settings: every section is a list of generic rows (see `settings.slint`), each with a handler.

use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::rc::{Rc, Weak};

use kinostash_core::downloads::autoclean;
use kinostash_core::downloads::format_bytes;
use kinostash_core::home as rows;
use kinostash_core::picker::QualityPref;
use kinostash_core::server::node::ServerState;
use kinostash_core::settings::{AutoDeleteDelay, PlayerChoice, UpdateFrequency};
use kinostash_core::updates::{UpdateState, UPDATE_REPO};
use kinostash_core::util::{day_label, time_label};
use slint::{Color, ComponentHandle, Image, Model, ModelRc, SharedString, VecModel};

use super::menus::Item;
use super::{on_ui, toast, App};
use crate::{ChipData, SectionData, SettingData, SettingsState};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Section {
    General,
    Home,
    Player,
    Subtitles,
    Downloads,
    Updates,
    Account,
    Addons,
    Groups,
    Server,
    About,
}

const SECTIONS: [(Section, &str, &str); 11] = [
    (Section::General, "General", "Start page, preferred quality"),
    (
        Section::Home,
        "Home rows",
        "Genre rows, which rows show and their order",
    ),
    (Section::Player, "Player", "Mouse gestures, seeking, external players"),
    (
        Section::Subtitles,
        "Subtitles",
        "Language, size, colours, position, delay",
    ),
    (Section::Downloads, "Downloads", "Folder, auto-delete watched"),
    (Section::Updates, "App updates", "Check now, automatic updates"),
    (
        Section::Account,
        "Stremio account",
        "Sign in, import addons and library",
    ),
    (Section::Addons, "Addons", "Install, order and remove addons"),
    (Section::Groups, "Groups", "Relay server, your name"),
    (Section::Server, "Streaming server", "Status, version, log"),
    (Section::About, "About", "Version, developer, licences"),
];

/// What happened on a row.
enum Ev {
    Click,
    Toggle(bool),
    Slide(f32),
    SlideDone(f32),
    Edit(String),
    Submit(String),
    Up,
    Down,
    Remove,
    Chip(usize),
    Swatch(usize),
}

type Handler = Rc<dyn Fn(&Rc<App>, Ev)>;

const LANGUAGES: [(&str, &str); 21] = [
    ("", "Off by default"),
    ("en", "English"),
    ("es", "Spanish"),
    ("fr", "French"),
    ("de", "German"),
    ("it", "Italian"),
    ("pt", "Portuguese"),
    ("ru", "Russian"),
    ("ar", "Arabic"),
    ("hi", "Hindi"),
    ("ur", "Urdu"),
    ("tr", "Turkish"),
    ("nl", "Dutch"),
    ("pl", "Polish"),
    ("sv", "Swedish"),
    ("ja", "Japanese"),
    ("ko", "Korean"),
    ("zh", "Chinese"),
    ("id", "Indonesian"),
    ("fa", "Persian"),
    ("bn", "Bengali"),
];
const TEXT_COLORS: [u32; 7] = [
    0xFFFFFFFF, 0xFFFFEB3B, 0xFFFFB547, 0xFF8FC7FF, 0xFF7CFC9A, 0xFFFF8A80, 0xFF000000,
];
const BG_COLORS: [u32; 5] = [0x00000000, 0x66000000, 0xAA000000, 0xFF000000, 0x99FFFFFF];

struct Recommended {
    id: &'static str,
    name: &'static str,
    about: &'static str,
    url: &'static str,
}

const RECOMMENDED: [Recommended; 4] = [
    Recommended {
        id: "tmdb-addon",
        name: "The Movie Database (TMDB)",
        about: "Trending and latest releases (movies and series).",
        url: "https://94c8cb9f702d-tmdb-addon.baby-beamup.club/manifest.json",
    },
    Recommended {
        id: "pw.ers.netflix-catalog",
        name: "Streaming Catalogs",
        about: "What's on Netflix, Disney+, Prime Video, HBO Max and Apple TV+.",
        url: "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club/manifest.json",
    },
    Recommended {
        id: "community.anime.kitsu",
        name: "Anime Kitsu",
        about: "Trending, airing and top-rated anime.",
        url: super::home::KITSU_URL,
    },
    Recommended {
        id: "community.trakt-tv",
        name: "Trakt",
        about: "Trending and popular movies and series on Trakt.",
        url: "https://2ecbbd610840-trakt.baby-beamup.club/manifest.json",
    },
];

const DEV_EMAIL: &str = "969.furqan@gmail.com";

#[derive(Default)]
pub struct Settings {
    app: RefCell<Weak<App>>,
    section: Cell<Option<usize>>,
    rows: Rc<VecModel<SettingData>>,
    handlers: RefCell<Vec<Option<Handler>>>,
    /// Text typed into inputs (by name), kept across re-renders.
    form: RefCell<HashMap<&'static str, String>>,
    /// Sign in (false) or create an account (true).
    create_account: Cell<bool>,
    agree: Cell<bool>,
    marketing: Cell<bool>,
    busy: RefCell<Option<&'static str>>,
}

/// Rows being built, with their handlers.
struct Build {
    rows: Vec<SettingData>,
    handlers: Vec<Option<Handler>>,
}

fn base(kind: &str, title: impl Into<SharedString>) -> SettingData {
    SettingData {
        kind: kind.into(),
        title: title.into(),
        enabled: true,
        ..Default::default()
    }
}

impl Build {
    fn push(&mut self, row: SettingData, h: Option<Handler>) {
        self.rows.push(row);
        self.handlers.push(h);
    }
    fn header(&mut self, t: &str) {
        self.push(base("header", t), None);
    }
    fn text(&mut self, t: impl Into<SharedString>) {
        self.push(base("text", t), None);
    }
    fn accent_text(&mut self, t: impl Into<SharedString>) {
        self.push(
            SettingData {
                accent: true,
                ..base("text", t)
            },
            None,
        );
    }
    fn switch(&mut self, title: &str, text: &str, on: bool, f: impl Fn(&Rc<App>, bool) + 'static) {
        self.push(
            SettingData {
                text: text.into(),
                checked: on,
                ..base("switch", title)
            },
            Some(Rc::new(move |a, e| {
                if let Ev::Toggle(v) = e {
                    f(a, v)
                }
            })),
        );
    }
    fn radio(&mut self, title: &str, on: bool, f: impl Fn(&Rc<App>) + 'static) {
        self.push(
            SettingData {
                checked: on,
                ..base("radio", title)
            },
            Some(Rc::new(move |a, e| {
                if let Ev::Click = e {
                    f(a)
                }
            })),
        );
    }
    fn button(&mut self, title: &str, accent: bool, enabled: bool, f: impl Fn(&Rc<App>) + 'static) {
        self.push(
            SettingData {
                accent,
                enabled,
                ..base("button", title)
            },
            Some(Rc::new(move |a, e| {
                if let Ev::Click = e {
                    f(a)
                }
            })),
        );
    }
    /// A slider from `min` to `max`, rounded to `step`; `label` shows the value in the title.
    fn slider(
        &mut self,
        label: impl Fn(f32) -> String + 'static,
        value: f32,
        (min, max, step): (f32, f32, f32),
        f: impl Fn(&Rc<App>, i32) + 'static,
    ) {
        let index = self.rows.len();
        let label = Rc::new(label);
        let l = label.clone();
        self.push(
            SettingData {
                num: value,
                min,
                max,
                ..base("slider", l(value))
            },
            Some(Rc::new(move |a, e| {
                let (v, done) = match e {
                    Ev::Slide(v) => (v, false),
                    Ev::SlideDone(v) => (v, true),
                    _ => return,
                };
                let v = ((v / step).round() * step).clamp(min, max);
                // Show the new value straight away; save it when released.
                let s = &a.settings;
                if let Some(mut row) = s.rows.row_data(index) {
                    row.num = v;
                    row.title = label(v).into();
                    s.rows.set_row_data(index, row);
                }
                if done {
                    f(a, v as i32);
                    s.render();
                }
            })),
        );
    }
}

fn argb(c: u32) -> Color {
    Color::from_argb_encoded(c)
}

impl Settings {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<SettingsState>();
        let sections: Vec<SectionData> = SECTIONS
            .iter()
            .map(|(_, t, sub)| SectionData {
                title: (*t).into(),
                subtitle: (*sub).into(),
            })
            .collect();
        s.set_sections(ModelRc::new(VecModel::from(sections)));
        s.set_rows(ModelRc::from(self.rows.clone()));
        s.set_section(-1);
        let w = Rc::downgrade(self);
        s.on_section_picked(move |i| {
            if let Some(st) = w.upgrade() {
                st.section.set(Some(i as usize));
                st.render();
            }
        });
        let w = Rc::downgrade(self);
        s.on_back(move || {
            if let Some(st) = w.upgrade() {
                st.section.set(None);
                st.render();
            }
        });
        macro_rules! ev {
            ($setter:ident, |$($arg:ident),*| $ev:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |i, $($arg),*| {
                    if let Some(st) = w.upgrade() {
                        st.fire(i as usize, $ev);
                    }
                });
            }};
        }
        let w = Rc::downgrade(self);
        s.on_clicked(move |i| {
            if let Some(st) = w.upgrade() {
                st.fire(i as usize, Ev::Click)
            }
        });
        ev!(on_toggled, |v| Ev::Toggle(v));
        ev!(on_slid, |v| Ev::Slide(v));
        ev!(on_slide_done, |v| Ev::SlideDone(v));
        ev!(on_edited, |t| Ev::Edit(t.to_string()));
        ev!(on_submitted, |t| Ev::Submit(t.to_string()));
        ev!(on_chip, |j| Ev::Chip(j as usize));
        ev!(on_swatch, |j| Ev::Swatch(j as usize));
        let w = Rc::downgrade(self);
        s.on_up(move |i| {
            if let Some(st) = w.upgrade() {
                st.fire(i as usize, Ev::Up)
            }
        });
        let w = Rc::downgrade(self);
        s.on_down(move |i| {
            if let Some(st) = w.upgrade() {
                st.fire(i as usize, Ev::Down)
            }
        });
        let w = Rc::downgrade(self);
        s.on_remove(move |i| {
            if let Some(st) = w.upgrade() {
                st.fire(i as usize, Ev::Remove)
            }
        });

        // Live sections follow their state.
        let core = &app.core;
        let refresh = |a: &Rc<App>| a.settings.render();
        super::watch_state(core, core.addons.addons.subscribe(), |l| l.len(), refresh);
        super::watch_state(core, core.account.email.subscribe(), |e| e.clone(), refresh);
        super::watch_state(core, core.updates.state.subscribe(), |s| s.clone(), refresh);
        super::watch_state(core, core.server.state.subscribe(), |s| s.clone(), refresh);
        super::watch_state(core, core.server.pending_update.subscribe(), |s| s.clone(), refresh);
        super::watch_state(core, rows::version().subscribe(), |v| *v, refresh);
    }

    /// Show a section ("updates", "addons"…: its title's first word, lower case).
    pub fn select(&self, name: &str) {
        let i = SECTIONS
            .iter()
            .position(|(_, t, _)| t.to_lowercase().split(' ').any(|w| w == name));
        if let Some(i) = i {
            self.section.set(Some(i));
        }
    }

    fn fire(&self, i: usize, e: Ev) {
        let h = self.handlers.borrow().get(i).cloned().flatten();
        if let (Some(h), Some(app)) = (h, self.app()) {
            h(&app, e);
        }
    }

    fn current(&self) -> Option<Section> {
        self.section.get().and_then(|i| SECTIONS.get(i)).map(|s| s.0)
    }

    /// Rebuild the open section (only while Settings is showing).
    pub fn render(&self) {
        let Some(app) = self.app() else { return };
        let st = app.window.global::<SettingsState>();
        st.set_section(self.section.get().map_or(-1, |i| i as i32));
        let mut b = Build {
            rows: Vec::new(),
            handlers: Vec::new(),
        };
        match self.current() {
            Some(Section::General) => general(&app, &mut b),
            Some(Section::Home) => home_rows(&app, &mut b),
            Some(Section::Player) => player(&app, &mut b),
            Some(Section::Subtitles) => subtitles(&app, &mut b),
            Some(Section::Downloads) => downloads(&app, &mut b),
            Some(Section::Updates) => updates(&app, &mut b),
            Some(Section::Account) => self.account(&app, &mut b),
            Some(Section::Addons) => self.addons(&app, &mut b),
            Some(Section::Groups) => groups(&app, &mut b),
            Some(Section::Server) => server(&app, &mut b),
            Some(Section::About) => about(&app, &mut b),
            None => {}
        }
        // Keep the images already loaded (logos).
        for r in &mut b.rows {
            if !r.image_url.is_empty() {
                if let Some(img) = app.images.get(&r.image_url) {
                    r.image = img;
                }
            }
        }
        *self.handlers.borrow_mut() = b.handlers;
        self.rows.set_vec(b.rows);
        app.images
            .fill_with(&self.rows, 96, |r| r.image_url.clone(), |r, img: Image| r.image = img);
    }

    fn field(&self, name: &'static str) -> String {
        self.form.borrow().get(name).cloned().unwrap_or_default()
    }

    /// A text input that remembers what's typed; `button` (if any) runs `go`.
    fn input(
        &self,
        b: &mut Build,
        name: &'static str,
        placeholder: &str,
        password: bool,
        button: Option<(&str, bool)>,
        go: impl Fn(&Rc<App>) + 'static,
    ) {
        let go = Rc::new(go);
        b.push(
            SettingData {
                value: self.field(name).into(),
                password,
                text: button.map_or("", |b| b.0).into(),
                enabled: button.is_none_or(|b| b.1),
                ..base("input", placeholder)
            },
            Some(Rc::new(move |a, e| match e {
                Ev::Edit(t) => {
                    a.settings.form.borrow_mut().insert(name, t);
                }
                Ev::Submit(t) => {
                    a.settings.form.borrow_mut().insert(name, t);
                    go(a);
                }
                Ev::Click => go(a),
                _ => {}
            })),
        );
    }

    fn account(&self, app: &Rc<App>, b: &mut Build) {
        let busy = self.busy.borrow().is_some();
        if let Some(email) = app.core.account.email.get() {
            b.header("Signed in");
            b.push(base("item", email), None);
            b.text("Your library and watched episodes stay in sync with Stremio: changes made here are sent to your Stremio account, and changes made in Stremio come in when Kinostash starts (or use Sync now).");
            b.button(if busy { "Syncing…" } else { "Sync now" }, true, !busy, |a| {
                *a.settings.busy.borrow_mut() = Some("sync");
                a.settings.render();
                sync_after(a, "Synced");
            });
            b.button("Sign out", false, true, |a| {
                a.core.account.logout();
                a.settings.render();
            });
            return;
        }
        let create = self.create_account.get();
        b.push(
            SettingData {
                chips: ModelRc::new(VecModel::from(vec![
                    ChipData {
                        key: "".into(),
                        label: "Sign in".into(),
                        selected: !create,
                    },
                    ChipData {
                        key: "".into(),
                        label: "Create account".into(),
                        selected: create,
                    },
                ])),
                ..base("chips", "")
            },
            Some(Rc::new(|a, e| {
                if let Ev::Chip(j) = e {
                    a.settings.create_account.set(j == 1);
                    a.settings.render();
                }
            })),
        );
        b.header(if create {
            "Create a Stremio account"
        } else {
            "Sign in to Stremio"
        });
        b.text(if create {
            "A free Stremio account syncs your library and addons with Stremio on your other devices. Torrentio, OpenSubtitles and Cinemeta are added to it automatically."
        } else {
            "Imports your addons and library and keeps the library in sync. Kinostash only stores the login token."
        });
        self.input(b, "email", "Email", false, None, |_| {});
        let submit = |a: &Rc<App>| a.settings.sign_in();
        if create {
            self.input(b, "pass", "Password", true, None, |_| {});
            self.input(b, "pass2", "Repeat password", true, None, submit);
            b.switch(
                "I agree to Stremio's Terms of Service and Privacy Policy",
                "",
                self.agree.get(),
                |a, v| {
                    a.settings.agree.set(v);
                    a.settings.render();
                },
            );
            b.button("Terms", false, true, |a| {
                a.core.platform.open_url("https://www.stremio.com/tos")
            });
            b.button("Privacy Policy", false, true, |a| {
                a.core.platform.open_url("https://www.stremio.com/privacy")
            });
            b.switch("Send me Stremio news (optional)", "", self.marketing.get(), |a, v| {
                a.settings.marketing.set(v)
            });
        } else {
            self.input(b, "pass", "Password", true, None, submit);
        }
        let label = if busy {
            "Please wait…"
        } else if create {
            "Create account"
        } else {
            "Sign in"
        };
        b.button(label, true, !busy, submit);
    }

    fn sign_in(&self) {
        let Some(app) = self.app() else { return };
        if self.busy.borrow().is_some() {
            return;
        }
        let create = self.create_account.get();
        let email = self.field("email").trim().to_string();
        let pass = self.field("pass");
        if !email.contains('@') || pass.is_empty() {
            toast("Enter your email and password", false);
            return;
        }
        if create {
            if pass.len() < 6 {
                toast("Use at least 6 characters for the password", false);
                return;
            }
            if pass != self.field("pass2") {
                toast("The passwords don't match", false);
                return;
            }
            if !self.agree.get() {
                toast("Agree to Stremio's terms to create an account", false);
                return;
            }
        }
        *self.busy.borrow_mut() = Some("account");
        self.render();
        let core = app.core.clone();
        let marketing = self.marketing.get();
        app.core.rt.spawn(async move {
            let r = if create {
                core.account.register(&email, &pass, marketing).await
            } else {
                core.account.login(&email, &pass).await
            };
            on_ui(move |a| {
                {
                    let mut f = a.settings.form.borrow_mut();
                    f.remove("pass");
                    f.remove("pass2");
                }
                match r {
                    Ok(()) => sync_after(a, if create { "Account created" } else { "Signed in" }),
                    Err(e) => {
                        *a.settings.busy.borrow_mut() = None;
                        let what = if create { "Sign-up failed" } else { "Sign-in failed" };
                        toast(&format!("{what}: {e}"), true);
                        a.settings.render();
                    }
                }
            });
        });
    }

    fn addons(&self, app: &Rc<App>, b: &mut Build) {
        let addons = app.core.addons.list();
        b.header("Addons");
        b.text("Paste an addon link (https://…/manifest.json or stremio://…). Configure Torrentio at torrentio.strem.fun/configure and paste its link here.");
        let busy = self.busy.borrow().is_some();
        self.input(
            b,
            "addon",
            "Addon URL",
            false,
            Some((if busy { "Adding…" } else { "Add" }, !busy)),
            |a| {
                let url = a.settings.field("addon").trim().to_string();
                if !url.is_empty() {
                    install(a, url, "addon", true);
                }
            },
        );
        let last = addons.len().saturating_sub(1);
        for (i, a) in addons.iter().enumerate() {
            let resources: Vec<&str> = a.resources.keys().map(String::as_str).collect();
            let url = a.transport_url.clone();
            b.push(
                SettingData {
                    text: format!("{} · v{}", resources.join(" · "), a.version).into(),
                    image_url: a.logo.clone().unwrap_or_default().into(),
                    can_up: i > 0,
                    can_down: i < last,
                    can_remove: true,
                    ..base("item", a.name.as_str())
                },
                Some(Rc::new(move |app, e| match e {
                    Ev::Up => app.core.addons.move_addon(&url, true),
                    Ev::Down => app.core.addons.move_addon(&url, false),
                    Ev::Remove => {
                        let url = url.clone();
                        app.menu(
                            "Remove this addon?",
                            vec![Item::new("Remove", move |a| a.core.addons.remove(&url))],
                        );
                    }
                    _ => {}
                })),
            );
        }
        if addons.is_empty() {
            b.button("Install default addons", true, true, |a| {
                let core = a.core.clone();
                a.core.rt.spawn(async move { core.addons.ensure_defaults().await });
            });
        }
        b.header("Recommended catalogs");
        b.text("Addons that add rows to Home. Their rows can be switched off or reordered in Settings → Home rows.");
        let busy = *self.busy.borrow();
        for r in &RECOMMENDED {
            let installed = addons.iter().any(|a| a.id == r.id);
            let url = r.url;
            let installing = busy == Some(r.id);
            b.push(
                SettingData {
                    text: r.about.into(),
                    value: if installed {
                        "Installed".into()
                    } else if installing {
                        "Installing…".into()
                    } else {
                        "Install".into()
                    },
                    enabled: !installed && busy.is_none(),
                    ..base("item", r.name)
                },
                Some(Rc::new(move |a, e| {
                    if let Ev::Click = e {
                        let id = RECOMMENDED.iter().find(|r| r.url == url).map_or("addon", |r| r.id);
                        install(a, url.to_string(), id, false);
                    }
                })),
            );
        }
    }
}

/// Install an addon (`busy` names what is installing, for the buttons).
fn install(app: &Rc<App>, url: String, busy: &'static str, clear_field: bool) {
    *app.settings.busy.borrow_mut() = Some(busy);
    app.settings.render();
    let core = app.core.clone();
    app.core.rt.spawn(async move {
        let r = core.addons.install(&url).await;
        on_ui(move |a| {
            *a.settings.busy.borrow_mut() = None;
            match r {
                Ok(addon) => {
                    toast(&format!("Installed {}", addon.name), false);
                    if clear_field {
                        a.settings.form.borrow_mut().remove("addon");
                    }
                }
                Err(e) => toast(&format!("Couldn't install: {e}"), true),
            }
            a.settings.render();
        });
    });
}

/// After signing in: import addons and library, then say what happened.
fn sync_after(app: &Rc<App>, what: &'static str) {
    let core = app.core.clone();
    app.core.rt.spawn(async move {
        let r = core.after_sign_in().await;
        on_ui(move |a| {
            *a.settings.busy.borrow_mut() = None;
            let msg = match r {
                Err(e) => format!("{what}, but syncing failed: {e}"),
                Ok(res) => {
                    let mut m = format!(
                        "{what}. {} addons, {} titles imported",
                        res.addons_imported, res.library_imported
                    );
                    if res.library_pushed > 0 {
                        m += &format!(", {} sent to Stremio", res.library_pushed);
                    }
                    if res.addons_added_to_account > 0 {
                        m += &format!(", {} addons added to your account", res.addons_added_to_account);
                    }
                    if res.watched_synced > 0 {
                        m += &format!(", watched progress updated for {} titles", res.watched_synced);
                    }
                    m
                }
            };
            toast(&msg, true);
            a.settings.render();
        });
    });
}

fn rerender(a: &Rc<App>) {
    a.settings.render();
}

fn general(app: &Rc<App>, b: &mut Build) {
    let s = &app.core.settings;
    b.header("Open the app on");
    let start = s.start_page();
    for (v, l) in [("home", "Home"), ("library", "Library"), ("downloads", "Downloads")] {
        b.radio(l, start == v, move |a| {
            a.core.settings.set_start_page(v);
            rerender(a);
        });
    }
    b.text("Takes effect the next time the app starts.");
    b.header("Preferred quality");
    b.text("Used by \"Play best\", \"Download best\" and season downloads. If it isn't available, the next lower quality is used (then higher), and among those the source with the most seeders, for the fastest start and downloads.");
    let q = s.quality();
    for p in QualityPref::ALL {
        b.radio(p.label(), q == p, move |a| {
            a.core.settings.set_quality(p);
            rerender(a);
        });
    }
}

fn home_rows(app: &Rc<App>, b: &mut Build) {
    let core = &app.core;
    let addons = core.addons.list();
    b.header("Genre rows");
    b.text("Genres that get their own row on Home (and on the Movies, Series or Anime tab).");
    for (t, label) in [("movie", "Movies"), ("series", "Series"), ("anime", "Anime")] {
        let Some((_, cat)) = rows::genre_catalog(&addons, t) else {
            continue;
        };
        let on = rows::genres(core, t);
        let all = rows::visible_genres(&cat);
        let chips: Vec<ChipData> = all
            .iter()
            .map(|g| ChipData {
                key: g.as_str().into(),
                label: g.as_str().into(),
                selected: on.contains(g),
            })
            .collect();
        b.push(
            SettingData {
                chips: ModelRc::new(VecModel::from(chips)),
                ..base("chips", label)
            },
            Some(Rc::new(move |a, e| {
                if let Ev::Chip(j) = e {
                    if let Some(g) = all.get(j) {
                        let on = rows::genres(&a.core, t).contains(g);
                        rows::set_genre(&a.core, t, g, !on);
                    }
                }
            })),
        );
    }
    b.header("Rows");
    b.text("Switch rows on or off and change their order. \"Continue watching\" always comes first. Rows from addons you install appear here too.");
    let all = Rc::new(rows::all_rows(core, &addons));
    let last = all.len().saturating_sub(1);
    for (i, r) in all.iter().enumerate() {
        let kind = if r.r#type.is_empty() {
            "Movies & series".to_string()
        } else {
            rows::type_label(&r.r#type)
        };
        let list = all.clone();
        b.push(
            SettingData {
                text: format!("{kind} · {}", r.source).into(),
                can_up: i > 0,
                can_down: i < last,
                has_switch: true,
                checked: rows::is_on(core, r),
                ..base("item", r.title(""))
            },
            Some(Rc::new(move |a, e| {
                let r = &list[i];
                match e {
                    Ev::Up => rows::move_row(&a.core, &list, r, true),
                    Ev::Down => rows::move_row(&a.core, &list, r, false),
                    Ev::Toggle(v) => rows::set_on(&a.core, r, v),
                    _ => {}
                }
            })),
        );
    }
    b.button("Reset rows and genres", false, true, |a| rows::reset(&a.core));
}

fn player(app: &Rc<App>, b: &mut Build) {
    let s = &app.core.settings;
    b.header("Play with");
    b.text(
        "Streams and downloads open in this player. External players get the stream from Kinostash's streaming server.",
    );
    let p = s.player();
    for c in [PlayerChoice::BuiltIn, PlayerChoice::Ask, PlayerChoice::Vlc] {
        b.radio(c.label(), p == c, move |a| {
            a.core.settings.set_player(c);
            rerender(a);
        });
    }
    b.header("Seeking");
    b.text("Double-click the left or right side of the picture to skip. Keep clicking to skip further.");
    let step = s.seek_step_sec() as f32;
    b.slider(
        |v| format!("Skip per double-click: {v} s"),
        step,
        (5.0, 60.0, 5.0),
        |a, v| {
            a.core.settings.set_seek_step_sec(v);
            if a.core.settings.seek_max_sec() < v {
                a.core.settings.set_seek_max_sec(v);
            }
        },
    );
    b.slider(
        |v| format!("Maximum per gesture: {v} s"),
        s.seek_max_sec() as f32,
        (step, 300.0, 5.0),
        |a, v| a.core.settings.set_seek_max_sec(v),
    );
    b.header("Gestures");
    b.text("Drag on the picture with the mouse, like swiping on a phone.");
    b.switch(
        "Drag on the left for brightness",
        "Up or down on the left half of the picture.",
        s.swipe_brightness(),
        |a, v| a.core.settings.set_swipe_brightness(v),
    );
    b.switch(
        "Drag on the right for volume",
        "Up or down on the right half of the picture.",
        s.swipe_volume(),
        |a, v| a.core.settings.set_swipe_volume(v),
    );
    b.switch(
        "Drag sideways to seek",
        "Left or right anywhere to scrub back or forward; release to jump.",
        s.swipe_seek(),
        |a, v| a.core.settings.set_swipe_seek(v),
    );
    b.header("Resume");
    b.switch(
        "Continue where I left off",
        "Start each episode or movie from its saved position.",
        s.auto_resume(),
        |a, v| a.core.settings.set_auto_resume(v),
    );
}

fn subtitles(app: &Rc<App>, b: &mut Build) {
    let s = &app.core.settings;
    let color = s.subtitle_text_color() as u32;
    let bg = s.subtitle_background_color() as u32;
    b.push(
        SettingData {
            text_color: argb(color),
            back_color: argb(bg),
            size: s.subtitle_size_percent() as f32 / 100.0,
            outline: s.subtitle_outline(),
            lift: s.subtitle_position_percent() as f32,
            ..base("preview", "")
        },
        None,
    );
    b.header("Default language");
    b.text("Subtitles in this language are turned on automatically when available.");
    let lang = s.subtitle_language();
    let chips: Vec<ChipData> = LANGUAGES
        .iter()
        .map(|(code, name)| ChipData {
            key: (*code).into(),
            label: (*name).into(),
            selected: lang == *code,
        })
        .collect();
    b.push(
        SettingData {
            chips: ModelRc::new(VecModel::from(chips)),
            ..base("chips", "")
        },
        Some(Rc::new(|a, e| {
            if let Ev::Chip(j) = e {
                if let Some((code, _)) = LANGUAGES.get(j) {
                    a.core.settings.set_subtitle_language(code);
                    rerender(a);
                }
            }
        })),
    );
    b.header("Style");
    b.slider(
        |v| format!("Size: {v}%"),
        s.subtitle_size_percent() as f32,
        (50.0, 250.0, 5.0),
        |a, v| a.core.settings.set_subtitle_size_percent(v),
    );
    for (title, colors, current, text) in [
        ("Text colour", &TEXT_COLORS[..], color, true),
        ("Background", &BG_COLORS[..], bg, false),
    ] {
        let list: Vec<Color> = colors.iter().map(|c| argb(*c)).collect();
        let owned: Vec<u32> = colors.to_vec();
        b.push(
            SettingData {
                colors: ModelRc::new(VecModel::from(list)),
                selected: colors.iter().position(|c| *c == current).map_or(-1, |p| p as i32),
                ..base("swatches", title)
            },
            Some(Rc::new(move |a, e| {
                if let Ev::Swatch(j) = e {
                    let c = owned[j] as i32;
                    if text {
                        a.core.settings.set_subtitle_text_color(c);
                    } else {
                        a.core.settings.set_subtitle_background_color(c);
                    }
                    rerender(a);
                }
            })),
        );
    }
    b.switch(
        "Outline",
        "A dark edge around the letters for readability.",
        s.subtitle_outline(),
        |a, v| {
            a.core.settings.set_subtitle_outline(v);
            rerender(a);
        },
    );
    b.slider(
        |v| format!("Position: {v}% from the bottom"),
        s.subtitle_position_percent() as f32,
        (0.0, 40.0, 1.0),
        |a, v| a.core.settings.set_subtitle_position_percent(v),
    );
    b.slider(
        |v| format!("Horizontal position: {:+}%", v as i32),
        s.subtitle_offset_x_percent() as f32,
        (-40.0, 40.0, 1.0),
        |a, v| a.core.settings.set_subtitle_offset_x_percent(v),
    );
    b.slider(
        |v| format!("Text width: {v}% (− squeeze, + stretch)"),
        s.subtitle_width_percent() as f32,
        (50.0, 150.0, 5.0),
        |a, v| a.core.settings.set_subtitle_width_percent(v),
    );
    b.text("You can also change all of this while watching (subtitles button → Style).");
    b.header("Timing");
    b.slider(
        |v| format!("Default delay: {:+.2} s (− earlier, + later)", v / 1000.0),
        s.subtitle_delay_ms() as f32,
        (-5000.0, 5000.0, 250.0),
        |a, v| a.core.settings.set_subtitle_delay_ms(v),
    );
    b.button("Reset style", false, true, |a| {
        a.core.settings.reset_subtitle_style();
        rerender(a);
    });
}

fn downloads(app: &Rc<App>, b: &mut Build) {
    let core = &app.core;
    let s = &core.settings;
    b.header("Folder");
    b.text(core.downloads.root_dir().display().to_string());
    b.button("Open folder", false, true, |a| {
        let dir = a.core.downloads.root_dir();
        let _ = std::fs::create_dir_all(&dir);
        a.core.platform.open_url(&dir.to_string_lossy());
    });
    b.button("Change folder…", false, true, |a| {
        let dir = a.core.downloads.root_dir();
        a.prompt(
            "Where should new downloads go?",
            &dir.to_string_lossy(),
            "Folder",
            |a, path| {
                super::downloads::change_folder(a, path.trim());
                a.settings.render();
            },
            None,
        );
    });
    b.header("Auto-delete watched");
    b.text("Free up space by removing downloads you've finished watching. Unwatched and half-watched downloads are never touched.");
    let delay = s.auto_delete_delay();
    for &d in AutoDeleteDelay::ALL {
        b.radio(d.label(), delay == d, move |a| {
            a.core.settings.set_auto_delete_delay(d);
            run_autoclean(a);
            rerender(a);
        });
    }
    if delay != AutoDeleteDelay::Off {
        b.switch(
            "Include movies",
            "Off: only episodes of series are deleted.",
            s.auto_delete_movies(),
            |a, v| {
                a.core.settings.set_auto_delete_movies(v);
                run_autoclean(a);
            },
        );
        let low = format!(
            "Wait until less than {} is free (now {} free).",
            format_bytes(kinostash_core::downloads::autoclean::LOW_STORAGE_BYTES),
            format_bytes(autoclean::free_bytes(core))
        );
        b.switch(
            "Only when storage is low",
            &low,
            s.auto_delete_only_when_low(),
            |a, v| {
                a.core.settings.set_auto_delete_only_when_low(v);
                run_autoclean(a);
            },
        );
    }
    let watched = autoclean::watched_downloads(core);
    let size: i64 = watched.iter().map(autoclean::size_of).sum();
    let label = if watched.is_empty() {
        "No watched downloads".to_string()
    } else {
        format!("Delete {} watched now ({})", watched.len(), format_bytes(size))
    };
    b.button(&label, false, !watched.is_empty(), |a| {
        let list = autoclean::watched_downloads(&a.core);
        let mut names: Vec<String> = list.iter().take(8).map(|d| d.title.clone()).collect();
        if list.len() > 8 {
            names.push(format!("…and {} more", list.len() - 8));
        }
        a.menu(
            &format!("Delete watched downloads?\n{}", names.join("\n")),
            vec![Item::new("Delete", move |a| {
                let freed = autoclean::delete(&a.core, &list);
                toast(
                    &format!("Deleted {} ({} freed)", list.len(), format_bytes(freed)),
                    false,
                );
                rerender(a);
            })],
        );
    });
}

fn run_autoclean(app: &Rc<App>) {
    let core = app.core.clone();
    app.core.rt.spawn_blocking(move || autoclean::run(&core, None));
}

fn updates(app: &Rc<App>, b: &mut Build) {
    let core = &app.core;
    let s = &core.settings;
    let state = core.updates.state.get();
    let last = core.updates.last_check.get();
    b.header(&format!("Kinostash {}", core.platform.app_version()));
    b.text(if last > 0 {
        format!("Last checked: {}, {}", day_label(last), time_label(last))
    } else {
        "Not checked yet".into()
    });
    let busy = matches!(state, UpdateState::Checking | UpdateState::Downloading(..));
    b.button("Check now", false, !busy, |a| {
        let core = a.core.clone();
        a.core.rt.spawn(async move {
            core.updates.check(false).await;
        });
    });
    let mut page = format!("https://github.com/{UPDATE_REPO}/releases");
    match &state {
        UpdateState::Idle => {}
        UpdateState::Checking => b.text("Checking…"),
        UpdateState::UpToDate => b.text("You have the latest version."),
        UpdateState::Available(rel) => {
            page = rel.page_url.clone();
            b.accent_text(format!(
                "Version {} is available ({}).",
                rel.version,
                format_bytes(rel.size_bytes)
            ));
            if !rel.notes.trim().is_empty() {
                b.text(rel.notes.chars().take(1200).collect::<String>());
            }
            let rel = rel.clone();
            b.button(&format!("Download & install {}", rel.version), true, true, move |a| {
                let (core, rel) = (a.core.clone(), rel.clone());
                a.core
                    .rt
                    .spawn(async move { core.updates.download_and_install(&rel).await });
            });
        }
        UpdateState::Downloading(rel, p) => {
            b.text(format!("Downloading {}… {}%", rel.version, (p * 100.0) as i32));
            b.push(
                SettingData {
                    num: *p,
                    ..base("progress", "")
                },
                None,
            );
        }
        UpdateState::ReadyToInstall(rel, file, note) => {
            page = rel.page_url.clone();
            if let Some(n) = note {
                b.text(n.clone());
            }
            b.accent_text(format!(
                "Version {} is downloaded and verified. Click Install.",
                rel.version
            ));
            let (rel, file) = (rel.clone(), file.clone());
            b.button(&format!("Install {}", rel.version), true, true, move |a| {
                let (core, rel, file) = (a.core.clone(), rel.clone(), file.clone());
                a.core
                    .rt
                    .spawn(async move { core.updates.install_prepared(&rel, &file).await });
            });
        }
        UpdateState::Installing(rel, file) => {
            b.text(format!(
                "Installing {}… If the installer didn't open, click Install again. The download is kept.",
                rel.version
            ));
            let (rel, file) = (rel.clone(), file.clone());
            b.button("Install again", true, true, move |a| {
                let (core, rel, file) = (a.core.clone(), rel.clone(), file.clone());
                a.core
                    .rt
                    .spawn(async move { core.updates.install_prepared(&rel, &file).await });
            });
        }
        UpdateState::Failed(m) => {
            b.accent_text(m.clone());
            b.button("Try again", true, true, |a| {
                let core = a.core.clone();
                a.core.rt.spawn(async move {
                    core.updates.check(false).await;
                });
            });
        }
    }
    b.button("Release notes & all versions", false, true, move |a| {
        a.core.platform.open_url(&page)
    });
    b.header("Automatic updates");
    let auto = s.auto_check_updates();
    b.switch(
        "Check for updates automatically",
        "Looks for new versions on GitHub.",
        auto,
        |a, v| {
            a.core.settings.set_auto_check_updates(v);
            rerender(a);
        },
    );
    if auto {
        b.text("How often");
        let f = s.update_frequency();
        for &x in UpdateFrequency::ALL {
            b.radio(x.label(), f == x, move |a| {
                a.core.settings.set_update_frequency(x);
                rerender(a);
            });
        }
        b.switch(
            "Notify me about updates",
            "A notification when a new version is found.",
            s.notify_updates(),
            |a, v| a.core.settings.set_notify_updates(v),
        );
        b.switch(
            "Download updates automatically",
            "Ready to install with one click.",
            s.auto_download_updates(),
            |a, v| a.core.settings.set_auto_download_updates(v),
        );
    }
}

fn groups(app: &Rc<App>, b: &mut Build) {
    let core = &app.core;
    b.header("Relay server");
    b.text("Groups and watch parties go through this relay (end-to-end encrypted). Leave it empty for the Kinostash relay, or enter your own (see relay/ in the source).");
    b.push(
        SettingData {
            value: core.settings.relay_url().into(),
            ..base("choice", "Relay address")
        },
        Some(Rc::new(|a, e| {
            if let Ev::Click = e {
                let url = a.core.settings.relay_url();
                a.prompt(
                    "Relay address",
                    &url,
                    "https://…",
                    |a, v| {
                        a.core.settings.set_relay_url(&v);
                        a.core.groups.start();
                        rerender(a);
                    },
                    None,
                );
            }
        })),
    );
    b.header("You");
    b.push(
        SettingData {
            value: core.groups.my_name().into(),
            ..base("choice", "Your name in groups")
        },
        Some(Rc::new(|a, e| {
            if let Ev::Click = e {
                let name = a.core.groups.my_name();
                a.prompt(
                    "Your name",
                    &name,
                    "Shown to your groups",
                    |a, v| {
                        if !v.trim().is_empty() {
                            a.core.groups.set_my_name(v.trim());
                        }
                        rerender(a);
                    },
                    None,
                );
            }
        })),
    );
}

fn server(app: &Rc<App>, b: &mut Build) {
    let core = &app.core;
    b.header("Streaming server");
    b.push(
        base(
            "item",
            match core.server.state.get() {
                ServerState::Ready(v) => format!("Running: Stremio server {v}"),
                ServerState::Starting => "Starting…".into(),
                ServerState::Stopped => "Not running (starts when you play a torrent)".into(),
                ServerState::Failed(m) => format!("Failed: {m}"),
            },
        ),
        None,
    );
    match core.server.pending_update.get() {
        Some(v) => b.accent_text(format!(
            "Update {v} downloaded. It will be used the next time the server starts."
        )),
        None => b.text("Kinostash runs Stremio's own streaming server (downloaded from dl.strem.io) and keeps it up to date automatically."),
    }
    b.button("Show server log", false, true, |a| {
        let f = a.core.server.log_file();
        if f.exists() {
            a.core.platform.open_url(&f.to_string_lossy());
        } else {
            toast("No log yet", false);
        }
    });
}

fn about(app: &Rc<App>, b: &mut Build) {
    b.header(&format!("Kinostash {}", app.core.platform.app_version()));
    b.push(base("item", "Developed by Furqan Azhar"), None);
    b.button(&format!("Email: {DEV_EMAIL}"), false, true, |a| {
        a.core
            .platform
            .open_url(&format!("mailto:{DEV_EMAIL}?subject=Kinostash"))
    });
    b.button("Source code on GitHub", false, true, |a| {
        a.core.platform.open_url(&format!("https://github.com/{UPDATE_REPO}"))
    });
    b.button("Open the app's data folder", false, true, |a| {
        a.core.platform.open_url(&a.core.platform.files_dir().to_string_lossy())
    });
    b.header("Licences");
    b.text("Kinostash's source code is under the MIT licence. The app itself includes libmpv and FFmpeg (GPL) and the Slint UI toolkit (used under the GPL-3.0), so this app is distributed under the GNU GPL version 3. Its complete source, the third-party libraries included, is attached to each release. Not affiliated with Stremio; it uses Stremio addons and Stremio's streaming server (downloaded from Stremio at runtime). Only stream and download content you have the right to.");
    let version = app.core.platform.app_version();
    let tag = format!("https://github.com/{UPDATE_REPO}/blob/v{version}");
    let notices = format!("{tag}/THIRD_PARTY_NOTICES.md");
    b.button("Licences and third-party components", false, true, move |a| {
        a.core.platform.open_url(&notices)
    });
    let source = format!("https://github.com/{UPDATE_REPO}/releases/tag/v{version}");
    b.button("Source code of this version", false, true, move |a| {
        a.core.platform.open_url(&source)
    });
    b.button("GNU General Public License v3", false, true, |a| {
        a.core.platform.open_url("https://www.gnu.org/licenses/gpl-3.0.html")
    });
    // The same texts are installed with the app.
    if let Some(dir) = licence_dir() {
        b.button("Open the licence files", false, true, move |a| {
            a.core.platform.open_url(&dir.to_string_lossy())
        });
    }
}

/// Where the installed app keeps its licence texts (desktop).
fn licence_dir() -> Option<std::path::PathBuf> {
    if cfg!(target_os = "android") {
        return None;
    }
    let exe_dir = std::env::current_exe().ok()?.parent()?.to_path_buf();
    [
        exe_dir.join("licenses"),
        std::path::PathBuf::from("/usr/share/doc/kinostash"),
    ]
    .into_iter()
    .find(|d| d.join("COPYING-GPL-3.0.txt").is_file())
}
