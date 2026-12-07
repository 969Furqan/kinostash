//! The downloader, shared by Android (run inside a foreground service) and desktop. Works through
//! the queue in the download store: at most [MAX_ACTIVE] at a time, pausing while you stream or
//! without an allowed network, retrying with backoff, saving subtitles.

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::{anyhow, bail, Result};
use futures::StreamExt;
use serde_json::{json, Value};
use std::io::Write;
use tokio::task::JoinHandle;

use super::{subtitles, DownloadItem, DownloadStatus, MAX_ACTIVE};
use crate::core::Core;
use crate::re;
use crate::server::urls::{torrent_url, BASE_URL};
use crate::util::{now_ms, replace_file};

pub const STREAMING_NOTE: &str = "Paused while you're streaming";
const SPEED_KEYS: [&str; 2] = ["btDownloadSpeedSoftLimit", "btDownloadSpeedHardLimit"];
/// 100 MB/s, i.e. effectively uncapped.
const BOOST_SPEED: i64 = 100 * 1024 * 1024;

/// What each app does around the engine (notification on Android, window title on desktop).
pub trait DownloadHost: Send + Sync + 'static {
    /// Nothing left to do. Return true to stop the engine (false: keep waiting).
    fn on_idle(&self) -> bool;
    /// Progress update for the active downloads.
    fn on_active(&self, active: &[DownloadItem]);
    /// A download completed.
    fn on_finished(&self, title: &str);
}

#[derive(Default)]
struct Jobs {
    running: Option<JoinHandle<()>>,
    jobs: HashMap<String, JoinHandle<()>>,
    stats: HashMap<String, JoinHandle<()>>,
    retry_at: HashMap<String, i64>,
    failures: HashMap<String, u32>,
}

pub struct DownloadEngine {
    core: Arc<Core>,
    host: Arc<dyn DownloadHost>,
    state: Mutex<Jobs>,
    // Stremio's server caps torrent speed by default (soft ~1.6 MB/s, hard ~2.5 MB/s): plenty for
    // watching, but it would limit downloads. While downloads run we raise those caps and put the
    // previous values back afterwards. Caps apply to torrents the server starts after the change.
    saved_caps: Mutex<Option<Value>>,
    /// For the local streaming server (never through a proxy).
    http: reqwest::Client,
    /// For direct links (follows the system's proxy settings).
    remote: reqwest::Client,
}

impl DownloadEngine {
    pub fn new(core: Arc<Core>, host: Arc<dyn DownloadHost>) -> Arc<Self> {
        let builder = || {
            reqwest::Client::builder()
                .connect_timeout(Duration::from_secs(30))
                .read_timeout(Duration::from_secs(120)) // the server may wait a while for torrent pieces
                .user_agent(crate::http::USER_AGENT)
        };
        let http = builder().no_proxy().build().expect("client");
        let remote = builder().build().expect("client");
        Arc::new(Self {
            core,
            host,
            state: Mutex::new(Jobs::default()),
            saved_caps: Mutex::new(None),
            http,
            remote,
        })
    }

    /// Start working through the queue (no-op if already running).
    pub fn ensure_running(self: &Arc<Self>) {
        let mut st = self.state.lock().unwrap();
        if st.running.as_ref().is_some_and(|h| !h.is_finished()) {
            return;
        }
        let me = self.clone();
        st.running = Some(self.core.rt.spawn(async move { me.run_loop().await }));
    }

    pub fn is_running(&self) -> bool {
        self.state
            .lock()
            .unwrap()
            .running
            .as_ref()
            .is_some_and(|h| !h.is_finished())
    }

    /// Stop all transfers (the app/service is going away).
    pub fn shutdown(self: &Arc<Self>) {
        let ids: Vec<String> = {
            let mut st = self.state.lock().unwrap();
            if let Some(h) = st.running.take() {
                h.abort();
            }
            st.jobs.keys().cloned().collect()
        };
        for id in ids {
            self.stop_job(&id);
        }
        if self.saved_caps.lock().unwrap().is_some() {
            let me = self.clone();
            self.core.rt.spawn(async move { me.restore_server_speed().await });
        }
        self.core.downloads.store.flush(true);
    }

