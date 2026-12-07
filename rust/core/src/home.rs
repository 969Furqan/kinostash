//! Home: its tabs (All, Movies, Series, Anime, Upcoming) and rows — addon catalogs plus rows
//! Kinostash builds itself (up next, new episodes, because you watched, new this year, genre rows,
//! library, downloads). Which rows show and in what order is set in Settings → Home rows.

use std::collections::{HashMap, HashSet};
use std::sync::{Mutex, OnceLock};

use chrono::{Datelike, Local, TimeZone, Utc};
use futures::future::join_all;
use indexmap::IndexMap;
use tokio::sync::Semaphore;

use crate::addon_client;
use crate::anime_ids;
use crate::core::Core;
use crate::history::WatchEntry;
use crate::models::*;
use crate::re;
use crate::state::State;
use crate::upcoming::{EpisodeRelease, DAY};
use crate::util::now_ms;

pub const ANIME: &str = "anime";
pub const UPCOMING: &str = "upcoming";
/// (tab, label); "" shows everything.
pub const TABS: [(&str, &str); 5] = [
    ("", "All"),
    ("movie", "Movies"),
    ("series", "Series"),
    (ANIME, "Anime"),
    (UPCOMING, "Upcoming"),
];

// --- Tabs --------------------------------------------------------------------------------------

pub fn search_hint(r#type: &str) -> &'static str {
    match r#type {
        "movie" => "Search movies",
        "series" => "Search series",
        ANIME => "Search anime",
        _ => "Search movies and series",
    }
}

/// The type search uses on a tab (None = everything).
pub fn search_type(tab: &str) -> Option<&str> {
    (!tab.is_empty() && tab != UPCOMING).then_some(tab)
}

/// Whether a title belongs on `tab`: Movies and Series leave anime to the Anime tab.
pub fn accepts(tab: &str, r#type: &str, id: &str) -> bool {
    match tab {
        "" => true,
        ANIME => anime_ids::is_anime(id),
        _ => r#type == tab && !anime_ids::is_anime(id),
    }
}

