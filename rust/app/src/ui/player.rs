//! The built-in player: libmpv drawing into the window, with controls, keyboard and mouse
//! shortcuts, tracks, subtitle delay and style, speed, sources, fit, fullscreen and watch parties.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};
use std::sync::Arc;
use std::time::{Duration, Instant};

use kinostash_core::player::external::ExternalPlay;
use kinostash_core::player::session::{PlayerSession, VideoAttach};
use kinostash_core::player::{language_display_name, mpv, PlayRequest};
use kinostash_core::settings::PlayerChoice;
use slint::{ComponentHandle, Image};

use super::menus::Item;
use super::App;
#[cfg(not(target_os = "android"))]
use crate::gl_video::{GlVideo, Setup};
use crate::video::VideoOutput;
use crate::PlayerState;

const SPEEDS: [f64; 6] = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0];

#[derive(Clone, Copy, PartialEq, Eq)]
#[allow(clippy::enum_variant_names)]
enum Fit {
    // Fit is "whole picture, black bars"; the names are what the button shows.
    Fit,
    Crop,
    Stretch,
}

impl Fit {
    fn label(self) -> &'static str {
        match self {
            Fit::Fit => "Fit",
            Fit::Crop => "Crop",
            Fit::Stretch => "Stretch",
        }
    }
    fn next(self) -> Self {
        match self {
            Fit::Fit => Fit::Crop,
            Fit::Crop => Fit::Stretch,
            Fit::Stretch => Fit::Fit,
        }
    }
}

