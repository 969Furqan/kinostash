//! A small binding to libmpv, loaded at run time (so the app still starts, and can explain, when
//! libmpv is missing). Covers the client API (options, properties, commands, events) and the
//! software renderer (frames drawn into a pixel buffer the UI shows).

use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::path::PathBuf;
use std::ptr;
use std::sync::{Arc, OnceLock};

use anyhow::{anyhow, bail, Result};
use libloading::Library;

#[repr(C)]
struct RawEvent {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

#[repr(C)]
struct RawProperty {
    name: *const c_char,
    format: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct RawEndFile {
    reason: c_int,
    error: c_int,
}

#[repr(C)]
struct RenderParam {
    kind: c_int,
    data: *mut c_void,
}

const FORMAT_NONE: c_int = 0;
const FORMAT_STRING: c_int = 1;
const FORMAT_FLAG: c_int = 3;
const FORMAT_INT64: c_int = 4;
const FORMAT_DOUBLE: c_int = 5;

const RENDER_PARAM_API_TYPE: c_int = 1;
const RENDER_PARAM_OPENGL_INIT_PARAMS: c_int = 2;
const RENDER_PARAM_OPENGL_FBO: c_int = 3;
const RENDER_PARAM_FLIP_Y: c_int = 4;
const RENDER_PARAM_BLOCK_FOR_TARGET_TIME: c_int = 12;
const RENDER_PARAM_SW_SIZE: c_int = 17;
const RENDER_PARAM_SW_FORMAT: c_int = 18;
const RENDER_PARAM_SW_STRIDE: c_int = 19;
const RENDER_PARAM_SW_POINTER: c_int = 20;
const RENDER_UPDATE_FRAME: u64 = 1;

type Handle = *mut c_void;

/// libmpv's functions.
struct Api {
    _lib: Library,
    create: unsafe extern "C" fn() -> Handle,
    initialize: unsafe extern "C" fn(Handle) -> c_int,
    terminate_destroy: unsafe extern "C" fn(Handle),
    error_string: unsafe extern "C" fn(c_int) -> *const c_char,
    free: unsafe extern "C" fn(*mut c_void),
    set_option_string: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    command: unsafe extern "C" fn(Handle, *mut *const c_char) -> c_int,
    command_async: unsafe extern "C" fn(Handle, u64, *mut *const c_char) -> c_int,
    set_property: unsafe extern "C" fn(Handle, *const c_char, c_int, *mut c_void) -> c_int,
    set_property_string: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    get_property: unsafe extern "C" fn(Handle, *const c_char, c_int, *mut c_void) -> c_int,
    get_property_string: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    observe_property: unsafe extern "C" fn(Handle, u64, *const c_char, c_int) -> c_int,
    wait_event: unsafe extern "C" fn(Handle, f64) -> *mut RawEvent,
    wakeup: unsafe extern "C" fn(Handle),
    render_create: unsafe extern "C" fn(*mut *mut c_void, Handle, *mut RenderParam) -> c_int,
    render_set_update_callback:
        unsafe extern "C" fn(*mut c_void, Option<unsafe extern "C" fn(*mut c_void)>, *mut c_void),
    render_update: unsafe extern "C" fn(*mut c_void) -> u64,
    render_render: unsafe extern "C" fn(*mut c_void, *mut RenderParam) -> c_int,
    render_free: unsafe extern "C" fn(*mut c_void),
    render_report_swap: unsafe extern "C" fn(*mut c_void),
}

/// File names libmpv goes by on each system.
fn library_names() -> &'static [&'static str] {
    if cfg!(windows) {
        &["libmpv-2.dll", "mpv-2.dll", "mpv-1.dll"]
    } else if cfg!(target_os = "macos") {
        &["libmpv.2.dylib", "libmpv.dylib"]
    } else {
        &["libmpv.so.2", "libmpv.so", "libmpv.so.1"]
    }
}

/// Folders searched before the system's: set by the app to where it ships libmpv.
static SEARCH_DIRS: OnceLock<Vec<PathBuf>> = OnceLock::new();

/// Look for libmpv in these folders first (call before the first player opens).
pub fn set_search_dirs(dirs: Vec<PathBuf>) {
    let _ = SEARCH_DIRS.set(dirs);
}

fn api() -> Result<&'static Api> {
    static API: OnceLock<std::result::Result<Api, String>> = OnceLock::new();
    API.get_or_init(|| load().map_err(|e| e.to_string()))
        .as_ref()
        .map_err(|e| anyhow!("{e}"))
}

