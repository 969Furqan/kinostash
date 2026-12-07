//! HTTP client for the Stremio addon protocol (https://github.com/Stremio/stremio-addon-sdk).

use std::collections::{BTreeMap, HashSet};

use anyhow::Result;
use serde_json::Value;

use crate::anime_ids;
use crate::http::{enc, get_json};
use crate::models::*;
use crate::re;
use crate::util::{opt_bool, opt_int, opt_str, opt_string, strings};

/// Accepts manifest URLs, base URLs and stremio:// links.
pub fn normalize_manifest_url(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    if let Some(rest) = s.strip_prefix("stremio://") {
        s = format!("https://{rest}");
    }
    if !s.starts_with("http") {
        s = format!("https://{s}");
    }
    let mut s = s.trim_end_matches('/').to_string();
    if !s.ends_with("/manifest.json") {
        s.push_str("/manifest.json");
    }
    s
}

pub async fn fetch_manifest(manifest_url: &str) -> Result<Addon> {
    Ok(parse_manifest(manifest_url, &get_json(manifest_url).await?))
}

fn string_or(o: &Value, key: &str, def: &str) -> String {
    match o.get(key) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Null) | None => def.to_string(),
        Some(v) => v.to_string(),
    }
}

pub fn parse_manifest(transport_url: &str, m: &Value) -> Addon {
    let types = strings(m.get("types"));
    let id_prefixes = strings(m.get("idPrefixes"));
    let mut resources = BTreeMap::new();
    if let Some(Value::Array(arr)) = m.get("resources") {
        for r in arr {
            match r {
                Value::String(name) => {
                    resources.insert(name.clone(), (types.clone(), id_prefixes.clone()));
                }
                Value::Object(_) => {
                    let rt = match r.get("types") {
                        Some(Value::Array(_)) => strings(r.get("types")),
                        _ => types.clone(),
                    };
                    let rp = match r.get("idPrefixes") {
                        Some(Value::Array(_)) => strings(r.get("idPrefixes")),
                        _ => id_prefixes.clone(),
                    };
                    resources.insert(opt_string(r, "name"), (rt, rp));
                }
                _ => {}
            }
        }
    }
    let mut catalogs = Vec::new();
    if let Some(Value::Array(arr)) = m.get("catalogs") {
        for c in arr.iter().filter(|c| c.is_object()) {
            let mut search = false;
            let mut required = false;
            let mut genres = Vec::new();
            if let Some(Value::Array(extras)) = c.get("extra") {
                for e in extras {
                    let name = opt_string(e, "name");
                    if name == "search" {
                        search = true;
                    }
                    if name == "genre" {
                        genres = strings(e.get("options"));
                    }
                    if opt_bool(e, "isRequired") {
                        required = true;
                    }
                }
            }
            if strings(c.get("extraSupported")).iter().any(|s| s == "search") {
                search = true;
            }
            if !strings(c.get("extraRequired")).is_empty() {
                required = true;
            }
            // Some addons leave the name out or set it to null; fall back to the addon's own name.
            let raw_name = opt_str(c, "name")
                .or_else(|| opt_str(m, "name"))
                .unwrap_or_else(|| opt_string(c, "id"));
            let name = re!(r"\s+").replace_all(&raw_name, " ").trim().to_string();
            catalogs.push(CatalogDef {
                r#type: opt_string(c, "type"),
                id: opt_string(c, "id"),
                name,
                supports_search: search,
                requires_extra: required,
                genres,
            });
        }
    }
    Addon {
        transport_url: transport_url.to_string(),
        id: opt_string(m, "id"),
        name: opt_str(m, "name").unwrap_or_else(|| opt_string(m, "id")),
        version: opt_string(m, "version"),
        description: opt_string(m, "description"),
        logo: opt_str(m, "logo"),
        types,
        catalogs,
        resources,
    }
}

