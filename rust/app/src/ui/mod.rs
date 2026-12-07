//! The app's controller: connects the core to the Slint UI. Lives on the UI thread; background
//! work runs on the tokio runtime and comes back with [on_ui].

mod catalog;
mod detail;
mod downloads;
mod groups;
mod home;
mod library;
mod menus;
mod party_chat;
mod player;
mod settings;
mod streams;

use std::cell::RefCell;
use std::rc::Rc;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use kinostash_core::downloads::engine::{DownloadEngine, DownloadHost};
use kinostash_core::downloads::store::DownloadItem;
use kinostash_core::Core;
use slint::{ComponentHandle, SharedString};

use crate::images::Images;
use crate::{AppWindow, Nav};

pub use home::poster_of;

/// One screen pushed on a tab.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Screen {
    /// A full catalog ("See all"): row key with an optional "#filter", and a genre.
    Catalog {
        key: String,
        genre: String,
    },
    Detail {
        r#type: String,
        id: String,
    },
    Streams {
        r#type: String,
        id: String,
        video_id: String,
    },
    Group {
        id: String,
    },
}

impl Screen {
    fn page(&self) -> &'static str {
        match self {
            Screen::Catalog { .. } => "catalog",
            Screen::Detail { .. } => "detail",
            Screen::Streams { .. } => "streams",
            Screen::Group { .. } => "group",
        }
    }
}

pub const TAB_PAGES: [&str; 5] = ["home", "library", "downloads", "groups", "settings"];

pub struct App {
    pub core: Arc<Core>,
    pub window: AppWindow,
    pub images: Rc<Images>,
    tab: RefCell<usize>,
    start_tab: usize,
    stacks: RefCell<[Vec<Screen>; 5]>,
    home: Rc<home::Home>,
    catalog: Rc<catalog::Catalog>,
    detail: Rc<detail::Detail>,
    streams: Rc<streams::Streams>,
    player: Rc<player::Player>,
    library: Rc<library::Library>,
    downloads: Rc<downloads::Downloads>,
    groups: Rc<groups::Groups>,
    party_chat: Rc<party_chat::PartyChat>,
    settings: Rc<settings::Settings>,
    menus: menus::Menus,
    snackbar_timer: slint::Timer,
    /// What the snackbar's action button does.
    snackbar_action: RefCell<Option<menus::Action>>,
    focus_timer: slint::Timer,
}

thread_local! {
    static APP: RefCell<Option<Rc<App>>> = const { RefCell::new(None) };
}

/// Run `f` on the UI thread with the app (from any thread). Dropped if the UI is gone.
pub fn on_ui(f: impl FnOnce(&Rc<App>) + Send + 'static) {
    let _ = slint::invoke_from_event_loop(move || {
        if let Some(app) = APP.with(|a| a.borrow().clone()) {
            f(&app);
        }
    });
}

/// Lowercase hex.
pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// A short message at the bottom of the window.
pub fn toast(message: &str, long: bool) {
    let m = message.to_string();
    on_ui(move |app| app.show_snackbar(&m, "", if long { 6 } else { 3 }));
}

// --- Background downloads -------------------------------------------------------------------------

struct DesktopHost;

impl DownloadHost for DesktopHost {
    fn on_idle(&self) -> bool {
        #[cfg(target_os = "android")]
        crate::android::downloads_idle();
        true
    }
    fn on_active(&self, _active: &[DownloadItem]) {
        #[cfg(target_os = "android")]
        crate::android::downloads_active(_active);
    }
    fn on_finished(&self, title: &str) {
        toast(&format!("Downloaded {title}"), false);
    }
}

fn engine() -> &'static Mutex<Option<Arc<DownloadEngine>>> {
    static E: OnceLock<Mutex<Option<Arc<DownloadEngine>>>> = OnceLock::new();
    E.get_or_init(Default::default)
}

/// Make sure the download engine runs (the platform's `start_downloads`).
pub fn start_downloads() {
    let Some(core) = kinostash_core::core::try_core() else {
        return;
    };
    let mut e = engine().lock().unwrap();
    let eng = e.get_or_insert_with(|| DownloadEngine::new(core.clone(), Arc::new(DesktopHost)));
    eng.ensure_running();
}