/// Whether libmpv could be loaded.
pub fn available() -> bool {
    api().is_ok()
}

fn open_library() -> Result<Library> {
    let mut tried = Vec::new();
    let dirs = SEARCH_DIRS.get().cloned().unwrap_or_default();
    for name in library_names() {
        for dir in &dirs {
            let p = dir.join(name);
            if p.exists() {
                // SAFETY: loading libmpv runs only its own initialisers.
                match unsafe { Library::new(&p) } {
                    Ok(l) => return Ok(l),
                    Err(e) => tried.push(format!("{}: {e}", p.display())),
                }
            }
        }
        // SAFETY: as above.
        match unsafe { Library::new(name) } {
            Ok(l) => return Ok(l),
            Err(e) => tried.push(format!("{name}: {e}")),
        }
    }
    bail!("libmpv not found ({})", tried.join("; "))
}

fn load() -> Result<Api> {
    let lib = open_library()?;
    macro_rules! sym {
        ($name:literal) => {
            // SAFETY: the signature matches libmpv's client.h / render.h for this symbol.
            *unsafe { lib.get(concat!($name, "\0").as_bytes()) }.map_err(|e| anyhow!("{}: {e}", $name))?
        };
    }
    Ok(Api {
        create: sym!("mpv_create"),
        initialize: sym!("mpv_initialize"),
        terminate_destroy: sym!("mpv_terminate_destroy"),
        error_string: sym!("mpv_error_string"),
        free: sym!("mpv_free"),
        set_option_string: sym!("mpv_set_option_string"),
        command: sym!("mpv_command"),
        command_async: sym!("mpv_command_async"),
        set_property: sym!("mpv_set_property"),
        set_property_string: sym!("mpv_set_property_string"),
        get_property: sym!("mpv_get_property"),
        get_property_string: sym!("mpv_get_property_string"),
        observe_property: sym!("mpv_observe_property"),
        wait_event: sym!("mpv_wait_event"),
        wakeup: sym!("mpv_wakeup"),
        render_create: sym!("mpv_render_context_create"),
        render_set_update_callback: sym!("mpv_render_context_set_update_callback"),
        render_update: sym!("mpv_render_context_update"),
        render_render: sym!("mpv_render_context_render"),
        render_free: sym!("mpv_render_context_free"),
        render_report_swap: sym!("mpv_render_context_report_swap"),
        _lib: lib,
    })
}

fn cstr(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_default()
}

/// A property value that changed (see [Mpv::observe]).
#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    None,
    Flag(bool),
    Int(i64),
    Double(f64),
    Str(String),
}

impl Value {
    pub fn as_f64(&self) -> Option<f64> {
        match self {
            Value::Double(d) => Some(*d),
            Value::Int(i) => Some(*i as f64),
            _ => None,
        }
    }
    pub fn as_bool(&self) -> Option<bool> {
        match self {
            Value::Flag(b) => Some(*b),
            _ => None,
        }
    }
}

/// How to receive an observed property.
#[derive(Clone, Copy, Debug)]
pub enum Format {
    Flag,
    Int,
    Double,
    Str,
    /// Only "it changed".
    None,
}

impl Format {
    fn raw(self) -> c_int {
        match self {
            Format::Flag => FORMAT_FLAG,
            Format::Int => FORMAT_INT64,
            Format::Double => FORMAT_DOUBLE,
            Format::Str => FORMAT_STRING,
            Format::None => FORMAT_NONE,
        }
    }
}

/// Why a file stopped playing.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum EndReason {
    Eof,
    Stopped,
    Quit,
    /// With mpv's error text.
    Error(String),
    Redirect,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Event {
    Shutdown,
    StartFile,
    FileLoaded,
    EndFile(EndReason),
    Seek,
    PlaybackRestart,
    VideoReconfig,
    AudioReconfig,
    PropertyChange { id: u64, name: String, value: Value },
    CommandReply { id: u64, error: Option<String> },
    Other(i32),
}

