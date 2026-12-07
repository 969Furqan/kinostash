//! Keeps Stremio's `server.js` up to date without app updates.
//!
//! - Baseline: a pinned version with a known SHA-256, downloaded on first use.
//! - Updates: the version Stremio ships is read from Stremio Service's public Cargo.toml (Stremio's
//!   own server package), then downloaded from dl.strem.io over HTTPS and sanity-checked.
//! - Safety: a new version is only a *candidate* until it has started successfully once. If it
//!   fails, it is blacklisted and the last working version is used again.

use std::cmp::Ordering;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use anyhow::{bail, Context, Result};

use crate::prefs::Prefs;
use crate::re;
use crate::util::{now_ms, replace_file};

pub const BASELINE_VERSION: &str = "v4.21.1";
pub const BASELINE_SHA256: &str = "405eb494d6708406a30e716c3cfb5abae7a5e9c7a8b79446d64c3f821385930f";
const STREMIO_SERVICE_CARGO_TOML: &str = "https://raw.githubusercontent.com/Stremio/stremio-service/master/Cargo.toml";
const CHECK_INTERVAL_MS: i64 = 12 * 60 * 60 * 1000;
const KEY_GOOD: &str = "good";
const KEY_CANDIDATE: &str = "candidate";
const KEY_BAD: &str = "bad";
const KEY_LAST_CHECK: &str = "last_check";

pub fn server_url(version: &str) -> String {
    format!("https://dl.strem.io/server/{version}/desktop/server.js")
}

fn normalize(v: &str) -> String {
    if v.starts_with('v') {
        v.to_string()
    } else {
        format!("v{v}")
    }
}

fn parts(v: &str) -> (i64, i64, i64) {
    let p: Vec<i64> = v
        .trim_start_matches('v')
        .split('.')
        .map(|x| x.parse().unwrap_or(0))
        .collect();
    (
        p.first().copied().unwrap_or(0),
        p.get(1).copied().unwrap_or(0),
        p.get(2).copied().unwrap_or(0),
    )
}

pub fn compare(a: &str, b: &str) -> Ordering {
    parts(a).cmp(&parts(b))
}

pub struct ServerUpdater {
    prefs: Arc<Prefs>,
    bin_dir: PathBuf,
}

impl ServerUpdater {
    pub fn new(prefs: Arc<Prefs>, bin_dir: PathBuf) -> Self {
        Self { prefs, bin_dir }
    }

    /// Last version that started successfully (None until the first successful start).
    pub fn good_version(&self) -> Option<String> {
        self.prefs.get_string(KEY_GOOD)
    }
    /// Newer version downloaded and waiting to be tried on the next server start.
    pub fn candidate_version(&self) -> Option<String> {
        self.prefs.get_string(KEY_CANDIDATE)
    }
    fn bad_versions(&self) -> Vec<String> {
        self.prefs.get_string_set(KEY_BAD).unwrap_or_default()
    }

    pub fn file(&self, version: &str) -> PathBuf {
        self.bin_dir.join(format!("server-{version}.js"))
    }

    /// Versions to try, newest first. Downloads the pinned baseline if nothing usable is on disk.
    pub async fn launch_order(&self) -> Result<Vec<(String, PathBuf)>> {
        std::fs::create_dir_all(&self.bin_dir)?;
        let mut order = Vec::new();
        let bad = self.bad_versions();
        let candidate = self.candidate_version();
        let good = self.good_version();
        if let Some(c) = candidate.clone().filter(|c| !bad.contains(c) && self.file(c).exists()) {
            order.push((c.clone(), self.file(&c)));
        }
        if let Some(g) = good
            .clone()
            .filter(|g| Some(g) != candidate.as_ref() && self.file(g).exists())
        {
            order.push((g.clone(), self.file(&g)));
        }
        // Last resort: the pinned, checksum-verified baseline. Only downloaded when nothing that
        // is known to work is on disk (so being offline never blocks an installed version).
        if !order.iter().any(|(v, _)| v == BASELINE_VERSION) {
            let have_good = order.iter().any(|(v, _)| Some(v) == good.as_ref());
            let baseline = self.file(BASELINE_VERSION);
            if baseline.exists() {
                order.push((BASELINE_VERSION.to_string(), baseline));
            } else if !have_good {
                match self.ensure_baseline().await {
                    Ok(f) => order.push((BASELINE_VERSION.to_string(), f)),
                    Err(e) if order.is_empty() => return Err(e),
                    Err(e) => log::warn!("baseline server download failed: {e}"),
                }
            }
        }
        Ok(order)
    }

