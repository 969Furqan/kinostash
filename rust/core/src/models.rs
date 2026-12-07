//! Data types of the Stremio addon protocol, as the app uses them.

use std::collections::BTreeMap;

use crate::util::parse_iso_ms;

/// A compiled regex, built once.
#[macro_export]
macro_rules! re {
    ($pat:expr) => {{
        static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
        #[allow(clippy::regex_creation_in_loops)]
        RE.get_or_init(|| regex::Regex::new($pat).unwrap())
    }};
}

/// A catalog an addon offers (from its manifest).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CatalogDef {
    pub r#type: String,
    pub id: String,
    pub name: String,
    pub supports_search: bool,
    pub requires_extra: bool,
    /// Values for the catalog's "genre" filter, if it has one.
    pub genres: Vec<String>,
}

/// An installed Stremio addon.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Addon {
    pub transport_url: String,
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: String,
    pub logo: Option<String>,
    pub types: Vec<String>,
    pub catalogs: Vec<CatalogDef>,
    /// resource name -> (types, idPrefixes); empty lists mean "any".
    pub resources: BTreeMap<String, (Vec<String>, Vec<String>)>,
}

impl Addon {
    pub fn base_url(&self) -> String {
        let u = match self.transport_url.find("/manifest.json") {
            Some(i) => &self.transport_url[..i],
            None => &self.transport_url,
        };
        u.trim_end_matches('/').to_string()
    }

    pub fn supports(&self, resource: &str, r#type: &str, id: &str) -> bool {
        let Some((types, prefixes)) = self.resources.get(resource) else {
            return false;
        };
        let type_ok = types.is_empty() || types.iter().any(|t| t == r#type);
        let prefix_ok = prefixes.is_empty() || prefixes.iter().any(|p| id.starts_with(p.as_str()));
        type_ok && prefix_ok
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct MetaPreview {
    pub id: String,
    pub r#type: String,
    pub name: String,
    pub poster: Option<String>,
    pub release_info: Option<String>,
    pub imdb_rating: Option<String>,
    /// Release time as ISO-8601, if the catalog gave one.
    pub released: Option<String>,
    /// From an anime catalog (Kitsu etc.).
    pub anime: bool,
}

impl MetaPreview {
    pub fn released_at(&self) -> Option<i64> {
        self.released.as_deref().and_then(parse_iso_ms)
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct Video {
    pub id: String,
    pub title: String,
    pub season: Option<i64>,
    pub episode: Option<i64>,
    /// Release time as ISO-8601 (e.g. 2026-11-30T04:00:00.000Z), if known.
    pub released: Option<String>,
    pub thumbnail: Option<String>,
}

impl Video {
    pub fn released_at(&self) -> Option<i64> {
        self.released.as_deref().and_then(parse_iso_ms)
    }
    pub fn released_date(&self) -> Option<String> {
        self.released.as_ref().map(|r| r.chars().take(10).collect())
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct MetaDetail {
    pub id: String,
    pub r#type: String,
    pub name: String,
    pub poster: Option<String>,
    pub background: Option<String>,
    pub logo: Option<String>,
    pub description: Option<String>,
    pub release_info: Option<String>,
    pub runtime: Option<String>,
    pub genres: Vec<String>,
    pub imdb_rating: Option<String>,
    pub videos: Vec<Video>,
    /// e.g. "Continuing" or "Ended" for series.
    pub status: Option<String>,
    pub cast: Vec<String>,
    pub director: Vec<String>,
}

/// A stream from a stream addon: a torrent (`info_hash`) or a direct link (`url`).
#[derive(Clone, Debug, PartialEq, Eq, Default, Hash)]
pub struct StreamItem {
    pub addon_name: String,
    pub name: String,
    pub description: String,
    pub info_hash: Option<String>,
    pub file_idx: Option<i64>,
    pub url: Option<String>,
    pub trackers: Vec<String>,
    pub filename: Option<String>,
}

impl StreamItem {
    pub fn is_torrent(&self) -> bool {
        self.info_hash.is_some()
    }
    pub fn is_playable(&self) -> bool {
        self.info_hash.is_some() || self.url.as_deref().is_some_and(|u| u.starts_with("http"))
    }
    pub fn seeders(&self) -> Option<i64> {
        re!(r"👤\s*(\d+)")
            .captures(&self.description)
            .and_then(|c| c[1].parse().ok())
    }
    pub fn size_label(&self) -> Option<String> {
        re!(r"💾\s*([\d.,]+\s*[KMGT]B)")
            .captures(&self.description)
            .map(|c| c[1].to_string())
    }
    pub fn quality(&self) -> Option<String> {
        let text = format!("{} {}", self.name, self.description);
        re!(r"(?i)\b(2160p|4k|1080p|720p|480p)\b").find(&text).map(|m| {
            let q = m.as_str().to_lowercase();
            if q == "4k" {
                "2160p".to_string()
            } else {
                q
            }
        })
    }
    /// Stable key for "is this exact stream already downloaded".
    pub fn key(&self) -> String {
        match &self.info_hash {
            Some(h) => format!("{h}/{}", self.file_idx.unwrap_or(-1)),
            None => self.url.clone().unwrap_or_default(),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SubtitleItem {
    pub id: String,
    pub url: String,
    pub lang: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stream_details() {
        let s = StreamItem {
            name: "Torrentio\n4k".into(),
            description: "Movie.2160p.mkv\n👤 152 💾 12.3 GB ⚙️ ThePirateBay".into(),
            info_hash: Some("abc".into()),
            ..Default::default()
        };
        assert_eq!(s.seeders(), Some(152));
        assert_eq!(s.size_label().as_deref(), Some("12.3 GB"));
        assert_eq!(s.quality().as_deref(), Some("2160p"));
        assert_eq!(s.key(), "abc/-1");
        assert!(s.is_playable());
        let d = StreamItem {
            url: Some("magnet:x".into()),
            ..Default::default()
        };
        assert!(!d.is_playable());
    }

    #[test]
    fn addon_supports() {
        let mut resources = BTreeMap::new();
        resources.insert(
            "stream".to_string(),
            (vec!["movie".to_string()], vec!["tt".to_string()]),
        );
        let a = Addon {
            transport_url: "https://x.io/abc/manifest.json".into(),
            id: "x".into(),
            name: "X".into(),
            version: "1".into(),
            description: String::new(),
            logo: None,
            types: vec![],
            catalogs: vec![],
            resources,
        };
        assert_eq!(a.base_url(), "https://x.io/abc");
        assert!(a.supports("stream", "movie", "tt123"));
        assert!(!a.supports("stream", "series", "tt123"));
        assert!(!a.supports("stream", "movie", "kitsu:1"));
        assert!(!a.supports("meta", "movie", "tt1"));
    }
}