impl App {
    fn new(core: Arc<Core>, window: AppWindow) -> Rc<Self> {
        let images = Images::new(core.rt.clone(), core.platform.cache_dir());
        let start_tab = match core.settings.start_page().as_str() {
            "library" => 1,
            "downloads" => 2,
            _ => 0,
        };
        let app = Rc::new(App {
            home: home::Home::new(),
            catalog: catalog::Catalog::new(),
            detail: detail::Detail::new(),
            streams: streams::Streams::new(),
            player: player::Player::new(),
            library: library::Library::new(),
            downloads: downloads::Downloads::new(),
            groups: groups::Groups::new(),
            party_chat: party_chat::PartyChat::new(),
            settings: settings::Settings::new(),
            menus: Default::default(),
            core,
            window,
            images,
            tab: RefCell::new(start_tab),
            start_tab,
            stacks: Default::default(),
            snackbar_timer: slint::Timer::default(),
            snackbar_action: Default::default(),
            focus_timer: slint::Timer::default(),
        });
        APP.with(|a| *a.borrow_mut() = Some(app.clone()));
        app.bind();
        app.home.attach(&app);
        app.catalog.attach(&app);
        app.detail.attach(&app);
        app.streams.attach(&app);
        app.player.attach(&app);
        app.library.attach(&app);
        app.downloads.attach(&app);
        app.groups.attach(&app);
        app.party_chat.attach(&app);
        app.settings.attach(&app);
        menus::Menus::attach(&app);
        app.show_current();
        app
    }

    fn bind(self: &Rc<Self>) {
        let nav = self.window.global::<Nav>();
        let w = Rc::downgrade(self);
        nav.on_select_tab(move |t| {
            if let Some(app) = w.upgrade() {
                app.select_tab(t as usize);
            }
        });
        let w = Rc::downgrade(self);
        nav.on_back(move || {
            if let Some(app) = w.upgrade() {
                // Nowhere left to go back to: on Android the app goes to the background.
                let _went_back = app.back();
                #[cfg(target_os = "android")]
                if !_went_back {
                    crate::android::move_to_back();
                }
            }
        });
        let w = Rc::downgrade(self);
        nav.on_snackbar_action_clicked(move || {
            let Some(app) = w.upgrade() else { return };
            app.window.global::<Nav>().set_snackbar("".into());
            let action = app.snackbar_action.borrow_mut().take();
            if let Some(f) = action {
                f(&app);
            }
        });
        let w = Rc::downgrade(self);
        nav.on_search(move || {
            if let Some(app) = w.upgrade() {
                app.go_to_search();
            }
        });
    }

    pub fn tab(&self) -> usize {
        *self.tab.borrow()
    }

    /// Switch tab; selecting the current tab again goes back to its top.
    pub fn select_tab(&self, t: usize) {
        if t == self.tab() {
            self.stacks.borrow_mut()[t].clear();
            self.catalog.forget();
        } else {
            *self.tab.borrow_mut() = t.min(4);
        }
        self.show_current();
    }

    pub fn push(&self, s: Screen) {
        self.stacks.borrow_mut()[self.tab()].push(s);
        self.show_current();
    }

    /// Back: pop the tab's stack, else return to the start tab. False if there's nowhere to go.
    pub fn back(&self) -> bool {
        if self.player.is_open() {
            self.player.close();
            return true;
        }
        let t = self.tab();
        let popped = self.stacks.borrow_mut()[t].pop();
        if let Some(popped) = popped {
            if matches!(popped, Screen::Catalog { .. }) {
                self.catalog.forget();
            }
            self.show_current();
            return true;
        }
        if t != self.start_tab {
            *self.tab.borrow_mut() = self.start_tab;
            self.show_current();
            return true;
        }
        false
    }

    fn current(&self) -> Option<Screen> {
        self.stacks.borrow()[self.tab()].last().cloned()
    }

