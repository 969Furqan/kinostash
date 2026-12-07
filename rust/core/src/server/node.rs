//! Runs `server.js` on Node as a child process. `server.js` is downloaded from Stremio's own download
//! server and kept up to date by the updater. Each platform says how to start Node ([NodeLauncher]).

use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::{anyhow, Result};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, Command};

use super::updater::ServerUpdater;
use super::urls::BASE_URL;
use crate::prefs::Prefs;
use crate::state::State;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ServerState {
    Stopped,
    Starting,
    Ready(String),
    Failed(String),
}

/// How a platform starts Node.
pub trait NodeLauncher: Send + Sync + 'static {
    /// Command line that runs a script with Node (the script's path is appended). May download or
    /// prepare Node first.
    fn node_command(&self) -> Result<Vec<String>>;
    /// Extra environment for the Node process.
    fn environment(&self, _env: &mut Vec<(String, String)>) {}
    /// Kill a server left over from a previous run, if `pid` is still one.
    fn kill_stale(&self, pid: u32);
    fn log(&self, _line: &str) {}
}

pub struct NodeStreamingServer {
    dir: PathBuf,
    launcher: Arc<dyn NodeLauncher>,
    updater: ServerUpdater,
    pub state: State<ServerState>,
    /// A newer server.js downloaded and waiting for the next start.
    pub pending_update: State<Option<String>>,
    start_lock: tokio::sync::Mutex<()>,
    child: Mutex<Option<Arc<tokio::sync::Mutex<Child>>>>,
    generation: Mutex<u64>,
}

impl NodeStreamingServer {
    /// `dir`: the server's own folder (settings, torrent cache, log); `prefs`: "stremio_server_updates".
    pub fn new(dir: PathBuf, prefs: Arc<Prefs>, launcher: Arc<dyn NodeLauncher>) -> Arc<Self> {
        let updater = ServerUpdater::new(prefs, dir.join("bin"));
        Arc::new(Self {
            dir,
            launcher,
            updater,
            state: State::new(ServerState::Stopped),
            pending_update: State::new(None),
            start_lock: tokio::sync::Mutex::new(()),
            child: Mutex::new(None),
            generation: Mutex::new(0),
        })
    }

    pub fn log_file(&self) -> PathBuf {
        self.dir.join("server.log")
    }

    fn pid_file(&self) -> PathBuf {
        let _ = std::fs::create_dir_all(&self.dir);
        self.dir.join("node.pid")
    }

    fn alive(&self) -> bool {
        let c = self.child.lock().unwrap().clone();
        match c {
            Some(c) => c
                .try_lock()
                .map(|mut ch| matches!(ch.try_wait(), Ok(None)))
                .unwrap_or(true),
            None => false,
        }
    }

    /// Start the server if needed and wait until it answers. Errors if it can't start.
    pub async fn ensure_running(self: &Arc<Self>) -> Result<()> {
        let _g = self.start_lock.lock().await;
        if matches!(self.state.get(), ServerState::Ready(_)) && self.alive() && reachable().await {
            return Ok(());
        }
        self.state.set(ServerState::Starting);
        match self.start().await {
            Ok(version) => {
                self.state.set(ServerState::Ready(version));
                let me = self.clone();
                tokio::spawn(async move {
                    me.updater.check_for_update(false).await;
                    me.pending_update.set(me.updater.candidate_version());
                });
                Ok(())
            }
            Err(e) => {
                self.state.set(ServerState::Failed(e.to_string()));
                Err(e)
            }
        }
    }

    async fn start(self: &Arc<Self>) -> Result<String> {
        self.kill_stale_from_pid_file();
        let order = self.updater.launch_order().await?;
        let mut last_error = "no server version available".to_string();
        for (version, script) in order {
            // node_command() may download Node first (blocking).
            let launcher = self.launcher.clone();
            let cmd_line = tokio::task::spawn_blocking(move || launcher.node_command()).await??;
            let child = self.launch(cmd_line, &script)?;
            if self.wait_ready(&child, Duration::from_secs(30)).await {
                self.updater.mark_good(&version);
                return Ok(version);
            }
            let alive = matches!(child.lock().await.try_wait(), Ok(None));
            last_error = if alive {
                format!("server {version} did not answer in time")
            } else {
                format!("server {version} exited")
            };
            self.stop_child(&child).await;
            self.updater.mark_bad(&version);
        }
        Err(anyhow!(last_error))
    }

