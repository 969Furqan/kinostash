//! Choosing a stream: preferred quality, then the most peers.

use std::cmp::Ordering;

use crate::models::StreamItem;

/// Preferred video quality for "play best" and automatic downloads.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum QualityPref {
    /// The stream with the most peers, whatever its quality: starts fastest and rarely stalls.
    #[default]
    Best,
    /// Highest resolution first, then the most peers within it.
    Highest,
    Q2160,
    Q1080,
    Q720,
    Q480,
}

impl QualityPref {
    pub const ALL: [QualityPref; 6] = [
        Self::Best,
        Self::Highest,
        Self::Q2160,
        Self::Q1080,
        Self::Q720,
        Self::Q480,
    ];

    /// Name stored in settings (the Kotlin enum names).
    pub fn name(self) -> &'static str {
        match self {
            Self::Best => "BEST",
            Self::Highest => "HIGHEST",
            Self::Q2160 => "Q2160",
            Self::Q1080 => "Q1080",
            Self::Q720 => "Q720",
            Self::Q480 => "Q480",
        }
    }
    pub fn from_name(s: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|q| q.name() == s)
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::Best => "Most peers (fastest)",
            Self::Highest => "Highest quality",
            Self::Q2160 => "4K (2160p)",
            Self::Q1080 => "1080p",
            Self::Q720 => "720p",
            Self::Q480 => "480p",
        }
    }
    pub fn value(self) -> Option<&'static str> {
        match self {
            Self::Best => None,
            Self::Highest => Some("highest"),
            Self::Q2160 => Some("2160p"),
            Self::Q1080 => Some("1080p"),
            Self::Q720 => Some("720p"),
            Self::Q480 => Some("480p"),
        }
    }
}

const ORDER: [&str; 4] = ["2160p", "1080p", "720p", "480p"];

/// Qualities to try, best match first: the preferred one, then the next lower ones, then higher
/// ones (e.g. 1080p -> 720p -> 480p -> 2160p). "Highest quality" is simply highest first.
/// `None` stands for streams without a known quality.
pub fn quality_order(pref: QualityPref) -> Vec<Option<&'static str>> {
    let mut out: Vec<Option<&'static str>> = Vec::new();
    match pref.value() {
        None | Some("highest") => out.extend(ORDER.iter().map(|q| Some(*q))),
        Some(p) => {
            let i = ORDER.iter().position(|q| *q == p).unwrap_or(0);
            out.extend(ORDER[i..].iter().map(|q| Some(*q)));
            out.extend(ORDER[..i].iter().rev().map(|q| Some(*q)));
        }
    }
    out.push(None);
    out
}

/// Direct (debrid) links are instant; otherwise most seeders = fastest. Ties go to the higher quality.
fn by_peers(a: &StreamItem, b: &StreamItem) -> Ordering {
    fn rank(s: &StreamItem) -> (i32, i64, usize) {
        let q = s.quality();
        let qi = q
            .as_deref()
            .and_then(|q| ORDER.iter().position(|o| *o == q))
            .unwrap_or(ORDER.len());
        (
            if s.is_torrent() { 0 } else { 1 },
            s.seeders().unwrap_or(0),
            ORDER.len() - qi,
        )
    }
    rank(a).cmp(&rank(b))
}

/// The best stream by [by_peers]; the first one wins a tie (like Kotlin's `maxWithOrNull`).
fn max_by_peers<'a>(it: impl Iterator<Item = &'a StreamItem>) -> Option<&'a StreamItem> {
    let mut best: Option<&StreamItem> = None;
    for s in it {
        if best.is_none_or(|b| by_peers(s, b) == Ordering::Greater) {
            best = Some(s);
        }
    }
    best
}

/// The stream to use. "Most peers" takes the best-seeded stream outright; otherwise the first quality
/// in [quality_order] that exists, and within it the one with the most seeders.
pub fn pick(streams: &[StreamItem], pref: QualityPref) -> Option<StreamItem> {
    let usable: Vec<&StreamItem> = streams.iter().filter(|s| s.is_playable()).collect();
    if pref == QualityPref::Best {
        return max_by_peers(usable.iter().copied()).cloned();
    }
    for q in quality_order(pref) {
        let candidates: Vec<&StreamItem> = usable.iter().copied().filter(|s| s.quality().as_deref() == q).collect();
        if !candidates.is_empty() {
            return max_by_peers(candidates.into_iter()).cloned();
        }
    }
    max_by_peers(usable.into_iter()).cloned()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn s(name: &str, seeders: i64, torrent: bool) -> StreamItem {
        StreamItem {
            name: name.into(),
            description: format!("👤 {seeders}"),
            info_hash: torrent.then(|| "h".to_string()),
            url: (!torrent).then(|| "https://x".to_string()),
            ..Default::default()
        }
    }

    #[test]
    fn order() {
        assert_eq!(
            quality_order(QualityPref::Q1080),
            vec![Some("1080p"), Some("720p"), Some("480p"), Some("2160p"), None]
        );
        assert_eq!(quality_order(QualityPref::Highest)[0], Some("2160p"));
    }

    #[test]
    fn picks() {
        let list = vec![
            s("720p", 900, true),
            s("1080p", 10, true),
            s("1080p", 50, true),
            s("4k", 5, true),
        ];
        assert_eq!(pick(&list, QualityPref::Best).unwrap().seeders(), Some(900));
        assert_eq!(pick(&list, QualityPref::Q1080).unwrap().seeders(), Some(50));
        assert_eq!(
            pick(&list, QualityPref::Highest).unwrap().quality().as_deref(),
            Some("2160p")
        );
        assert_eq!(
            pick(&list, QualityPref::Q480).unwrap().quality().as_deref(),
            Some("720p")
        );
        let with_direct = vec![s("720p", 900, true), s("720p", 0, false)];
        assert!(!pick(&with_direct, QualityPref::Best).unwrap().is_torrent());
        assert_eq!(pick(&[], QualityPref::Best), None);
    }
}