/// One mpv instance. Thread-safe: libmpv's client API may be called from any thread.
pub struct Mpv {
    api: &'static Api,
    handle: Handle,
}

// SAFETY: libmpv's client API is thread-safe (documented in client.h).
unsafe impl Send for Mpv {}
// SAFETY: as above.
unsafe impl Sync for Mpv {}

impl Mpv {
    /// A new instance; set options with [Mpv::set_option] before [Mpv::initialize].
    pub fn create() -> Result<Self> {
        let api = api()?;
        // SAFETY: plain constructor.
        let handle = unsafe { (api.create)() };
        if handle.is_null() {
            bail!("mpv_create failed");
        }
        Ok(Self { api, handle })
    }

    fn check(&self, code: c_int, what: &str) -> Result<()> {
        if code >= 0 {
            return Ok(());
        }
        // SAFETY: mpv_error_string returns a static string.
        let msg = unsafe { CStr::from_ptr((self.api.error_string)(code)) }.to_string_lossy();
        bail!("{what}: {msg}")
    }

    pub fn set_option(&self, name: &str, value: &str) -> Result<()> {
        let (n, v) = (cstr(name), cstr(value));
        // SAFETY: valid handle and NUL-terminated strings.
        let r = unsafe { (self.api.set_option_string)(self.handle, n.as_ptr(), v.as_ptr()) };
        self.check(r, name)
    }

    pub fn initialize(&self) -> Result<()> {
        // SAFETY: valid handle.
        let r = unsafe { (self.api.initialize)(self.handle) };
        self.check(r, "mpv_initialize")
    }

    fn argv(args: &[&str]) -> (Vec<CString>, Vec<*const c_char>) {
        let owned: Vec<CString> = args.iter().map(|a| cstr(a)).collect();
        let mut ptrs: Vec<*const c_char> = owned.iter().map(|c| c.as_ptr()).collect();
        ptrs.push(ptr::null());
        (owned, ptrs)
    }

    /// Run a command (e.g. `["loadfile", url]`) and wait for it.
    pub fn command(&self, args: &[&str]) -> Result<()> {
        let (_owned, mut ptrs) = Self::argv(args);
        // SAFETY: NULL-terminated array of valid strings that outlive the call.
        let r = unsafe { (self.api.command)(self.handle, ptrs.as_mut_ptr()) };
        self.check(r, args.first().copied().unwrap_or("command"))
    }

    /// Run a command without waiting; its result comes as [Event::CommandReply] with `id`.
    pub fn command_async(&self, id: u64, args: &[&str]) -> Result<()> {
        let (_owned, mut ptrs) = Self::argv(args);
        // SAFETY: as in `command`; mpv copies the arguments.
        let r = unsafe { (self.api.command_async)(self.handle, id, ptrs.as_mut_ptr()) };
        self.check(r, args.first().copied().unwrap_or("command"))
    }

    pub fn set_property(&self, name: &str, value: &str) -> Result<()> {
        let (n, v) = (cstr(name), cstr(value));
        // SAFETY: valid handle and strings.
        let r = unsafe { (self.api.set_property_string)(self.handle, n.as_ptr(), v.as_ptr()) };
        self.check(r, name)
    }

    pub fn set_double(&self, name: &str, mut value: f64) -> Result<()> {
        let n = cstr(name);
        // SAFETY: data points to a double, as FORMAT_DOUBLE requires.
        let r = unsafe {
            (self.api.set_property)(
                self.handle,
                n.as_ptr(),
                FORMAT_DOUBLE,
                &mut value as *mut f64 as *mut c_void,
            )
        };
        self.check(r, name)
    }

    pub fn set_flag(&self, name: &str, value: bool) -> Result<()> {
        let n = cstr(name);
        let mut v: c_int = value as c_int;
        // SAFETY: data points to an int, as FORMAT_FLAG requires.
        let r = unsafe {
            (self.api.set_property)(
                self.handle,
                n.as_ptr(),
                FORMAT_FLAG,
                &mut v as *mut c_int as *mut c_void,
            )
        };
        self.check(r, name)
    }