    async fn run_loop(self: Arc<Self>) {
        let store = &self.core.downloads.store;
        let mut last_flush = 0;
        loop {
            self.schedule();
            let now = now_ms();
            if now - last_flush > 5_000 {
                store.flush(false);
                last_flush = now;
            }
            let active: Vec<DownloadItem> = store
                .items
                .with(|l| l.iter().filter(|d| d.status.is_active()).cloned().collect());
            let jobs_running = self.state.lock().unwrap().jobs.values().any(|h| !h.is_finished());
            if active.is_empty() && !jobs_running {
                store.flush(true);
                self.restore_server_speed().await;
                if self.host.on_idle() {
                    return;
                }
            } else {
                self.host.on_active(&active);
            }
            tokio::time::sleep(Duration::from_secs(1)).await;
        }
    }

    fn stop_job(&self, id: &str) {
        let mut st = self.state.lock().unwrap();
        if let Some(h) = st.stats.remove(id) {
            h.abort();
        }
        if let Some(h) = st.jobs.remove(id) {
            h.abort();
        }
        drop(st);
        self.core.downloads.store.update(id, false, |d| {
            d.peers = -1;
            d.torrent_speed = 0;
        });
    }

    fn schedule(self: &Arc<Self>) {
        let downloads = &self.core.downloads;
        let store = &downloads.store;
        let items = store.items.get();
        // Stop transfers for anything paused, finished or deleted.
        let running: Vec<String> = self.state.lock().unwrap().jobs.keys().cloned().collect();
        for id in running {
            if !items.iter().any(|d| d.id == id && d.status.is_active()) {
                self.stop_job(&id);
            }
        }
        let net_ok = downloads.network_allowed();
        let streaming = downloads.streaming.get();
        let mut active: Vec<&DownloadItem> = items.iter().filter(|d| d.status.is_active()).collect();
        active.sort_by_key(|d| d.added_at);
        for (index, item) in active.into_iter().enumerate() {
            if streaming {
                // Give the video being watched all the bandwidth; resume when the player closes.
                self.stop_job(&item.id);
                if item.status != DownloadStatus::Queued || item.error.as_deref() != Some(STREAMING_NOTE) {
                    store.update(&item.id, false, |d| {
                        d.status = DownloadStatus::Queued;
                        d.speed = 0;
                        d.error = Some(STREAMING_NOTE.into());
                    });
                }
            } else if !net_ok {
                self.stop_job(&item.id);
                if item.status != DownloadStatus::WaitingForWifi {
                    store.update(&item.id, false, |d| {
                        d.status = DownloadStatus::WaitingForWifi;
                        d.speed = 0;
                    });
                }
            } else if index >= MAX_ACTIVE {
                self.stop_job(&item.id);
                if item.status != DownloadStatus::Queued {
                    store.update(&item.id, false, |d| {
                        d.status = DownloadStatus::Queued;
                        d.speed = 0;
                    });
                }
            } else {
                let mut st = self.state.lock().unwrap();
                if st.jobs.get(&item.id).is_some_and(|h| !h.is_finished()) {
                    continue;
                }
                if st.retry_at.get(&item.id).copied().unwrap_or(0) > now_ms() {
                    continue;
                }
                let me = self.clone();
                let id = item.id.clone();
                let h = self.core.rt.spawn(async move {
                    me.download(&id).await;
                    me.state.lock().unwrap().jobs.remove(&id);
                });
                st.jobs.insert(item.id.clone(), h);
            }
        }
    }

    async fn post_settings(&self, body: &Value) -> Result<()> {
        self.http.post(format!("{BASE_URL}/settings")).json(body).send().await?;
        Ok(())
    }