    /// Stop the server.
    pub async fn stop(&self) {
        let c = self.child.lock().unwrap().take();
        if let Some(c) = c {
            self.stop_child(&c).await;
        }
        self.state.set(ServerState::Stopped);
    }

    fn launch(self: &Arc<Self>, mut cmd_line: Vec<String>, script: &Path) -> Result<Arc<tokio::sync::Mutex<Child>>> {
        cmd_line.push(script.to_string_lossy().to_string());
        let mut env = vec![
            ("APP_PATH".to_string(), self.dir.to_string_lossy().to_string()), // server settings + torrent cache
            ("NO_CORS".to_string(), "1".to_string()),
            ("NO_HTTPS_SERVER".to_string(), "1".to_string()),
            ("CASTING_DISABLED".to_string(), "1".to_string()),
        ];
        self.launcher.environment(&mut env);
        let mut cmd = Command::new(&cmd_line[0]);
        cmd.args(&cmd_line[1..])
            .current_dir(&self.dir)
            .envs(env)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        #[cfg(windows)]
        {
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }
        let _ = std::fs::remove_file(self.log_file());
        let mut child = cmd.spawn()?;
        if let Some(pid) = child.id() {
            let _ = std::fs::write(self.pid_file(), pid.to_string());
        }
        let (out, err) = (child.stdout.take(), child.stderr.take());
        let child = Arc::new(tokio::sync::Mutex::new(child));
        let generation = {
            let mut g = self.generation.lock().unwrap();
            *g += 1;
            *g
        };
        *self.child.lock().unwrap() = Some(child.clone());
        // Log both streams to server.log (capped at 2 MB). Each is read to its end, whatever it
        // contains: a pipe nobody reads fills up and the server then blocks on every log line,
        // stalling playback.
        let log_file = self.log_file();
        let launcher = self.launcher.clone();
        let log = Arc::new(tokio::sync::Mutex::new((
            std::fs::File::create(&log_file).ok().map(tokio::fs::File::from_std),
            0usize,
        )));
        fn drain<R: tokio::io::AsyncRead + Unpin + Send + 'static>(
            stream: Option<R>,
            log: Arc<tokio::sync::Mutex<(Option<tokio::fs::File>, usize)>>,
            launcher: Arc<dyn NodeLauncher>,
        ) {
            let Some(stream) = stream else { return };
            tokio::spawn(async move {
                let mut reader = BufReader::new(stream);
                let mut buf = Vec::new();
                loop {
                    buf.clear();
                    match reader.read_until(b'\n', &mut buf).await {
                        Ok(0) | Err(_) => break,
                        Ok(_) => {
                            let line = String::from_utf8_lossy(&buf);
                            let line = line.trim_end();
                            launcher.log(line);
                            let mut l = log.lock().await;
                            if l.1 < 2_000_000 {
                                l.1 += line.len() + 1;
                                if let Some(f) = l.0.as_mut() {
                                    let _ = f.write_all(format!("{line}\n").as_bytes()).await;
                                }
                            }
                        }
                    }
                }
            });
        }
        drain(out, log.clone(), launcher.clone());
        drain(err, log, launcher);
        // Watch for exit: the next ensure_running() starts it again.
        let me = self.clone();
        let watched = child.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(500)).await;
                let exited = matches!(watched.lock().await.try_wait(), Ok(Some(_)) | Err(_));
                if exited {
                    if *me.generation.lock().unwrap() == generation {
                        me.child.lock().unwrap().take();
                        let _ = std::fs::remove_file(me.pid_file());
                        me.state.set(ServerState::Stopped);
                    }
                    break;
                }
            }
        });
        Ok(child)
    }

    async fn stop_child(&self, c: &Arc<tokio::sync::Mutex<Child>>) {
        let mut ch = c.lock().await;
        #[cfg(unix)]
        if let Some(pid) = ch.id() {
            unsafe {
                libc::kill(pid as i32, libc::SIGTERM);
            }
            if tokio::time::timeout(Duration::from_secs(3), ch.wait()).await.is_ok() {
                let _ = std::fs::remove_file(self.pid_file());
                return;
            }
        }
        let _ = ch.kill().await;
        let _ = std::fs::remove_file(self.pid_file());
    }

    fn kill_stale_from_pid_file(&self) {
        let pf = self.pid_file();
        if let Some(pid) = std::fs::read_to_string(&pf).ok().and_then(|s| s.trim().parse().ok()) {
            self.launcher.kill_stale(pid);
        }
        let _ = std::fs::remove_file(pf);
    }

    async fn wait_ready(&self, child: &Arc<tokio::sync::Mutex<Child>>, timeout: Duration) -> bool {
        let deadline = tokio::time::Instant::now() + timeout;
        while tokio::time::Instant::now() < deadline {
            if !matches!(child.lock().await.try_wait(), Ok(None)) {
                return false;
            }
            if reachable().await {
                return true;
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
        false
    }
}

/// Whether the server answers on 127.0.0.1:11470.
pub async fn reachable() -> bool {
    let client = local_client();
    match client.get(format!("{BASE_URL}/settings")).send().await {
        Ok(r) => (200..500).contains(&r.status().as_u16()),
        Err(_) => false,
    }
}

fn local_client() -> &'static reqwest::Client {
    static C: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    C.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_millis(500))
            .timeout(Duration::from_millis(1_500))
            .no_proxy()
            .build()
            .expect("client")
    })
}

