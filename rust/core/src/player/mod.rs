//! Playback requests and what the player needs from the core (the player itself is per platform).

pub mod external;
pub mod mpv;
pub mod session;
pub mod subtitles;

use crate::downloads::store::DownloadItem;
use crate::groups::party::{JoinTarget, PartyMedia, PartyRef};
use crate::models::StreamItem;

pub use crate::lang::display_name as language_display_name;

/// What to play, plus what to remember it as in watch history.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct PlayRequest {
    pub stream: Option<StreamItem>,
    pub title: String,
    pub meta_type: String,
    pub meta_id: String,
    pub video_id: String,
    pub meta_name: String,
    pub poster: Option<String>,
    pub label: Option<String>,
    /// A downloaded file to play instead of the stream.
    pub file_path: Option<String>,
    pub download_id: Option<String>,
    /// Set when this is part of a group watch party.
    pub party: Option<PartyRef>,
}

/// Opens the player (a screen in the app, or an external player).
pub trait PlayerLauncher: Send + Sync {
    fn play(&self, req: PlayRequest);
    fn play_download(&self, d: &DownloadItem);
}

impl PlayRequest {
    /// What a watch party started from this request shows.
    pub fn party_media(&self) -> PartyMedia {
        PartyMedia {
            title: self.title.clone(),
            meta_type: self.meta_type.clone(),
            meta_id: self.meta_id.clone(),
            video_id: self.video_id.clone(),
            meta_name: self.meta_name.clone(),
            poster: self.poster.clone(),
            label: self.label.clone(),
            stream: self.stream.clone(),
        }
    }

    /// Joining a group's party: the local copy when there is one, else the host's stream.
    pub fn from_party(t: JoinTarget) -> Self {
        let (file_path, download_id) = t.local.map_or((None, None), |(f, id)| (Some(f), Some(id)));
        Self {
            stream: t.media.stream,
            title: t.media.title,
            meta_type: t.media.meta_type,
            meta_id: t.media.meta_id,
            video_id: t.media.video_id,
            meta_name: t.media.meta_name,
            poster: t.media.poster,
            label: t.media.label,
            file_path,
            download_id,
            party: Some(t.party_ref),
        }
    }
}

/// A seekable 10 s test video made with ffmpeg (None when ffmpeg isn't installed).
#[cfg(test)]
pub(crate) fn test_video(dir: &std::path::Path) -> Option<std::path::PathBuf> {
    let video = dir.join("v.mkv");
    let ok = std::process::Command::new("ffmpeg")
        .args([
            "-v",
            "quiet",
            "-y",
            "-f",
            "lavfi",
            "-i",
            "testsrc=duration=10:size=160x120:rate=10",
            "-c:v",
            "mpeg4",
        ])
        .arg(&video)
        .status()
        .is_ok_and(|s| s.success());
    ok.then_some(video)
}
