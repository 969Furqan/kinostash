# Kinostash relay

Passes messages between members of Kinostash groups (shared downloads, watch parties) and keeps
each group's state. Apps encrypt everything with the group key (AES-256-GCM) before sending it,
so the relay only ever stores and forwards ciphertext. It never sees video.

## Deploy on Cloudflare (free)

The repository's `Relay` GitHub workflow deploys this folder whenever it changes. It needs two
repository secrets:

- `CLOUDFLARE_ACCOUNT_ID`: Cloudflare dashboard → Workers & Pages → Account ID (right side).
- `CLOUDFLARE_API_TOKEN`: My Profile → API Tokens → Create Token → template "Edit Cloudflare Workers".

The workflow log prints the relay's address (`https://kinostash-relay.<you>.workers.dev`).

Optional: a `TMDB_API_KEY` secret fills the app's Upcoming tab with unreleased movies
(`/upcoming/movie.json`). Get a free key at themoviedb.org → Settings → API (either the "API Key"
or the "API Read Access Token" works). The key stays on the relay; the app never sees it.

## Self-host

```
npm install
PORT=8787 DATA_DIR=./data TMDB_API_KEY=... node server.mjs
```

Put it behind HTTPS and enter its address in Kinostash → Groups → "Set relay address".

## Protocol

See `src/room.js`. `npm test` runs an end-to-end test against the self-hosted server.
