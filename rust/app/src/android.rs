//! Android: the entry point (`android_main`, started by the app's NativeActivity) and the
//! [Platform] for it. What needs Java (toasts, intents, the download service, keeping the screen
//! on) goes through the small `app.kinostash.rust.Bridge` class in the Android project.

use std::path::PathBuf;
use std::sync::{Arc, OnceLock};

use jni::objects::{JObject, JValue};
use jni::JNIEnv;
use kinostash_core::server::NodeLauncher;
use kinostash_core::Platform;
use slint::android::AndroidApp;

const BRIDGE: &str = "app.kinostash.rust.Bridge";

/// Run `f` with a JNI environment for this thread and the activity (as a Context).
fn with_env<T>(f: impl FnOnce(&mut JNIEnv, &JObject) -> jni::errors::Result<T>) -> Option<T> {
    let ctx = ndk_context::android_context();
    let vm = unsafe { jni::JavaVM::from_raw(ctx.vm().cast()) }.ok()?;
    let mut env = vm.attach_current_thread().ok()?;
    let activity = unsafe { JObject::from_raw(ctx.context().cast()) };
    let r = f(&mut env, &activity);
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
    fn new(app: &AndroidApp) -> Self {
        let files = app
            .internal_data_path()
            .or_else(|| call_string("filesDir").map(PathBuf::from))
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

/// Back on the first screen: leave the app (it keeps running, like other Android apps).
pub fn move_to_back() {
    call_void("moveToBack", "(Landroid/content/Context;)V", &[], &[]);
}

/// Nothing left to download: the service stops.
pub fn downloads_idle() {
    call_void("stopDownloadService", "(Landroid/content/Context;)V", &[], &[]);
}

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();

/// Started by the NativeActivity on its own thread; returns when the activity is destroyed.
#[no_mangle]
fn android_main(app: AndroidApp) {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("Kinostash"),
    );
    if let Err(e) = slint::android::init(app.clone()) {
        log::error!("slint: {e}");
        return;
    }
    let platform = AndroidPlatform::new(&app);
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
    let rt = RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("tokio runtime")
    });
    let core = kinostash_core::core::Core::init(Arc::new(platform), rt.handle().clone()).clone();
    if let Err(e) = crate::ui::run(core) {
        log::error!("ui: {e:#}");
    }
}
