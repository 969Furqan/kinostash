//! Starts Stremio's streaming server like the desktop app: `cargo run --example server_smoke`.
use std::sync::Arc;

use kinostash_core::prefs::Prefs;
use kinostash_core::server::node::{reachable, DesktopNodeLauncher, NodeStreamingServer};

#[tokio::main]
async fn main() {
    let files = std::env::temp_dir().join("kinostash-server-smoke");
    let prefs = Arc::new(Prefs::open(files.join("prefs/stremio_server_updates.properties")));
    let launcher = Arc::new(DesktopNodeLauncher {
        files_dir: files.clone(),
    });
    let server = NodeStreamingServer::new(files.join("stremio-server"), prefs, launcher);
    let t = std::time::Instant::now();
    let r = tokio::task::spawn(async move {
        let res = server.ensure_running().await;
        (res, server)
    })
    .await
    .unwrap();
    println!(
        "start: {:?} in {:?}, state {:?}",
        r.0.as_ref().map_err(|e| e.to_string()),
        t.elapsed(),
        r.1.state.get()
    );
    println!("reachable: {}", reachable().await);
    let settings = reqwest::get("http://127.0.0.1:11470/settings")
        .await
        .unwrap()
        .text()
        .await
        .unwrap();
    println!("settings: {}", &settings[..settings.len().min(160)]);
    r.1.stop().await;
    println!(
        "after stop: reachable {} state {:?}",
        reachable().await,
        r.1.state.get()
    );
}