    pub fn get_string(&self, name: &str) -> Option<String> {
        let n = cstr(name);
        // SAFETY: the returned string is owned by us and freed with mpv_free.
        unsafe {
            let p = (self.api.get_property_string)(self.handle, n.as_ptr());
            if p.is_null() {
                return None;
            }
            let s = CStr::from_ptr(p).to_string_lossy().into_owned();
            (self.api.free)(p as *mut c_void);
            Some(s)
        }
    }

    pub fn get_double(&self, name: &str) -> Option<f64> {
        let n = cstr(name);
        let mut v = 0f64;
        // SAFETY: data points to a double.
        let r = unsafe {
            (self.api.get_property)(
                self.handle,
                n.as_ptr(),
                FORMAT_DOUBLE,
                &mut v as *mut f64 as *mut c_void,
            )
        };
        (r >= 0).then_some(v)
    }

    pub fn get_int(&self, name: &str) -> Option<i64> {
        let n = cstr(name);
        let mut v = 0i64;
        // SAFETY: data points to an int64.
        let r = unsafe {
            (self.api.get_property)(self.handle, n.as_ptr(), FORMAT_INT64, &mut v as *mut i64 as *mut c_void)
        };
        (r >= 0).then_some(v)
    }

    pub fn get_flag(&self, name: &str) -> Option<bool> {
        let n = cstr(name);
        let mut v: c_int = 0;
        // SAFETY: data points to an int.
        let r = unsafe {
            (self.api.get_property)(
                self.handle,
                n.as_ptr(),
                FORMAT_FLAG,
                &mut v as *mut c_int as *mut c_void,
            )
        };
        (r >= 0).then_some(v != 0)
    }

    /// Get [Event::PropertyChange] with `id` whenever `name` changes.
    pub fn observe(&self, id: u64, name: &str, format: Format) -> Result<()> {
        let n = cstr(name);
        // SAFETY: valid handle and string.
        let r = unsafe { (self.api.observe_property)(self.handle, id, n.as_ptr(), format.raw()) };
        self.check(r, name)
    }

    /// The next event, waiting up to `timeout` seconds (negative: forever). None on timeout.
    pub fn wait_event(&self, timeout: f64) -> Option<Event> {
        // SAFETY: the event stays valid until the next mpv_wait_event on this handle, and we copy
        // everything out of it here. Only one thread may wait for events.
        unsafe {
            let e = &*(self.api.wait_event)(self.handle, timeout);
            Some(match e.event_id {
                0 => return None,
                1 => Event::Shutdown,
                5 => Event::CommandReply {
                    id: e.reply_userdata,
                    error: (e.error < 0).then(|| {
                        CStr::from_ptr((self.api.error_string)(e.error))
                            .to_string_lossy()
                            .into_owned()
                    }),
                },
                6 => Event::StartFile,
                7 => {
                    let end = &*(e.data as *const RawEndFile);
                    Event::EndFile(match end.reason {
                        0 => EndReason::Eof,
                        2 => EndReason::Stopped,
                        3 => EndReason::Quit,
                        5 => EndReason::Redirect,
                        _ => EndReason::Error(
                            CStr::from_ptr((self.api.error_string)(end.error))
                                .to_string_lossy()
                                .into_owned(),
                        ),
                    })
                }
                8 => Event::FileLoaded,
                17 => Event::VideoReconfig,
                18 => Event::AudioReconfig,
                20 => Event::Seek,
                21 => Event::PlaybackRestart,
                22 => {
                    let p = &*(e.data as *const RawProperty);
                    let name = CStr::from_ptr(p.name).to_string_lossy().into_owned();
                    let value = if p.data.is_null() {
                        Value::None
                    } else {
                        match p.format {
                            FORMAT_FLAG => Value::Flag(*(p.data as *const c_int) != 0),
                            FORMAT_INT64 => Value::Int(*(p.data as *const i64)),
                            FORMAT_DOUBLE => Value::Double(*(p.data as *const f64)),
                            FORMAT_STRING => {
                                let s = *(p.data as *const *const c_char);
                                Value::Str(CStr::from_ptr(s).to_string_lossy().into_owned())
                            }
                            _ => Value::None,
                        }
                    };
                    Event::PropertyChange {
                        id: e.reply_userdata,
                        name,
                        value,
                    }
                }
                n => Event::Other(n),
            })
        }
    }