    fn show_current(&self) {
        let t = self.tab();
        let depth = self.stacks.borrow()[t].len();
        let screen = self.current();
        let page = screen.as_ref().map_or(TAB_PAGES[t], Screen::page);
        let nav = self.window.global::<Nav>();
        nav.set_tab(t as i32);
        nav.set_depth(depth as i32);
        nav.set_page(page.into());
        match &screen {
            None if page == "home" => self.home.shown(),
            None if page == "library" => self.library.shown(),
            None if page == "downloads" => self.downloads.render(),
            None if page == "groups" => self.groups.show_list(),
            None if page == "settings" => self.settings.render(),
            Some(Screen::Group { id }) => self.groups.show_group(id),
            Some(Screen::Catalog { key, genre }) => self.catalog.show(key, genre),
            Some(Screen::Detail { r#type, id }) => self.detail.show(r#type, id),
            Some(Screen::Streams { r#type, id, video_id }) => self.streams.show(r#type, id, video_id),
            _ => {}
        }
    }

    /// Home's search field, with the cursor in it.
    pub fn go_to_search(&self) {
        if self.player.is_open() {
            return;
        }
        self.stacks.borrow_mut()[0].clear();
        *self.tab.borrow_mut() = 0;
        self.show_current();
        // The page is (re)created on the next frame; focus it then.
        let w = self.window.as_weak();
        self.focus_timer
            .start(slint::TimerMode::SingleShot, Duration::from_millis(60), move || {
                if let Some(w) = w.upgrade() {
                    let h = w.global::<crate::HomeState>();
                    h.set_focus_search(h.get_focus_search() + 1);
                }
            });
    }

    /// A snackbar whose action button runs `f`.
    pub fn snackbar_with(&self, text: &str, action: &str, seconds: u64, f: impl FnOnce(&Rc<App>) + 'static) {
        *self.snackbar_action.borrow_mut() = Some(Box::new(f));
        self.show_snackbar(text, action, seconds);
    }

    /// Open Settings at a section.
    pub fn open_settings(&self, section: &str) {
        self.settings.select(section);
        self.select_tab(4);
    }

    pub fn show_snackbar(&self, text: &str, action: &str, seconds: u64) {
        let nav = self.window.global::<Nav>();
        nav.set_snackbar(SharedString::from(text));
        nav.set_snackbar_action(SharedString::from(action));
        let w = self.window.as_weak();
        self.snackbar_timer
            .start(slint::TimerMode::SingleShot, Duration::from_secs(seconds), move || {
                if let Some(w) = w.upgrade() {
                    w.global::<Nav>().set_snackbar("".into());
                }
            });
    }
}

/// Start the app: core, window, controller; returns when the window closes.
pub fn run(core: Arc<Core>) -> anyhow::Result<()> {
    let window = AppWindow::new()?;
    let c = core.clone();
    core.rt.spawn(async move { c.addons.ensure_defaults().await });
    // Tidy up watched downloads and carry on with unfinished ones.
    let c = core.clone();
    core.rt.spawn_blocking(move || {
        kinostash_core::downloads::autoclean::run(&c, None);
        c.downloads.kick();
    });
    let app = App::new(core.clone(), window);
    if let Some(arg) = std::env::args().nth(1) {
        open_argument(&app, &arg);
    }
    watch_title(&app);
    auto_update(&app);
    #[cfg(target_os = "android")]
    watch_links(&app);
    if let Some(report) = crate::crash::take_last() {
        app.snackbar_with(
            "Kinostash closed unexpectedly last time",
            "Share report",
            15,
            move |a| {
                a.window.invoke_copy_text(report.clone().into());
                a.core.platform.share_text("Kinostash crash report", &report);
            },
        );
    }
    // Closing the window: stop playback and the streaming server, and install a ready update.
    let w = Rc::downgrade(&app);
    app.window.window().on_close_requested(move || {
        if let Some(app) = w.upgrade() {
            app.player.close();
            let core = app.core.clone();
            let _ = app
                .core
                .rt
                .block_on(async { tokio::time::timeout(Duration::from_secs(3), core.server.stop()).await });
            app.core.updates.install_on_exit();
        }
        slint::CloseRequestResponse::HideWindow
    });
    app.window.run()?;
    APP.with(|a| a.borrow_mut().take());
    Ok(())
}

/// "Open with Kinostash" / the command line: a video file or an http(s) link plays straight away.
fn open_argument(app: &Rc<App>, arg: &str) {
    use kinostash_core::player::PlayRequest;
    if arg.starts_with("http://") || arg.starts_with("https://") {
        let name = arg.rsplit('/').next().unwrap_or(arg).to_string();
        app.play(PlayRequest {
            stream: Some(kinostash_core::models::StreamItem {
                addon_name: "Link".into(),
                name: "Link".into(),
                url: Some(arg.to_string()),
                ..Default::default()
            }),
            title: name.clone(),
            meta_type: "movie".into(),
            meta_id: format!("url:{arg}"),
            video_id: format!("url:{arg}"),
            meta_name: name,
            ..Default::default()
        });
        return;
    }
    let path = std::path::PathBuf::from(arg);
    if path.is_file() {
        let title = path
            .file_stem()
            .map(|s| s.to_string_lossy().to_string())
            .unwrap_or_default();
        app.play(PlayRequest {
            title: title.clone(),
            meta_name: title,
            video_id: format!("file:{}", path.display()),
            file_path: Some(path.to_string_lossy().to_string()),
            ..Default::default()
        });
    }
}

/// Android: addon links (stremio://…) the app is opened with offer to install the addon.
#[cfg(target_os = "android")]
fn watch_links(app: &Rc<App>) {
    let w = Rc::downgrade(app);
    let timer = slint::Timer::default();
    timer.start(slint::TimerMode::Repeated, Duration::from_secs(1), move || {
        let (Some(app), Some(link)) = (w.upgrade(), crate::android::take_link()) else {
            return;
        };
        if !(link.starts_with("stremio://") || link.ends_with("manifest.json")) {
            return;
        }
        app.menu(
            &format!("Install this addon?\n{link}"),
            vec![menus::Item::new("Install", move |a| {
                let core = a.core.clone();
                a.core.rt.spawn(async move {
                    match core.addons.install(&link).await {
                        Ok(addon) => toast(&format!("Installed {}", addon.name), false),
                        Err(e) => toast(&format!("Couldn't install: {e}"), true),
                    }
                });
            })],
        );
    });
    // The timer lives as long as the app.
    std::mem::forget(timer);
}

/// The window title shows what's downloading: "Kinostash — 2 downloading · 45%".
fn watch_title(app: &Rc<App>) {
    fn set(app: &Rc<App>) {
        let items = app.core.downloads.store.items.get();
        let active: Vec<_> = items
            .iter()
            .filter(|d| d.status == kinostash_core::downloads::DownloadStatus::Downloading)
            .collect();
        let title = if active.is_empty() {
            "Kinostash".to_string()
        } else {
            let (done, total) = active
                .iter()
                .fold((0i64, 0i64), |(a, b), d| (a + d.bytes_done, b + d.bytes_total.max(0)));
            let pct = if total > 0 {
                format!(" · {}%", done * 100 / total)
            } else {
                String::new()
            };
            format!("Kinostash — {} downloading{pct}", active.len())
        };
        app.window.global::<Nav>().set_title(title.into());
    }
    set(app);
    let core = &app.core;
    watch_state(
        core,
        core.downloads.store.items.subscribe(),
        |l| {
            l.iter()
                .map(|d| (d.status, d.bytes_done * 100 / d.bytes_total.max(1)))
                .collect::<Vec<_>>()
        },
        set,
    );
}

/// Look for updates at start and every 6 hours (following the update settings); a found update is
/// offered in a snackbar, and one downloaded in the background installs when the app closes.
fn auto_update(app: &Rc<App>) {
    let core = app.core.clone();
    app.core.rt.spawn(async move {
        loop {
            if let Some(rel) = core.updates.check_if_due(&core.settings).await {
                if core.settings.notify_updates() && core.updates.should_notify(&rel) {
                    let v = rel.version.clone();
                    on_ui(move |a| {
                        a.snackbar_with(&format!("Kinostash {v} is available"), "Details", 10, |a| {
                            a.open_settings("updates")
                        });
                    });
                }
            }
            tokio::time::sleep(Duration::from_secs(6 * 3600)).await;
        }
    });
}

/// Build the UI without showing it (screenshots, tests).
pub fn build(core: Arc<Core>) -> anyhow::Result<Rc<App>> {
    let window = AppWindow::new()?;
    Ok(App::new(core, window))
}

/// Call `f` on the UI thread whenever `key` of a core state changes (ignoring repeats; coalesced
/// so a burst of changes refreshes once).
pub fn watch_state<T, K>(
    core: &Core,
    mut rx: tokio::sync::watch::Receiver<T>,
    key: impl Fn(&T) -> K + Send + 'static,
    f: impl Fn(&Rc<App>) + Clone + Send + 'static,
) where
    T: Send + Sync + 'static,
    K: PartialEq + Send + 'static,
{
    let mut last = key(&rx.borrow_and_update());
    core.rt.spawn(async move {
        while rx.changed().await.is_ok() {
            tokio::time::sleep(Duration::from_millis(150)).await;
            let k = key(&rx.borrow_and_update());
            if k != last {
                last = k;
                let f = f.clone();
                on_ui(move |app| f(app));
            }
        }
    });
}

impl App {
    /// Play a stream (or a downloaded file).
    pub fn play(&self, req: kinostash_core::player::PlayRequest) {
        self.player.play(req);
    }

    /// Join the watch party running in a group (your own copy if you downloaded it).
    pub fn join_party(&self, group_id: &str) {
        let core = &self.core;
        match kinostash_core::groups::party::join_target(&core.groups, Some(&core.downloads), group_id) {
            Some(t) => self.play(kinostash_core::player::PlayRequest::from_party(t)),
            None if core.groups.live_of(group_id).party.is_none() => toast("That party has ended", false),
            None => {}
        }
    }

    /// Close the player (if open).
    pub fn close_player(&self) {
        self.player.close();
    }

    /// Play a downloaded (or downloading) video.
    pub fn play_download(&self, d: DownloadItem) {
        self.play(kinostash_core::player::session::request_for_download(&d));
    }
}
