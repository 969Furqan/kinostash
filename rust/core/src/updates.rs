//! In-app updates from this project's GitHub Releases. The release lookup, version check,
//! resumable download, checksum and cached download are shared; each platform installs its own
//! package type (Android: APK, Windows: MSI, Linux: .deb) through an [Installer].

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::{anyhow, bail, Context, Result};
use futures::StreamExt;
use serde_json::{json, Value};
use std::io::Write;

use crate::platform::Platform;
use crate::prefs::Prefs;
use crate::settings::AppSettings;
use crate::state::State;
use crate::util::{now_ms, opt_i64, opt_str, opt_string};

/// This project's GitHub repository (releases, source).
pub const UPDATE_REPO: &str = "969Furqan/kinostash";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AppRelease {
    pub version: String,
    pub notes: String,
    /// The package to download (APK, MSI or .deb).
    pub url: String,
    pub name: String,
    pub sha256: Option<String>,
    pub size_bytes: i64,
    pub page_url: String,
}

#[derive(Clone, Debug, PartialEq)]
pub enum UpdateState {
    Idle,
    Checking,
    UpToDate,
    Available(AppRelease),
    Downloading(AppRelease, f32),
    /// Downloaded and verified; installing is one tap. `note` explains anything unusual.
    ReadyToInstall(AppRelease, PathBuf, Option<String>),
    /// Handed to the system installer; the file stays so it can be installed again.
    Installing(AppRelease, PathBuf),
    Failed(String),
}

/// "0.10.1" > "0.9.3". With the same numbers, a release is newer than a test build of it
/// ("0.17.1" > "0.17.1-test.12"); otherwise suffixes after '-' are ignored.
pub fn is_newer(candidate: &str, current: &str) -> bool {
    let parts = |v: &str| -> Vec<i64> {
        v.split('-')
            .next()
            .unwrap_or("")
            .split('.')
            .map(|p| p.trim().parse().unwrap_or(0))
            .collect()
    };
    let (a, b) = (parts(candidate), parts(current));
    for i in 0..a.len().max(b.len()) {
        let (x, y) = (a.get(i).copied().unwrap_or(0), b.get(i).copied().unwrap_or(0));
        if x != y {
            return x > y;
        }
    }
    !candidate.contains('-') && current.contains('-')
}

/// `SHA256SUMS.txt` → file name → lowercase hex.
pub fn parse_sums(text: &str) -> Vec<(String, String)> {
    text.lines()
        .filter_map(|l| {
            let parts: Vec<&str> = l.split_whitespace().collect();
            (parts.len() >= 2).then(|| {
                (
                    parts[parts.len() - 1].trim_start_matches('*').to_string(),
                    parts[0].to_lowercase(),
                )
            })
        })
        .collect()
}

/// The CHANGELOG.md section of `version`.
pub fn changelog_notes(changelog: &str, version: &str) -> String {
    let Some(i) = changelog.find(&format!("## {version}")) else {
        return String::new();
    };
    let rest = &changelog[i + 3 + version.len()..];
    rest.split("\n## ").next().unwrap_or("").trim().to_string()
}

/// What a platform installs and how.
pub trait Installer: Send + Sync {
    /// Asset names to look for in a release, best first (e.g. the device's ABI, then universal).
    fn asset_names(&self, version: &str) -> Vec<String>;
    /// Extra checks of a downloaded package beyond its checksum (Android: same app, same signing key).
    fn verify(&self, _file: &Path) -> Result<()> {
        Ok(())
    }
    /// Start installing. `relaunch`: open the new version afterwards.
    fn install(&self, file: &Path, relaunch: bool) -> Result<()>;
}

/// Desktop packages: the per-user MSI on Windows, the .deb on Linux.
pub fn desktop_asset_names(version: &str) -> Vec<String> {
    if cfg!(windows) {
        vec![format!("kinostash-{version}-windows-x64.msi")]
    } else {
        vec![format!("kinostash-{version}-linux-amd64.deb")]
    }
}

/// Android packages: the device's ABI first, then the universal APK.
pub fn android_asset_names(version: &str, abis: &[&str]) -> Vec<String> {
    let abi = abis
        .iter()
        .find(|a| **a == "arm64-v8a" || **a == "armeabi-v7a")
        .copied()
        .unwrap_or("universal");
    let mut v = vec![format!("kinostash-{version}-{abi}.apk")];
    if abi != "universal" {
        v.push(format!("kinostash-{version}-universal.apk"));
    }
    v
}