    async fn boost_server_speed(&self) {
        if self.saved_caps.lock().unwrap().is_some() {
            return;
        }
        let result = async {
            let current: Value = self
                .http
                .get(format!("{BASE_URL}/settings"))
                .send()
                .await?
                .json()
                .await?;
            let values = current.get("values").cloned().unwrap_or(json!({}));
            let mut saved = serde_json::Map::new();
            for k in SPEED_KEYS {
                saved.insert(k.into(), values.get(k).cloned().unwrap_or(Value::Null));
            }
            self.post_settings(
                &json!({"btDownloadSpeedSoftLimit": BOOST_SPEED, "btDownloadSpeedHardLimit": BOOST_SPEED}),
            )
            .await?;
            *self.saved_caps.lock().unwrap() = Some(Value::Object(saved));
            Ok::<_, anyhow::Error>(())
        }
        .await;
        if let Err(e) = result {
            log::warn!("DownloadEngine: couldn't raise server speed caps {e}");
        }
    }

    async fn restore_server_speed(&self) {
        let Some(saved) = self.saved_caps.lock().unwrap().take() else {
            return;
        };
        let body: serde_json::Map<String, Value> = saved
            .as_object()
            .into_iter()
            .flatten()
            .filter(|(_, v)| !v.is_null())
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();
        if !body.is_empty() {
            if let Err(e) = self.post_settings(&Value::Object(body)).await {
                log::warn!("DownloadEngine: couldn't restore server speed caps {e}");
            }
        }
    }

    async fn resolve_url(&self, item: &DownloadItem) -> Result<String> {
        if !item.source_url.starts_with(BASE_URL) {
            return Ok(item.source_url.clone());
        }
        // Torrent: make sure Stremio's streaming server is up, then read the whole file from it.
        self.core.server.ensure_running().await?;
        self.boost_server_speed().await;
        let hash = item.info_hash.as_deref().ok_or_else(|| anyhow!("missing info hash"))?;
        Ok(torrent_url(hash, item.file_idx, &item.trackers, true))
    }

    async fn download(self: &Arc<Self>, id: &str) {
        let store = &self.core.downloads.store;
        let Some(start) = store.get(id) else { return };
        let dir = self.core.downloads.item_dir(id);
        let _ = std::fs::create_dir_all(&dir);
        let part = dir.join("download.part");
        let result = self.transfer(id, &start, &part).await;
        let mut st = self.state.lock().unwrap();
        if let Some(h) = st.stats.remove(id) {
            h.abort();
        }
        drop(st);
        store.update(id, false, |d| {
            d.peers = -1;
            d.torrent_speed = 0;
        });
        let Err(err) = result else { return };
        let Some(current) = store.get(id) else { return };
        if !current.status.is_active() {
            return; // stopped because it was paused/deleted
        }
        let part_len = std::fs::metadata(&part).map(|m| m.len() as i64).unwrap_or(0);
        // Stopped on purpose (streaming started / Wi-Fi lost): not a failure, no retry backoff.
        if self.core.downloads.streaming.get() || !self.core.downloads.network_allowed() {
            store.update(id, false, |d| {
                d.bytes_done = part_len;
                d.speed = 0;
            });
            return;
        }
        let count = {
            let mut st = self.state.lock().unwrap();
            let c = st.failures.entry(id.to_string()).or_insert(0);
            *c += 1;
            let count = *c;
            if count < 8 {
                st.retry_at.insert(id.to_string(), now_ms() + 10_000 * count as i64);
            }
            count
        };
        log::warn!("DownloadEngine: download {id} failed (attempt {count}): {err}");
        if count >= 8 {
            store.update(id, true, |d| {
                d.status = DownloadStatus::Failed;
                d.speed = 0;
                d.error = Some(err.to_string());
            });
        } else {
            store.update(id, true, |d| {
                d.status = DownloadStatus::Queued;
                d.speed = 0;
                d.bytes_done = part_len;
                d.error = Some(format!("Retrying… ({err})"));
            });
        }
    }

