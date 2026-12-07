//! The desktop [Platform] (Windows, Linux): the same folders as the Kotlin desktop app, so its data
//! carries over.

use std::path::PathBuf;
use std::sync::Arc;

use kinostash_core::server::NodeLauncher;
use kinostash_core::Platform;

pub struct DesktopPlatform {
    files: PathBuf,
    cache: PathBuf,
    home: PathBuf,
}

fn env_dir(var: &str) -> Option<PathBuf> {
    std::env::var_os(var).filter(|v| !v.is_empty()).map(PathBuf::from)
}

impl DesktopPlatform {
    pub fn new() -> Self {
        let home = env_dir(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).unwrap_or_else(|| PathBuf::from("."));
        let (files, cache) = if cfg!(windows) {
            (
                env_dir("APPDATA")
                    .unwrap_or_else(|| home.join("AppData/Roaming"))
                    .join("Kinostash"),
                env_dir("LOCALAPPDATA")
                    .unwrap_or_else(|| home.join("AppData/Local"))
                    .join("Kinostash/cache"),
            )
        } else {
            (
                env_dir("XDG_DATA_HOME")
                    .unwrap_or_else(|| home.join(".local/share"))
                    .join("kinostash"),
                env_dir("XDG_CACHE_HOME")
                    .unwrap_or_else(|| home.join(".cache"))
                    .join("kinostash"),
            )
        };
        let _ = std::fs::create_dir_all(&files);
        let _ = std::fs::create_dir_all(&cache);
        Self { files, cache, home }
    }

    /// Everything under one folder (tests, screenshots, `--data-dir`).
    pub fn at(root: PathBuf) -> Self {
        let p = Self {
            files: root.join("files"),
            cache: root.join("cache"),
            home: root.clone(),
        };
        let _ = std::fs::create_dir_all(&p.files);
        let _ = std::fs::create_dir_all(&p.cache);
        p
    }
}

impl Default for DesktopPlatform {
    fn default() -> Self {
        Self::new()
    }
}

impl Platform for DesktopPlatform {
    fn files_dir(&self) -> PathBuf {
        self.files.clone()
    }
    fn cache_dir(&self) -> PathBuf {
        self.cache.clone()
    }
    fn app_version(&self) -> String {
        env!("CARGO_PKG_VERSION").to_string()
    }
    fn toast(&self, message: &str, long: bool) {
        crate::ui::toast(message, long);
    }
    fn open_url(&self, url: &str) {
        let r = if cfg!(windows) {
            std::process::Command::new("cmd").args(["/c", "start", "", url]).spawn()
        } else if cfg!(target_os = "macos") {
            std::process::Command::new("open").arg(url).spawn()
        } else {
            std::process::Command::new("xdg-open").arg(url).spawn()
        };
        if let Err(e) = r {
            log::warn!("open {url}: {e}");
        }
    }
    fn share_text(&self, title: &str, text: &str) {
        // No share sheet on desktop: save it next to the app data.
        let name: String = title
            .chars()
            .map(|c| {
                if c.is_ascii_alphanumeric() {
                    c.to_ascii_lowercase()
                } else {
                    '-'
                }
            })
            .collect();
        let f = self.files.join(format!("{name}.txt"));
        match std::fs::write(&f, text) {
            Ok(()) => self.toast(&format!("Saved to {}", f.display()), true),
            Err(e) => self.toast(&format!("Couldn't save: {e}"), true),
        }
    }
    fn is_online(&self) -> bool {
        // A route to the internet exists (nothing is sent).
        std::net::UdpSocket::bind("0.0.0.0:0")
            .and_then(|s| s.connect("1.1.1.1:53"))
            .is_ok()
    }
    fn is_unmetered(&self) -> bool {
        true
    }
    fn downloads_dir(&self) -> PathBuf {
        let prefs = kinostash_core::PrefsStore::new(&self.files).get("desktop");
        let d = prefs
            .get_string("downloads_dir")
            .map(PathBuf::from)
            .unwrap_or_else(|| self.home.join("Videos").join("Kinostash"));
        let _ = std::fs::create_dir_all(&d);
        d
    }
    fn start_downloads(&self) {
        crate::ui::start_downloads();
    }
    fn node_launcher(&self) -> Arc<dyn NodeLauncher> {
        Arc::new(kinostash_core::server::node::DesktopNodeLauncher {
            files_dir: self.files.clone(),
        })
    }
    fn keep_awake(&self, on: bool) {
        crate::keep_awake::set(on);
    }
    fn device_name(&self) -> String {
        if cfg!(windows) {
            "Windows"
        } else if cfg!(target_os = "macos") {
            "macOS"
        } else {
            "Linux"
        }
        .to_string()
    }
}