    /// Wake a thread blocked in [Mpv::wait_event].
    pub fn wakeup(&self) {
        // SAFETY: valid handle.
        unsafe { (self.api.wakeup)(self.handle) }
    }

    /// A software renderer for this instance (needs the option `vo=libmpv`).
    /// `on_update` is called (from an mpv thread) when a new frame may be ready.
    pub fn software_renderer(self: &Arc<Self>, on_update: impl Fn() + Send + Sync + 'static) -> Result<SwRenderer> {
        let api_type = cstr("sw");
        let mut params = [
            RenderParam {
                kind: RENDER_PARAM_API_TYPE,
                data: api_type.as_ptr() as *mut c_void,
            },
            RenderParam {
                kind: 0,
                data: ptr::null_mut(),
            },
        ];
        let mut ctx: *mut c_void = ptr::null_mut();
        // SAFETY: params is a 0-terminated array valid for the call.
        let r = unsafe { (self.api.render_create)(&mut ctx, self.handle, params.as_mut_ptr()) };
        self.check(r, "mpv_render_context_create")?;
        let cb: Box<Box<dyn Fn() + Send + Sync>> = Box::new(Box::new(on_update));
        let cb_ptr = Box::into_raw(cb);
        unsafe extern "C" fn trampoline(data: *mut c_void) {
            // SAFETY: data is the boxed callback, alive until the renderer is freed.
            let f = unsafe { &*(data as *const Box<dyn Fn() + Send + Sync>) };
            f();
        }
        // SAFETY: ctx is valid; the callback data lives until `SwRenderer::drop`.
        unsafe { (self.api.render_set_update_callback)(ctx, Some(trampoline), cb_ptr as *mut c_void) };
        Ok(SwRenderer {
            mpv: self.clone(),
            ctx,
            callback: cb_ptr,
        })
    }
}

impl Mpv {
    /// An OpenGL renderer for this instance (needs `vo=libmpv`), made while the UI's OpenGL
    /// context is current. `get_proc_address` resolves GL functions (only during this call).
    /// `on_update` is called (from an mpv thread) when a new frame may be ready.
    pub fn opengl_renderer(
        self: &Arc<Self>,
        get_proc_address: &dyn Fn(&std::ffi::CStr) -> *const c_void,
        on_update: impl Fn() + Send + Sync + 'static,
    ) -> Result<GlRenderer> {
        #[repr(C)]
        struct InitParams {
            get_proc_address: unsafe extern "C" fn(*mut c_void, *const c_char) -> *mut c_void,
            ctx: *mut c_void,
            // Older libmpv (client API 1.x) reads this; newer ones ignore it.
            extra_exts: *const c_char,
        }
        type Resolve<'a> = &'a dyn Fn(&std::ffi::CStr) -> *const c_void;
        unsafe extern "C" fn resolve(ctx: *mut c_void, name: *const c_char) -> *mut c_void {
            // SAFETY: ctx points at the resolver for the duration of mpv_render_context_create.
            let f = unsafe { &*(ctx as *const Resolve) };
            f(unsafe { std::ffi::CStr::from_ptr(name) }) as *mut c_void
        }
        let mut resolver: Resolve = get_proc_address;
        let mut init = InitParams {
            get_proc_address: resolve,
            ctx: &mut resolver as *mut Resolve as *mut c_void,
            extra_exts: ptr::null(),
        };
        let api_type = cstr("opengl");
        let mut params = [
            RenderParam {
                kind: RENDER_PARAM_API_TYPE,
                data: api_type.as_ptr() as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_OPENGL_INIT_PARAMS,
                data: &mut init as *mut InitParams as *mut c_void,
            },
            RenderParam {
                kind: 0,
                data: ptr::null_mut(),
            },
        ];
        let mut ctx: *mut c_void = ptr::null_mut();
        // SAFETY: params is a 0-terminated array of live values for the call.
        let r = unsafe { (self.api.render_create)(&mut ctx, self.handle, params.as_mut_ptr()) };
        self.check(r, "mpv_render_context_create (opengl)")?;
        let cb: Box<Box<dyn Fn() + Send + Sync>> = Box::new(Box::new(on_update));
        let cb_ptr = Box::into_raw(cb);
        unsafe extern "C" fn trampoline(data: *mut c_void) {
            // SAFETY: data is the boxed callback, alive until the renderer is freed.
            let f = unsafe { &*(data as *const Box<dyn Fn() + Send + Sync>) };
            f();
        }
        // SAFETY: ctx is valid; the callback data lives until `GlRenderer::drop`.
        unsafe { (self.api.render_set_update_callback)(ctx, Some(trampoline), cb_ptr as *mut c_void) };
        Ok(GlRenderer {
            mpv: self.clone(),
            ctx,
            callback: cb_ptr,
        })
    }
}

