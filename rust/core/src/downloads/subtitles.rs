//! Subtitles saved next to a download, so they work offline. Files live in the download's own
//! folder (`subs/<lang>.<n>.srt|vtt`) and are deleted with it.

use std::collections::HashSet;
use std::path::PathBuf;
use std::time::Duration;

use futures::future::join_all;

use super::DownloadItem;
use crate::core::Core;
use crate::lang::same_language;
use crate::models::SubtitleItem;

/// How many subtitles to keep per download (different releases are often timed differently).
const PER_DOWNLOAD: usize = 2;

fn dir(core: &Core, id: &str) -> PathBuf {
    core.downloads.item_dir(id).join("subs")
}

/// `file://` URL of a local path.
pub fn file_url(p: &std::path::Path) -> String {
    let s = p.to_string_lossy().replace('\\', "/");
    let s = if s.starts_with('/') { s } else { format!("/{s}") };
    format!(
        "file://{}",
        s.split('/')
            .map(|seg| urlencoding::encode(seg).into_owned())
            .collect::<Vec<_>>()
            .join("/")
    )
}

/// Saved subtitles for a download, ready for the player (file:// URLs).
pub fn saved(core: &Core, id: &str) -> Vec<SubtitleItem> {
    let Ok(rd) = std::fs::read_dir(dir(core, id)) else {
        return Vec::new();
    };
    let mut files: Vec<PathBuf> = rd
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "srt" || e == "vtt"))
        .collect();
    files.sort();
    files
        .iter()
        .map(|f| {
            let name = f.file_name().unwrap_or_default().to_string_lossy().to_string();
            SubtitleItem {
                id: format!("offline:{name}"),
                url: file_url(f),
                lang: name.split('.').next().unwrap_or("").to_string(),
            }
        })
        .collect()
}

pub fn has_saved(core: &Core, id: &str, lang: &str) -> bool {
    saved(core, id).iter().any(|s| same_language(&s.lang, lang))
}

/// Fetch and save the default-language subtitles for `item`. Safe to call repeatedly: does
/// nothing when they're already saved or no default language is set. Returns how many were saved.
pub async fn fetch(core: &Core, item: &DownloadItem) -> usize {
    let lang = core.settings.subtitle_language();
    let (Some(t), Some(video_id)) = (&item.meta_type, &item.video_id) else {
        return 0;
    };
    if lang.trim().is_empty() || has_saved(core, &item.id, &lang) {
        return 0;
    }
    let list = tokio::time::timeout(Duration::from_secs(15), core.addons.subtitles(t, video_id))
        .await
        .unwrap_or_default();
    let mut seen = HashSet::new();
    let picks: Vec<SubtitleItem> = list
        .into_iter()
        .filter(|s| same_language(&s.lang, &lang))
        .filter(|s| seen.insert(s.url.clone()))
        .take(PER_DOWNLOAD)
        .collect();
    if picks.is_empty() {
        return 0;
    }
    let out = dir(core, &item.id);
    let _ = std::fs::create_dir_all(&out);
    join_all(picks.iter().enumerate().map(|(i, sub)| {
        let (out, lang) = (&out, &lang);
        async move {
            let Ok(bytes) = crate::http::get_bytes(&sub.url).await else {
                return false;
            };
            let text = String::from_utf8_lossy(&bytes);
            if !text.contains("-->") {
                return false; // not a usable SRT/VTT
            }
            let ext = if text.trim_start_matches('\u{feff}').starts_with("WEBVTT") {
                "vtt"
            } else {
                "srt"
            };
            std::fs::write(out.join(format!("{lang}.{}.{ext}", i + 1)), &bytes).is_ok()
        }
    }))
    .await
    .into_iter()
    .filter(|ok| *ok)
    .count()
}
