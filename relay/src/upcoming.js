// Unreleased movies (with release dates) from TMDB, as a Stremio catalog response ({ metas: [...] }).
// Needs a free TMDB key in TMDB_API_KEY: either the v3 "API key" or the v4 "API Read Access Token".
// Titles get their IMDb id so the app can open them like any other title; ones without one are skipped.

const DAY = 86_400_000;
const IMG = "https://image.tmdb.org/t/p/";
export const UPCOMING_TTL_S = 6 * 3600;

export async function upcomingMovies(key, fetchImpl = fetch, now = Date.now()) {
  const bearer = key.length > 60; // v4 read tokens are long JWTs; v3 keys are 32 hex characters
  const get = async (path, params = {}) => {
    const u = new URL("https://api.themoviedb.org/3" + path);
    for (const [k, v] of Object.entries(params)) u.searchParams.set(k, v);
    if (!bearer) u.searchParams.set("api_key", key);
    const r = await fetchImpl(u.toString(), bearer ? { headers: { Authorization: `Bearer ${key}` } } : {});
    if (!r.ok) throw new Error(`TMDB ${r.status}`);
    return r.json();
  };
  const from = new Date(now + DAY).toISOString().slice(0, 10);
  const to = new Date(now + 365 * DAY).toISOString().slice(0, 10);
  const pages = await Promise.all([1, 2].map((page) => get("/discover/movie", {
    "primary_release_date.gte": from, "primary_release_date.lte": to,
    sort_by: "popularity.desc", include_adult: "false", page: String(page),
  })));
  // At most 40 titles: one IMDb lookup each keeps a Cloudflare Worker under its 50-subrequest limit.
  const movies = pages.flatMap((p) => p.results || []).filter((m) => m.release_date && m.poster_path).slice(0, 40);
  const ids = await Promise.all(movies.map((m) => get(`/movie/${m.id}/external_ids`).then((x) => x.imdb_id).catch(() => null)));
  const metas = [];
  const seen = new Set();
  movies.forEach((m, i) => {
    const imdb = ids[i];
    if (!imdb || !imdb.startsWith("tt") || seen.has(imdb)) return;
    seen.add(imdb);
    metas.push({
      id: imdb, imdb_id: imdb, type: "movie", name: m.title,
      poster: IMG + "w342" + m.poster_path,
      background: m.backdrop_path ? IMG + "w1280" + m.backdrop_path : undefined,
      description: m.overview || undefined,
      released: m.release_date + "T00:00:00.000Z",
      releaseInfo: m.release_date.slice(0, 4),
    });
  });
  metas.sort((a, b) => a.released.localeCompare(b.released));
  return { metas };
}