/// Desktop installs: on Windows the per-user MSI installs silently (no admin rights) after the app
/// exits, then the new version starts; on Linux the .deb opens in the software installer.
pub struct DesktopInstaller {
    pub platform: Arc<dyn Platform>,
}

impl Installer for DesktopInstaller {
    fn asset_names(&self, version: &str) -> Vec<String> {
        desktop_asset_names(version)
    }

    fn install(&self, file: &Path, relaunch: bool) -> Result<()> {
        if cfg!(windows) {
            let dir = file.parent().unwrap_or(Path::new("."));
            let exe = std::env::current_exe()
                .ok()
                .filter(|e| e.extension().is_some_and(|x| x.eq_ignore_ascii_case("exe")));
            let mut lines = vec![
                "@echo off".to_string(),
                "ping -n 3 127.0.0.1 >nul".to_string(), // let this app finish closing first
                format!(
                    "msiexec /i \"{}\" /qn /norestart /l*v \"{}\"",
                    file.display(),
                    dir.join("install.log").display()
                ),
            ];
            if let (true, Some(exe)) = (relaunch, exe) {
                lines.push(format!("start \"\" \"{}\"", exe.display()));
            }
            let script = dir.join("install.cmd");
            std::fs::write(&script, lines.join("\r\n"))?;
            std::process::Command::new("cmd")
                // An empty arg reaches cmd as `""` (start's empty title); "\"\"" was escaped to `"\"\""`,
                // which start read as the program `\\`.
                .args(["/c", "start", "", "/min", "cmd", "/c"])
                .arg(&script)
                .spawn()?;
            std::process::exit(0);
        }
        self.platform.open_url(&crate::downloads::subtitles::file_url(file));
        self.platform
            .toast("Opening the update in your software installer…", true);
        Ok(())
    }
}

pub struct Updates {
    platform: Arc<dyn Platform>,
    prefs: Arc<Prefs>,
    installer: Arc<dyn Installer>,
    /// Where the download is kept until it's installed.
    dir: PathBuf,
    repo: String,
    current: String,
    http: reqwest::Client,
    no_redirect: reqwest::Client,
    pub state: State<UpdateState>,
    /// When the app last looked for an update (0 = never).
    pub last_check: State<i64>,
    lock: Mutex<()>,
}

struct RateLimited;

impl Updates {
    pub fn new(platform: Arc<dyn Platform>, prefs: Arc<Prefs>, installer: Arc<dyn Installer>, dir: PathBuf) -> Self {
        let build = |redirect: bool| {
            let mut b = reqwest::Client::builder()
                .connect_timeout(Duration::from_secs(15))
                .read_timeout(Duration::from_secs(60))
                .user_agent("Kinostash");
            if !redirect {
                b = b.redirect(reqwest::redirect::Policy::none());
            }
            b.build().expect("http client")
        };
        let current = platform.app_version();
        let u = Self {
            last_check: State::new(prefs.get_long("last_check", 0)),
            platform,
            prefs,
            installer,
            dir,
            repo: UPDATE_REPO.to_string(),
            current,
            http: build(true),
            no_redirect: build(false),
            state: State::new(UpdateState::Idle),
            lock: Mutex::new(()),
        };
        u.restore_cached();
        u
    }

    /// Use another repository (tests, forks).
    pub fn with_repo(mut self, repo: &str, current_version: &str) -> Self {
        self.repo = repo.to_string();
        self.current = current_version.to_string();
        self
    }

    // --- The downloaded package is kept until it's installed or a newer version replaces it ------

    fn save_cached(&self, rel: &AppRelease) {
        let v = json!({"version": rel.version, "notes": rel.notes, "apkUrl": rel.url, "apkName": rel.name,
            "sha256": rel.sha256.clone().unwrap_or_default(), "size": rel.size_bytes, "pageUrl": rel.page_url});
        self.prefs.set_string("cached_release", Some(&v.to_string()));
    }

    /// The cached release (Android and desktop Kotlin apps used different key names).
    fn cached_release(&self) -> Option<AppRelease> {
        let j: Value = serde_json::from_str(&self.prefs.get_string("cached_release")?).ok()?;
        let either = |a: &str, b: &str| opt_str(&j, a).or_else(|| opt_str(&j, b));
        Some(AppRelease {
            version: opt_str(&j, "version")?,
            notes: opt_string(&j, "notes"),
            url: either("apkUrl", "url")?,
            name: either("apkName", "name")?,
            sha256: opt_str(&j, "sha256"),
            size_bytes: opt_i64(&j, "size"),
            page_url: either("pageUrl", "page").unwrap_or_default(),
        })
    }

