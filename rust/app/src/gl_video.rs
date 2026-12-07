//! Video drawn by libmpv with OpenGL straight into the window, under Slint's UI (desktop). Much
//! lighter than the software renderer: no per-frame copies, scaling on the GPU.
//!
//! The renderer can only be made while Slint's OpenGL context is current, so it's created in the
//! window's rendering callback on the first frame after the player opens, and the video is drawn
//! there before the UI on every frame.

use std::ffi::{c_void, CStr};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use kinostash_core::player::mpv::{GlRenderer, Mpv};

const GL_FRAMEBUFFER: u32 = 0x8D40;
const GL_TEXTURE0: u32 = 0x84C0;
const GL_TEXTURE_2D: u32 = 0x0DE1;
const GL_ARRAY_BUFFER: u32 = 0x8892;
const GL_ELEMENT_ARRAY_BUFFER: u32 = 0x8893;
const GL_SCISSOR_TEST: u32 = 0x0C11;
const GL_DEPTH_TEST: u32 = 0x0B71;
const GL_STENCIL_TEST: u32 = 0x0B90;
const GL_CULL_FACE: u32 = 0x0B44;
const GL_BLEND: u32 = 0x0BE2;
const GL_UNPACK_ALIGNMENT: u32 = 0x0CF5;
const GL_PACK_ALIGNMENT: u32 = 0x0D05;
const GL_UNPACK_ROW_LENGTH: u32 = 0x0CF2;
const GL_UNPACK_SKIP_ROWS: u32 = 0x0CF3;
const GL_UNPACK_SKIP_PIXELS: u32 = 0x0CF4;
const GL_PIXEL_UNPACK_BUFFER: u32 = 0x88EC;
const GL_PIXEL_PACK_BUFFER: u32 = 0x88EB;

type Fn4I = unsafe extern "C" fn(i32, i32, i32, i32);
type Fn2U = unsafe extern "C" fn(u32, u32);
type Fn1U = unsafe extern "C" fn(u32);
type FnUI = unsafe extern "C" fn(u32, i32);

/// The GL calls used to put the state back the way the UI's renderer expects after mpv drew.
struct Gl {
    viewport: Fn4I,
    bind_framebuffer: Fn2U,
    use_program: Fn1U,
    active_texture: Fn1U,
    bind_texture: Fn2U,
    bind_buffer: Fn2U,
    bind_vertex_array: Option<Fn1U>,
    enable: Fn1U,
    disable: Fn1U,
    pixel_storei: FnUI,
}

impl Gl {
    fn load(get: &dyn Fn(&CStr) -> *const c_void) -> Option<Self> {
        macro_rules! f {
            ($name:literal, $ty:ty) => {{
                let p = get($name);
                if p.is_null() {
                    return None;
                }
                // SAFETY: the GL function of that name has this signature.
                unsafe { std::mem::transmute::<*const c_void, $ty>(p) }
            }};
        }
        let vao = get(c"glBindVertexArray");
        Some(Self {
            viewport: f!(c"glViewport", Fn4I),
            bind_framebuffer: f!(c"glBindFramebuffer", Fn2U),
            use_program: f!(c"glUseProgram", Fn1U),
            active_texture: f!(c"glActiveTexture", Fn1U),
            bind_texture: f!(c"glBindTexture", Fn2U),
            bind_buffer: f!(c"glBindBuffer", Fn2U),
            // SAFETY: as above; missing on old GL ES 2 drivers.
            bind_vertex_array: (!vao.is_null()).then(|| unsafe { std::mem::transmute::<*const c_void, Fn1U>(vao) }),
            enable: f!(c"glEnable", Fn1U),
            disable: f!(c"glDisable", Fn1U),
            pixel_storei: f!(c"glPixelStorei", FnUI),
        })
    }

    /// Texture uploads as GL's defaults: the UI's renderer can leave a row length or an unpack
    /// buffer set, which makes mpv upload video planes with the wrong stride (scrambled lines).
    fn reset_pixel_store(&self) {
        // SAFETY: called on the UI thread with its GL context current.
        unsafe {
            (self.bind_buffer)(GL_PIXEL_UNPACK_BUFFER, 0);
            (self.bind_buffer)(GL_PIXEL_PACK_BUFFER, 0);
            (self.pixel_storei)(GL_UNPACK_ROW_LENGTH, 0);
            (self.pixel_storei)(GL_UNPACK_SKIP_ROWS, 0);
            (self.pixel_storei)(GL_UNPACK_SKIP_PIXELS, 0);
            (self.pixel_storei)(GL_UNPACK_ALIGNMENT, 4);
            (self.pixel_storei)(GL_PACK_ALIGNMENT, 4);
        }
    }