/// The command line of a process (`/proc/<pid>/cmdline`, Linux and Android).
pub fn proc_cmdline(pid: u32) -> Option<String> {
    std::fs::read(format!("/proc/{pid}/cmdline"))
        .ok()
        .map(|b| String::from_utf8_lossy(&b).replace('\0', " "))
}

/// Kill a process and give it a moment to go.
pub fn kill_pid(pid: u32) {
    #[cfg(unix)]
    unsafe {
        libc::kill(pid as i32, libc::SIGKILL);
    }
    #[cfg(windows)]
    {
        let _ = std::process::Command::new("taskkill")
            .args(["/PID", &pid.to_string(), "/F"])
            .output();
    }
    std::thread::sleep(Duration::from_millis(500));
}

/// Android: Node is nodejs-mobile's `libnode.so`, started by a tiny launcher (`libstremionode.so`,
/// see rust/android/node-launcher/) from the app's native library directory.
pub struct AndroidNodeLauncher {
    pub native_dir: PathBuf,
    pub files_dir: PathBuf,
    pub cache_dir: PathBuf,
}

impl NodeLauncher for AndroidNodeLauncher {
    fn node_command(&self) -> Result<Vec<String>> {
        let exe = self.native_dir.join("libstremionode.so");
        if !exe.exists() {
            return Err(anyhow!("Node launcher missing"));
        }
        if !self.native_dir.join("libnode.so").exists() {
            return Err(anyhow!("Node runtime missing for this CPU"));
        }
        Ok(vec![exe.to_string_lossy().to_string()])
    }
    fn environment(&self, env: &mut Vec<(String, String)>) {
        let tmp = self.cache_dir.join("stremio-server-tmp");
        let _ = std::fs::create_dir_all(&tmp);
        let tmp = tmp.to_string_lossy().to_string();
        env.push(("LD_LIBRARY_PATH".into(), self.native_dir.to_string_lossy().to_string()));
        env.push(("HOME".into(), self.files_dir.to_string_lossy().to_string()));
        env.push(("TMPDIR".into(), tmp.clone()));
        env.push(("TMP".into(), tmp));
    }
    fn kill_stale(&self, pid: u32) {
        if proc_cmdline(pid).is_some_and(|c| c.contains("libstremionode")) {
            kill_pid(pid);
        }
    }
    fn log(&self, line: &str) {
        log::info!(target: "StremioServer", "{line}");
    }
}

/// Windows and Linux: the official Node.js, downloaded on first use (see node_runtime).
pub struct DesktopNodeLauncher {
    pub files_dir: PathBuf,
}

impl NodeLauncher for DesktopNodeLauncher {
    fn node_command(&self) -> Result<Vec<String>> {
        Ok(vec![super::node_runtime::ensure(&self.files_dir)?
            .to_string_lossy()
            .to_string()])
    }
    fn kill_stale(&self, pid: u32) {
        let is_node = if cfg!(windows) {
            std::process::Command::new("tasklist")
                .args(["/FI", &format!("PID eq {pid}"), "/FO", "CSV", "/NH"])
                .output()
                .map(|o| String::from_utf8_lossy(&o.stdout).to_lowercase().contains("node"))
                .unwrap_or(false)
        } else {
            proc_cmdline(pid).is_some_and(|c| c.to_lowercase().contains("node"))
        };
        if is_node {
            kill_pid(pid);
        }
    }
}