pub fn catalog_url(addon: &Addon, c: &CatalogDef, search: Option<&str>, skip: u32, genre: Option<&str>) -> String {
    let mut extra = Vec::new();
    if let Some(s) = search {
        extra.push(format!("search={}", enc(s)));
    }
    if let Some(g) = genre {
        extra.push(format!("genre={}", enc(g)));
    }
    if skip > 0 {
        extra.push(format!("skip={skip}"));
    }
    let extra = extra.join("&");
    format!(
        "{}/catalog/{}/{}{}.json",
        addon.base_url(),
        c.r#type,
        enc(&c.id),
        if extra.is_empty() {
            String::new()
        } else {
            format!("/{extra}")
        }
    )
}

pub async fn catalog(
    addon: &Addon,
    c: &CatalogDef,
    search: Option<&str>,
    skip: u32,
    genre: Option<&str>,
) -> Result<Vec<MetaPreview>> {
    let json = get_json(&catalog_url(addon, c, search, skip, genre)).await?;
    Ok(parse_catalog(c, &json))
}

pub fn parse_catalog(c: &CatalogDef, json: &Value) -> Vec<MetaPreview> {
    let Some(Value::Array(arr)) = json.get("metas") else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|m| {
            let raw = opt_str(m, "id")?;
            if raw.ends_with(":no-content") {
                return None; // TMDB addon's "nothing here" placeholder
            }
            // Prefer the IMDb id when an addon (e.g. TMDB) gives one: streams, watched marks and Stremio sync all use it.
            let id = opt_str(m, "imdb_id")
                .filter(|i| !raw.starts_with("tt") && i.starts_with("tt"))
                .unwrap_or(raw.clone());
            let anime = c.r#type == "anime" || anime_ids::is_anime(&raw);
            let t = string_or(m, "type", &c.r#type);
            Some(MetaPreview {
                id,
                r#type: if t == "anime" { "series".to_string() } else { t },
                name: opt_string(m, "name"),
                poster: opt_str(m, "poster"),
                release_info: opt_str(m, "releaseInfo"),
                // "0.0" = not rated yet
                imdb_rating: opt_str(m, "imdbRating").filter(|r| r.parse::<f64>().unwrap_or(1.0) > 0.0),
                released: opt_str(m, "released"),
                anime,
            })
        })
        .collect()
}