/// Draws video frames with OpenGL into a framebuffer (on the UI thread, its context current).
pub struct GlRenderer {
    mpv: Arc<Mpv>,
    ctx: *mut c_void,
    callback: *mut Box<dyn Fn() + Send + Sync>,
}

impl GlRenderer {
    /// Whether a new frame should be drawn (call after the update callback fired).
    pub fn needs_frame(&self) -> bool {
        // SAFETY: valid context.
        unsafe { (self.mpv.api.render_update)(self.ctx) & RENDER_UPDATE_FRAME != 0 }
    }

    /// Draw the current frame into framebuffer `fbo` (`width` × `height` pixels; 0 is the window).
    pub fn render(&mut self, fbo: i32, width: i32, height: i32, flip_y: bool) -> Result<()> {
        #[repr(C)]
        struct Fbo {
            fbo: c_int,
            w: c_int,
            h: c_int,
            internal_format: c_int,
        }
        let mut target = Fbo {
            fbo,
            w: width,
            h: height,
            internal_format: 0,
        };
        let mut flip: c_int = flip_y as c_int;
        // Don't wait for the frame's display time: this runs on the UI thread, and waiting there
        // stalls input and the rest of the UI (see report_swap).
        let mut block: c_int = 0;
        let mut params = [
            RenderParam {
                kind: RENDER_PARAM_OPENGL_FBO,
                data: &mut target as *mut Fbo as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_FLIP_Y,
                data: &mut flip as *mut c_int as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_BLOCK_FOR_TARGET_TIME,
                data: &mut block as *mut c_int as *mut c_void,
            },
            RenderParam {
                kind: 0,
                data: ptr::null_mut(),
            },
        ];
        // SAFETY: every parameter points to live memory of the right type for the call.
        let r = unsafe { (self.mpv.api.render_render)(self.ctx, params.as_mut_ptr()) };
        self.mpv.check(r, "render (opengl)")
    }

    /// The frame drawn by [Self::render] is on screen (call after the window's buffers swapped).
    pub fn report_swap(&self) {
        // SAFETY: valid context.
        unsafe { (self.mpv.api.render_report_swap)(self.ctx) }
    }
}

impl Drop for GlRenderer {
    fn drop(&mut self) {
        // SAFETY: as for SwRenderer; the UI's GL context must be current (it is during rendering
        // callbacks, where this is dropped).
        unsafe {
            (self.mpv.api.render_free)(self.ctx);
            drop(Box::from_raw(self.callback));
        }
    }
}

impl Drop for Mpv {
    fn drop(&mut self) {
        // SAFETY: the handle is ours and not used after this.
        unsafe { (self.api.terminate_destroy)(self.handle) }
    }
}

/// Draws video frames into a pixel buffer (RGBA-ordered bytes: "rgb0").
pub struct SwRenderer {
    mpv: Arc<Mpv>,
    ctx: *mut c_void,
    callback: *mut Box<dyn Fn() + Send + Sync>,
}

// SAFETY: the render API may be used from any one thread at a time; we take &mut self to render.
unsafe impl Send for SwRenderer {}

