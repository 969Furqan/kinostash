//! "Garbage collection" for downloads: removes downloads you've finished watching, following the
//! options in Settings → Downloads → Auto-delete. Runs when the app starts and when you close the player.

use std::path::Path;

use super::{DownloadItem, DownloadStatus};
use crate::core::Core;
use crate::settings::AutoDeleteDelay;
use crate::util::now_ms;

/// Free-space level under which "only when storage is low" kicks in.
pub const LOW_STORAGE_BYTES: i64 = 5 * 1024 * 1024 * 1024;

fn watched_at(core: &Core, video_id: Option<&str>) -> Option<i64> {
    let v = video_id?;
    core.history
        .entries
        .with(|l| l.iter().find(|e| e.video_id == v && e.finished()).map(|e| e.updated_at))
}

/// Completed downloads that have been watched.
pub fn watched_downloads(core: &Core) -> Vec<DownloadItem> {
    core.downloads
        .store
        .items
        .get()
        .into_iter()
        .filter(|d| d.status == DownloadStatus::Completed && watched_at(core, d.video_id.as_deref()).is_some())
        .collect()
}

/// Free space where downloads are stored.
pub fn free_bytes(core: &Core) -> i64 {
    let dir = core.downloads.root_dir();
    let _ = std::fs::create_dir_all(&dir);
    available_space(&dir).unwrap_or(i64::MAX)
}

#[cfg(unix)]
pub fn available_space(dir: &Path) -> Option<i64> {
    use std::os::unix::ffi::OsStrExt;
    let c = std::ffi::CString::new(dir.as_os_str().as_bytes()).ok()?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(c.as_ptr(), &mut st) } != 0 {
        return None;
    }
    Some(st.f_bavail as i64 * st.f_frsize as i64)
}

#[cfg(windows)]
pub fn available_space(dir: &Path) -> Option<i64> {
    // `fsutil` needs admin rights; PowerShell's drive info doesn't.
    let drive = dir
        .components()
        .next()?
        .as_os_str()
        .to_string_lossy()
        .trim_end_matches(['\\', ':'])
        .to_string();
    let out = std::process::Command::new("powershell")
        .args(["-NoProfile", "-Command", &format!("(Get-PSDrive {drive}).Free")])
        .output()
        .ok()?;
    String::from_utf8_lossy(&out.stdout).trim().parse().ok()
}

pub fn size_of(d: &DownloadItem) -> i64 {
    d.file_path
        .as_ref()
        .and_then(|f| std::fs::metadata(f).ok())
        .map(|m| m.len() as i64)
        .unwrap_or(d.bytes_total)
}

/// Downloads the current settings say should go now. `exclude_video_id` protects what's playing.
pub fn due(core: &Core, exclude_video_id: Option<&str>) -> Vec<DownloadItem> {
    let s = &core.settings;
    let delay = s.auto_delete_delay();
    if delay == AutoDeleteDelay::Off {
        return Vec::new();
    }
    if s.auto_delete_only_when_low() && free_bytes(core) >= LOW_STORAGE_BYTES {
        return Vec::new();
    }
    let now = now_ms();
    watched_downloads(core)
        .into_iter()
        .filter(|d| {
            d.video_id.as_deref() != exclude_video_id
                && (s.auto_delete_movies() || d.meta_type.as_deref() != Some("movie"))
                && now - watched_at(core, d.video_id.as_deref()).unwrap_or(now) >= delay.ms()
        })
        .collect()
}

/// Delete `list` now; returns bytes freed.
pub fn delete(core: &Core, list: &[DownloadItem]) -> i64 {
    list.iter()
        .map(|d| {
            let size = size_of(d);
            core.downloads.delete(&d.id);
            size
        })
        .sum()
}

/// Delete what's due; shows a short message when anything was removed.
pub fn run(core: &Core, exclude_video_id: Option<&str>) {
    let list = due(core, exclude_video_id);
    if list.is_empty() {
        return;
    }
    let freed = delete(core, &list);
    let n = list.len();
    core.platform.toast(
        &format!(
            "Auto-deleted {n} watched download{} ({} freed)",
            if n == 1 { "" } else { "s" },
            super::format_bytes(freed)
        ),
        true,
    );
}
