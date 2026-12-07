//! Tells anime from other titles, for Home's Anime tab. Kitsu, MAL, AniList and AniDB ids are anime;
//! IMDb ids are looked up in the community anime-lists project (github.com/Fribb/anime-lists), which
//! maps every AniDB entry to its IMDb id. That list is fetched about once a week and kept on disk.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock, RwLock};
use std::time::{Duration, SystemTime};

use crate::models::MetaPreview;
use crate::re;
use crate::state::State;

const LIST_URL: &str = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-mini.json";
const MAX_AGE: Duration = Duration::from_secs(7 * 24 * 3600);
const PREFIXES: [&str; 4] = ["kitsu:", "mal:", "anilist:", "anidb:"];

struct AnimeIds {
    file: Mutex<Option<PathBuf>>,
    ids: RwLock<HashSet<String>>,
    lock: tokio::sync::Mutex<()>,
    /// Goes up whenever the list changes, so screens can filter again.
    version: State<u64>,
}

fn me() -> &'static AnimeIds {
    static ME: OnceLock<AnimeIds> = OnceLock::new();
    ME.get_or_init(|| AnimeIds {
        file: Mutex::new(None),
        ids: RwLock::new(HashSet::new()),
        lock: tokio::sync::Mutex::new(()),
        version: State::new(0),
    })
}

pub fn init(files_dir: &Path) {
    let f = files_dir.join("anime_ids.txt");
    let ids: HashSet<String> = std::fs::read_to_string(&f)
        .map(|t| t.lines().filter(|l| l.starts_with("tt")).map(str::to_string).collect())
        .unwrap_or_default();
    *me().ids.write().unwrap() = ids;
    *me().file.lock().unwrap() = Some(f);
}

pub fn version() -> &'static State<u64> {
    &me().version
}

/// Only the list decides for IMDb ids, not what anime addons report: Kitsu also lists some western
/// cartoons (e.g. Avatar: The Last Airbender), which would then hop between tabs depending on
/// which Kitsu pages happened to load.
pub fn is_anime(id: &str) -> bool {
    PREFIXES.iter().any(|p| id.starts_with(p)) || me().ids.read().unwrap().contains(id)
}

/// Also true for anything an anime catalog listed (on the Anime tab's own rows).
pub fn is_anime_meta(m: &MetaPreview) -> bool {
    m.anime || is_anime(&m.id)
}

fn age(f: &Path) -> Duration {
    std::fs::metadata(f)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| SystemTime::now().duration_since(t).ok())
        .unwrap_or(Duration::MAX)
}

fn fresh(f: &Path) -> bool {
    !me().ids.read().unwrap().is_empty() && age(f) < MAX_AGE
}

/// Make sure the list is there and not too old (downloads it if needed). Safe to call often.
pub async fn ensure() {
    let Some(f) = me().file.lock().unwrap().clone() else {
        return;
    };
    if fresh(&f) {
        return;
    }
    let _guard = me().lock.lock().await;
    if fresh(&f) {
        return;
    }
    let Ok(text) = crate::http::get_text(LIST_URL).await else {
        return;
    };
    let ids = extract_ids(&text);
    if ids.is_empty() {
        return;
    }
    let mut sorted: Vec<&String> = ids.iter().collect();
    sorted.sort();
    let body = sorted.iter().map(|s| s.as_str()).collect::<Vec<_>>().join("\n");
    let _ = crate::util::write_atomic(&f, body.as_bytes());
    *me().ids.write().unwrap() = ids;
    me().version.update(|v| *v += 1);
}

/// The file is a few MB of JSON; only the IMDb ids matter, so pick them out without parsing it.
pub fn extract_ids(text: &str) -> HashSet<String> {
    re!(r"tt\d{7,}")
        .find_iter(text)
        .map(|m| m.as_str().to_string())
        .collect()
}

#[cfg(test)]
pub(crate) fn set_for_test(ids: &[&str]) {
    me().ids.write().unwrap().extend(ids.iter().map(|s| s.to_string()));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognises_anime() {
        assert!(is_anime("kitsu:123"));
        assert!(is_anime("mal:5"));
        assert!(!is_anime("tt0000001"));
        set_for_test(&["tt0388629"]);
        assert!(is_anime("tt0388629"));
        let ids = extract_ids(r#"[{"imdb_id":"tt0388629","x":"tt12"},{"imdb_id":"tt12345678"}]"#);
        assert_eq!(ids.len(), 2);
    }
}
