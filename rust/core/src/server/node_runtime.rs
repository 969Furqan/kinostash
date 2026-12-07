//! The official Node.js runtime that runs Stremio's server.js on the desktop. Downloaded once from
//! nodejs.org on first use and checked against pinned SHA-256 hashes (the same Node version as on
//! Android).

use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use anyhow::{anyhow, bail, Result};
use sha2::{Digest, Sha256};

pub const VERSION: &str = "v18.20.4";

struct Dist {
    file: &'static str,
    sha256: &'static str,
}

fn dist() -> Dist {
    if cfg!(windows) {
        Dist {
            file: "node-v18.20.4-win-x64.zip",
            sha256: "a2864d9048fb83cc85e3b2c3d18f5731b69cae8964bb029f5cdecbb0820eccd7",
        }
    } else if cfg!(target_arch = "aarch64") {
        Dist {
            file: "node-v18.20.4-linux-arm64.tar.gz",
            sha256: "f4e0b8b1a89e5d6529e517d57b42ac5cbab0562d86e88566d8e90578257e2b16",
        }
    } else {
        Dist {
            file: "node-v18.20.4-linux-x64.tar.gz",
            sha256: "c4b0827dc47609d0a8379e6de6c74b3934da0b1312c733b5ebdcac16e3f1e954",
        }
    }
}

/// Path to the node executable, downloading it first if needed (blocking: call off the UI thread).
pub fn ensure(base_dir: &Path) -> Result<PathBuf> {
    static LOCK: Mutex<()> = Mutex::new(());
    let _g = LOCK.lock().unwrap();
    let root = base_dir.join("node").join(VERSION);
    let exe = if cfg!(windows) {
        root.join("node.exe")
    } else {
        root.join("bin/node")
    };
    if exe.exists() {
        return Ok(exe);
    }
    let d = dist();
    let url = format!("https://nodejs.org/dist/{VERSION}/{}", d.file);
    let bytes = reqwest::blocking::Client::builder()
        .timeout(std::time::Duration::from_secs(600))
        .build()?
        .get(&url)
        .send()
        .and_then(|r| r.error_for_status())
        .map_err(|e| anyhow!("Couldn't download Node.js ({e})"))?
        .bytes()?;
    let sha = crate::util::hex(&Sha256::digest(&bytes));
    if sha != d.sha256 {
        bail!("Node.js download failed verification");
    }
    let tmp = base_dir.join("node/extract");
    let _ = std::fs::remove_dir_all(&tmp);
    std::fs::create_dir_all(&tmp)?;
    if d.file.ends_with(".zip") {
        unzip(&bytes, &tmp)?;
    } else {
        tar::Archive::new(flate2::read::GzDecoder::new(&bytes[..])).unpack(&tmp)?;
    }
    let unpacked = std::fs::read_dir(&tmp)?
        .flatten()
        .find(|e| e.path().is_dir())
        .map(|e| e.path())
        .ok_or_else(|| anyhow!("Unexpected Node.js archive"))?;
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(root.parent().unwrap())?;
    std::fs::rename(&unpacked, &root).map_err(|e| anyhow!("Couldn't install Node.js: {e}"))?;
    let _ = std::fs::remove_dir_all(&tmp);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&exe, std::fs::Permissions::from_mode(0o755))?;
    }
    Ok(exe)
}

fn unzip(bytes: &[u8], into: &Path) -> Result<()> {
    let mut z = zip::ZipArchive::new(std::io::Cursor::new(bytes))?;
    for i in 0..z.len() {
        let mut e = z.by_index(i)?;
        // enclosed_name() refuses entries that would escape the target folder.
        let Some(rel) = e.enclosed_name() else {
            bail!("Bad zip entry")
        };
        let f = into.join(rel);
        if e.is_dir() {
            std::fs::create_dir_all(&f)?;
        } else {
            if let Some(p) = f.parent() {
                std::fs::create_dir_all(p)?;
            }
            let mut buf = Vec::new();
            e.read_to_end(&mut buf)?;
            std::fs::write(&f, buf)?;
        }
    }
    Ok(())
}