    fn file_for(&self, rel: &AppRelease) -> PathBuf {
        self.dir.join(&rel.name)
    }

    /// A download of `version` (any, if None) still on disk. Only a verified download is ever given
    /// its final name, so finding it is enough.
    fn cached_ready(&self, version: Option<&str>) -> Option<UpdateState> {
        let rel = self.cached_release()?;
        if version.is_some_and(|v| v != rel.version) {
            return None;
        }
        let f = self.file_for(&rel);
        let ok = std::fs::metadata(&f).is_ok_and(|m| m.is_file() && m.len() > 0);
        ok.then_some(UpdateState::ReadyToInstall(rel, f, None))
    }

    fn restore_cached(&self) {
        match self.cached_release() {
            Some(rel) if is_newer(&rel.version, &self.current) => {
                if let Some(r) = self.cached_ready(None) {
                    self.state.set(r);
                }
            }
            _ => {
                // Installed (or older): clean up.
                let _ = std::fs::remove_dir_all(&self.dir);
                self.prefs.remove("cached_release");
            }
        }
    }

    // --- Finding the latest release ------------------------------------------------------------

    async fn text(&self, url: &str) -> Result<String> {
        let r = self.http.get(url).send().await?;
        if !r.status().is_success() {
            bail!("HTTP {}", r.status().as_u16());
        }
        Ok(r.text().await?)
    }

    async fn notes_for(&self, version: &str) -> String {
        let url = format!("https://raw.githubusercontent.com/{}/main/CHANGELOG.md", self.repo);
        self.text(&url)
            .await
            .map(|t| changelog_notes(&t, version))
            .unwrap_or_default()
    }

    async fn latest_from_api(&self) -> Result<std::result::Result<Option<AppRelease>, RateLimited>> {
        let url = format!("https://api.github.com/repos/{}/releases/latest", self.repo);
        let r = self
            .http
            .get(url)
            .header("Accept", "application/vnd.github+json")
            .send()
            .await?;
        match r.status().as_u16() {
            404 => return Ok(Ok(None)), // no releases yet
            403 | 429 => return Ok(Err(RateLimited)),
            s if !(200..300).contains(&s) => bail!("HTTP {s}"),
            _ => {}
        }
        let j: Value = r.json().await?;
        let Some(version) = opt_str(&j, "tag_name").map(|t| t.trim_start_matches('v').to_string()) else {
            return Ok(Ok(None));
        };
        let assets = j.get("assets").and_then(Value::as_array).cloned().unwrap_or_default();
        let names = self.installer.asset_names(&version);
        let Some(chosen) = names.iter().find_map(|n| {
            assets
                .iter()
                .find(|a| opt_str(a, "name").as_deref() == Some(n.as_str()))
        }) else {
            return Ok(Ok(None));
        };
        let name = opt_string(chosen, "name");
        // GitHub reports a digest per asset ("sha256:…"); SHA256SUMS.txt is the fallback.
        let mut sha = opt_str(chosen, "digest").and_then(|d| d.strip_prefix("sha256:").map(str::to_lowercase));
        if sha.is_none() {
            if let Some(sums_url) = assets
                .iter()
                .find(|a| opt_str(a, "name").as_deref() == Some("SHA256SUMS.txt"))
                .and_then(|a| opt_str(a, "browser_download_url"))
            {
                if let Ok(t) = self.text(&sums_url).await {
                    sha = parse_sums(&t).into_iter().find(|(n, _)| *n == name).map(|(_, h)| h);
                }
            }
        }
        Ok(Ok(Some(AppRelease {
            version,
            notes: opt_string(&j, "body").trim().to_string(),
            url: opt_string(chosen, "browser_download_url"),
            name,
            sha256: sha,
            size_bytes: opt_i64(chosen, "size"),
            page_url: opt_string(&j, "html_url"),
        })))
    }

