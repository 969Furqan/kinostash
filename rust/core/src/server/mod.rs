//! Stremio's streaming server (`server.js`, the one the official Stremio app uses), run on Node as a
//! separate process listening on 127.0.0.1:11470.

pub mod node;
pub mod node_runtime;
pub mod updater;
pub mod urls;

pub use node::{NodeLauncher, NodeStreamingServer, ServerState};
pub use urls::{torrent_url, BASE_URL};

use sha2::{Digest, Sha256};
use std::path::Path;

/// SHA-256 of a file, as lowercase hex.
pub fn sha256_file(path: &Path) -> std::io::Result<String> {
    let mut f = std::fs::File::open(path)?;
    let mut h = Sha256::new();
    std::io::copy(&mut f, &mut h)?;
    Ok(crate::util::hex(&h.finalize()))
}