impl SwRenderer {
    /// Whether a new frame should be drawn (call after the update callback fired).
    pub fn needs_frame(&self) -> bool {
        // SAFETY: valid context.
        unsafe { (self.mpv.api.render_update)(self.ctx) & RENDER_UPDATE_FRAME != 0 }
    }

    /// Draw the current frame into `pixels` (`width * height * 4` bytes, 4 bytes per pixel in
    /// R, G, B, X order), scaled to fit with black bars.
    pub fn render(&mut self, width: u32, height: u32, pixels: &mut [u8]) -> Result<()> {
        let stride = width as usize * 4;
        if pixels.len() < stride * height as usize || width == 0 || height == 0 {
            bail!("pixel buffer too small");
        }
        let mut size: [c_int; 2] = [width as c_int, height as c_int];
        let format = cstr("rgb0");
        let mut stride_v: usize = stride;
        let mut params = [
            RenderParam {
                kind: RENDER_PARAM_SW_SIZE,
                data: size.as_mut_ptr() as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_SW_FORMAT,
                data: format.as_ptr() as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_SW_STRIDE,
                data: &mut stride_v as *mut usize as *mut c_void,
            },
            RenderParam {
                kind: RENDER_PARAM_SW_POINTER,
                data: pixels.as_mut_ptr() as *mut c_void,
            },
            RenderParam {
                kind: 0,
                data: ptr::null_mut(),
            },
        ];
        // SAFETY: every parameter points to live memory of the right type for the call.
        let r = unsafe { (self.mpv.api.render_render)(self.ctx, params.as_mut_ptr()) };
        self.mpv.check(r, "render")
    }
}

impl Drop for SwRenderer {
    fn drop(&mut self) {
        // SAFETY: the context must be freed before the mpv handle (we hold an Arc to it), and the
        // callback can't run after mpv_render_context_free returns.
        unsafe {
            (self.mpv.api.render_free)(self.ctx);
            drop(Box::from_raw(self.callback));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Plays a generated test video through libmpv (skipped when libmpv isn't installed).
    #[test]
    fn plays_and_renders() {
        if !available() {
            eprintln!("skipped: no libmpv");
            return;
        }
        let dir = tempfile::tempdir().unwrap();
        let Some(video) = super::super::test_video(dir.path()) else {
            eprintln!("skipped: no ffmpeg");
            return;
        };
        let mpv = Arc::new(Mpv::create().unwrap());
        for (k, v) in [("vo", "libmpv"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")] {
            mpv.set_option(k, v).unwrap();
        }
        mpv.initialize().unwrap();
        let frames = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let f = frames.clone();
        let mut r = mpv
            .software_renderer(move || {
                f.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            })
            .unwrap();
        mpv.observe(1, "duration", Format::Double).unwrap();
        mpv.observe(2, "pause", Format::Flag).unwrap();
        mpv.command(&["loadfile", &video.to_string_lossy()]).unwrap();
        let (mut loaded, mut duration, mut restarted) = (false, None, false);
        let end = std::time::Instant::now() + std::time::Duration::from_secs(10);
        while std::time::Instant::now() < end && !(loaded && restarted && duration.is_some()) {
            match mpv.wait_event(0.2) {
                Some(Event::FileLoaded) => loaded = true,
                Some(Event::PlaybackRestart) => restarted = true,
                Some(Event::PropertyChange { id: 1, value, .. }) => duration = value.as_f64(),
                Some(Event::EndFile(EndReason::Error(e))) => panic!("{e}"),
                _ => {}
            }
        }
        assert!(loaded && restarted, "loaded={loaded} restarted={restarted}");
        assert!((duration.unwrap() - 10.0).abs() < 0.5, "{duration:?}");
        let mut px = vec![0u8; 160 * 120 * 4];
        r.needs_frame();
        r.render(160, 120, &mut px).unwrap();
        assert!(px.iter().any(|&b| b != 0), "frame is blank");
        assert!(frames.load(std::sync::atomic::Ordering::SeqCst) > 0);
        mpv.set_flag("pause", true).unwrap();
        assert_eq!(mpv.get_flag("pause"), Some(true));
        mpv.command(&["seek", "2", "absolute"]).unwrap();
        assert!(mpv.get_string("track-list/count").is_some());
        drop(r);
    }
}