pub async fn meta(addon: &Addon, r#type: &str, id: &str) -> Result<Option<MetaDetail>> {
    let json = get_json(&format!("{}/meta/{}/{}.json", addon.base_url(), r#type, enc(id))).await?;
    Ok(parse_meta(r#type, id, &json))
}

/// `JSONObject.optInt` on a key that is present: null/garbage count as 0.
fn present_int(o: &Value, key: &str) -> Option<i64> {
    o.get(key).map(|_| opt_int(o, key).unwrap_or(0))
}

pub fn parse_meta(r#type: &str, id: &str, json: &Value) -> Option<MetaDetail> {
    let m = json.get("meta").filter(|m| m.is_object())?;
    let mut videos = Vec::new();
    if let Some(Value::Array(arr)) = m.get("videos") {
        for v in arr.iter().filter(|v| v.is_object()) {
            let season = present_int(v, "season");
            let episode = present_int(v, "episode").or_else(|| present_int(v, "number"));
            videos.push(Video {
                id: opt_string(v, "id"),
                title: opt_str(v, "name")
                    .or_else(|| opt_str(v, "title"))
                    .or_else(|| episode.map(|e| format!("Episode {e}")))
                    .unwrap_or_else(|| "Video".to_string()),
                season,
                episode,
                released: opt_str(v, "released"),
                thumbnail: opt_str(v, "thumbnail"),
            });
        }
    }
    videos.sort_by_key(|v| (v.season.unwrap_or(0), v.episode.unwrap_or(0)));
    // Lists are keyed by video id; some addons repeat entries.
    let mut seen = HashSet::new();
    videos.retain(|v| seen.insert(v.id.clone()));
    Some(MetaDetail {
        id: string_or(m, "id", id),
        r#type: string_or(m, "type", r#type),
        name: opt_string(m, "name"),
        poster: opt_str(m, "poster"),
        background: opt_str(m, "background"),
        logo: opt_str(m, "logo"),
        description: opt_str(m, "description"),
        release_info: opt_str(m, "releaseInfo").or_else(|| opt_str(m, "year")),
        runtime: opt_str(m, "runtime"),
        genres: strings(m.get("genres")),
        imdb_rating: opt_str(m, "imdbRating"),
        videos,
        status: opt_str(m, "status"),
        cast: strings(m.get("cast")),
        director: strings(m.get("director")),
    })
}

pub async fn streams(addon: &Addon, r#type: &str, id: &str) -> Result<Vec<StreamItem>> {
    let json = get_json(&format!("{}/stream/{}/{}.json", addon.base_url(), r#type, enc(id))).await?;
    Ok(parse_streams(&addon.name, &json))
}

pub fn parse_streams(addon_name: &str, json: &Value) -> Vec<StreamItem> {
    let Some(Value::Array(arr)) = json.get("streams") else {
        return Vec::new();
    };
    arr.iter()
        .filter(|s| s.is_object())
        .map(|s| {
            let hints = s.get("behaviorHints").cloned().unwrap_or(Value::Null);
            StreamItem {
                addon_name: addon_name.to_string(),
                name: opt_string(s, "name").replace('\n', " ").trim().to_string(),
                description: opt_str(s, "description").unwrap_or_else(|| opt_string(s, "title")),
                info_hash: opt_str(s, "infoHash").map(|h| h.to_lowercase()),
                file_idx: opt_int(s, "fileIdx"),
                url: opt_str(s, "url"),
                trackers: strings(s.get("sources"))
                    .into_iter()
                    .filter(|t| t.starts_with("tracker:") || t.starts_with("udp://") || t.starts_with("http"))
                    .collect(),
                filename: opt_str(&hints, "filename"),
            }
        })
        .collect()
}

pub async fn subtitles(addon: &Addon, r#type: &str, id: &str) -> Result<Vec<SubtitleItem>> {
    let json = get_json(&format!("{}/subtitles/{}/{}.json", addon.base_url(), r#type, enc(id))).await?;
    Ok(parse_subtitles(&json))
}

pub fn parse_subtitles(json: &Value) -> Vec<SubtitleItem> {
    let Some(Value::Array(arr)) = json.get("subtitles") else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|s| {
            let url = opt_str(s, "url")?;
            Some(SubtitleItem {
                id: string_or(s, "id", &url),
                lang: string_or(s, "lang", "und"),
                url,
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn normalizes_urls() {
        assert_eq!(
            normalize_manifest_url("stremio://x.io/a/manifest.json"),
            "https://x.io/a/manifest.json"
        );
        assert_eq!(
            normalize_manifest_url(" torrentio.strem.fun/ "),
            "https://torrentio.strem.fun/manifest.json"
        );
        assert_eq!(
            normalize_manifest_url("http://a.b/manifest.json"),
            "http://a.b/manifest.json"
        );
    }

    fn cinemeta() -> Addon {
        parse_manifest(
            "https://v3-cinemeta.strem.io/manifest.json",
            &json!({
                "id": "com.linvo.cinemeta", "name": "Cinemeta", "version": "3.0.13",
                "types": ["movie", "series"], "idPrefixes": ["tt"],
                "resources": ["catalog", {"name": "meta", "types": ["movie", "series"], "idPrefixes": ["tt"]}],
                "catalogs": [
                    {"type": "movie", "id": "top", "name": "Popular", "extra": [
                        {"name": "search"}, {"name": "genre", "options": ["Action", "Comedy"]}, {"name": "skip"}]},
                    {"type": "movie", "id": "year", "name": null, "extra": [{"name": "genre", "options": ["2026"], "isRequired": true}]},
                    {"type": "series", "id": "imdbRating", "name": "Featured\n  series", "extraSupported": ["search"]}
                ]
            }),
        )
    }

    #[test]
    fn parses_manifest() {
        let a = cinemeta();
        assert_eq!(a.name, "Cinemeta");
        assert_eq!(a.catalogs.len(), 3);
        assert!(a.catalogs[0].supports_search);
        assert_eq!(a.catalogs[0].genres, vec!["Action", "Comedy"]);
        assert!(a.catalogs[1].requires_extra);
        assert_eq!(a.catalogs[1].name, "Cinemeta");
        assert_eq!(a.catalogs[2].name, "Featured series");
        assert!(a.catalogs[2].supports_search);
        assert!(a.supports("catalog", "movie", "tt1"));
        assert!(a.supports("meta", "series", "tt1"));
        assert_eq!(
            catalog_url(&a, &a.catalogs[0], Some("the office"), 100, Some("Sci-Fi")),
            "https://v3-cinemeta.strem.io/catalog/movie/top/search=the%20office&genre=Sci-Fi&skip=100.json"
        );
        assert_eq!(
            catalog_url(&a, &a.catalogs[0], None, 0, None),
            "https://v3-cinemeta.strem.io/catalog/movie/top.json"
        );
    }

    #[test]
    fn parses_catalog() {
        let a = cinemeta();
        let metas = parse_catalog(
            &a.catalogs[0],
            &json!({"metas": [
                {"id": "tmdb:1", "imdb_id": "tt9", "type": "movie", "name": "A", "imdbRating": "0.0"},
                {"id": "tmdb:2:no-content", "name": "x"},
                {"id": "tt5", "type": "anime", "name": "B", "imdbRating": "7.1", "poster": ""}
            ]}),
        );
        assert_eq!(metas.len(), 2);
        assert_eq!(metas[0].id, "tt9");
        assert_eq!(metas[0].imdb_rating, None);
        assert_eq!(metas[1].r#type, "series");
        assert_eq!(metas[1].imdb_rating.as_deref(), Some("7.1"));
        assert_eq!(metas[1].poster, None);
    }

    #[test]
    fn parses_meta() {
        let d = parse_meta(
            "series",
            "tt1",
            &json!({"meta": {"name": "Show", "year": "2020-", "genres": ["Drama"], "videos": [
                {"id": "tt1:2:1", "season": 2, "episode": 1, "name": "Two"},
                {"id": "tt1:1:2", "season": 1, "number": 2},
                {"id": "tt1:1:1", "season": 1, "episode": 1, "title": "Pilot", "released": "2020-01-01T00:00:00.000Z"},
                {"id": "tt1:1:1", "season": 1, "episode": 1}
            ]}}),
        )
        .unwrap();
        assert_eq!(d.id, "tt1");
        assert_eq!(d.release_info.as_deref(), Some("2020-"));
        let ids: Vec<_> = d.videos.iter().map(|v| v.id.as_str()).collect();
        assert_eq!(ids, vec!["tt1:1:1", "tt1:1:2", "tt1:2:1"]);
        assert_eq!(d.videos[1].title, "Episode 2");
        assert_eq!(d.videos[0].released_date().as_deref(), Some("2020-01-01"));
    }

    #[test]
    fn parses_streams_and_subtitles() {
        let s = parse_streams(
            "Torrentio",
            &json!({"streams": [{"name": "Torrentio\n1080p", "title": "x\n👤 5", "infoHash": "ABC", "fileIdx": 2,
                "sources": ["tracker:udp://t", "dht:abc", "udp://u"], "behaviorHints": {"filename": "f.mkv"}},
                {"name": "RD", "url": "https://d/x.mp4", "fileIdx": null}]}),
        );
        assert_eq!(s[0].name, "Torrentio 1080p");
        assert_eq!(s[0].info_hash.as_deref(), Some("abc"));
        assert_eq!(s[0].file_idx, Some(2));
        assert_eq!(s[0].trackers, vec!["tracker:udp://t", "udp://u"]);
        assert_eq!(s[0].filename.as_deref(), Some("f.mkv"));
        assert_eq!(s[0].seeders(), Some(5));
        assert_eq!(s[1].file_idx, None);
        let subs = parse_subtitles(&json!({"subtitles": [{"url": "https://s/1.srt", "lang": "eng"}, {"id": "x"}]}));
        assert_eq!(
            subs,
            vec![SubtitleItem {
                id: "https://s/1.srt".into(),
                url: "https://s/1.srt".into(),
                lang: "eng".into()
            }]
        );
    }
}