pub fn catalogs_for(all: &[(Addon, CatalogDef)], r#type: &str) -> Vec<(Addon, CatalogDef)> {
    all.iter()
        .filter(|(_, c)| r#type.is_empty() || effective_type(c) == r#type)
        .cloned()
        .collect()
}

pub fn continue_watching_for(entries: &[WatchEntry], r#type: &str) -> Vec<WatchEntry> {
    entries
        .iter()
        .filter(|e| r#type.is_empty() || accepts(r#type, &e.r#type, &e.meta_id))
        .cloned()
        .collect()
}

/// A catalog's genres minus adult ones (Kitsu lists them), for chips and settings.
pub fn visible_genres(c: &CatalogDef) -> Vec<String> {
    c.genres.iter().filter(|g| *g != "Hentai").cloned().collect()
}

/// Whether any installed addon has anime catalogs (Kitsu etc.).
pub fn has_anime_catalogs(addons: &[Addon]) -> bool {
    addons
        .iter()
        .any(|a| a.catalogs.iter().any(|c| c.r#type == ANIME && !c.requires_extra))
}

/// The catalog whose genre filter the genre chips use: a catalog of `type` that has one, preferably
/// a "popular" one that also works without a genre.
pub fn genre_catalog(addons: &[Addon], r#type: &str) -> Option<(Addon, CatalogDef)> {
    if r#type.is_empty() || r#type == UPCOMING {
        return None;
    }
    let with_genres: Vec<(Addon, CatalogDef)> = addons
        .iter()
        .flat_map(|a| {
            a.catalogs
                .iter()
                .filter(|c| c.r#type == r#type && !c.genres.is_empty())
                .map(|c| (a.clone(), c.clone()))
        })
        .collect();
    let optional: Vec<&(Addon, CatalogDef)> = with_genres.iter().filter(|(_, c)| !c.requires_extra).collect();
    optional
        .iter()
        .find(|(_, c)| re!(r"(?i)popular").is_match(&format!("{} {}", c.id, c.name)))
        .or(optional.first())
        .map(|x| (*x).clone())
        .or_else(|| with_genres.first().cloned())
}

fn start_of_day(ms: i64) -> i64 {
    let d = Local
        .timestamp_millis_opt(ms)
        .single()
        .map(|t| t.date_naive())
        .unwrap_or_default();
    Local
        .from_local_datetime(&d.and_hms_opt(0, 0, 0).unwrap())
        .earliest()
        .map(|t| t.timestamp_millis())
        .unwrap_or(ms)
}

/// Latest unwatched episode per show in your library that aired in the last two weeks.
pub fn new_episodes(core: &Core, releases: &[EpisodeRelease], now: i64) -> Vec<EpisodeRelease> {
    let mut v: Vec<EpisodeRelease> = releases
        .iter()
        .filter(|r| r.released_at >= now - 14 * DAY && r.released_at <= now && !core.history.is_watched(&r.video_id))
        .cloned()
        .collect();
    v.sort_by_key(|r| std::cmp::Reverse(r.released_at));
    let mut seen = HashSet::new();
    v.retain(|r| seen.insert(r.meta_id.clone()));
    v
}

/// "S2E5 · Today", "S2E4 · 3 days ago".
pub fn episode_label(r: &EpisodeRelease, now: i64) -> String {
    let days = (start_of_day(now) - start_of_day(r.released_at)) / DAY;
    let ago = match days {
        d if d <= 0 => "Today".to_string(),
        1 => "Yesterday".to_string(),
        d => format!("{d} days ago"),
    };
    [r.code(), ago]
        .into_iter()
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" · ")
}

pub fn row_key(a: &Addon, c: &CatalogDef) -> String {
    format!("{}|{}|{}", a.transport_url, c.r#type, c.id)
}

type TimedCache<T> = Mutex<HashMap<String, (i64, T)>>;

fn catalog_rows() -> &'static TimedCache<Vec<MetaPreview>> {
    static C: OnceLock<TimedCache<Vec<MetaPreview>>> = OnceLock::new();
    C.get_or_init(Default::default)
}

fn dedupe(list: Vec<MetaPreview>) -> Vec<MetaPreview> {
    let mut seen = HashSet::new();
    list.into_iter()
        .filter(|m| seen.insert(format!("{}{}", m.r#type, m.id)))
        .collect()
}

/// A catalog row as last loaded (kept so switching tabs or coming back from a title doesn't reload it).
pub fn cached_row(a: &Addon, c: &CatalogDef) -> Option<Vec<MetaPreview>> {
    catalog_rows()
        .lock()
        .unwrap()
        .get(&row_key(a, c))
        .map(|(_, l)| l.clone())
}

pub async fn load_row(a: &Addon, c: &CatalogDef) -> Vec<MetaPreview> {
    let key = row_key(a, c);
    let now = now_ms();
    if let Some((at, list)) = catalog_rows().lock().unwrap().get(&key) {
        if now - at < 15 * 60_000 {
            return list.clone();
        }
    }
    match addon_client::catalog(a, c, None, 0, None).await {
        Ok(list) => {
            let list = dedupe(list);
            if !list.is_empty() {
                catalog_rows().lock().unwrap().insert(key, (now, list.clone()));
            }
            list
        }
        Err(_) => cached_row(a, c).unwrap_or_default(),
    }
}

// --- Rows --------------------------------------------------------------------------------------

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Kind {
    UpNext,
    NewEpisodes,
    Because,
    Latest,
    Catalog,
    Genre,
    Anime,
    Library,
    Downloaded,
}

/// One row. `type` is "movie", "series", another addon type (e.g. "anime"), or "" for rows that mix
/// types (filtered by the Home tab instead).
#[derive(Clone, Debug, PartialEq)]
pub struct Row {
    pub key: String,
    pub kind: Kind,
    pub r#type: String,
    pub name: String,
    pub source: String,
    pub addon: Option<Addon>,
    pub catalog: Option<CatalogDef>,
    pub genre: Option<String>,
}

impl Row {
    fn new(key: &str, kind: Kind, t: &str, name: &str, source: &str) -> Self {
        Row {
            key: key.into(),
            kind,
            r#type: t.into(),
            name: name.into(),
            source: source.into(),
            addon: None,
            catalog: None,
            genre: None,
        }
    }

    /// Title on a Home tab ("" = All).
    pub fn title(&self, tab: &str) -> String {
        match self.kind {
            Kind::Genre if tab.is_empty() => format!("{} {}", self.name, type_plural(&self.r#type).to_lowercase()),
            Kind::Genre => self.name.clone(),
            // On All, add the type unless the name already says it ("Trending movies · Trakt").
            Kind::Catalog
                if tab.is_empty()
                    && !self.r#type.is_empty()
                    && !re!(r"(?i)movie|series|anime").is_match(&self.name) =>
            {
                format!("{} · {}", self.name, type_label(&self.r#type))
            }
            Kind::Latest | Kind::Library if tab.is_empty() => format!("{} · {}", self.name, type_label(&self.r#type)),
            _ => self.name.clone(),
        }
    }

    /// Row with a full catalog behind it ("See all").
    pub fn browsable(&self) -> bool {
        self.addon.is_some() && self.catalog.is_some()
    }

    /// Whether the row belongs on a Home tab. Up next and new episodes cover anime series too.
    pub fn shows_on(&self, tab: &str) -> bool {
        if tab == UPCOMING {
            false
        } else if tab.is_empty() || self.r#type.is_empty() {
            true
        } else if matches!(self.kind, Kind::UpNext | Kind::NewEpisodes) {
            tab == "series" || tab == ANIME
        } else {
            self.r#type == tab
        }
    }

    /// What "See all" filters the full catalog by: anime only for anime rows built from a general
    /// catalog, no anime on the Movies and Series tabs.
    pub fn see_all_filter(&self, tab: &str) -> String {
        if self.kind == Kind::Anime {
            ANIME.into()
        } else if self.r#type == ANIME || tab.is_empty() {
            String::new()
        } else {
            tab.into()
        }
    }
}

/// A poster in a row.
#[derive(Clone, Debug, PartialEq)]
pub struct Item {
    pub r#type: String,
    pub id: String,
    pub name: String,
    pub poster: Option<String>,
    pub subtitle: Option<String>,
    pub rating: Option<String>,
    pub progress: Option<f32>,
}

impl Item {
    pub fn new(t: &str, id: &str, name: &str, poster: Option<String>, subtitle: Option<String>) -> Self {
        Item {
            r#type: t.into(),
            id: id.into(),
            name: name.into(),
            poster,
            subtitle,
            rating: None,
            progress: None,
        }
    }
    pub fn preview(&self) -> MetaPreview {
        MetaPreview {
            id: self.id.clone(),
            r#type: self.r#type.clone(),
            name: self.name.clone(),
            poster: self.poster.clone(),
            release_info: self.subtitle.clone(),
            imdb_rating: self.rating.clone(),
            ..Default::default()
        }
    }
}

fn item_of(m: &MetaPreview) -> Item {
    Item {
        r#type: m.r#type.clone(),
        id: m.id.clone(),
        name: m.name.clone(),
        poster: m.poster.clone(),
        subtitle: m.release_info.clone(),
        rating: m.imdb_rating.clone(),
        progress: None,
    }
}

/// A row's contents: `title` replaces the row's own title (e.g. "Because you watched Dune").
#[derive(Clone, Debug, PartialEq, Default)]
pub struct Loaded {
    pub items: Vec<Item>,
    pub title: Option<String>,
}

impl Loaded {
    fn of(items: Vec<Item>) -> Self {
        Loaded { items, title: None }
    }
}

pub fn default_genres(t: &str) -> Vec<String> {
    let g: &[&str] = match t {
        "movie" => &["Action", "Comedy", "Horror", "Sci-Fi", "Thriller", "Animation"],
        "series" => &["Drama", "Comedy", "Crime", "Sci-Fi", "Animation", "Reality-TV"],
        "anime" => &["Action", "Fantasy", "Romance", "Comedy", "Slice of Life", "Sports"],
        _ => &[],
    };
    g.iter().map(|s| s.to_string()).collect()
}

/// Addon catalogs that are off until switched on (they repeat other rows or need a filter to be useful).
const DEFAULT_OFF: [&str; 3] = ["tmdb.top", "tmdb.year", "tmdb.language"];

/// Bumped when the row settings change, so Home and Settings refresh.
pub fn version() -> &'static State<u64> {
    static V: OnceLock<State<u64>> = OnceLock::new();
    V.get_or_init(|| State::new(0))
}
fn bump() {
    version().update(|v| *v += 1);
}

pub fn type_label(t: &str) -> String {
    match t {
        "movie" => "Movies".into(),
        "series" => "Series".into(),
        "" => "All".into(),
        other => crate::addons::capitalize(other),
    }
}

fn type_plural(t: &str) -> String {
    type_label(t)
}

/// The type a catalog really holds. Some addons use their own type (Trakt uses "trakt" for both
/// movies and series), so fall back to the catalog's id and name.
pub fn effective_type(c: &CatalogDef) -> String {
    if c.r#type == "movie" || c.r#type == "series" {
        return c.r#type.clone();
    }
    let text = format!("{} {}", c.id, c.name);
    if re!(r"(?i)movie|film").is_match(&text) {
        "movie".into()
    } else if re!(r"(?i)series|show|\btv\b").is_match(&text) {
        "series".into()
    } else {
        c.r#type.clone()
    }
}

pub fn genres(core: &Core, t: &str) -> Vec<String> {
    core.settings.home_genres(t).unwrap_or_else(|| default_genres(t))
}

pub fn set_genre(core: &Core, t: &str, genre: &str, on: bool) {
    let mut now = genres(core, t);
    if on {
        if !now.iter().any(|g| g == genre) {
            now.push(genre.to_string());
        }
    } else {
        now.retain(|g| g != genre);
    }
    core.settings.set_home_genres(t, &now);
    bump();
}

fn default_on(key: &str) -> bool {
    !DEFAULT_OFF.iter().any(|d| key.ends_with(&format!("|{d}")))
}

pub fn is_on(core: &Core, row: &Row) -> bool {
    let s = &core.settings;
    s.home_rows_on().contains(&row.key) || (!s.home_rows_off().contains(&row.key) && default_on(&row.key))
}

pub fn set_on(core: &Core, row: &Row, on: bool) {
    let s = &core.settings;
    let (mut ons, mut offs) = (s.home_rows_on(), s.home_rows_off());
    ons.retain(|k| *k != row.key);
    offs.retain(|k| *k != row.key);
    if on {
        ons.push(row.key.clone());
    } else {
        offs.push(row.key.clone());
    }
    s.set_home_rows_on(&ons);
    s.set_home_rows_off(&offs);
    bump();
}

/// Move a row up or down in `rows` (the list Settings shows) and keep that order.
pub fn move_row(core: &Core, rows: &[Row], row: &Row, up: bool) {
    let mut keys: Vec<String> = rows.iter().map(|r| r.key.clone()).collect();
    let Some(i) = keys.iter().position(|k| *k == row.key) else {
        return;
    };
    let Some(j) = (if up { i.checked_sub(1) } else { Some(i + 1) }).filter(|&j| j < keys.len()) else {
        return;
    };
    keys.swap(i, j);
    core.settings.set_home_row_order(&keys);
    bump();
}

pub fn reset(core: &Core) {
    core.settings.reset_home_rows();
    bump();
}

/// "trakt - Trending movies" → "Trending movies · Trakt" (addon name first reads oddly as a row title).
fn clean_name(name: &str, addon_name: &str) -> String {
    let Some(c) = re!(r"^(.+?)\s+-\s+(.+)$").captures(name) else {
        return name.to_string();
    };
    let (prefix, rest) = (&c[1], &c[2]);
    if !addon_name.to_lowercase().starts_with(&prefix.to_lowercase()) {
        return name.to_string();
    }
    format!(
        "{} · {}",
        crate::addons::capitalize(rest),
        crate::addons::capitalize(prefix)
    )
}

/// The user's order, with rows they haven't placed yet (e.g. a new addon's) at their default spot.
fn apply_order(defaults: Vec<Row>, order: &[String]) -> Vec<Row> {
    if order.is_empty() {
        return defaults;
    }
    let by_key: HashMap<&str, &Row> = defaults.iter().map(|r| (r.key.as_str(), r)).collect();
    let mut result: Vec<Row> = order
        .iter()
        .filter_map(|k| by_key.get(k.as_str()).map(|r| (*r).clone()))
        .collect();
    for (i, row) in defaults.iter().enumerate() {
        if result.iter().any(|r| r.key == row.key) {
            continue;
        }
        let before = defaults[..i]
            .iter()
            .rev()
            .find(|d| result.iter().any(|r| r.key == d.key));
        let at = before
            .and_then(|b| result.iter().position(|r| r.key == b.key))
            .map(|p| p + 1)
            .unwrap_or(0);
        result.insert(at, row.clone());
    }
    result
}

/// Every row that can be shown, in the user's order (switched-off rows included).
pub fn all_rows(core: &Core, addons: &[Addon]) -> Vec<Row> {
    let mut seen = HashSet::new();
    let catalogs: Vec<(Addon, CatalogDef)> = addons
        .iter()
        .flat_map(|a| a.catalogs.iter().map(|c| (a.clone(), c.clone())))
        .filter(|(a, c)| seen.insert(row_key(a, c)))
        .collect();
    let year = Utc::now().year().to_string();

    let personal = vec![
        Row::new("up_next", Kind::UpNext, "series", "Up next", "Your watch history"),
        Row::new(
            "new_episodes",
            Kind::NewEpisodes,
            "series",
            "New episodes",
            "Series in your library",
        ),
        Row::new(
            "because:movie",
            Kind::Because,
            "movie",
            "Because you watched…",
            "Your watch history",
        ),
        Row::new(
            "because:series",
            Kind::Because,
            "series",
            "Because you watched…",
            "Your watch history",
        ),
        Row::new(
            "because:anime",
            Kind::Because,
            "anime",
            "Because you watched…",
            "Your watch history",
        ),
    ];
    let with = |mut r: Row, a: &Addon, c: &CatalogDef, g: Option<&str>| {
        r.addon = Some(a.clone());
        r.catalog = Some(c.clone());
        r.genre = g.map(str::to_string);
        r
    };
    // "New" catalogs that need a year picked (Cinemeta's "New"): show this year's.
    let latest: Vec<Row> = catalogs
        .iter()
        .filter(|(_, c)| c.requires_extra && c.genres.contains(&year))
        .map(|(a, c)| {
            let r = Row::new(
                &format!("latest:{}", row_key(a, c)),
                Kind::Latest,
                &effective_type(c),
                &format!("New in {year}"),
                &a.name,
            );
            with(r, a, c, Some(&year))
        })
        .collect();
    let plain: Vec<Row> = catalogs
        .iter()
        .filter(|(_, c)| !c.requires_extra)
        .map(|(a, c)| {
            let r = Row::new(
                &format!("cat:{}", row_key(a, c)),
                Kind::Catalog,
                &effective_type(c),
                &clean_name(&c.name, &a.name),
                &a.name,
            );
            with(r, a, c, None)
        })
        .collect();
    let fresh_re = re!(r"(?i)trending|latest|new|airing|recent");
    let (fresh, other): (Vec<Row>, Vec<Row>) = plain
        .into_iter()
        .partition(|r| fresh_re.is_match(&format!("{} {}", r.catalog.as_ref().unwrap().id, r.name)));
    // Anime picked out of a general catalog's Animation genre (Cinemeta has no anime catalog of its own).
    let anime: Vec<Row> = [("series", "Popular anime series"), ("movie", "Popular anime movies")]
        .iter()
        .filter_map(|(t, name)| {
            let (a, c) = genre_catalog(addons, t).filter(|(_, c)| c.genres.iter().any(|g| g == "Animation"))?;
            let source = format!("{} {} · {}, anime only", c.name, type_label(t).to_lowercase(), a.name);
            Some(with(
                Row::new(&format!("anime:{t}"), Kind::Anime, ANIME, name, &source),
                &a,
                &c,
                Some("Animation"),
            ))
        })
        .collect();
    let genre_rows: Vec<Row> = ["movie", "series", ANIME]
        .iter()
        .flat_map(|t| {
            let Some((a, c)) = genre_catalog(addons, t) else {
                return Vec::new();
            };
            genres(core, t)
                .into_iter()
                .filter(|g| c.genres.contains(g))
                .map(|g| {
                    let r = Row::new(
                        &format!("genre:{t}:{g}"),
                        Kind::Genre,
                        t,
                        &g,
                        &format!("{} · {}", c.name, a.name),
                    );
                    with(r, &a, &c, Some(&g))
                })
                .collect()
        })
        .collect();
    let mine = vec![
        Row::new(
            "library:movie",
            Kind::Library,
            "movie",
            "Unwatched in your library",
            "Your library",
        ),
        Row::new(
            "library:series",
            Kind::Library,
            "series",
            "Unwatched in your library",
            "Your library",
        ),
        Row::new(
            "library:anime",
            Kind::Library,
            ANIME,
            "Unwatched in your library",
            "Your library",
        ),
        Row::new("downloaded", Kind::Downloaded, "", "Downloaded", "Your downloads"),
    ];
    // Anime catalogs (Kitsu) sit with the anime rows rather than among the movie and series ones.
    let (anime_fresh, fresh2): (Vec<Row>, Vec<Row>) = fresh.into_iter().partition(|r| r.r#type == ANIME);
    let (anime_other, other2): (Vec<Row>, Vec<Row>) = other.into_iter().partition(|r| r.r#type == ANIME);
    let defaults: Vec<Row> = [
        personal,
        latest,
        fresh2,
        other2,
        anime_fresh,
        anime,
        anime_other,
        genre_rows,
        mine,
    ]
    .into_iter()
    .flatten()
    .collect();
    apply_order(defaults, &core.settings.home_row_order())
}

/// The rows to show on a Home tab ("" = All).
pub fn rows_for_tab(core: &Core, addons: &[Addon], tab: &str) -> Vec<Row> {
    all_rows(core, addons)
        .into_iter()
        .filter(|r| is_on(core, r) && r.shows_on(tab))
        .collect()
}

// --- Loading -----------------------------------------------------------------------------------

const FRESH_MS: i64 = 15 * 60_000;

fn loaded_cache() -> &'static TimedCache<Loaded> {
    static C: OnceLock<TimedCache<Loaded>> = OnceLock::new();
    C.get_or_init(Default::default)
}

pub fn cached(key: &str) -> Option<Loaded> {
    loaded_cache().lock().unwrap().get(key).map(|(_, l)| l.clone())
}

/// `keep_empty`: an empty result is a real answer (e.g. nothing up next), not a failed request.
async fn cached_load<F: std::future::Future<Output = Option<Loaded>>>(
    key: &str,
    max_age: i64,
    keep_empty: bool,
    block: F,
) -> Loaded {
    let now = now_ms();
    if let Some((at, v)) = loaded_cache().lock().unwrap().get(key) {
        if now - at < max_age {
            return v.clone();
        }
    }
    match block.await {
        Some(v) => {
            if keep_empty || !v.items.is_empty() {
                loaded_cache().lock().unwrap().insert(key.to_string(), (now, v.clone()));
            }
            v
        }
        None => cached(key).unwrap_or_default(),
    }
}

/// What a row shows the moment it appears, without waiting: the last result, or nothing when it's
/// certain to be empty. None means "still loading" (rows built from local data are never None).
pub fn initial(core: &Core, row: &Row) -> Option<Loaded> {
    let (a, c) = (row.addon.as_ref(), row.catalog.as_ref());
    match row.kind {
        Kind::Catalog => cached_row(a?, c?).map(|l| Loaded::of(l.iter().map(item_of).collect())),
        Kind::Genre | Kind::Latest => cached(&format!(
            "{}|{}",
            row_key(a?, c?),
            row.genre.clone().unwrap_or_default()
        )),
        Kind::Anime => cached(&format!("anime:{}", row_key(a?, c?))),
        Kind::Because => match because_seed(core, &row.r#type) {
            Some(seed) if genre_catalog(&core.addons.list(), &row.r#type).is_some() => {
                cached(&format!("because:{}:{}", row.r#type, seed.meta_id))
            }
            _ => Some(Loaded::default()),
        },
        Kind::UpNext => {
            if up_next_shows(core).is_empty() {
                Some(Loaded::default())
            } else {
                cached(&up_next_key(core))
            }
        }
        Kind::NewEpisodes | Kind::Library | Kind::Downloaded => Some(local(core, row)),
    }
}

/// Contents of a row built from data on this device (updates straight away).
pub fn local(core: &Core, row: &Row) -> Loaded {
    match row.kind {
        Kind::NewEpisodes => {
            let releases = core.upcoming.releases.get();
            Loaded::of(
                new_episodes(core, &releases, now_ms())
                    .iter()
                    .map(|r| {
                        Item::new(
                            "series",
                            &r.meta_id,
                            &r.show_name,
                            r.poster.clone(),
                            Some(episode_label(r, now_ms())),
                        )
                    })
                    .collect(),
            )
        }
        Kind::Library => {
            let started: HashSet<String> = core
                .history
                .entries
                .with(|l| l.iter().map(|e| e.meta_id.clone()).collect());
            let mut items = core.library.items.get();
            items.retain(|i| {
                accepts(&row.r#type, &i.r#type, &i.id) && !started.contains(&i.id) && !core.history.is_watched(&i.id)
            });
            items.sort_by_key(|i| std::cmp::Reverse(i.added_at));
            Loaded::of(
                items
                    .iter()
                    .map(|i| Item::new(&i.r#type, &i.id, &i.name, i.poster.clone(), None))
                    .collect(),
            )
        }
        Kind::Downloaded => Loaded::of(downloaded_items(core)),
        _ => Loaded::default(),
    }
}

/// Completed downloads, one per title, newest first.
pub fn downloaded_items(core: &Core) -> Vec<Item> {
    let _ = core;
    // Filled in once offline downloads are part of the core (see downloads::home_items).
    Vec::new()
}

/// Contents of a row that comes from the network (catalogs, because-you-watched, up next), or of a
/// local row.
pub async fn load(core: &Core, row: &Row) -> Loaded {
    let (a, c) = (row.addon.as_ref(), row.catalog.as_ref());
    match (row.kind, a, c) {
        (Kind::Catalog, Some(a), Some(c)) => Loaded::of(load_row(a, c).await.iter().map(item_of).collect()),
        (Kind::Genre | Kind::Latest, Some(a), Some(c)) => {
            let genre = row.genre.clone();
            cached_load(
                &format!("{}|{}", row_key(a, c), genre.clone().unwrap_or_default()),
                FRESH_MS,
                false,
                async {
                    let list = addon_client::catalog(a, c, None, 0, genre.as_deref()).await.ok()?;
                    Some(Loaded::of(dedupe(list).iter().map(item_of).collect()))
                },
            )
            .await
        }
        (Kind::Anime, Some(a), Some(c)) => {
            cached_load(
                &format!("anime:{}", row_key(a, c)),
                6 * 60 * 60_000,
                false,
                anime_from(a, c),
            )
            .await
        }
        (Kind::Because, _, _) => because(core, &row.r#type).await.unwrap_or_default(),
        (Kind::UpNext, _, _) => up_next(core).await,
        _ => local(core, row),
    }
}

/// The contents of a row for a tab: on the Movies and Series tabs anime is left out; on the Anime
/// tab only anime is kept.
pub fn filter_for_tab(row: &Row, tab: &str, loaded: Loaded) -> Loaded {
    if tab.is_empty() || row.r#type == ANIME {
        return loaded;
    }
    Loaded {
        items: loaded
            .items
            .into_iter()
            .filter(|i| accepts(tab, &i.r#type, &i.id))
            .collect(),
        title: loaded.title,
    }
}

/// The anime in a general catalog's Animation genre. Most of it isn't anime, so this reads six
/// pages, all at once after the first (which tells the page size).
async fn anime_from(a: &Addon, c: &CatalogDef) -> Option<Loaded> {
    let (_, first) = tokio::join!(
        anime_ids::ensure(),
        addon_client::catalog(a, c, None, 0, Some("Animation"))
    );
    let first = first.ok()?;
    let size = first.len() as u32;
    let rest: Vec<MetaPreview> = if size == 0 {
        Vec::new()
    } else {
        join_all((1..6).map(|i| async move {
            addon_client::catalog(a, c, None, i * size, Some("Animation"))
                .await
                .unwrap_or_default()
        }))
        .await
        .into_iter()
        .flatten()
        .collect()
    };
    let mut seen = HashSet::new();
    let items = first
        .iter()
        .chain(rest.iter())
        .filter(|m| anime_ids::is_anime_meta(m))
        .filter(|m| seen.insert(m.id.clone()))
        .take(40)
        .map(item_of)
        .collect();
    Some(Loaded::of(items))
}

/// The title "because you watched" is based on: the one you watched most recently. Anime counts
/// for the anime row only.
pub fn because_seed(core: &Core, t: &str) -> Option<WatchEntry> {
    core.history.entries.with(|l| {
        l.iter()
            .filter(|e| {
                if t == ANIME {
                    anime_ids::is_anime(&e.meta_id)
                } else {
                    e.r#type == t && !anime_ids::is_anime(&e.meta_id)
                }
            })
            .fold(None::<&WatchEntry>, |best, e| match best {
                Some(b) if b.updated_at >= e.updated_at => Some(b),
                _ => Some(e),
            })
            .cloned()
    })
}

/// Map a title's genre to one the catalog filters by ("Science Fiction" → "Sci-Fi").
fn match_genre(g: &str, options: &[String]) -> Option<String> {
    if let Some(o) = options.iter().find(|o| o.eq_ignore_ascii_case(g)) {
        return Some(o.clone());
    }
    let alias = match g.to_lowercase().as_str() {
        "science fiction" | "sci-fi & fantasy" => "Sci-Fi",
        "action & adventure" => "Action",
        "war & politics" => "War",
        "kids" => "Family",
        _ => return None,
    };
    options.iter().any(|o| o == alias).then(|| alias.to_string())
}

/// Popular titles sharing the genres of what you watched last: titles in both of its main genres
/// first. Skips what you've already watched.
async fn because(core: &Core, t: &str) -> Option<Loaded> {
    let seed = because_seed(core, t)?;
    let key = format!("because:{t}:{}", seed.meta_id);
    Some(
        cached_load(&key, FRESH_MS, true, async {
            let m = core.meta(&seed.r#type, &seed.meta_id).await?;
            // Anime recommendations come from an anime catalog (Kitsu); "Animation" says nothing there.
            let (a, c) = genre_catalog(&core.addons.list(), t)?;
            let mut wanted: Vec<String> = Vec::new();
            for g in m
                .genres
                .iter()
                .filter(|g| t != ANIME || (*g != "Animation" && *g != "Anime"))
            {
                if let Some(x) = match_genre(g, &c.genres) {
                    if !wanted.contains(&x) {
                        wanted.push(x);
                    }
                }
            }
            wanted.truncate(2);
            if wanted.is_empty() {
                return None;
            }
            let lists = join_all(wanted.iter().map(|g| {
                let (a, c) = (&a, &c);
                async move { addon_client::catalog(a, c, None, 0, Some(g)).await.unwrap_or_default() }
            }))
            .await;
            let seen: HashSet<String> = core
                .history
                .entries
                .with(|l| l.iter().map(|e| e.meta_id.clone()).collect());
            let mut score: IndexMap<String, (MetaPreview, i32)> = IndexMap::new();
            for p in lists.iter().flatten() {
                score.entry(p.id.clone()).or_insert_with(|| (p.clone(), 0)).1 += 1;
            }
            let mut ranked: Vec<(MetaPreview, i32)> = score
                .into_values()
                .filter(|(p, _)| {
                    p.id != seed.meta_id
                        && !seen.contains(&p.id)
                        && !core.history.is_watched(&p.id)
                        && (t == ANIME || !anime_ids::is_anime_meta(p))
                })
                .collect();
            ranked.sort_by_key(|(_, s)| std::cmp::Reverse(*s)); // stable: keeps popularity order within a score
            let name = if m.name.trim().is_empty() {
                seed.name.clone()
            } else {
                m.name.clone()
            };
            Some(Loaded {
                items: ranked.iter().take(30).map(|(p, _)| item_of(p)).collect(),
                title: Some(format!("Because you watched {name}")),
            })
        })
        .await,
    )
}

/// Series you've finished an episode of lately (and aren't in the middle of an episode of).
fn up_next_shows(core: &Core) -> Vec<String> {
    let in_progress: HashSet<String> = core
        .history
        .continue_watching()
        .into_iter()
        .map(|e| e.meta_id)
        .collect();
    let mut finished: Vec<WatchEntry> = core.history.entries.with(|l| {
        l.iter()
            .filter(|e| e.r#type == "series" && e.finished())
            .cloned()
            .collect()
    });
    finished.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
    let mut seen = HashSet::new();
    finished
        .into_iter()
        .map(|e| e.meta_id)
        .filter(|id| seen.insert(id.clone()))
        .filter(|id| !in_progress.contains(id))
        .take(12)
        .collect()
}

/// Changes whenever an episode is marked watched, so up next is worked out again.
fn up_next_key(core: &Core) -> String {
    let n = core
        .history
        .entries
        .with(|l| l.iter().filter(|e| e.r#type == "series" && e.finished()).count());
    format!("up_next:{n}:{}", up_next_shows(core).join(","))
}

/// The next unwatched, already released episode of each series you've finished an episode of lately.
async fn up_next(core: &Core) -> Loaded {
    let shows = up_next_shows(core);
    cached_load(&up_next_key(core), FRESH_MS, true, async {
        let now = now_ms();
        let gate = Semaphore::new(4);
        let items = join_all(shows.iter().map(|id| {
            let gate = &gate;
            async move {
                let _p = gate.acquire().await;
                let m = core.meta("series", id).await?;
                let mut eps: Vec<&Video> = m.videos.iter().filter(|v| v.season.unwrap_or(0) > 0).collect();
                eps.sort_by_key(|v| (v.season, v.episode));
                let last = eps.iter().rposition(|v| core.history.is_watched(&v.id))?;
                let next = eps[last + 1..].iter().find(|v| !core.history.is_watched(&v.id))?;
                if next.released_at().unwrap_or(i64::MAX) > now {
                    return None;
                }
                let mut sub = format!("S{}E{}", next.season.unwrap_or(0), next.episode.unwrap_or(0));
                if !next.title.trim().is_empty() {
                    sub.push_str(&format!(" · {}", next.title));
                }
                Some(Item::new("series", id, &m.name, m.poster.clone(), Some(sub)))
            }
        }))
        .await;
        Some(Loaded::of(items.into_iter().flatten().collect()))
    })
    .await
}

// --- Upcoming tab ------------------------------------------------------------------------------

/// TMDB's terms ask apps that use its API to say so.
pub const TMDB_NOTICE: &str =
    "Release dates from TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.";

#[derive(Clone, Debug, PartialEq, Default)]
pub struct UpcomingMovies {
    pub movies: Vec<MetaPreview>,
    pub from_tmdb: bool,
}

fn upcoming_cache() -> &'static Mutex<Option<(i64, UpcomingMovies)>> {
    static C: OnceLock<Mutex<Option<(i64, UpcomingMovies)>>> = OnceLock::new();
    C.get_or_init(Default::default)
}

pub fn cached_upcoming() -> Option<UpcomingMovies> {
    upcoming_cache().lock().unwrap().as_ref().map(|(_, r)| r.clone())
}

/// Movies that aren't out yet: from the relay (TMDB, when the relay has a TMDB key) plus any title in
/// the installed movie catalogs whose release date is still ahead.
pub async fn load_upcoming(core: &Core, now: i64) -> UpcomingMovies {
    if let Some((at, r)) = upcoming_cache().lock().unwrap().as_ref() {
        if now - at < 60 * 60_000 {
            return r.clone();
        }
    }
    let (tmdb, from_addons) = tokio::join!(upcoming_from_relay(core), upcoming_from_catalogs(core));
    let mut seen = HashSet::new();
    let mut movies: Vec<MetaPreview> = tmdb
        .clone()
        .unwrap_or_default()
        .into_iter()
        .chain(from_addons)
        .filter(|m| m.released_at().unwrap_or(0) > now && m.poster.is_some())
        .filter(|m| seen.insert(m.id.clone()))
        .collect();
    movies.sort_by_key(|m| m.released_at());
    let r = UpcomingMovies {
        movies,
        from_tmdb: tmdb.is_some(),
    };
    if !r.movies.is_empty() {
        *upcoming_cache().lock().unwrap() = Some((now, r.clone()));
    }
    r
}

async fn upcoming_from_relay(core: &Core) -> Option<Vec<MetaPreview>> {
    let url = format!(
        "{}/upcoming/movie.json",
        core.settings.relay_url().trim_end_matches('/')
    );
    let json = crate::http::get_json(&url).await.ok()?;
    let arr = json
        .get("metas")
        .and_then(|a| a.as_array())
        .cloned()
        .unwrap_or_default();
    Some(
        arr.iter()
            .filter_map(|m| {
                Some(MetaPreview {
                    id: crate::util::opt_str(m, "id")?,
                    r#type: "movie".into(),
                    name: crate::util::opt_string(m, "name"),
                    poster: crate::util::opt_str(m, "poster"),
                    release_info: crate::util::opt_str(m, "releaseInfo"),
                    released: crate::util::opt_str(m, "released"),
                    ..Default::default()
                })
            })
            .collect(),
    )
}

// Popular lists often carry a few films that are announced but not out yet, with their dates.
async fn upcoming_from_catalogs(core: &Core) -> Vec<MetaPreview> {
    let year = Utc::now().year();
    let addons = core.addons.list();
    let plain: Vec<(&Addon, &CatalogDef)> = addons
        .iter()
        .flat_map(|a| {
            a.catalogs
                .iter()
                .filter(|c| !c.requires_extra && effective_type(c) == "movie")
                .map(move |c| (a, c))
        })
        .collect();
    // Year catalogs (Cinemeta's "New"): this year's and next year's.
    let by_year: Vec<(&Addon, &CatalogDef, String)> = addons
        .iter()
        .flat_map(|a| {
            a.catalogs
                .iter()
                .filter(|c| c.r#type == "movie" && c.requires_extra)
                .flat_map(move |c| {
                    [year, year + 1]
                        .into_iter()
                        .map(|y| y.to_string())
                        .filter(|y| c.genres.contains(y))
                        .map(move |y| (a, c, y))
                })
        })
        .collect();
    let (a, b) =
        tokio::join!(
            join_all(plain.iter().map(|(a, c)| load_row(a, c))),
            join_all(by_year.iter().map(|(a, c, y)| async move {
                addon_client::catalog(a, c, None, 0, Some(y)).await.unwrap_or_default()
            }))
        );
    a.into_iter()
        .chain(b)
        .flatten()
        .filter(|m| m.r#type == "movie")
        .collect()
}

const MONTHS: [&str; 12] = [
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
];

/// Release dates are calendar days (TMDB and Cinemeta give midnight UTC), so read them in UTC;
/// otherwise a 18 December release would show as the 17th west of Greenwich.
fn utc_day(ms: i64) -> chrono::NaiveDate {
    Utc.timestamp_millis_opt(ms)
        .single()
        .map(|d| d.date_naive())
        .unwrap_or_default()
}

/// "Dec 18".
pub fn short_date(ms: i64) -> String {
    utc_day(ms).format("%b %-d").to_string()
}

/// "Fri, Dec 18, 2026".
pub fn long_date(ms: i64) -> String {
    utc_day(ms).format("%a, %b %-d, %Y").to_string()
}

/// Movies grouped by month ("December 2026"), each with its date as the poster's subtitle.
pub fn by_month(movies: &[MetaPreview]) -> Vec<(String, Vec<MetaPreview>)> {
    let mut groups: std::collections::BTreeMap<(i32, u32), Vec<MetaPreview>> = Default::default();
    for m in movies {
        let Some(at) = m.released_at() else { continue };
        let d = utc_day(at);
        let mut m = m.clone();
        m.release_info = Some(short_date(at));
        groups.entry((d.year(), d.month())).or_default().push(m);
    }
    groups
        .into_iter()
        .map(|((y, mo), list)| (format!("{} {y}", MONTHS[mo as usize - 1]), list))
        .collect()
}

/// The next episode of each series in your library that hasn't aired yet.
pub fn library_episodes(core: &Core, now: i64) -> Vec<Item> {
    let mut seen = HashSet::new();
    core.upcoming
        .upcoming(now)
        .into_iter()
        .filter(|r| seen.insert(r.meta_id.clone()))
        .map(|r| {
            let date = Local
                .timestamp_millis_opt(r.released_at)
                .single()
                .map(|d| d.format("%b %-d").to_string())
                .unwrap_or_default();
            let sub = [r.code(), date]
                .into_iter()
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>()
                .join(" · ");
            Item::new("series", &r.meta_id, &r.show_name, r.poster.clone(), Some(sub))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::addon_client::parse_manifest;
    use crate::platform::TestPlatform;
    use serde_json::json;
    use std::sync::Arc;

    fn core() -> (tempfile::TempDir, Arc<Core>) {
        let dir = tempfile::tempdir().unwrap();
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let c = Core::new(Arc::new(TestPlatform::new(dir.path())), rt.handle().clone());
        std::mem::forget(rt);
        (dir, c)
    }

    fn addons() -> Vec<Addon> {
        vec![
            parse_manifest(
                "https://cinemeta/manifest.json",
                &json!({"id": "cinemeta", "name": "Cinemeta", "catalogs": [
                    {"type": "movie", "id": "top", "name": "Popular", "extra": [{"name": "genre", "options": ["Action", "Comedy", "Animation", "Sci-Fi"]}]},
                    {"type": "movie", "id": "year", "name": "New", "extra": [{"name": "genre", "options": [Utc::now().year().to_string()], "isRequired": true}]},
                    {"type": "series", "id": "top", "name": "Popular", "extra": [{"name": "genre", "options": ["Drama", "Animation"]}]}
                ]}),
            ),
            parse_manifest(
                "https://trakt/manifest.json",
                &json!({"id": "trakt", "name": "Trakt", "catalogs": [{"type": "trakt", "id": "trending-movies", "name": "trakt - Trending movies"}]}),
            ),
        ]
    }

    #[test]
    fn builds_rows() {
        let (_d, c) = core();
        let rows = all_rows(&c, &addons());
        let keys: Vec<&str> = rows.iter().map(|r| r.key.as_str()).collect();
        assert_eq!(
            &keys[..5],
            &[
                "up_next",
                "new_episodes",
                "because:movie",
                "because:series",
                "because:anime"
            ]
        );
        let trakt = rows
            .iter()
            .find(|r| r.key == "cat:https://trakt/manifest.json|trakt|trending-movies")
            .unwrap();
        assert_eq!(trakt.name, "Trending movies · Trakt");
        assert_eq!(trakt.r#type, "movie");
        assert_eq!(trakt.title(""), "Trending movies · Trakt");
        let latest = rows.iter().find(|r| r.kind == Kind::Latest).unwrap();
        assert_eq!(latest.title(""), format!("New in {} · Movies", Utc::now().year()));
        assert!(rows.iter().any(|r| r.key == "anime:series"));
        assert!(rows.iter().any(|r| r.key == "genre:movie:Action"));
        assert!(!rows.iter().any(|r| r.key == "genre:movie:Horror")); // not in the catalog's options
        let genre = rows.iter().find(|r| r.key == "genre:movie:Action").unwrap();
        assert_eq!(genre.title(""), "Action movies");
        // Order and switches.
        let up = rows.iter().find(|r| r.key == "because:movie").unwrap();
        move_row(&c, &rows, up, true);
        let rows2 = all_rows(&c, &addons());
        assert_eq!(rows2[1].key, "because:movie");
        set_on(&c, &rows2[0], false);
        assert!(!rows_for_tab(&c, &addons(), "").iter().any(|r| r.key == "up_next"));
        assert!(rows_for_tab(&c, &addons(), "movie")
            .iter()
            .all(|r| r.r#type.is_empty() || r.r#type == "movie"));
        reset(&c);
        assert_eq!(all_rows(&c, &addons())[0].key, "up_next");
    }

    #[test]
    fn keeps_user_order_with_new_rows() {
        let r = |k: &str| Row::new(k, Kind::Library, "", k, "");
        let out = apply_order(vec![r("a"), r("b"), r("c"), r("d")], &["c".into(), "a".into()]);
        let keys: Vec<_> = out.iter().map(|r| r.key.as_str()).collect();
        assert_eq!(keys, vec!["c", "d", "a", "b"]); // "d" follows "c", its predecessor in the defaults
    }

    #[test]
    fn genres_and_dates() {
        assert_eq!(
            match_genre("Science Fiction", &["Sci-Fi".into()]).as_deref(),
            Some("Sci-Fi")
        );
        assert_eq!(match_genre("drama", &["Drama".into()]).as_deref(), Some("Drama"));
        assert_eq!(match_genre("Kids", &["Drama".into()]), None);
        let ms = crate::util::parse_iso_ms("2026-12-18T00:00:00.000Z").unwrap();
        assert_eq!(short_date(ms), "Dec 18");
        assert_eq!(long_date(ms), "Fri, Dec 18, 2026");
        let m = MetaPreview {
            id: "tt1".into(),
            released: Some("2026-12-18T00:00:00.000Z".into()),
            ..Default::default()
        };
        let g = by_month(&[m]);
        assert_eq!(g[0].0, "December 2026");
        assert_eq!(g[0].1[0].release_info.as_deref(), Some("Dec 18"));
    }
}
