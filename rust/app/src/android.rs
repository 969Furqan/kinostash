//! Android: the entry point (`android_main`, started by the app's NativeActivity) and the
//! [Platform] for it. What needs Java (toasts, intents, the download service, keeping the screen
//! on) goes through the small `app.kinostash.rust.Bridge` class in the Android project.

use std::path::PathBuf;
use std::sync::{Arc, OnceLock, RwLock};

use jni::objects::{GlobalRef, JClass, JObject, JValue};
use jni::sys::jstring;
use jni::JNIEnv;
use kinostash_core::server::NodeLauncher;
use kinostash_core::Platform;
use slint::android::AndroidApp;

const BRIDGE: &str = "app.kinostash.rust.Bridge";

/// The Java VM and the Context the Bridge gets: the activity while it runs, else (a background
/// job) the application.
static JAVA: RwLock<Option<(jni::JavaVM, GlobalRef)>> = RwLock::new(None);

fn set_java(vm: jni::JavaVM, context: GlobalRef) {
    enable_mediacodec(&vm);
    *JAVA.write().unwrap() = Some((vm, context));
}

/// FFmpeg needs the Java VM to use the phone's hardware video decoders (MediaCodec); without it
/// libmpv decodes in software.
fn enable_mediacodec(vm: &jni::JavaVM) {
    static DONE: OnceLock<()> = OnceLock::new();
    DONE.get_or_init(|| unsafe {
        type SetVm = unsafe extern "C" fn(*mut std::ffi::c_void, *mut std::ffi::c_void) -> i32;
        match libloading::Library::new("libavcodec.so") {
            Ok(lib) => {
                if let Ok(f) = lib.get::<SetVm>(b"av_jni_set_java_vm\0") {
                    f(vm.get_java_vm_pointer().cast(), std::ptr::null_mut());
                }
                // Keep FFmpeg loaded for the life of the process.
                std::mem::forget(lib);
            }
            Err(e) => log::warn!("libavcodec: {e}"),
        }
    });
}

/// Run `f` with a JNI environment for this thread and the Context.
fn with_env<T>(f: impl FnOnce(&mut JNIEnv, &JObject) -> jni::errors::Result<T>) -> Option<T> {
    let guard = JAVA.read().unwrap();
    let (vm, ctx) = guard.as_ref()?;
    let mut env = vm.attach_current_thread().ok()?;
    let r = f(&mut env, ctx.as_obj());
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_describe();
        let _ = env.exception_clear();
    }
    r.ok()
}

/// Call a static method of the Bridge (loaded with the app's class loader: native threads only see
/// the system's). Its first argument is always the Context.
fn bridge<'a>(
    env: &mut JNIEnv<'a>,
    activity: &JObject,
    name: &str,
    sig: &str,
    args: &[JValue],
) -> jni::errors::Result<jni::objects::JValueOwned<'a>> {
    let loader = env
        .call_method(activity, "getClassLoader", "()Ljava/lang/ClassLoader;", &[])?
        .l()?;
    let class_name = env.new_string(BRIDGE)?;
    let class = env
        .call_method(
            &loader,
            "loadClass",
            "(Ljava/lang/String;)Ljava/lang/Class;",
            &[JValue::Object(&class_name)],
        )?
        .l()?;
    let mut all = vec![JValue::Object(activity)];
    all.extend_from_slice(args);
    env.call_static_method(jni::objects::JClass::from(class), name, sig, &all)
}

fn call_void(name: &str, sig: &str, strings: &[&str], extra: &[bool]) {
    with_env(|env, act| {
        let js: Vec<JObject> = strings
            .iter()
            .map(|s| env.new_string(s).map(JObject::from))
            .collect::<Result<_, _>>()?;
        let mut args: Vec<JValue> = js.iter().map(JValue::Object).collect();
        args.extend(extra.iter().map(|b| JValue::Bool(*b as u8)));
        bridge(env, act, name, sig, &args).map(|_| ())
    });
}

fn call_bool(name: &str) -> bool {
    with_env(|env, act| bridge(env, act, name, "(Landroid/content/Context;)Z", &[])?.z()).unwrap_or(false)
}

fn call_string(name: &str) -> Option<String> {
    with_env(|env, act| {
        let o = bridge(env, act, name, "(Landroid/content/Context;)Ljava/lang/String;", &[])?.l()?;
        let s: String = env.get_string(&o.into())?.into();
        Ok(s)
    })
}

pub struct AndroidPlatform {
    files: PathBuf,
    cache: PathBuf,
    native_dir: PathBuf,
    version: String,
}

