# Privacy policy

Kinostash has no accounts of its own, no analytics, no telemetry and no ads. It collects nothing
about you. The only network connections it makes are the ones below, each made because you use the
feature or set it up.

| What | Who it talks to | When |
| --- | --- | --- |
| Catalogs, metadata, streams and subtitles | The Stremio addons you have installed. Cinemeta, Torrentio and OpenSubtitles are installed by default and can be removed. | When you browse, search or play |
| Torrent streaming and downloads | Torrent trackers and peers, through the streaming server running on your own device | When you play or download a torrent stream |
| Streaming server | Downloads Stremio's streaming server from `dl.strem.io` and, on desktop, the Node.js runtime from `nodejs.org` | On first start and when they have updates |
| Stremio account (optional) | `api.strem.io`, to sign in and sync your library and watched episodes ([Stremio's privacy policy](https://www.stremio.com/privacy)) | Only if you sign in |
| App updates | GitHub (`api.github.com`, `github.com`), to check this repository's releases and download new versions | Periodically, and when you press Check for updates |
| Anime tab | GitHub (`raw.githubusercontent.com`), to download the public anime id list from the [anime-lists](https://github.com/Fribb/anime-lists) project | About once a week |
| Upcoming tab | The relay (see below), which asks TMDB for unreleased movies and caches the answer. Nothing about you is sent along | When you open the Upcoming tab |
| Groups and watch parties (optional) | The group relay (by default `kinostash-relay.969-furqan.workers.dev`, which you can change in Settings) | Only if you create or join a group |

Group data (members, shared downloads, watch-party state and chat) is encrypted on your device with
a key made from the group's name and password, so the relay can't read it. The relay sees only an
anonymous group id, encrypted messages and the IP address you connect from, and stores the latest
encrypted state of each group so members can catch up.

Your settings, history, library and downloads stay on your device. Uninstalling Kinostash removes the
app; its data folders (`%APPDATA%\Kinostash` and `%LOCALAPPDATA%\Kinostash` on Windows,
`~/.local/share/kinostash` and `~/.cache/kinostash` on Linux) can be deleted to remove the rest. On
Android, uninstalling removes everything.
