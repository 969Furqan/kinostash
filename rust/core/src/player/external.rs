//! Playing in another player app (VLC, MX Player, mpv, Just Player… or "ask every time").

use std::path::{Path, PathBuf};
use std::sync::Arc;

use super::session::resolve_url;
use super::PlayRequest;
use crate::core::Core;
use crate::settings::PlayerChoice;

/// What to hand to another player. On Android this becomes an ACTION_VIEW intent.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ExternalPlay {
    /// A local path or an http(s) URL.
    pub url: String,
    pub title: String,
    pub position_ms: i64,
    /// Open in this app (Android package name); None: the system's choice.
    pub package: Option<String>,
    /// Show the system's app chooser.
    pub chooser: bool,
    /// The player streams from Kinostash's streaming server, which must keep running meanwhile.
    pub uses_server: bool,
    /// Shown when the chosen player isn't installed.
    pub player_name: String,
}

impl ExternalPlay {
    pub fn new(choice: PlayerChoice, url: String, title: &str, position_ms: i64) -> Self {
        let uses_server = url.starts_with(crate::server::urls::BASE_URL);
        Self {
            url,
            title: title.to_string(),
            position_ms,
            package: choice.package_name().map(str::to_string),
            chooser: matches!(choice, PlayerChoice::Ask | PlayerChoice::BuiltIn),
            uses_server,
            player_name: choice.label().to_string(),
        }
    }

    pub fn is_local_file(&self) -> bool {
        !self.url.starts_with("http://") && !self.url.starts_with("https://")
    }
}

/// VLC installed on this computer.
pub fn find_vlc() -> Option<PathBuf> {
    let candidates: Vec<PathBuf> = if cfg!(windows) {
        ["ProgramFiles", "ProgramFiles(x86)"]
            .iter()
            .filter_map(std::env::var_os)
            .map(|d| Path::new(&d).join("VideoLAN").join("VLC").join("vlc.exe"))
            .collect()
    } else if cfg!(target_os = "macos") {
        vec!["/Applications/VLC.app/Contents/MacOS/VLC".into()]
    } else {
        [
            "/usr/bin/vlc",
            "/snap/bin/vlc",
            "/usr/local/bin/vlc",
            "/var/lib/flatpak/exports/bin/org.videolan.VLC",
        ]
        .iter()
        .map(PathBuf::from)
        .collect()
    };
    candidates.into_iter().find(|p| p.exists())
}

/// Desktop: open in VLC, or explain how to get it.
pub fn open_on_desktop<P: crate::platform::Platform + ?Sized>(platform: &P, p: &ExternalPlay) -> bool {
    match find_vlc() {
        Some(vlc) => {
            let ok = std::process::Command::new(vlc)
                .arg(format!("--start-time={}", p.position_ms / 1000))
                .arg(format!("--meta-title={}", p.title))
                .arg(&p.url)
                .spawn()
                .is_ok();
            if !ok {
                platform.toast("Couldn't start VLC", true);
            }
            ok
        }
        None => {
            platform.toast(
                "No video player found. Install VLC (videolan.org) to play videos.",
                true,
            );
            platform.open_url("https://www.videolan.org/vlc/");
            false
        }
    }
}

/// Resolve what to play (starting the streaming server for torrents) and hand it to the player
/// chosen in the settings, through the platform.
pub async fn open_externally(core: &Arc<Core>, req: &PlayRequest, position_ms: i64) -> Option<ExternalPlay> {
    let url = match resolve_url(core, req).await {
        Ok(Some(u)) => u,
        Ok(None) => return None,
        Err(e) => {
            core.platform.toast(&format!("Streaming server failed: {e}"), true);
            return None;
        }
    };
    let p = ExternalPlay::new(core.settings.player(), url, &req.title, position_ms);
    core.platform.open_in_player(&p).then_some(p)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn requests() {
        let p = ExternalPlay::new(
            PlayerChoice::Vlc,
            "http://127.0.0.1:11470/abc/0?tr=x".into(),
            "Movie",
            65_000,
        );
        assert_eq!(p.package.as_deref(), Some("org.videolan.vlc"));
        assert!(!p.chooser && p.uses_server && !p.is_local_file());
        assert_eq!(p.player_name, "VLC");
        let a = ExternalPlay::new(PlayerChoice::Ask, "/data/x.mkv".into(), "Movie", 0);
        assert!(a.chooser && a.package.is_none() && a.is_local_file() && !a.uses_server);
    }
}