    async fn transfer(self: &Arc<Self>, id: &str, start: &DownloadItem, part: &Path) -> Result<()> {
        let store = &self.core.downloads.store;
        store.update(id, true, |d| {
            d.status = DownloadStatus::Downloading;
            d.error = None;
        });
        // Default-language subtitles go along with the video, for offline playback.
        {
            let core = self.core.clone();
            let item = start.clone();
            self.core.rt.spawn(async move {
                subtitles::fetch(&core, &item).await;
            });
        }
        let url = self.resolve_url(start).await?;
        let mut done = std::fs::metadata(part).map(|m| m.len() as i64).unwrap_or(0);
        if let Some(hash) = start.info_hash.clone() {
            let me = self.clone();
            let (id2, url2) = (id.to_string(), url.clone());
            let h = self
                .core
                .rt
                .spawn(async move { me.poll_torrent_stats(&id2, &url2, &hash).await });
            if let Some(old) = self.state.lock().unwrap().stats.insert(id.to_string(), h) {
                old.abort();
            }
        }
        let client = if url.starts_with(BASE_URL) {
            &self.http
        } else {
            &self.remote
        };
        let resp = client
            .get(&url)
            .header("Range", format!("bytes={done}-"))
            .send()
            .await?;
        let code = resp.status().as_u16();
        let content_type = resp
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);
        if code == 416 && done > 0 {
            // we already have everything
            return self.finish(id, part, done, content_type.as_deref());
        }
        if !resp.status().is_success() {
            bail!("HTTP {code}");
        }
        let append = code == 206 && done > 0;
        if !append {
            done = 0; // server ignored the range: start over
        }
        let length = resp.content_length().map(|l| l as i64).unwrap_or(-1);
        let total = if code == 206 {
            resp.headers()
                .get("content-range")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.rsplit('/').next())
                .and_then(|v| v.parse().ok())
                .unwrap_or(done + length)
        } else {
            length
        };
        store.update(id, true, |d| {
            if total > 0 {
                d.bytes_total = total;
            }
            d.bytes_done = done;
        });
        // Plain file writes: each chunk is on disk once written, even if the task is cancelled
        // (pause/delete), so resuming continues from it.
        let mut out = if append {
            std::fs::OpenOptions::new().append(true).open(part)?
        } else {
            std::fs::File::create(part)?
        };
        let mut body = resp.bytes_stream();
        let mut last_tick = now_ms();
        let mut since_tick = 0i64;
        while let Some(chunk) = body.next().await {
            let chunk = chunk?;
            out.write_all(&chunk)?;
            done += chunk.len() as i64;
            since_tick += chunk.len() as i64;
            let now = now_ms();
            if now - last_tick >= 1_000 {
                let speed = since_tick * 1000 / (now - last_tick);
                last_tick = now;
                since_tick = 0;
                self.state.lock().unwrap().failures.remove(id); // making progress
                store.update(id, false, |d| {
                    d.bytes_done = done;
                    d.speed = speed;
                    d.status = DownloadStatus::Downloading;
                    d.error = None;
                });
                if !store.get(id).is_some_and(|d| d.status.is_active()) {
                    return Ok(()); // paused / deleted
                }
            }
        }
        out.flush()?;
        drop(out);
        if total > 0 && done < total {
            bail!("Connection ended early ({done}/{total})");
        }
        self.finish(id, part, done, content_type.as_deref())
    }

    /// Poll the streaming server's torrent stats so the UI can show peers/speed while data trickles in.
    async fn poll_torrent_stats(&self, id: &str, stream_url: &str, hash: &str) {
        let base = stream_url
            .split('?')
            .next()
            .unwrap_or("")
            .split(&format!("/{hash}"))
            .next()
            .unwrap_or("")
            .to_string();
        let started = now_ms();
        let store = &self.core.downloads.store;
        loop {
            if let Ok(r) = self.http.get(format!("{base}/{hash}/stats.json")).send().await {
                if r.status().is_success() {
                    if let Ok(o) = r.json::<Value>().await {
                        let peers = o.get("peers").and_then(|v| v.as_i64()).unwrap_or(-1);
                        let speed = o.get("downloadSpeed").and_then(|v| v.as_f64()).unwrap_or(0.0) as i64;
                        let stalled = store.get(id).is_some_and(|d| d.bytes_done == 0) && now_ms() - started > 180_000;
                        store.update(id, false, |d| {
                            d.peers = peers;
                            d.torrent_speed = speed;
                            if stalled && peers <= 0 {
                                d.error =
                                    Some("No peers found for this torrent yet. Try a stream with more seeders.".into());
                            }
                        });
                    }
                }
            }
            tokio::time::sleep(Duration::from_secs(3)).await;
        }
    }

    fn finish(self: &Arc<Self>, id: &str, part: &Path, size: i64, content_type: Option<&str>) -> Result<()> {
        let store = &self.core.downloads.store;
        let Some(item) = store.get(id) else { return Ok(()) };
        let ext = extension_for(&item, content_type);
        let base_name = match item.filename.as_deref() {
            Some(f) => f.rsplit_once('.').map(|(b, _)| b).unwrap_or(f).to_string(),
            None => item.title.clone(),
        };
        let mut base: String = re!(r#"[\\/:*?"<>|]"#)
            .replace_all(&base_name, "_")
            .trim()
            .chars()
            .take(120)
            .collect();
        if base.trim().is_empty() {
            base = "video".into();
        }
        let target = part.with_file_name(format!("{base}.{ext}"));
        replace_file(part, &target).map_err(|e| anyhow!("Couldn't save file: {e}"))?;
        store.update(id, true, |d| {
            d.status = DownloadStatus::Completed;
            d.file_path = Some(target.to_string_lossy().to_string());
            d.bytes_done = size;
            d.bytes_total = size;
            d.speed = 0;
            d.error = None;
        });
        self.state.lock().unwrap().failures.remove(id);
        self.host.on_finished(&item.title);
        // Tell the streaming server we're done with this torrent, so its own cached copy is no longer
        // protected and its cache cleaner can free the space (we keep our own copy of the file).
        if let Some(hash) = item.info_hash.clone() {
            let others = store.items.with(|l| {
                l.iter()
                    .any(|d| d.info_hash.as_deref() == Some(&hash) && d.id != item.id && d.status.is_active())
            });
            if !others {
                let http = self.http.clone();
                self.core.rt.spawn(async move {
                    if let Err(e) = http.get(format!("{BASE_URL}/{hash}/remove")).send().await {
                        log::warn!("DownloadEngine: couldn't release torrent {hash}: {e}");
                    }
                });
            }
        }
        Ok(())
    }
}