impl AndroidPlatform {
    /// From the Context set with [set_java].
    fn new() -> Self {
        let files = call_string("filesDir")
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("/data/local/tmp/kinostash"));
        let cache = call_string("cacheDir")
            .map(PathBuf::from)
            .unwrap_or_else(|| files.join("../cache"));
        let native_dir = call_string("nativeLibraryDir").map(PathBuf::from).unwrap_or_default();
        let version = call_string("appVersion").unwrap_or_else(|| env!("CARGO_PKG_VERSION").into());
        let _ = std::fs::create_dir_all(&files);
        let _ = std::fs::create_dir_all(&cache);
        Self {
            files,
            cache,
            native_dir,
            version,
        }
    }
}

const STRING: &str = "Ljava/lang/String;";

impl Platform for AndroidPlatform {
    fn files_dir(&self) -> PathBuf {
        self.files.clone()
    }
    fn cache_dir(&self) -> PathBuf {
        self.cache.clone()
    }
    fn app_version(&self) -> String {
        self.version.clone()
    }
    fn toast(&self, message: &str, long: bool) {
        call_void(
            "toast",
            &format!("(Landroid/content/Context;{STRING}Z)V"),
            &[message],
            &[long],
        );
    }
    fn open_url(&self, url: &str) {
        call_void("openUrl", &format!("(Landroid/content/Context;{STRING})V"), &[url], &[]);
    }
    fn share_text(&self, title: &str, text: &str) {
        call_void(
            "shareText",
            &format!("(Landroid/content/Context;{STRING}{STRING})V"),
            &[title, text],
            &[],
        );
    }
    fn is_online(&self) -> bool {
        call_bool("isOnline")
    }
    fn is_unmetered(&self) -> bool {
        call_bool("isUnmetered")
    }
    fn downloads_dir(&self) -> PathBuf {
        let d = call_string("downloadsDir")
            .map(PathBuf::from)
            .unwrap_or_else(|| self.files.join("Movies"));
        let _ = std::fs::create_dir_all(&d);
        d
    }
    fn start_downloads(&self) {
        crate::ui::start_downloads();
        call_void("startDownloadService", "(Landroid/content/Context;)V", &[], &[]);
    }
    fn node_launcher(&self) -> Arc<dyn NodeLauncher> {
        Arc::new(AndroidNodeLauncher {
            native_dir: self.native_dir.clone(),
            files: self.files.clone(),
            cache: self.cache.clone(),
        })
    }
    fn keep_awake(&self, on: bool) {
        call_void("keepScreenOn", "(Landroid/content/Context;Z)V", &[], &[on]);
    }
    fn device_name(&self) -> String {
        call_string("deviceName").unwrap_or_else(|| "Android".into())
    }
    fn open_in_player(&self, p: &kinostash_core::player::external::ExternalPlay) -> bool {
        with_env(|env, act| {
            let url = env.new_string(&p.url)?;
            let title = env.new_string(&p.title)?;
            let package = env.new_string(p.package.as_deref().unwrap_or(""))?;
            let name = env.new_string(&p.player_name)?;
            bridge(
                env,
                act,
                "openInPlayer",
                &format!("(Landroid/content/Context;{STRING}{STRING}J{STRING}ZZ{STRING})Z"),
                &[
                    JValue::Object(&url),
                    JValue::Object(&title),
                    JValue::Long(p.position_ms),
                    JValue::Object(&package),
                    JValue::Bool(p.chooser as u8),
                    JValue::Bool(p.uses_server as u8),
                    JValue::Object(&name),
                ],
            )?
            .z()
        })
        .unwrap_or(false)
    }
    /// Not the cache folder: Android may empty it, and the update should stay until it's installed.
    fn updates_dir(&self) -> PathBuf {
        self.files
            .parent()
            .map(|d| d.join("no_backup/updates"))
            .unwrap_or_else(|| self.files.join("updates"))
    }
    fn update_installer(&self) -> Option<Arc<dyn kinostash_core::updates::Installer>> {
        Some(Arc::new(AndroidInstaller))
    }
}

/// Updates: the APK for this device's CPU (else the universal one), checked to be this app signed
/// with the same key, installed with the system's package installer.
struct AndroidInstaller;

fn call_with_path(name: &str, path: &std::path::Path) -> Option<String> {
    with_env(|env, act| {
        let p = env.new_string(path.to_string_lossy())?;
        let o = bridge(
            env,
            act,
            name,
            &format!("(Landroid/content/Context;{STRING}){STRING}"),
            &[JValue::Object(&p)],
        )?
        .l()?;
        let s: String = env.get_string(&o.into())?.into();
        Ok(s)
    })
}

