//! Runs the download engine: `cargo run --example download_smoke`.
use std::sync::Arc;
use std::time::Duration;

use kinostash_core::downloads::engine::{DownloadEngine, DownloadHost};
use kinostash_core::downloads::{DownloadItem, DownloadMeta};
use kinostash_core::platform::TestPlatform;
use kinostash_core::{Core, StreamItem};

struct Host;
impl DownloadHost for Host {
    fn on_idle(&self) -> bool {
        true
    }
    fn on_active(&self, a: &[DownloadItem]) {
        for d in a {
            println!(
                "  {} {:?} {}/{} speed {} peers {} err {:?}",
                d.title, d.status, d.bytes_done, d.bytes_total, d.speed, d.peers, d.error
            );
        }
    }
    fn on_finished(&self, t: &str) {
        println!("finished: {t}");
    }
}

#[tokio::main]
async fn main() {
    let root = std::env::temp_dir().join("kinostash-dl-smoke");
    let _ = std::fs::remove_dir_all(root.join("files/offline_downloads.json"));
    let core = Core::new(Arc::new(TestPlatform::new(&root)), tokio::runtime::Handle::current());
    let which = std::env::args().nth(1).unwrap_or_default();
    let stream = if which == "torrent" {
        // Big Buck Bunny (Blender Foundation, CC-BY), the WebTorrent sample torrent.
        StreamItem {
            addon_name: "test".into(),
            name: "BBB".into(),
            info_hash: Some("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c".into()),
            file_idx: Some(1),
            trackers: vec![
                "tracker:udp://tracker.opentrackr.org:1337/announce".into(),
                "tracker:wss://tracker.openwebtorrent.com".into(),
            ],
            ..Default::default()
        }
    } else {
        StreamItem {
            addon_name: "test".into(),
            name: "direct".into(),
            url: Some("https://nodejs.org/dist/v18.20.4/node-v18.20.4-linux-x64.tar.gz".into()),
            filename: Some("node.tar.gz".into()),
            ..Default::default()
        }
    };
    let meta = DownloadMeta {
        title: "Smoke".into(),
        meta_type: "movie".into(),
        meta_id: "tt0".into(),
        video_id: "tt0".into(),
        show_name: "Smoke".into(),
        ..Default::default()
    };
    core.downloads.set_wifi_only(false);
    let item = core.downloads.enqueue(&stream, &meta).unwrap();
    let engine = DownloadEngine::new(core.clone(), Arc::new(Host));
    if which == "resume" {
        // A partial file from an earlier run: 1 MB of zeros. If the engine resumes with a Range
        // request, the finished file starts with them.
        let dir = core.downloads.item_dir(&item.id);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("download.part"), vec![0u8; 1 << 20]).unwrap();
    }
    engine.ensure_running();
    for _ in 0..90 {
        tokio::time::sleep(Duration::from_secs(1)).await;
        if !engine.is_running() {
            break;
        }
    }
    let d = core.downloads.store.get(&item.id).unwrap();
    println!("final: {:?} {:?} {} bytes", d.status, d.file_path, d.bytes_done);
    if let Some(f) = &d.file_path {
        let bytes = std::fs::read(f).unwrap();
        println!(
            "starts with the seeded zeros: {}",
            bytes[..1 << 20].iter().all(|b| *b == 0)
        );
    }
    engine.shutdown();
    core.downloads.delete(&item.id);
    core.server.stop().await;
}