fn extension_for(item: &DownloadItem, content_type: Option<&str>) -> String {
    if let Some(ext) = item
        .filename
        .as_deref()
        .and_then(|f| f.rsplit_once('.'))
        .map(|(_, e)| e)
        .filter(|e| (2..=4).contains(&e.len()))
    {
        return ext.to_lowercase();
    }
    match content_type
        .map(|c| c.split(';').next().unwrap_or("").trim().to_lowercase())
        .as_deref()
    {
        Some("video/mp4") => "mp4".into(),
        Some("video/webm") => "webm".into(),
        Some("video/x-msvideo") => "avi".into(),
        Some("video/mp2t") => "ts".into(),
        _ => {
            let path = item.source_url.split('?').next().unwrap_or("");
            let last = path.rsplit('/').next().unwrap_or("");
            last.rsplit_once('.')
                .map(|(_, e)| e.to_string())
                .filter(|e| (2..=4).contains(&e.len()))
                .unwrap_or_else(|| "mkv".into())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extensions() {
        let mut d = DownloadItem {
            filename: Some("Movie.2024.MKV".into()),
            ..Default::default()
        };
        assert_eq!(extension_for(&d, None), "mkv");
        d.filename = None;
        d.source_url = "https://x/y/file.mp4?token=1".into();
        assert_eq!(extension_for(&d, Some("application/octet-stream")), "mp4");
        assert_eq!(extension_for(&d, Some("video/webm; charset=x")), "webm");
        d.source_url = "http://127.0.0.1:11470/abc/-1".into();
        assert_eq!(extension_for(&d, None), "mkv");
    }
}