    pub fn mark_good(&self, version: &str) {
        let candidate = self.candidate_version();
        self.prefs.edit(|e| {
            e.put_string(KEY_GOOD, Some(version));
            if candidate.as_deref() == Some(version) {
                e.remove(KEY_CANDIDATE);
            }
        });
        // Keep only the working version (and the baseline as a last resort).
        let keep = [
            Some(self.file(version)),
            Some(self.file(BASELINE_VERSION)),
            self.candidate_version().map(|c| self.file(&c)),
        ];
        if let Ok(dir) = std::fs::read_dir(&self.bin_dir) {
            for f in dir.flatten() {
                let p = f.path();
                let name = f.file_name().to_string_lossy().to_string();
                if name.starts_with("server-") && !keep.iter().flatten().any(|k| *k == p) {
                    let _ = std::fs::remove_file(p);
                }
            }
        }
    }

    pub fn mark_bad(&self, version: &str) {
        if version == BASELINE_VERSION {
            return; // the pinned baseline is never blacklisted
        }
        log::warn!("Stremio server {version} failed to start; rolling back");
        let mut bad = self.bad_versions();
        bad.push(version.to_string());
        let candidate = self.candidate_version();
        self.prefs.edit(|e| {
            e.put_string_set(KEY_BAD, &bad);
            if candidate.as_deref() == Some(version) {
                e.remove(KEY_CANDIDATE);
            }
        });
        let _ = std::fs::remove_file(self.file(version));
    }

    /// Look for a newer server.js and stage it as the candidate for the next server start.
    /// Cheap and rate-limited (every 12 hours); safe to call after each start.
    pub async fn check_for_update(&self, force: bool) {
        let now = now_ms();
        if !force && now - self.prefs.get_long(KEY_LAST_CHECK, 0) < CHECK_INTERVAL_MS {
            return;
        }
        self.prefs.set_long(KEY_LAST_CHECK, now);
        let current = self
            .candidate_version()
            .or_else(|| self.good_version())
            .unwrap_or_else(|| BASELINE_VERSION.into());
        let Some(latest) = discover_latest().await else { return };
        if compare(&latest, &current) != Ordering::Greater || self.bad_versions().contains(&latest) {
            return;
        }
        log::info!("Stremio server update found: {current} -> {latest}");
        let dest = self.file(&latest);
        let result = async {
            download(&server_url(&latest), &dest).await?;
            validate(&dest)?;
            Ok::<_, anyhow::Error>(())
        }
        .await;
        match result {
            Ok(()) => {
                self.prefs.set_string(KEY_CANDIDATE, Some(&latest));
                log::info!("Stremio server {latest} staged; it will be used from the next server start");
            }
            Err(e) => {
                let _ = std::fs::remove_file(&dest);
                log::warn!("Couldn't stage Stremio server {latest}: {e}");
            }
        }
    }

    async fn ensure_baseline(&self) -> Result<PathBuf> {
        let f = self.file(BASELINE_VERSION);
        if f.exists() && super::sha256_file(&f).ok().as_deref() == Some(BASELINE_SHA256) {
            return Ok(f);
        }
        log::info!("Downloading Stremio server {BASELINE_VERSION}");
        download(&server_url(BASELINE_VERSION), &f).await?;
        let actual = super::sha256_file(&f)?;
        if actual != BASELINE_SHA256 {
            let _ = std::fs::remove_file(&f);
            bail!("server.js checksum mismatch ({actual})");
        }
        Ok(f)
    }
}

/// The server.js version Stremio currently ships, as declared by Stremio Service (Stremio's own
/// standalone server package) in its public Cargo.toml. dl.strem.io also hosts newer builds that
/// Stremio hasn't rolled out yet; those are deliberately ignored.
async fn discover_latest() -> Option<String> {
    match crate::http::get_text(STREMIO_SERVICE_CARGO_TOML).await {
        Ok(toml) => parse_service_version(&toml),
        Err(e) => {
            log::warn!("Stremio server version lookup failed: {e}");
            None
        }
    }
}