/// "1:02:03" or "2:03".
pub fn fmt_time(ms: i64) -> String {
    let t = ms.max(0) / 1000;
    let (h, m, s) = (t / 3600, (t % 3600) / 60, t % 60);
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

/// A drag on the picture in progress: 1 = seek, 2 = brightness, 3 = volume.
#[derive(Default, Clone, Copy)]
struct Drag {
    mode: u8,
    start_pos: i64,
    start_val: f32,
    /// The value last applied (brightness / volume), so unchanged steps aren't applied again.
    shown: f32,
    target: i64,
}

/// The screen brightness (Android), 0..1.
fn screen_brightness() -> f32 {
    #[cfg(target_os = "android")]
    return crate::android::brightness();
    #[cfg(not(target_os = "android"))]
    1.0
}

#[derive(Default)]
pub struct Player {
    app: RefCell<Weak<App>>,
    session: RefCell<Option<Arc<PlayerSession>>>,
    video: RefCell<Option<VideoOutput>>,
    timer: slint::Timer,
    last_activity: Cell<Option<Instant>>,
    bubble_until: Cell<Option<Instant>>,
    hud_until: Cell<Option<Instant>>,
    fit: Cell<Option<Fit>>,
    dim: Cell<f32>,
    drag: Cell<Drag>,
    size: Cell<(u32, u32)>,
    /// OpenGL video (desktop), and one closed but not yet freed (that needs the GL context).
    #[cfg(not(target_os = "android"))]
    gl: RefCell<Option<GlVideo>>,
    #[cfg(not(target_os = "android"))]
    gl_trash: RefCell<Option<GlVideo>>,
    /// mpv's margins (right, bottom), so the video stays in the player's area of the window.
    margins: Cell<(i32, i32)>,
    /// The last tap on the picture (touch) and which third it was in, and whether quick taps
    /// are seeking.
    last_tap: Cell<Option<(Instant, i32)>>,
    tap_streak: Cell<bool>,
}

/// Draw video with OpenGL (desktop) unless KINOSTASH_VIDEO=sw.
fn opengl_video() -> bool {
    !cfg!(target_os = "android") && std::env::var("KINOSTASH_VIDEO").as_deref() != Ok("sw")
}

impl Player {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    fn session(&self) -> Option<Arc<PlayerSession>> {
        self.session.borrow().clone()
    }

    /// The session playing now.
    pub fn current(&self) -> Option<Arc<PlayerSession>> {
        self.session()
    }

    pub fn is_open(&self) -> bool {
        self.session.borrow().is_some()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<PlayerState>();
        macro_rules! on {
            ($setter:ident, |$p:ident, $ses:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |$($arg),*| {
                    if let Some($p) = w.upgrade() {
                        if let Some($ses) = $p.session() {
                            $body;
                        }
                    }
                });
            }};
        }
        on!(on_close, |p, _s| p.close());
        on!(on_toggle_play, |p, s| s.toggle_play());
        s.set_touch(cfg!(target_os = "android"));
        let w = Rc::downgrade(self);
        s.on_toggle_controls(move || {
            let Some(p) = w.upgrade() else { return };
            let Some(app) = p.app() else { return };
            let st = app.window.global::<PlayerState>();
            if st.get_controls() {
                p.last_activity.set(None);
                st.set_controls(false);
            } else {
                p.activity();
            }
        });
        on!(on_seek_by, |p, s, d| p.seek_by(&s, d));
        on!(on_seek_to, |p, s, f| {
            let d = s.duration_ms.get();
            if d > 0 {
                s.seek_to((f.clamp(0.0, 1.0) as f64 * d as f64) as i64);
            }
        });
        on!(on_set_volume, |p, s, v| {
            s.set_volume(v.clamp(0, 200));
            p.show_hud(&format!("Volume {}%", s.volume.get() / 2));
        });
        on!(on_toggle_mute, |p, s| s.toggle_mute());
        on!(on_start_over, |p, s| s.start_over());
        on!(on_subtitles, |p, _s| p.subtitles_menu());
        on!(on_audio, |p, s| p.audio_menu(&s));
        on!(on_sources, |p, s| p.sources_menu(&s));
        on!(on_speed, |p, s| p.speed_menu(&s));
        on!(on_party, |p, s| p.party(&s));
        on!(on_fit, |p, s| p.cycle_fit(&s));
        on!(on_external, |p, s| p.external(&s));
        on!(on_toggle_fullscreen, |p, _s| p.toggle_fullscreen());
        on!(on_activity, |p, _s| p.activity());
        on!(on_tapped, |p, s, x, w| p.tapped(&s, x, w));
        on!(on_double_clicked, |p, s, x, w| {
            // The first click already toggled play: undo that, then act on the side clicked.
            s.toggle_play();
            if x < w / 3.0 {
                p.seek_by(&s, -1);
            } else if x > w * 2.0 / 3.0 {
                p.seek_by(&s, 1);
            } else {
                p.toggle_fullscreen();
            }
        });
        on!(on_drag, |p, s, sx, sy, dx, dy, w, h, end| p.drag(
            &s,
            (sx, sy),
            (dx, dy),
            (w, h),
            end
        ));
        // OpenGL video is drawn by the window's rendering callback, before the UI.
        #[cfg(not(target_os = "android"))]
        {
            let w = Rc::downgrade(self);
            let _ = app.window.window().set_rendering_notifier(move |state, api| {
                let Some(p) = w.upgrade() else { return };
                match state {
                    slint::RenderingState::BeforeRendering => p.gl_frame(api),
                    slint::RenderingState::AfterRendering => {
                        if let Some(g) = &*p.gl.borrow() {
                            g.swapped();
                        }
                    }
                    slint::RenderingState::RenderingTeardown => {
                        p.gl.borrow_mut().take();
                        p.gl_trash.borrow_mut().take();
                    }
                    _ => {}
                }
            });
        }
        let w = Rc::downgrade(self);
        s.on_resized(move |width, height| {
            if let Some(p) = w.upgrade() {
                let scale = p.app().map_or(1.0, |a| a.window.window().scale_factor());
                let size = ((width * scale) as u32, (height * scale) as u32);
                p.size.set(size);
                if let Some(v) = &*p.video.borrow() {
                    v.resize(size.0, size.1);
                }
            }
        });
        let w = Rc::downgrade(self);
        s.on_key(move |text, _ctrl| {
            let Some(p) = w.upgrade() else { return false };
            let Some(app) = p.app() else { return false };
            match text.as_str() {
                "\u{1b}" => {
                    if app.window.global::<crate::MenuState>().get_open() {
                        app.window.global::<crate::MenuState>().invoke_closed();
                    } else if app.window.window().is_fullscreen() {
                        p.toggle_fullscreen();
                    } else {
                        p.close();
                    }
                    true
                }
                "c" => {
                    p.subtitles_menu();
                    true
                }
                _ => false,
            }
        });
    }

    /// Play `req` in the built-in player (or the external one, if chosen or libmpv is missing).
    pub fn play(self: &Rc<Self>, req: PlayRequest) {
        let Some(app) = self.app() else { return };
        self.stop();
        if app.core.settings.player() != PlayerChoice::BuiltIn || !mpv::available() {
            self.play_externally(&app, req);
            return;
        }
        let use_gl = opengl_video();
        // Android: mpv draws straight into the video surface behind the UI, when there is one.
        #[cfg(target_os = "android")]
        let surface = crate::android::video_surface_wid();
        #[cfg(not(target_os = "android"))]
        let surface: Option<i64> = None;
        let mut video: Option<VideoOutput> = None;
        let mut later: Option<Arc<mpv::Mpv>> = None;
        let mut on_surface: Option<Arc<mpv::Mpv>> = None;
        let opened = PlayerSession::open_with(
            app.core.clone(),
            req.clone(),
            |m| match surface {
                Some(wid) => {
                    m.set_option("vo", "gpu")?;
                    m.set_option("gpu-context", "android")?;
                    m.set_option("wid", &wid.to_string())
                }
                None => m.set_option("vo", "libmpv"),
            },
            |mpv| {
                if surface.is_some() {
                    on_surface = Some(mpv.clone());
                    return Ok(VideoAttach::Ready);
                }
                if use_gl {
                    // Made on the window's next frame (see `gl_frame`).
                    later = Some(mpv.clone());
                    return Ok(VideoAttach::Later);
                }
                video = Some(self.software_video(&app, mpv)?);
                Ok(VideoAttach::Ready)
            },
        );
        let session = match opened {
            Ok(s) if video.is_some() || later.is_some() || on_surface.is_some() => s,
            Ok(s) => {
                s.close();
                self.play_externally(&app, req);
                return;
            }
            Err(e) => {
                log::warn!("player: {e:#}");
                self.play_externally(&app, req);
                return;
            }
        };
        app.window.global::<PlayerState>().set_gl_video(later.is_some());
        app.window
            .global::<PlayerState>()
            .set_surface_video(on_surface.is_some());
        #[cfg(target_os = "android")]
        {
            crate::android::set_surface_mpv(on_surface.clone());
            crate::android::player_mode(true);
        }
        #[cfg(not(target_os = "android"))]
        if let Some(mpv) = later {
            let window = app.window.as_weak();
            *self.gl.borrow_mut() = Some(GlVideo::new(mpv, move || {
                let window = window.clone();
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = window.upgrade() {
                        w.window().request_redraw();
                    }
                });
            }));
            self.margins.set((-1, -1));
            app.window.window().request_redraw();
        }
        if let Some(video) = video {
            let (w, h) = self.size.get();
            video.resize(w, h);
            *self.video.borrow_mut() = Some(video);
        }
        *self.session.borrow_mut() = Some(session.clone());
        self.fit.set(Some(Fit::Fit));
        self.dim.set(0.0);

        let s = app.window.global::<PlayerState>();
        s.set_frame(Image::default());
        s.set_has_frame(false);
        s.set_bubble("".into());
        s.set_hud("".into());
        s.set_dim(0.0);
        s.set_fit_label(Fit::Fit.label().into());
        s.set_meta_name(
            if req.meta_name.is_empty() {
                req.title.clone()
            } else {
                req.meta_name.clone()
            }
            .into(),
        );
        s.set_label(req.label.clone().unwrap_or_default().into());
        s.set_can_switch_source(!req.meta_id.is_empty() && req.file_path.is_none());
        s.set_backdrop(Image::default());
        let art = app
            .core
            .meta_cache
            .get(&req.meta_type, &req.meta_id)
            .and_then(|m| m.background)
            .or(req.poster.clone())
            .unwrap_or_default();
        let ws = app.window.as_weak();
        app.images.with(&art, 1280, move |img| {
            if let Some(w) = ws.upgrade() {
                w.global::<PlayerState>().set_backdrop(img);
            }
        });
        s.set_open(true);
        app.window.invoke_focus_player();
        self.activity();
        let w = Rc::downgrade(self);
        self.timer
            .start(slint::TimerMode::Repeated, Duration::from_millis(250), move || {
                if let Some(p) = w.upgrade() {
                    p.tick();
                }
            });
        self.tick();
    }

    /// Video drawn in software into an image the UI shows (Android, or when OpenGL isn't there).
    fn software_video(&self, app: &Rc<App>, mpv: &Arc<mpv::Mpv>) -> anyhow::Result<VideoOutput> {
        let window = app.window.as_weak();
        VideoOutput::start(mpv, move |frame| {
            let window = window.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = window.upgrade() {
                    let s = w.global::<PlayerState>();
                    s.set_frame(Image::from_rgba8(frame));
                    s.set_has_frame(true);
                }
                super::on_ui(|app| {
                    if let Some(v) = &*app.player.video.borrow() {
                        v.shown();
                    }
                });
            });
        })
    }

    /// The window's rendering callback, before the UI is drawn: set up and draw OpenGL video.
    #[cfg(not(target_os = "android"))]
    fn gl_frame(&self, api: &slint::GraphicsAPI) {
        // Free a closed player's renderer now that the GL context is current.
        self.gl_trash.borrow_mut().take();
        let Some(app) = self.app() else { return };
        let mut gl = self.gl.borrow_mut();
        let Some(g) = gl.as_mut() else { return };
        let setup = match api {
            slint::GraphicsAPI::NativeOpenGL { get_proc_address } => g.setup(get_proc_address),
            _ => Setup::Failed,
        };
        match setup {
            Setup::Ready => {
                if let Some(s) = self.session() {
                    s.video_attached();
                }
            }
            Setup::Failed => {
                // Fall back to drawing in software.
                let mpv = g.mpv();
                *gl = None;
                drop(gl);
                app.window.global::<PlayerState>().set_gl_video(false);
                if let Ok(v) = self.software_video(&app, &mpv) {
                    let (w, h) = self.size.get();
                    v.resize(w, h);
                    *self.video.borrow_mut() = Some(v);
                }
                if let Some(s) = self.session() {
                    s.video_attached();
                }
                return;
            }
            Setup::Idle => {}
        }
        let size = app.window.window().size();
        g.draw(size.width as i32, size.height as i32);
    }

    /// Keep OpenGL video inside the player's area (the party chat can take the right side).
    fn update_margins(&self, app: &Rc<App>, s: &Arc<PlayerSession>) {
        if !app.window.global::<PlayerState>().get_gl_video() {
            return;
        }
        let win = app.window.window().size();
        let (w, h) = self.size.get();
        let right = win.width.saturating_sub(w) as i32;
        let bottom = win.height.saturating_sub(h) as i32;
        if self.margins.get() == (right, bottom) || win.width == 0 || win.height == 0 {
            return;
        }
        self.margins.set((right, bottom));
        let _ = s.mpv.set_property(
            "video-margin-ratio-right",
            &format!("{:.4}", right as f64 / win.width as f64),
        );
        let _ = s.mpv.set_property(
            "video-margin-ratio-bottom",
            &format!("{:.4}", bottom as f64 / win.height as f64),
        );
    }

    fn play_externally(&self, app: &Rc<App>, req: PlayRequest) {
        let core = app.core.clone();
        app.core.rt.spawn(async move {
            let url = match &req.file_path {
                Some(f) => Some(f.clone()),
                None => kinostash_core::player::session::resolve_url(&core, &req)
                    .await
                    .ok()
                    .flatten(),
            };
            let Some(url) = url else {
                core.platform.toast("Couldn't open this stream", false);
                return;
            };
            let position = core.history.position_for(&req.video_id);
            let p = ExternalPlay::new(PlayerChoice::Vlc, url, &req.title, position);
            if !core.platform.open_in_player(&p) {
                core.platform.toast("Install VLC (or libmpv) to play videos", true);
            }
        });
    }

    /// Hand the current video to VLC at the current position, and pause here.
    fn external(&self, s: &Arc<PlayerSession>) {
        let Some(app) = self.app() else { return };
        let Some(url) = s.current_url() else { return };
        s.pause();
        let p = ExternalPlay::new(PlayerChoice::Vlc, url, &s.title.get(), s.current_position_ms());
        if !app.core.platform.open_in_player(&p) {
            app.show_snackbar("VLC isn't installed", "", 3);
        }
    }

    pub fn close(&self) {
        let playing = self.session.borrow().is_some();
        self.stop();
        #[cfg(target_os = "android")]
        if playing {
            crate::android::player_mode(false);
        }
        #[cfg(not(target_os = "android"))]
        let _ = playing;
    }

    /// Stop playing (the next video may start at once: the phone stays in landscape).
    fn stop(&self) {
        self.timer.stop();
        // Stop drawing before mpv goes away.
        self.video.borrow_mut().take();
        #[cfg(target_os = "android")]
        crate::android::set_surface_mpv(None);
        #[cfg(not(target_os = "android"))]
        if let Some(g) = self.gl.borrow_mut().take() {
            // Freed in the next rendering callback, where the GL context is current.
            *self.gl_trash.borrow_mut() = Some(g);
            if let Some(app) = self.app() {
                app.window.window().request_redraw();
            }
        }
        if let Some(s) = self.session.borrow_mut().take() {
            s.close();
        }
        let Some(app) = self.app() else { return };
        app.window.global::<crate::PartyState>().set_open(false);
        let st = app.window.global::<PlayerState>();
        if st.get_open() {
            st.set_open(false);
            st.set_frame(Image::default());
            st.set_has_frame(false);
            if app.window.window().is_fullscreen() {
                app.window.window().set_fullscreen(false);
            }
            app.window.invoke_focus_main();
        }
    }

    fn activity(&self) {
        self.last_activity.set(Some(Instant::now()));
        if let Some(app) = self.app() {
            app.window.global::<PlayerState>().set_controls(true);
        }
    }

    fn show_bubble(&self, text: &str) {
        if let Some(app) = self.app() {
            app.window.global::<PlayerState>().set_bubble(text.into());
            self.bubble_until.set(Some(Instant::now() + Duration::from_millis(700)));
        }
    }

    /// A tap on the picture (touch): shows or hides the controls; a second tap within a moment
    /// on the left or right third seeks back or forward instead (and each further quick tap
    /// seeks again).
    fn tapped(&self, s: &Arc<PlayerSession>, x: f32, w: f32) {
        let Some(app) = self.app() else { return };
        let st = app.window.global::<PlayerState>();
        let side = if x < w / 3.0 {
            -1
        } else if x > w * 2.0 / 3.0 {
            1
        } else {
            0
        };
        let now = Instant::now();
        let quick = self
            .last_tap
            .get()
            .is_some_and(|(t, last)| now.duration_since(t) < Duration::from_millis(350) && last == side);
        if quick && side != 0 {
            if !self.tap_streak.get() {
                // The first tap toggled the controls: put them back.
                self.tap_streak.set(true);
                self.toggle_controls(&st);
            }
            self.seek_by(s, side);
            let step = app.core.settings.seek_step_sec();
            self.show_hud(&if side < 0 {
                format!("« {step} s")
            } else {
                format!("{step} s »")
            });
        } else {
            self.tap_streak.set(false);
            self.toggle_controls(&st);
        }
        self.last_tap.set(Some((now, side)));
    }

    fn toggle_controls(&self, st: &PlayerState) {
        if st.get_controls() {
            self.last_activity.set(None);
            st.set_controls(false);
        } else {
            self.activity();
        }
    }

    fn show_hud(&self, text: &str) {
        if let Some(app) = self.app() {
            app.window.global::<PlayerState>().set_hud(text.into());
            self.hud_until.set(Some(Instant::now() + Duration::from_millis(900)));
        }
    }

    /// Seek by `d` ms; ±1 means the seek step from settings.
    fn seek_by(&self, s: &Arc<PlayerSession>, d: i32) {
        let Some(app) = self.app() else { return };
        let step = app.core.settings.seek_step_sec() as i64 * 1000;
        let delta = match d {
            1 => step,
            -1 => -step,
            d => d as i64,
        };
        s.seek_by(delta);
        let sign = if delta < 0 { "−" } else { "+" };
        self.show_bubble(&format!("{sign}{}s", delta.abs() / 1000));
    }

    fn drag(&self, s: &Arc<PlayerSession>, start: (f32, f32), d: (f32, f32), area: (f32, f32), end: bool) {
        let Some(app) = self.app() else { return };
        let settings = &app.core.settings;
        let mut g = self.drag.get();
        let st = app.window.global::<PlayerState>();
        if end {
            if g.mode == 1 {
                s.seek_to(g.target);
            }
            self.drag.set(Drag::default());
            st.set_bubble("".into());
            return;
        }
        if g.mode == 0 {
            g.mode = if d.0.abs() > d.1.abs() {
                1
            } else if start.0 < area.0 / 2.0 {
                2
            } else {
                3
            };
            g.start_pos = s.position_ms.get();
            g.start_val = if g.mode == 2 {
                if cfg!(target_os = "android") {
                    screen_brightness()
                } else {
                    1.0 - self.dim.get() / 0.85
                }
            } else {
                s.volume.get() as f32 / 200.0
            };
        }
        match g.mode {
            1 if settings.swipe_seek() => {
                let frac = d.0 / area.0.max(1.0);
                let delta = (frac * 120_000.0 * (1.0 + frac.abs())) as i64;
                let dur = s.duration_ms.get();
                let dur = if dur > 0 { dur } else { i64::MAX };
                g.target = (g.start_pos + delta).clamp(0, dur);
                let sign = if g.target >= g.start_pos { "+" } else { "−" };
                st.set_bubble(
                    format!(
                        "{sign}{}\n{} / {}",
                        fmt_time((g.target - g.start_pos).abs()),
                        fmt_time(g.target),
                        fmt_time(s.duration_ms.get())
                    )
                    .into(),
                );
                self.bubble_until.set(None);
            }
            2 if settings.swipe_brightness() => {
                let v = (g.start_val - d.1 / area.1.max(1.0) * 1.3)
                    .clamp(if cfg!(target_os = "android") { 0.01 } else { 0.15 }, 1.0);
                let pct = (v * 100.0).round();
                // Only when it changes by a step: each change redraws the screen.
                if pct != (g.shown * 100.0).round() {
                    g.shown = v;
                    #[cfg(target_os = "android")]
                    crate::android::set_brightness(v);
                    #[cfg(not(target_os = "android"))]
                    {
                        self.dim.set((1.0 - v) * 0.85);
                        st.set_dim(self.dim.get());
                    }
                    self.show_hud(&format!("Brightness {pct}%"));
                }
            }
            3 if settings.swipe_volume() => {
                let v = (g.start_val - d.1 / area.1.max(1.0) * 1.3).clamp(0.0, 1.0);
                let pct = (v * 100.0).round();
                if pct != (g.shown * 100.0).round() {
                    g.shown = v;
                    s.set_volume((v * 200.0).round() as i32);
                    self.show_hud(&format!("Volume {pct}%"));
                }
            }
            _ => {}
        }
        self.drag.set(g);
    }

    fn cycle_fit(&self, s: &Arc<PlayerSession>) {
        let f = self.fit.get().unwrap_or(Fit::Fit).next();
        self.fit.set(Some(f));
        let _ = s
            .mpv
            .set_property("panscan", if f == Fit::Crop { "1.0" } else { "0.0" });
        let _ = s
            .mpv
            .set_property("keepaspect", if f == Fit::Stretch { "no" } else { "yes" });
        if let Some(app) = self.app() {
            app.window.global::<PlayerState>().set_fit_label(f.label().into());
        }
    }

    fn toggle_fullscreen(&self) {
        let Some(app) = self.app() else { return };
        let w = app.window.window();
        let on = !w.is_fullscreen();
        w.set_fullscreen(on);
        app.window.global::<PlayerState>().set_fullscreen(on);
    }

    /// Copy the session's state to the UI.
    fn tick(&self) {
        let Some(app) = self.app() else { return };
        let Some(s) = self.session() else { return };
        let st = app.window.global::<PlayerState>();
        let now = Instant::now();
        if s.finished.get() && !app.window.global::<crate::MenuState>().get_open() {
            // Played to the end.
            self.close();
            return;
        }
        st.set_title(s.title.get().into());
        self.update_margins(&app, &s);
        // Surface video (Android): no frames come through here; playing means the picture is up.
        if st.get_surface_video() && !st.get_has_frame() && s.position_ms.get() > 0 {
            st.set_has_frame(true);
        }
        #[cfg(not(target_os = "android"))]
        if !st.get_has_frame() && self.gl.borrow().as_ref().is_some_and(|g| g.drew) {
            st.set_has_frame(true);
        }
        st.set_status(s.status.get().unwrap_or_default().into());
        st.set_error(s.error.get().unwrap_or_default().into());
        st.set_buffering(s.is_buffering.get());
        let playing = s.wants_play.get();
        st.set_playing(playing);
        let (pos, dur) = (s.position_ms.get(), s.duration_ms.get());
        if self.drag.get().mode != 1 {
            st.set_position(if dur > 0 {
                (pos as f64 / dur as f64).clamp(0.0, 1.0) as f32
            } else {
                0.0
            });
        }
        st.set_position_text(fmt_time(pos).into());
        st.set_duration_text(fmt_time(dur).into());
        st.set_volume(s.volume.get());
        st.set_muted(s.muted.get());
        let resumed = s.resumed_from.get();
        st.set_resumed_text(
            if resumed > 0 {
                format!("Resumed at {}", fmt_time(resumed))
            } else {
                String::new()
            }
            .into(),
        );
        match s.party.get() {
            Some(p) => {
                let mut label = format!("Party · {} watching", p.watching.get());
                if p.is_host() {
                    label += " · you host";
                }
                if let Some(status) = p.status.get() {
                    label += &format!(" · {status}");
                }
                st.set_in_party(true);
                st.set_party_label(label.into());
                st.set_party_unread(p.unread.get() as i32);
                app.party_chat.update(&s);
            }
            None => {
                st.set_in_party(false);
                st.set_party_label("".into());
                st.set_party_unread(0);
            }
        }
        if self.bubble_until.get().is_some_and(|t| now > t) {
            self.bubble_until.set(None);
            st.set_bubble("".into());
        }
        if self.hud_until.get().is_some_and(|t| now > t) {
            self.hud_until.set(None);
            st.set_hud("".into());
        }
        let menu_open = app.window.global::<crate::MenuState>().get_open();
        let idle = self
            .last_activity
            .get()
            .is_none_or(|t| now.duration_since(t) > Duration::from_secs(3));
        if playing && !menu_open && idle && st.get_controls() {
            st.set_controls(false);
        }
    }

    fn subtitles_menu(&self) {
        let Some(app) = self.app() else { return };
        let Some(s) = self.session() else { return };
        s.refresh_tracks();
        let tracks = s.subtitle_tracks();
        let delay = s.subtitle_delay_ms.get();
        let mut items = Vec::new();
        for d in [-1000i64, -250, 250, 1000] {
            let sign = if d > 0 { "+" } else { "−" };
            items.push(Item::new(
                format!(
                    "Delay {sign}{}s  (now {:+.2}s)",
                    d.abs() as f64 / 1000.0,
                    delay as f64 / 1000.0
                ),
                move |app| {
                    if let Some(s) = app.player.session() {
                        s.change_subtitle_delay(d);
                        app.player.subtitles_menu();
                    }
                },
            ));
        }
        items.push(Item::new("Style: size, colour, position…", |app| {
            app.player.style_menu()
        }));
        items.push(
            Item::new("Off", |app| {
                if let Some(s) = app.player.session() {
                    s.select_subtitle(None);
                }
            })
            .current(tracks.iter().all(|t| !t.selected)),
        );
        for t in &tracks {
            let id = t.id;
            items.push(
                Item::new(t.label.clone(), move |app| {
                    if let Some(s) = app.player.session() {
                        s.select_subtitle(Some(id));
                    }
                })
                .current(t.selected),
            );
        }
        if s.loading_subs.get() {
            items.push(Item::new("Downloading subtitle…", |_| {}).enabled(false));
        }
        // More languages the addons offer, not loaded yet.
        let mut langs: Vec<(String, String, usize)> = Vec::new();
        for sub in s.available_subs.get() {
            match langs.iter_mut().find(|l| l.0 == sub.lang) {
                Some(l) => l.2 += 1,
                None => langs.push((sub.lang.clone(), language_display_name(&sub.lang), 1)),
            }
        }
        langs.retain_mut(|l| {
            l.2 = l.2.saturating_sub(s.attached_addon_count(&l.0));
            l.2 > 0
        });
        langs.sort_by(|a, b| a.1.cmp(&b.1));
        for (lang, name, left) in langs {
            items.push(Item::new(format!("More: {name}  ({left})"), move |app| {
                if let Some(s) = app.player.session() {
                    s.load_addon_subtitle(&lang);
                }
            }));
        }
        app.menu("Subtitles", items);
    }

    /// Subtitle style, one setting at a time (saved as your defaults, applied right away).
    fn style_menu(&self) {
        let Some(app) = self.app() else { return };
        let st = &app.core.settings;
        type Apply = fn(&kinostash_core::settings::AppSettings, i32);
        let choices: [(String, &str, Vec<i32>, Apply); 4] = [
            (
                format!("Size: {}%", st.subtitle_size_percent()),
                "Size",
                vec![50, 75, 100, 125, 150, 200, 250],
                |s, v| s.set_subtitle_size_percent(v),
            ),
            (
                format!("Width: {}%", st.subtitle_width_percent()),
                "Width",
                vec![50, 75, 90, 100, 110, 125, 150],
                |s, v| s.set_subtitle_width_percent(v),
            ),
            (
                format!("Up / down: {}%", st.subtitle_position_percent()),
                "Up / down",
                vec![0, 4, 8, 12, 16, 24, 32, 45, 60],
                |s, v| s.set_subtitle_position_percent(v),
            ),
            (
                format!("Left / right: {:+}%", st.subtitle_offset_x_percent()),
                "Left / right",
                vec![-40, -20, -10, 0, 10, 20, 40],
                |s, v| s.set_subtitle_offset_x_percent(v),
            ),
        ];
        let mut items = Vec::new();
        for (label, title, values, apply) in choices {
            items.push(Item::new(label, move |app| {
                let items = values
                    .iter()
                    .map(|&v| {
                        Item::new(format!("{v}%"), move |app| {
                            apply(&app.core.settings, v);
                            if let Some(s) = app.player.session() {
                                s.style_changed();
                            }
                            app.player.style_menu();
                        })
                    })
                    .collect();
                app.menu(title, items);
            }));
        }
        let colors: [(&str, i32); 5] = [
            ("White", -1),
            ("Yellow", 0xFFFFEB3Bu32 as i32),
            ("Cyan", 0xFF80DEEAu32 as i32),
            ("Green", 0xFFA5D6A7u32 as i32),
            ("Pink", 0xFFF8BBD0u32 as i32),
        ];
        let current = st.subtitle_text_color();
        let name = colors.iter().find(|c| c.1 == current).map_or("Custom", |c| c.0);
        items.push(Item::new(format!("Text colour: {name}"), move |app| {
            let items = colors
                .iter()
                .map(|&(n, c)| {
                    Item::new(n, move |app| {
                        app.core.settings.set_subtitle_text_color(c);
                        if let Some(s) = app.player.session() {
                            s.style_changed();
                        }
                        app.player.style_menu();
                    })
                    .current(c == current)
                })
                .collect();
            app.menu("Text colour", items);
        }));
        let bgs: [(&str, i32); 3] = [
            ("None", 0),
            ("Translucent", 0x99000000u32 as i32),
            ("Black", 0xFF000000u32 as i32),
        ];
        let current_bg = st.subtitle_background_color();
        let bg_name = bgs.iter().find(|c| c.1 == current_bg).map_or("Custom", |c| c.0);
        items.push(Item::new(format!("Background: {bg_name}"), move |app| {
            let items = bgs
                .iter()
                .map(|&(n, c)| {
                    Item::new(n, move |app| {
                        app.core.settings.set_subtitle_background_color(c);
                        if let Some(s) = app.player.session() {
                            s.style_changed();
                        }
                        app.player.style_menu();
                    })
                    .current(c == current_bg)
                })
                .collect();
            app.menu("Background", items);
        }));
        let outline = st.subtitle_outline();
        items.push(Item::new(
            format!("Outline: {}", if outline { "on" } else { "off" }),
            move |app| {
                app.core.settings.set_subtitle_outline(!outline);
                if let Some(s) = app.player.session() {
                    s.style_changed();
                }
                app.player.style_menu();
            },
        ));
        items.push(Item::new("Reset to defaults", |app| {
            app.core.settings.reset_subtitle_style();
            if let Some(s) = app.player.session() {
                s.style_changed();
            }
            app.player.style_menu();
        }));
        app.menu("Subtitle style", items);
    }

    fn audio_menu(&self, s: &Arc<PlayerSession>) {
        let Some(app) = self.app() else { return };
        s.refresh_tracks();
        let tracks = s.audio_tracks();
        if tracks.is_empty() {
            app.menu(
                "Audio",
                vec![Item::new("Nothing to choose from yet.", |_| {}).enabled(false)],
            );
            return;
        }
        let items = tracks
            .into_iter()
            .map(|t| {
                let id = t.id;
                Item::new(t.label, move |app| {
                    if let Some(s) = app.player.session() {
                        s.select_audio(id);
                    }
                })
                .current(t.selected)
            })
            .collect();
        app.menu("Audio", items);
    }

    fn speed_menu(&self, s: &Arc<PlayerSession>) {
        let Some(app) = self.app() else { return };
        let current = s.speed.get();
        let items = SPEEDS
            .iter()
            .map(|&v| {
                Item::new(format!("{v}×"), move |app| {
                    if let Some(s) = app.player.session() {
                        s.set_speed(v);
                    }
                })
                .current((v - current).abs() < 0.01)
            })
            .collect();
        app.menu("Speed", items);
    }

    fn sources_menu(&self, s: &Arc<PlayerSession>) {
        let Some(app) = self.app() else { return };
        app.menu(
            "Change source",
            vec![Item::new("Looking for sources…", |_| {}).enabled(false)],
        );
        let s = s.clone();
        app.core.rt.clone().spawn(async move {
            let list = s.alternative_streams().await;
            super::on_ui(move |app| {
                if !app.window.global::<crate::MenuState>().get_open() {
                    return;
                }
                if list.is_empty() {
                    app.menu(
                        "Change source",
                        vec![Item::new("No other sources found.", |_| {}).enabled(false)],
                    );
                    return;
                }
                let items = list
                    .into_iter()
                    .map(|st| {
                        let mut parts: Vec<String> = Vec::new();
                        parts.extend(st.quality().map(|q| q.to_uppercase()));
                        parts.extend(st.seeders().map(|n| format!("{n} seeders")));
                        parts.extend(st.size_label());
                        let first = st.description.lines().next().unwrap_or_default();
                        let label = format!("{} — {first}", parts.join(" · "));
                        Item::new(label, move |app| {
                            if let Some(s) = app.player.session() {
                                app.window.global::<PlayerState>().set_has_frame(false);
                                s.switch_source(st);
                            }
                        })
                    })
                    .collect();
                app.menu("Change source", items);
            });
        });
    }

    fn party(&self, s: &Arc<PlayerSession>) {
        let Some(app) = self.app() else { return };
        if s.party.get().is_some() {
            app.party_chat.set_open(!app.party_chat.is_open());
            return;
        }
        let s = s.clone();
        app.pick_group("Start a watch party with…", false, move |_, g| s.start_party(&g.id));
    }
}