impl kinostash_core::updates::Installer for AndroidInstaller {
    fn asset_names(&self, version: &str) -> Vec<String> {
        let abis = call_string("abis").unwrap_or_default();
        let abis: Vec<&str> = abis.split(',').filter(|a| !a.is_empty()).collect();
        kinostash_core::updates::android_asset_names(version, &abis)
    }
    fn verify(&self, file: &std::path::Path) -> anyhow::Result<()> {
        match call_with_path("verifyApk", file) {
            Some(e) if e.is_empty() => Ok(()),
            Some(e) => anyhow::bail!(e),
            None => anyhow::bail!("Couldn't check the update"),
        }
    }
    fn install(&self, file: &std::path::Path, _relaunch: bool) -> anyhow::Result<()> {
        match call_with_path("installApk", file) {
            Some(e) if e.is_empty() => Ok(()),
            Some(e) => anyhow::bail!(e),
            None => anyhow::bail!("Couldn't start the installer"),
        }
    }
}

/// Node is nodejs-mobile's `libnode.so`, started by the tiny `libstremionode.so` launcher, both in
/// the app's native library folder (as in the Kotlin app).
struct AndroidNodeLauncher {
    native_dir: PathBuf,
    files: PathBuf,
    cache: PathBuf,
}

impl NodeLauncher for AndroidNodeLauncher {
    fn node_command(&self) -> anyhow::Result<Vec<String>> {
        let exe = self.native_dir.join("libstremionode.so");
        anyhow::ensure!(exe.exists(), "Node launcher missing");
        anyhow::ensure!(
            self.native_dir.join("libnode.so").exists(),
            "Node runtime missing for this CPU"
        );
        Ok(vec![exe.to_string_lossy().to_string()])
    }
    fn environment(&self, env: &mut Vec<(String, String)>) {
        let tmp = self.cache.join("stremio-server-tmp");
        let _ = std::fs::create_dir_all(&tmp);
        let tmp = tmp.to_string_lossy().to_string();
        env.push(("LD_LIBRARY_PATH".into(), self.native_dir.to_string_lossy().to_string()));
        env.push(("HOME".into(), self.files.to_string_lossy().to_string()));
        env.push(("TMPDIR".into(), tmp.clone()));
        env.push(("TMP".into(), tmp));
    }
    fn kill_stale(&self, pid: u32) {
        if kinostash_core::server::node::proc_cmdline(pid).is_some_and(|c| c.contains("libstremionode")) {
            kinostash_core::server::node::kill_pid(pid);
        }
    }
    fn log(&self, line: &str) {
        log::info!(target: "StremioServer", "{line}");
    }
}

/// The download service's notification: what's downloading.
pub fn downloads_active(active: &[kinostash_core::downloads::DownloadItem]) {
    let (done, total) = active
        .iter()
        .fold((0i64, 0i64), |(a, b), d| (a + d.bytes_done, b + d.bytes_total.max(0)));
    let pct = if total > 0 { (done * 100 / total) as i32 } else { -1 };
    let text = match active {
        [one] => one.title.clone(),
        _ => format!("{} downloads", active.len()),
    };
    with_env(|env, act| {
        let t = env.new_string(&text)?;
        bridge(
            env,
            act,
            "downloadProgress",
            &format!("(Landroid/content/Context;{STRING}I)V"),
            &[JValue::Object(&t), JValue::Int(pct)],
        )
        .map(|_| ())
    });
}

/// The video surface (a global reference kept while mpv may use it) and the mpv drawing into it.
static SURFACE: std::sync::Mutex<Option<GlobalRef>> = std::sync::Mutex::new(None);
static SURFACE_MPV: std::sync::Mutex<Option<Arc<kinostash_core::player::mpv::Mpv>>> = std::sync::Mutex::new(None);

/// The video surface as mpv's `wid` (a JNI global reference), if it exists now.
pub fn video_surface_wid() -> Option<i64> {
    let global = with_env(|env, act| {
        let o = bridge(
            env,
            act,
            "videoSurface",
            "(Landroid/content/Context;)Landroid/view/Surface;",
            &[],
        )?
        .l()?;
        if o.is_null() {
            return Err(jni::errors::Error::NullPtr("no surface"));
        }
        env.new_global_ref(o)
    })?;
    let wid = global.as_obj().as_raw() as i64;
    *SURFACE.lock().unwrap() = Some(global);
    Some(wid)
}

/// mpv drawing into the video surface (None when it stops).
pub fn set_surface_mpv(mpv: Option<Arc<kinostash_core::player::mpv::Mpv>>) {
    *SURFACE_MPV.lock().unwrap() = mpv;
}

/// The video surface is going away (app in the background): mpv lets go of it first.
#[no_mangle]
pub extern "system" fn Java_app_kinostash_rust_Native_videoSurfaceGone(_env: JNIEnv, _class: JClass) {
    if let Some(mpv) = SURFACE_MPV.lock().unwrap().take() {
        let _ = mpv.set_property("vo", "null");
        let _ = mpv.set_flag("pause", true);
        // The player closes on the UI thread (mpv no longer touches the surface).
        crate::ui::on_ui(|app| app.close_player());
    }
    SURFACE.lock().unwrap().take();
}