pub fn parse_service_version(toml: &str) -> Option<String> {
    re!(r#"\[package\.metadata\.server\]\s*\n\s*version\s*=\s*"(v?[0-9]+\.[0-9]+\.[0-9]+)""#)
        .captures(toml)
        .map(|c| normalize(&c[1]))
}

/// Make sure a downloaded file is really Stremio's server bundle (no checksum is published for new versions).
pub fn validate(f: &Path) -> Result<()> {
    let size = std::fs::metadata(f)?.len();
    if !(1_000_000..=80_000_000).contains(&size) {
        bail!("unexpected server.js size {size}");
    }
    let text = std::fs::read_to_string(f).context("not text")?;
    if !text.starts_with("/*! For license information please see server.js.LICENSE.txt */") {
        bail!("not a Stremio server bundle");
    }
    if !(text.contains("\"stremio-server\"") && text.contains("EngineFS")) {
        bail!("not a Stremio server bundle");
    }
    Ok(())
}

/// Download to `dest` through a temporary file.
pub async fn download(url: &str, dest: &Path) -> Result<()> {
    use futures::StreamExt;
    use tokio::io::AsyncWriteExt;
    if let Some(d) = dest.parent() {
        std::fs::create_dir_all(d)?;
    }
    let tmp = dest.with_file_name(format!(
        "{}.download",
        dest.file_name().unwrap_or_default().to_string_lossy()
    ));
    let r = crate::http::client()
        .get(url)
        .timeout(std::time::Duration::from_secs(600))
        .send()
        .await?;
    if r.status().as_u16() != 200 {
        bail!("HTTP {} for {url}", r.status().as_u16());
    }
    let mut out = tokio::fs::File::create(&tmp).await?;
    let mut body = r.bytes_stream();
    while let Some(chunk) = body.next().await {
        out.write_all(&chunk?).await?;
    }
    out.flush().await?;
    drop(out);
    if let Err(e) = replace_file(&tmp, dest) {
        let _ = std::fs::remove_file(&tmp);
        bail!("couldn't save {}: {e}", dest.display());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn versions() {
        assert_eq!(compare("v4.21.1", "v4.20.12"), Ordering::Greater);
        assert_eq!(compare("4.21.1", "v4.21.1"), Ordering::Equal);
        let toml = "[package]\nname = \"stremio-service\"\n\n[package.metadata.server]\nversion = \"v4.20.12\"\n";
        assert_eq!(parse_service_version(toml).as_deref(), Some("v4.20.12"));
        assert_eq!(
            parse_service_version("[package.metadata.server]\nversion = \"4.22.0\"").as_deref(),
            Some("v4.22.0")
        );
    }

    #[tokio::test]
    async fn launch_order_and_rollback() {
        let dir = tempfile::tempdir().unwrap();
        let prefs = Arc::new(Prefs::open(dir.path().join("p.properties")));
        let u = ServerUpdater::new(prefs.clone(), dir.path().join("bin"));
        std::fs::create_dir_all(dir.path().join("bin")).unwrap();
        for v in ["v4.20.0", "v4.22.0", BASELINE_VERSION] {
            std::fs::write(u.file(v), "x").unwrap();
        }
        prefs.set_string(KEY_GOOD, Some("v4.20.0"));
        prefs.set_string(KEY_CANDIDATE, Some("v4.22.0"));
        let order: Vec<String> = u.launch_order().await.unwrap().into_iter().map(|(v, _)| v).collect();
        assert_eq!(order, vec!["v4.22.0", "v4.20.0", BASELINE_VERSION]);
        u.mark_bad("v4.22.0");
        assert_eq!(u.candidate_version(), None);
        assert!(!u.file("v4.22.0").exists());
        u.mark_bad(BASELINE_VERSION); // never blacklisted
        u.mark_good(BASELINE_VERSION);
        assert!(!u.file("v4.20.0").exists());
        assert!(u.file(BASELINE_VERSION).exists());
        let order: Vec<String> = u.launch_order().await.unwrap().into_iter().map(|(v, _)| v).collect();
        assert_eq!(order, vec![BASELINE_VERSION]);
    }
}
