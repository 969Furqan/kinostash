//! Installed addons (persisted in `addons.json`), plus helpers that query all of them.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use anyhow::Result;
use futures::future::join_all;
use serde_json::{json, Value};

use crate::addon_client::{self as client, normalize_manifest_url, parse_manifest};
use crate::anime_ids;
use crate::models::*;
use crate::state::State;
use crate::util::{opt_string, read_json, write_json};

pub const DEFAULT_ADDONS: [&str; 3] = [
    "https://v3-cinemeta.strem.io/manifest.json",
    "https://torrentio.strem.fun/manifest.json",
    "https://opensubtitles-v3.strem.io/manifest.json",
];

/// One result section per searchable catalog.
#[derive(Clone, Debug, PartialEq)]
pub struct SearchSection {
    pub key: String,
    pub title: String,
    pub items: Vec<MetaPreview>,
}

pub struct AddonRepository {
    file: PathBuf,
    /// Raw (transportUrl, manifest) entries: the persisted source of truth, in display order.
    entries: Mutex<Vec<(String, Value)>>,
    pub addons: State<Vec<Addon>>,
}

fn parse_all(list: &[(String, Value)]) -> Vec<Addon> {
    list.iter()
        .filter(|(_, m)| m.is_object())
        .map(|(u, m)| parse_manifest(u, m))
        .collect()
}

/// Capitalise the first letter ("movie" -> "Movie").
pub fn capitalize(s: &str) -> String {
    let mut c = s.chars();
    match c.next() {
        Some(f) => f.to_uppercase().collect::<String>() + c.as_str(),
        None => String::new(),
    }
}

impl AddonRepository {
    pub fn new(files_dir: &Path) -> Self {
        let file = files_dir.join("addons.json");
        let entries: Vec<(String, Value)> = match read_json(&file) {
            Some(Value::Array(arr)) => arr
                .iter()
                .filter_map(|o| {
                    let url = o.get("transportUrl")?.as_str()?.to_string();
                    let m = o.get("manifest").filter(|m| m.is_object())?.clone();
                    Some((url, m))
                })
                .collect(),
            _ => Vec::new(),
        };
        let addons = State::new(parse_all(&entries));
        Self {
            file,
            entries: Mutex::new(entries),
            addons,
        }
    }

    fn commit(&self, list: Vec<(String, Value)>) {
        let arr: Vec<Value> = list
            .iter()
            .map(|(u, m)| json!({"transportUrl": u, "manifest": m}))
            .collect();
        self.addons.set(parse_all(&list));
        *self.entries.lock().unwrap() = list;
        if let Err(e) = write_json(&self.file, &Value::Array(arr)) {
            log::warn!("couldn't save addons: {e}");
        }
    }

    pub fn list(&self) -> Vec<Addon> {
        self.addons.get()
    }

    /// Installed addons as (manifest URL, raw manifest), e.g. to add them to a Stremio account.
    pub fn raw_entries(&self) -> Vec<(String, Value)> {
        self.entries.lock().unwrap().clone()
    }

    /// First launch: install the defaults (Cinemeta for catalogs/metadata, Torrentio, OpenSubtitles).
    pub async fn ensure_defaults(&self) {
        if !self.addons.with(|a| a.is_empty()) {
            return;
        }
        for url in DEFAULT_ADDONS {
            if let Err(e) = self.install(url).await {
                log::warn!("couldn't install {url}: {e}");
            }
        }
    }

    pub async fn install(&self, raw_url: &str) -> Result<Addon> {
        let url = normalize_manifest_url(raw_url);
        let json = crate::http::get_json(&url).await?;
        let addon = parse_manifest(&url, &json);
        let mut list: Vec<_> = self
            .raw_entries()
            .into_iter()
            .filter(|(u, m)| *u != url && opt_string(m, "id") != addon.id)
            .collect();
        list.push((url, json));
        self.commit(list);
        Ok(addon)
    }

    /// Replace all addons with this list of (transportUrl, manifest), e.g. from a Stremio account.
    pub fn replace_all(&self, items: Vec<(String, Value)>) {
        let valid: Vec<_> = items.into_iter().filter(|(_, m)| m.is_object()).collect();
        if !valid.is_empty() {
            self.commit(valid);
        }
    }

    pub fn remove(&self, transport_url: &str) {
        self.commit(
            self.raw_entries()
                .into_iter()
                .filter(|(u, _)| u != transport_url)
                .collect(),
        );
    }

    pub fn move_addon(&self, transport_url: &str, up: bool) {
        let mut list = self.raw_entries();
        let Some(i) = list.iter().position(|(u, _)| u == transport_url) else {
            return;
        };
        let j = if up { i.checked_sub(1) } else { Some(i + 1) };
        let Some(j) = j.filter(|&j| j < list.len()) else { return };
        list.swap(i, j);
        self.commit(list);
    }

    // --- aggregate queries ---------------------------------------------------------------------

