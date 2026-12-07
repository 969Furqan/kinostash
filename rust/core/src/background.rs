//! Checks that run while the app is closed (Android: a periodic background job): episodes of
//! library series that came out since the last check, and a new app version.

use serde_json::{json, Value};

use crate::core::Core;
use crate::upcoming::EpisodeRelease;
use crate::util::now_ms;

/// One notification for the platform to show.
#[derive(Clone, Debug, PartialEq)]
pub struct Notice {
    /// Same id: the notification replaces the earlier one.
    pub id: i32,
    /// "new_episodes" or "updates".
    pub channel: &'static str,
    pub title: String,
    pub text: String,
}

impl Notice {
    pub fn to_json(&self) -> Value {
        json!({"id": self.id, "channel": self.channel, "title": self.title, "text": self.text})
    }
}

fn stable_id(s: &str) -> i32 {
    // FNV-1a, folded to a positive i32 (Kotlin used String.hashCode; any stable value will do).
    let mut h: u32 = 0x811c9dc5;
    for b in s.bytes() {
        h ^= b as u32;
        h = h.wrapping_mul(0x01000193);
    }
    (h & 0x7fff_ffff) as i32
}

/// Releases in `(since, now]`, one notice per series ("New episode: Show" — "S1E2 Title, …").
pub fn episode_notices(releases: &[EpisodeRelease], since: i64, now: i64) -> Vec<Notice> {
    let mut by_show: Vec<(String, Vec<&EpisodeRelease>)> = Vec::new();
    for r in releases
        .iter()
        .filter(|r| r.released_at > since && r.released_at <= now)
    {
        match by_show.iter_mut().find(|(id, _)| *id == r.meta_id) {
            Some((_, list)) => list.push(r),
            None => by_show.push((r.meta_id.clone(), vec![r])),
        }
    }
    by_show
        .into_iter()
        .map(|(id, eps)| Notice {
            id: stable_id(&id),
            channel: "new_episodes",
            title: format!("New episode: {}", eps[0].show_name),
            text: eps
                .iter()
                .map(|e| {
                    [e.code(), e.title.clone()]
                        .into_iter()
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                        .join(" ")
                })
                .collect::<Vec<_>>()
                .join(", "),
        })
        .collect()
}

/// Run the checks (following the settings) and say what to notify about.
pub async fn check(core: &Core) -> Vec<Notice> {
    let mut out = Vec::new();
    if core.settings.episode_notifications() {
        let prefs = core.prefs.get("episode_notifier");
        let now = now_ms();
        let since = prefs.get_long("last_check", now - 24 * 3600 * 1000);
        core.upcoming.refresh(true).await;
        prefs.set_long("last_check", now);
        out.extend(episode_notices(&core.upcoming.releases.get(), since, now));
    }
    if core.settings.notify_updates() {
        if let Some(rel) = core.updates.check_if_due(&core.settings).await {
            if core.updates.should_notify(&rel) {
                out.push(Notice {
                    id: 9001,
                    channel: "updates",
                    title: format!("Kinostash {} is available", rel.version),
                    text: "Open Settings → App updates to install it.".into(),
                });
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rel(meta: &str, show: &str, s: i64, e: i64, title: &str, at: i64) -> EpisodeRelease {
        EpisodeRelease {
            meta_id: meta.into(),
            show_name: show.into(),
            poster: None,
            video_id: format!("{meta}:{s}:{e}"),
            season: Some(s),
            episode: Some(e),
            title: title.into(),
            released_at: at,
        }
    }

    #[test]
    fn one_notice_per_show_for_new_releases() {
        let list = vec![
            rel("tt1", "Show", 1, 1, "Pilot", 50),
            rel("tt1", "Show", 1, 2, "Two", 150),
            rel("tt1", "Show", 1, 3, "", 160),
            rel("tt2", "Other", 2, 5, "Five", 170),
            rel("tt2", "Other", 2, 6, "Later", 999),
        ];
        let n = episode_notices(&list, 100, 200);
        assert_eq!(n.len(), 2);
        assert_eq!(n[0].title, "New episode: Show");
        assert_eq!(n[0].text, "S1E2 Two, S1E3");
        assert_eq!(n[1].text, "S2E5 Five");
        assert_eq!(n[0].id, stable_id("tt1"));
        assert!(n[0].id >= 0);
    }
}