    /// No API needed: /releases/latest redirects to the newest tag, assets have predictable names
    /// and SHA256SUMS.txt has the checksums.
    async fn latest_from_web(&self) -> Result<Option<AppRelease>> {
        let repo = format!("https://github.com/{}", self.repo);
        let r = self.no_redirect.get(format!("{repo}/releases/latest")).send().await?;
        let Some(loc) = r
            .headers()
            .get("location")
            .and_then(|v| v.to_str().ok())
            .map(str::to_string)
        else {
            if r.status().as_u16() == 404 {
                return Ok(None);
            }
            bail!("HTTP {}", r.status().as_u16());
        };
        let Some(tag) = loc
            .rsplit_once("/tag/")
            .map(|(_, t)| t.to_string())
            .filter(|t| !t.is_empty())
        else {
            return Ok(None);
        };
        let version = tag.trim_start_matches('v').to_string();
        let base = format!("{repo}/releases/download/{tag}");
        let sums = parse_sums(&self.text(&format!("{base}/SHA256SUMS.txt")).await.unwrap_or_default());
        let Some((name, sha)) = self
            .installer
            .asset_names(&version)
            .into_iter()
            .find_map(|n| sums.iter().find(|(s, _)| *s == n).cloned())
        else {
            bail!("No package for this device in release {tag}");
        };
        let url = format!("{base}/{name}");
        // HEAD isn't allowed on the storage redirect; a 1-byte range reports the full size.
        let size = match self.http.get(&url).header("Range", "bytes=0-0").send().await {
            Ok(r) => r
                .headers()
                .get("content-range")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.rsplit('/').next())
                .and_then(|v| v.parse().ok())
                .unwrap_or(0),
            Err(_) => 0,
        };
        Ok(Some(AppRelease {
            notes: self.notes_for(&version).await,
            version,
            url,
            name,
            sha256: Some(sha),
            size_bytes: size,
            page_url: format!("{repo}/releases/tag/{tag}"),
        }))
    }

    /// GitHub's API first; when it refuses (60 requests an hour per IP), the website.
    pub async fn fetch_latest(&self) -> Result<Option<AppRelease>> {
        match self.latest_from_api().await? {
            Ok(r) => Ok(r),
            Err(RateLimited) => self.latest_from_web().await,
        }
    }

    // --- Checking ----------------------------------------------------------------------------------

    /// Look for a newer release. `quiet` keeps the state as it was when there is nothing new.
    pub async fn check(&self, quiet: bool) -> Option<AppRelease> {
        let previous = self.state.get();
        if !quiet {
            self.state.set(UpdateState::Checking);
        }
        let now = now_ms();
        self.prefs.set_long("last_check", now);
        self.last_check.set(now);
        match self.fetch_latest().await {
            Ok(Some(rel)) if is_newer(&rel.version, &self.current) => {
                // Already downloaded: ready to install, no second download.
                let state = match self.cached_ready(Some(&rel.version)) {
                    Some(UpdateState::ReadyToInstall(_, f, n)) => UpdateState::ReadyToInstall(rel.clone(), f, n),
                    _ => UpdateState::Available(rel.clone()),
                };
                self.state.set(state);
                Some(rel)
            }
            Ok(_) => {
                self.state.set(if quiet { previous } else { UpdateState::UpToDate });
                None
            }
            Err(e) => {
                if let Some(UpdateState::ReadyToInstall(rel, f, _)) = self.cached_ready(None) {
                    let note = "Couldn't reach GitHub, but the downloaded update can still be installed.";
                    self.state
                        .set(UpdateState::ReadyToInstall(rel.clone(), f, Some(note.into())));
                    return Some(rel);
                }
                self.state.set(if quiet {
                    previous
                } else {
                    UpdateState::Failed(format!("Couldn't check for updates: {e}"))
                });
                None
            }
        }
    }

    /// Automatic check (app start / background), following the update settings.
    pub async fn check_if_due(&self, settings: &AppSettings) -> Option<AppRelease> {
        if !settings.auto_check_updates() {
            return None;
        }
        if now_ms() - self.prefs.get_long("last_check", 0) < settings.update_frequency().interval_ms() {
            return None;
        }
        let rel = self.check(true).await?;
        if settings.auto_download_updates() && self.platform.is_unmetered() {
            self.prepare(&rel).await;
        }
        Some(rel)
    }

    /// Notify about `rel` only once per version (background checks).
    pub fn should_notify(&self, rel: &AppRelease) -> bool {
        if self.prefs.get_string("notified_version").as_deref() == Some(rel.version.as_str()) {
            return false;
        }
        self.prefs.set_string("notified_version", Some(&rel.version));
        true
    }

    // --- Downloading -------------------------------------------------------------------------------

    fn verify(&self, file: &Path, rel: &AppRelease) -> Result<()> {
        let expected = rel
            .sha256
            .as_deref()
            .ok_or_else(|| anyhow!("The release has no checksum; refusing to install"))?;
        if crate::server::sha256_file(file)? != expected {
            bail!("Checksum mismatch; the download is corrupted");
        }
        self.installer.verify(file)
    }

    /// A verified copy of `rel` already on disk.
    fn reusable(&self, rel: &AppRelease) -> Option<PathBuf> {
        let f = self.file_for(rel);
        (f.is_file() && self.verify(&f, rel).is_ok()).then_some(f)
    }

    /// Download `rel` (continuing a download cut short earlier) and verify it.
    async fn download(&self, rel: &AppRelease) -> Result<PathBuf> {
        if let Some(f) = self.reusable(rel) {
            return Ok(f);
        }
        std::fs::create_dir_all(&self.dir)?;
        let out = self.file_for(rel);
        let part_name = format!("{}.part", rel.name);
        let part = self.dir.join(&part_name);
        // Anything else here is an older update or a broken copy: it can go.
        for e in std::fs::read_dir(&self.dir)?.flatten() {
            if e.file_name().to_string_lossy() != part_name {
                let p = e.path();
                let _ = if p.is_dir() {
                    std::fs::remove_dir_all(p)
                } else {
                    std::fs::remove_file(p)
                };
            }
        }
        let have = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
        let mut req = self.http.get(&rel.url);
        if have > 0 {
            req = req.header("Range", format!("bytes={have}-"));
        }
        let r = req.send().await.context("Download failed")?;
        // 416: the partial file is already complete.
        if r.status().as_u16() != 416 {
            if !r.status().is_success() {
                bail!("Download failed (HTTP {})", r.status().as_u16());
            }
            let resume = have > 0 && r.status().as_u16() == 206;
            let total = r
                .content_length()
                .map(|n| n as i64 + if resume { have as i64 } else { 0 })
                .unwrap_or(rel.size_bytes);
            let mut done = if resume { have as i64 } else { 0 };
            let mut f = std::fs::OpenOptions::new()
                .create(true)
                .write(true)
                .append(resume)
                .truncate(!resume)
                .open(&part)?;
            let mut body = r.bytes_stream();
            let mut last = 0i64;
            while let Some(chunk) = body.next().await {
                let chunk = chunk.context("Download interrupted")?;
                f.write_all(&chunk)?;
                done += chunk.len() as i64;
                let now = now_ms();
                if total > 0 && now - last > 200 {
                    last = now;
                    let p = (done as f32 / total as f32).clamp(0.0, 1.0);
                    self.state.set(UpdateState::Downloading(rel.clone(), p));
                }
            }
            f.flush()?;
        }
        if let Err(e) = self.verify(&part, rel) {
            let _ = std::fs::remove_file(&part);
            return Err(e);
        }
        std::fs::rename(&part, &out).context("Couldn't save the update")?;
        self.save_cached(rel);
        Ok(out)
    }

    /// Download and verify without installing (background auto-download).
    pub async fn prepare(&self, rel: &AppRelease) -> bool {
        if let UpdateState::ReadyToInstall(r, f, _) = self.state.get() {
            if r.version == rel.version && f.is_file() {
                return true;
            }
        }
        self.state.set(UpdateState::Downloading(rel.clone(), 0.0));
        match self.download(rel).await {
            Ok(f) => {
                self.state.set(UpdateState::ReadyToInstall(rel.clone(), f, None));
                true
            }
            Err(e) => {
                log::warn!("update download: {e:#}");
                self.state.set(UpdateState::Available(rel.clone())); // fall back to a manual download
                false
            }
        }
    }

    /// Download, verify and install.
    pub async fn download_and_install(&self, rel: &AppRelease) {
        self.state.set(UpdateState::Downloading(rel.clone(), 0.0));
        match self.download(rel).await {
            Ok(f) => self.install_file(rel, &f, true),
            Err(e) => self.state.set(UpdateState::Failed(format!("{e:#}"))),
        }
    }

    /// Install an update that [Updates::prepare] already downloaded.
    pub async fn install_prepared(&self, rel: &AppRelease, file: &Path) {
        if !file.exists() {
            return self.download_and_install(rel).await;
        }
        if let Err(e) = self.verify(file, rel) {
            self.state.set(UpdateState::Failed(e.to_string()));
            return;
        }
        self.install_file(rel, file, true);
    }

    fn install_file(&self, rel: &AppRelease, file: &Path, relaunch: bool) {
        let _l = self.lock.lock().unwrap();
        self.state.set(UpdateState::Installing(rel.clone(), file.to_path_buf()));
        if let Err(e) = self.installer.install(file, relaunch) {
            self.back_to_ready(Some(format!("Install failed: {e}")));
        }
    }

    /// Install a ready update now, without relaunching (desktop: when the app closes).
    pub fn install_on_exit(&self) {
        if let UpdateState::ReadyToInstall(rel, f, _) = self.state.get() {
            self.install_file(&rel, &f, false);
        }
    }

    /// The installer was cancelled or failed: keep the download and offer to install again.
    pub fn back_to_ready(&self, note: Option<String>) {
        let ready = match self.state.get() {
            UpdateState::Installing(rel, f) if f.exists() => Some(UpdateState::ReadyToInstall(rel, f, None)),
            _ => self.cached_ready(None),
        };
        self.state.set(match (ready, note) {
            (Some(UpdateState::ReadyToInstall(r, f, _)), n) => UpdateState::ReadyToInstall(r, f, n),
            (_, Some(n)) => UpdateState::Failed(n),
            _ => UpdateState::Idle,
        });
    }

    /// The installer finished (Android reports this asynchronously).
    pub fn installed(&self) {
        self.state.set(UpdateState::Idle);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::platform::TestPlatform;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    #[test]
    fn versions() {
        assert!(is_newer("0.10.1", "0.9.3"));
        assert!(is_newer("1.0", "0.99.99"));
        assert!(is_newer("0.16.3", "0.16.2"));
        assert!(!is_newer("0.16.2", "0.16.2"));
        assert!(!is_newer("0.16.2-beta", "0.16.2"));
        assert!(is_newer("0.17.1", "0.17.1-test.12"));
        assert!(!is_newer("0.17.1-test.13", "0.17.1-test.12"));
        assert!(!is_newer("0.9", "0.10"));
        assert!(is_newer("0.16.2.1", "0.16.2"));
    }

    #[test]
    fn sums_and_notes() {
        let s = parse_sums("ABC123  kinostash-1.0-universal.apk\nfff *kinostash-1.0-linux-amd64.deb\n\nbad\n");
        assert_eq!(s[0], ("kinostash-1.0-universal.apk".into(), "abc123".into()));
        assert_eq!(s[1].0, "kinostash-1.0-linux-amd64.deb");
        assert_eq!(s.len(), 2);
        let log = "# Changelog\n\n## 0.16.3\n- Fix A\n- Fix B\n\n## 0.16.2\n- Old\n";
        assert_eq!(changelog_notes(log, "0.16.3"), "- Fix A\n- Fix B");
        assert_eq!(changelog_notes(log, "0.16.2"), "- Old");
        assert_eq!(changelog_notes(log, "9.9"), "");
        assert_eq!(
            android_asset_names("1.0", &["x86_64", "arm64-v8a"]),
            ["kinostash-1.0-arm64-v8a.apk", "kinostash-1.0-universal.apk"]
        );
        assert_eq!(android_asset_names("1.0", &["x86"]), ["kinostash-1.0-universal.apk"]);
    }

    struct FakeInstaller(AtomicUsize);
    impl Installer for FakeInstaller {
        fn asset_names(&self, v: &str) -> Vec<String> {
            vec![format!("kinostash-{v}-linux-amd64.deb")]
        }
        fn install(&self, _file: &Path, _relaunch: bool) -> Result<()> {
            self.0.fetch_add(1, Ordering::SeqCst);
            Ok(())
        }
    }

    /// A tiny HTTP server for one file, honouring Range; `cut` stops the first response early.
    async fn serve(data: Arc<Vec<u8>>, cut: usize) -> String {
        let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = l.local_addr().unwrap();
        tokio::spawn(async move {
            let mut first = true;
            loop {
                let Ok((mut s, _)) = l.accept().await else { return };
                let mut buf = vec![0u8; 4096];
                let n = s.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let from = req
                    .lines()
                    .find_map(|l| l.strip_prefix("range: bytes="))
                    .and_then(|r| r.trim_end_matches('-').split('-').next()?.parse::<usize>().ok());
                let (status, body) = match from {
                    Some(f) => ("206 Partial Content", &data[f..]),
                    None => ("200 OK", &data[..]),
                };
                let head = format!(
                    "HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = s.write_all(head.as_bytes()).await;
                let body = if first && cut > 0 { &body[..cut] } else { body };
                first = false;
                let _ = s.write_all(body).await;
            }
        });
        format!("http://{addr}/pkg.deb")
    }

    #[tokio::test]
    async fn downloads_resumes_verifies_and_installs() {
        let dir = tempfile::tempdir().unwrap();
        let platform: Arc<dyn Platform> = Arc::new(TestPlatform::new(dir.path()));
        let prefs = crate::prefs::PrefsStore::new(&platform.files_dir()).get("updater");
        let installer = Arc::new(FakeInstaller(AtomicUsize::new(0)));
        let data: Arc<Vec<u8>> = Arc::new((0..300_000u32).map(|i| (i % 251) as u8).collect());
        let url = serve(data.clone(), 100_000).await;
        let sha = {
            use sha2::Digest;
            crate::util::hex(&sha2::Sha256::digest(&*data))
        };
        let rel = AppRelease {
            version: "99.0".into(),
            notes: String::new(),
            url,
            name: "kinostash-99.0-linux-amd64.deb".into(),
            sha256: Some(sha),
            size_bytes: data.len() as i64,
            page_url: String::new(),
        };
        let upd_dir = dir.path().join("updates");
        let u = Updates::new(platform.clone(), prefs.clone(), installer.clone(), upd_dir.clone());
        // First attempt is cut short (the server sends too little): verification fails, the
        // download is retried from scratch next time.
        assert!(!u.prepare(&rel).await);
        assert_eq!(u.state.get(), UpdateState::Available(rel.clone()));
        // A partial file from an earlier attempt continues with a Range request.
        std::fs::create_dir_all(&upd_dir).unwrap();
        std::fs::write(upd_dir.join(format!("{}.part", rel.name)), &data[..120_000]).unwrap();
        std::fs::write(upd_dir.join("old-version.deb"), b"x").unwrap();
        assert!(u.prepare(&rel).await);
        let UpdateState::ReadyToInstall(_, f, None) = u.state.get() else {
            panic!("{:?}", u.state.get())
        };
        assert_eq!(std::fs::read(&f).unwrap(), *data);
        assert!(!upd_dir.join("old-version.deb").exists());

        // After a restart, the verified download is found again.
        let u2 = Updates::new(platform.clone(), prefs.clone(), installer.clone(), upd_dir.clone());
        assert!(matches!(u2.state.get(), UpdateState::ReadyToInstall(ref r, _, _) if r.version == "99.0"));
        u2.install_prepared(&rel, &f).await;
        assert_eq!(installer.0.load(Ordering::SeqCst), 1);
        assert!(matches!(u2.state.get(), UpdateState::Installing(..)));
        u2.back_to_ready(Some("Install was cancelled.".into()));
        assert!(matches!(u2.state.get(), UpdateState::ReadyToInstall(_, _, Some(_))));

        // Once that version (or a newer one) is installed, the download is cleaned up.
        prefs.set_string(
            "cached_release",
            Some(&prefs.get_string("cached_release").unwrap().replace("99.0", "0.0.1")),
        );
        let u3 = Updates::new(platform, prefs.clone(), installer, upd_dir.clone());
        assert_eq!(u3.state.get(), UpdateState::Idle);
        assert!(!upd_dir.exists());
        assert!(prefs.get_string("cached_release").is_none());
    }

    /// The real repository's latest release (needs network; prints instead of failing offline).
    #[tokio::test]
    #[ignore]
    async fn live_latest_release() {
        let dir = tempfile::tempdir().unwrap();
        let platform: Arc<dyn Platform> = Arc::new(TestPlatform::new(dir.path()));
        let prefs = crate::prefs::PrefsStore::new(&platform.files_dir()).get("updater");
        let u = Updates::new(
            platform,
            prefs,
            Arc::new(FakeInstaller(AtomicUsize::new(0))),
            dir.path().join("u"),
        );
        println!(
            "api: {:?}",
            u.fetch_latest().await.map(|r| r.map(|r| (r.version, r.name, r.sha256)))
        );
        println!(
            "web: {:?}",
            u.latest_from_web()
                .await
                .map(|r| r.map(|r| (r.version, r.name, r.sha256, r.size_bytes)))
        );
    }
}