    /// Undo what mpv's renderer leaves bound or enabled.
    fn restore(&self, width: i32, height: i32) {
        self.reset_pixel_store();
        // SAFETY: called on the UI thread with its GL context current.
        unsafe {
            (self.bind_framebuffer)(GL_FRAMEBUFFER, 0);
            (self.viewport)(0, 0, width, height);
            (self.use_program)(0);
            (self.active_texture)(GL_TEXTURE0);
            (self.bind_texture)(GL_TEXTURE_2D, 0);
            (self.bind_buffer)(GL_ARRAY_BUFFER, 0);
            (self.bind_buffer)(GL_ELEMENT_ARRAY_BUFFER, 0);
            if let Some(f) = self.bind_vertex_array {
                f(0);
            }
            (self.disable)(GL_SCISSOR_TEST);
            (self.disable)(GL_DEPTH_TEST);
            (self.disable)(GL_STENCIL_TEST);
            (self.disable)(GL_CULL_FACE);
            (self.enable)(GL_BLEND);
            (self.pixel_storei)(GL_UNPACK_ALIGNMENT, 4);
            (self.pixel_storei)(GL_PACK_ALIGNMENT, 4);
        }
    }
}

/// What happened when the renderer was set up.
pub enum Setup {
    /// Nothing to do (not waiting for one).
    Idle,
    Ready,
    Failed,
}

pub struct GlVideo {
    mpv: Arc<Mpv>,
    renderer: Option<(GlRenderer, Gl)>,
    failed: bool,
    /// A frame was drawn (the loading screen can go).
    pub drew: bool,
    /// mpv has a new frame: ask for a redraw.
    wake: Arc<dyn Fn() + Send + Sync>,
    pending: Arc<AtomicBool>,
}

impl GlVideo {
    pub fn new(mpv: Arc<Mpv>, request_redraw: impl Fn() + Send + Sync + 'static) -> Self {
        Self {
            mpv,
            renderer: None,
            failed: false,
            drew: false,
            wake: Arc::new(request_redraw),
            pending: Arc::new(AtomicBool::new(false)),
        }
    }

    /// Make the renderer, if not yet (in the rendering callback: `get_proc_address` is valid).
    pub fn setup(&mut self, get_proc_address: &dyn Fn(&CStr) -> *const c_void) -> Setup {
        if self.renderer.is_some() || self.failed {
            return Setup::Idle;
        }
        let Some(gl) = Gl::load(get_proc_address) else {
            self.failed = true;
            return Setup::Failed;
        };
        let wake = self.wake.clone();
        let pending = self.pending.clone();
        match self.mpv.opengl_renderer(get_proc_address, move || {
            // One redraw request at a time.
            if !pending.swap(true, Ordering::SeqCst) {
                wake();
            }
        }) {
            Ok(r) => {
                self.renderer = Some((r, gl));
                Setup::Ready
            }
            Err(e) => {
                log::warn!("OpenGL video: {e:#}; drawing in software");
                self.failed = true;
                Setup::Failed
            }
        }
    }

    /// Draw the current frame over the whole `width` × `height` window (mpv's margins keep it in
    /// the player's area), then restore the GL state.
    pub fn draw(&mut self, width: i32, height: i32) {
        self.pending.store(false, Ordering::SeqCst);
        let Some((r, gl)) = self.renderer.as_mut() else { return };
        gl.reset_pixel_store();
        let _ = r.needs_frame();
        if r.render(0, width, height, true).is_ok() {
            self.drew = true;
        }
        gl.restore(width, height);
    }

    /// The window was drawn: tells mpv's frame timing (render doesn't wait for it any more).
    pub fn swapped(&self) {
        if let Some((r, _)) = &self.renderer {
            r.report_swap();
        }
    }

    pub fn mpv(&self) -> Arc<Mpv> {
        self.mpv.clone()
    }
}