/// The video surface was resized (rotation): mpv draws at the new size.
#[no_mangle]
pub extern "system" fn Java_app_kinostash_rust_Native_videoSurfaceChanged(
    _env: JNIEnv,
    _class: JClass,
    width: jni::sys::jint,
    height: jni::sys::jint,
) {
    if let Some(mpv) = SURFACE_MPV.lock().unwrap().as_ref() {
        let _ = mpv.set_property("android-surface-size", &format!("{width}x{height}"));
    }
}

/// Playing: landscape and full screen; off: back to normal (and the system's brightness).
pub fn player_mode(on: bool) {
    call_void("playerMode", "(Landroid/content/Context;Z)V", &[], &[on]);
}

/// The window's screen brightness, 0..1 (below 0: the system's).
pub fn set_brightness(v: f32) {
    with_env(|env, act| {
        bridge(
            env,
            act,
            "setBrightness",
            "(Landroid/content/Context;F)V",
            &[JValue::Float(v)],
        )
        .map(|_| ())
    });
}

/// The screen brightness now, 0..1.
pub fn brightness() -> f32 {
    with_env(|env, act| bridge(env, act, "brightness", "(Landroid/content/Context;)F", &[])?.f()).unwrap_or(0.5)
}

/// A link the app was opened with (e.g. stremio://…/manifest.json), once.
pub fn take_link() -> Option<String> {
    call_string("takeLink").filter(|s| !s.is_empty())
}

/// Back on the first screen: leave the app (it keeps running, like other Android apps).
pub fn move_to_back() {
    call_void("moveToBack", "(Landroid/content/Context;)V", &[], &[]);
}

/// Nothing left to download: the service stops.
pub fn downloads_idle() {
    call_void("stopDownloadService", "(Landroid/content/Context;)V", &[], &[]);
}

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();

fn runtime() -> &'static tokio::runtime::Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("tokio runtime")
    })
}

/// The core for this process (made once: by the activity or by a background job).
fn core() -> Arc<kinostash_core::core::Core> {
    if let Some(c) = kinostash_core::core::try_core() {
        return c.clone();
    }
    let platform = AndroidPlatform::new();
    crate::crash::install(&platform.files, &platform.version, &platform.device_name());
    // The Kotlin app's settings (SharedPreferences) become prefs files, once.
    if let Some(data) = platform.files.parent() {
        let done = kinostash_core::migrate::migrate_shared_prefs(&data.join("shared_prefs"), &platform.files);
        if !done.is_empty() {
            log::info!("migrated settings: {done:?}");
        }
    }
    // libmpv ships in the APK's native libraries.
    kinostash_core::player::mpv::set_search_dirs(vec![platform.native_dir.clone()]);
    kinostash_core::core::Core::init(Arc::new(platform), runtime().handle().clone()).clone()
}

fn init_logging() {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("Kinostash"),
    );
}

/// The periodic background job (`Native.backgroundCheck`): new episodes and app updates while the
/// app is closed. Returns the notifications to show, as a JSON array.
#[no_mangle]
pub extern "system" fn Java_app_kinostash_rust_Native_backgroundCheck(
    env: JNIEnv,
    _class: JClass,
    context: JObject,
) -> jstring {
    init_logging();
    if JAVA.read().unwrap().is_none() {
        if let (Ok(vm), Ok(ctx)) = (env.get_java_vm(), env.new_global_ref(&context)) {
            set_java(vm, ctx);
        }
    }
    let core = core();
    let notices = runtime().block_on(kinostash_core::background::check(&core));
    let json = serde_json::Value::Array(notices.iter().map(|n| n.to_json()).collect()).to_string();
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Started by the NativeActivity on its own thread; returns when the activity is destroyed.
#[no_mangle]
fn android_main(app: AndroidApp) {
    init_logging();
    // The activity is the Bridge's Context from now on.
    {
        let ctx = ndk_context::android_context();
        let vm = unsafe { jni::JavaVM::from_raw(ctx.vm().cast()) };
        if let Ok(vm) = vm {
            let activity = unsafe { JObject::from_raw(ctx.context().cast()) };
            let global = vm.attach_current_thread().and_then(|env| env.new_global_ref(&activity));
            if let Ok(global) = global {
                set_java(vm, global);
            }
        }
    }
    if let Err(e) = slint::android::init(app) {
        log::error!("slint: {e}");
        return;
    }
    if let Err(e) = crate::ui::run(core()) {
        log::error!("ui: {e:#}");
    }
}