    /// Catalogs that can be shown on the home screen (no required extras).
    pub fn home_catalogs(&self) -> Vec<(Addon, CatalogDef)> {
        self.list()
            .into_iter()
            .flat_map(|a| {
                a.catalogs
                    .iter()
                    .filter(|c| !c.requires_extra)
                    .map(|c| (a.clone(), c.clone()))
                    .collect::<Vec<_>>()
            })
            .collect()
    }

    /// Search every searchable catalog, or only catalogs of `type` ("movie", "series") when given.
    /// "anime" searches anime catalogs plus the anime among movie and series results.
    pub async fn search(&self, query: &str, r#type: Option<&str>) -> Vec<SearchSection> {
        let anime = r#type == Some("anime");
        if anime {
            anime_ids::ensure().await;
        }
        let pairs: Vec<(Addon, CatalogDef)> = self
            .list()
            .into_iter()
            .flat_map(|a| {
                a.catalogs
                    .iter()
                    .filter(|c| {
                        c.supports_search
                            && (r#type.is_none()
                                || Some(c.r#type.as_str()) == r#type
                                || (anime && (c.r#type == "movie" || c.r#type == "series")))
                    })
                    .map(|c| (a.clone(), c.clone()))
                    .collect::<Vec<_>>()
            })
            .collect();
        let results = join_all(pairs.iter().map(|(a, c)| async move {
            let items = client::catalog(a, c, Some(query), 0, None).await.ok()?;
            let mut seen = HashSet::new();
            let items: Vec<MetaPreview> = items
                .into_iter()
                .filter(|m| seen.insert(format!("{}{}", m.r#type, m.id)))
                .filter(|m| !anime || anime_ids::is_anime_meta(m))
                .collect();
            // Several catalogs share a name (e.g. Cinemeta's "Popular" for movies and for series),
            // so the key includes the addon, type and catalog id.
            Some(SearchSection {
                key: format!("{}|{}|{}", a.transport_url, c.r#type, c.id),
                title: format!("{} · {} · {}", c.name, capitalize(&c.r#type), a.name),
                items,
            })
        }))
        .await;
        let mut keys = HashSet::new();
        results
            .into_iter()
            .flatten()
            .filter(|s| !s.items.is_empty())
            .filter(|s| keys.insert(s.key.clone()))
            .collect()
    }

    pub async fn meta(&self, r#type: &str, id: &str) -> Option<MetaDetail> {
        for a in self.list().iter().filter(|a| a.supports("meta", r#type, id)) {
            if let Ok(Some(m)) = client::meta(a, r#type, id).await {
                return Some(m);
            }
        }
        None
    }

    pub async fn streams(&self, r#type: &str, id: &str) -> Vec<StreamItem> {
        let addons: Vec<Addon> = self
            .list()
            .into_iter()
            .filter(|a| a.supports("stream", r#type, id))
            .collect();
        join_all(
            addons
                .iter()
                .map(|a| async move { client::streams(a, r#type, id).await.unwrap_or_default() }),
        )
        .await
        .into_iter()
        .flatten()
        .collect()
    }

    pub async fn subtitles(&self, r#type: &str, id: &str) -> Vec<SubtitleItem> {
        let addons: Vec<Addon> = self
            .list()
            .into_iter()
            .filter(|a| a.supports("subtitles", r#type, id))
            .collect();
        join_all(
            addons
                .iter()
                .map(|a| async move { client::subtitles(a, r#type, id).await.unwrap_or_default() }),
        )
        .await
        .into_iter()
        .flatten()
        .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn manifest(id: &str) -> Value {
        json!({"id": id, "name": id.to_uppercase(), "version": "1", "resources": ["stream"], "types": ["movie"],
            "catalogs": [{"type": "movie", "id": "top", "name": "Top"}, {"type": "movie", "id": "y", "extraRequired": ["genre"]}]})
    }

    #[test]
    fn persists_and_reorders() {
        let dir = tempfile::tempdir().unwrap();
        let repo = AddonRepository::new(dir.path());
        assert!(repo.list().is_empty());
        repo.replace_all(vec![
            ("https://a/manifest.json".into(), manifest("a")),
            ("https://b/manifest.json".into(), manifest("b")),
            ("https://bad/manifest.json".into(), json!("nope")),
        ]);
        assert_eq!(repo.list().len(), 2);
        repo.move_addon("https://b/manifest.json", true);
        repo.move_addon("https://b/manifest.json", true); // already first: no-op
        let again = AddonRepository::new(dir.path());
        let names: Vec<_> = again.list().iter().map(|a| a.name.clone()).collect();
        assert_eq!(names, vec!["B", "A"]);
        assert_eq!(again.home_catalogs().len(), 2);
        again.remove("https://b/manifest.json");
        assert_eq!(AddonRepository::new(dir.path()).list().len(), 1);
    }

    #[test]
    fn reads_kotlin_file() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("addons.json"),
            r#"[{"transportUrl":"https://v3-cinemeta.strem.io/manifest.json","manifest":{"id":"com.linvo.cinemeta","name":"Cinemeta","version":"3","catalogs":[],"resources":["meta"],"types":["movie"]}}]"#,
        )
        .unwrap();
        let repo = AddonRepository::new(dir.path());
        assert_eq!(repo.list()[0].name, "Cinemeta");
    }
}
