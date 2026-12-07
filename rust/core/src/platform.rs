//! What the shared code needs from the operating system. Implemented once per app (Android, desktop).

use std::path::PathBuf;
use std::sync::Arc;

use crate::server::NodeLauncher;

pub trait Platform: Send + Sync + 'static {
    /// Private app data (library, history, settings…).
    fn files_dir(&self) -> PathBuf;
    /// Disposable cache (subtitles, images…).
    fn cache_dir(&self) -> PathBuf;
    fn app_version(&self) -> String;
    /// A short message to the user.
    fn toast(&self, message: &str, long: bool);
    fn open_url(&self, url: &str);
    /// Share or save some text (e.g. a log).
    fn share_text(&self, title: &str, text: &str);
    fn is_online(&self) -> bool;
    /// Wi-Fi/Ethernet (not metered mobile data).
    fn is_unmetered(&self) -> bool;
    /// Where downloaded videos are stored.
    fn downloads_dir(&self) -> PathBuf;
    /// Make sure the background downloader is running (a foreground service on Android).
    fn start_downloads(&self);
    /// How this platform starts Node for Stremio's streaming server.
    fn node_launcher(&self) -> Arc<dyn NodeLauncher>;
    /// Hand a video to another player app (desktop: VLC). True if it opened.
    fn open_in_player(&self, p: &crate::player::external::ExternalPlay) -> bool {
        crate::player::external::open_on_desktop(self, p)
    }
    /// How app updates are installed (None: the desktop installer, the MSI).
    fn update_installer(&self) -> Option<Arc<dyn crate::updates::Installer>> {
        None
    }
    /// Where a downloaded app update waits until it's installed.
    fn updates_dir(&self) -> PathBuf {
        self.cache_dir().join("updates")
    }
    /// Keep the screen on (and the computer awake) while a video plays.
    fn keep_awake(&self, _on: bool) {}
    /// Shown to other group members ("Windows", "Android 15"…).
    fn device_name(&self) -> String {
        std::env::consts::OS.to_string()
    }
}

/// A platform for tests and tools: everything lives under one folder, messages go to the log.
pub struct TestPlatform {
    pub root: PathBuf,
}

impl TestPlatform {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        let root = root.into();
        let _ = std::fs::create_dir_all(&root);
        Self { root }
    }
}

impl Platform for TestPlatform {
    fn files_dir(&self) -> PathBuf {
        self.root.join("files")
    }
    fn cache_dir(&self) -> PathBuf {
        self.root.join("cache")
    }
    fn app_version(&self) -> String {
        // Test builds are labelled (e.g. 0.17.1-test.12) so the release replaces them.
        option_env!("KINOSTASH_VERSION")
            .unwrap_or(env!("CARGO_PKG_VERSION"))
            .to_string()
    }
    fn toast(&self, message: &str, _long: bool) {
        log::info!("toast: {message}");
    }
    fn open_url(&self, url: &str) {
        log::info!("open url: {url}");
    }
    fn share_text(&self, title: &str, _text: &str) {
        log::info!("share: {title}");
    }
    fn is_online(&self) -> bool {
        true
    }
    fn is_unmetered(&self) -> bool {
        true
    }
    fn downloads_dir(&self) -> PathBuf {
        self.root.join("downloads")
    }
    fn start_downloads(&self) {}
    fn node_launcher(&self) -> Arc<dyn NodeLauncher> {
        Arc::new(crate::server::node::DesktopNodeLauncher {
            files_dir: self.files_dir(),
        })
    }
}
