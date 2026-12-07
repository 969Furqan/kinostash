//! Two app instances talking through a real relay (relay/server.mjs on Node). Skipped when Node or
//! relay/node_modules is missing.

use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use kinostash_core::downloads::{DownloadMeta, Downloads};
use kinostash_core::groups::party::{self, PartyMedia, PartyPlayer, PartyRef, PartySession};
use kinostash_core::groups::{Access, Groups, GroupsDeps};
use kinostash_core::platform::TestPlatform;
use kinostash_core::{Platform, PrefsStore, StreamItem};

struct Relay(Child);
impl Drop for Relay {
    fn drop(&mut self) {
        let _ = self.0.kill();
    }
}

fn start_relay(port: u16, data: &Path) -> Option<Relay> {
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../relay");
    if !dir.join("node_modules/ws").exists() || Command::new("node").arg("--version").output().is_err() {
        eprintln!("skipped: needs Node and relay/node_modules");
        return None;
    }
    let child = Command::new("node")
        .arg("server.mjs")
        .current_dir(&dir)
        .env("PORT", port.to_string())
        .env("DATA_DIR", data)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    std::thread::sleep(Duration::from_millis(800));
    Some(Relay(child))
}

fn instance(root: &Path, name: &str, port: u16, rt: &tokio::runtime::Handle) -> (Arc<Groups>, Arc<Downloads>) {
    let platform: Arc<dyn Platform> = Arc::new(TestPlatform::new(root.join(name)));
    let prefs = PrefsStore::new(&platform.files_dir());
    let downloads = Arc::new(Downloads::new(platform.clone(), prefs.get("downloads")));
    let groups = Groups::new(GroupsDeps {
        platform,
        prefs: prefs.get("groups"),
        relay_url: Box::new(move || format!("http://127.0.0.1:{port}/")),
        default_name: Box::new(|| "Me".into()),
        downloads: Some(downloads.clone()),
        rt: rt.clone(),
    });
    (groups, downloads)
}

async fn wait_for(ms: u64, what: &str, cond: impl Fn() -> bool, info: impl Fn() -> String) {
    let end = Instant::now() + Duration::from_millis(ms);
    while !cond() {
        assert!(Instant::now() < end, "timed out waiting for {what}: {}", info());
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}

/// A player that just advances a clock while "playing".
struct FakePlayer {
    playing: AtomicBool,
    buffering: AtomicBool,
    state: Mutex<(i64, Instant, f32)>, // base, since, rate
}
impl FakePlayer {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            playing: AtomicBool::new(false),
            buffering: AtomicBool::new(false),
            state: Mutex::new((0, Instant::now(), 1.0)),
        })
    }
    fn pos(&self) -> i64 {
        let s = self.state.lock().unwrap();
        if self.playing.load(Ordering::SeqCst) {
            s.0 + (s.1.elapsed().as_millis() as f64 * s.2 as f64) as i64
        } else {
            s.0
        }
    }
    fn playing(&self) -> bool {
        self.playing.load(Ordering::SeqCst)
    }
}
impl PartyPlayer for FakePlayer {
    fn position_ms(&self) -> i64 {
        self.pos()
    }
    fn is_playing(&self) -> bool {
        self.playing()
    }
    fn is_buffering(&self) -> bool {
        self.buffering.load(Ordering::SeqCst)
    }
    fn play(&self) {
        if !self.playing() {
            self.state.lock().unwrap().1 = Instant::now();
            self.playing.store(true, Ordering::SeqCst);
        }
    }
    fn pause(&self) {
        let p = self.pos();
        self.state.lock().unwrap().0 = p;
        self.playing.store(false, Ordering::SeqCst);
    }
    fn seek_to(&self, ms: i64) {
        let mut s = self.state.lock().unwrap();
        s.0 = ms;
        s.1 = Instant::now();
    }
    fn set_rate(&self, rate: f32) {
        let p = self.pos();
        *self.state.lock().unwrap() = (p, Instant::now(), rate);
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn groups_downloads_and_watch_party() {
    let tmp = tempfile::tempdir().unwrap();
    let port = 18799;
    let Some(_relay) = start_relay(port, &tmp.path().join("relay")) else {
        return;
    };
    let rt = tokio::runtime::Handle::current();
    let (a, _) = instance(tmp.path(), "a", port, &rt);
    let (b, b_downloads) = instance(tmp.path(), "b", port, &rt);
    a.set_my_name("Alice");
    b.set_my_name("Bob");
    a.start();
    b.start();

    // Create, then join; taken name / wrong password / unknown group are refused.
    let Access::Ok(g) = a.create("movie-night", "correct horse battery", "Movie night").await else {
        panic!("create failed")
    };
    assert!(matches!(
        b.create("movie-night", "another password", "x").await,
        Access::Error(_)
    ));
    assert!(matches!(
        b.join("movie-night", "wrong password!").await,
        Access::Error(_)
    ));
    assert!(matches!(b.join("no-such-group", "whatever123").await, Access::Error(_)));
    let Access::Ok(joined) = b.join("Movie-Night", "correct horse battery").await else {
        panic!("join failed")
    };
    assert_eq!(g.id, joined.id);
    let gid = g.id.clone();
    wait_for(
        5_000,
        "both connected",
        || b.live_of(&gid).name.as_deref() == Some("Movie night") && a.live_of(&gid).members.len() == 2,
        || format!("A={:?} B={:?}", a.live_of(&gid), b.live_of(&gid)),
    )
    .await;
    assert!(a.is_host(&gid));
    assert!(!b.is_host(&gid));
    let mut names: Vec<String> = b.live_of(&gid).members.into_iter().map(|m| m.name).collect();
    names.sort();
    assert_eq!(names, ["Alice", "Bob"]);
    // B's local copy of the group took the name from the relay.
    assert_eq!(b.group(&gid).unwrap().name, "Movie night");

    // The relay only ever stores ciphertext.
    let stored = reqwest::Client::builder()
        .no_proxy()
        .build()
        .unwrap()
        .get(format!("http://127.0.0.1:{port}/g/{gid}"))
        .bearer_auth(&g.token)
        .send()
        .await
        .unwrap()
        .text()
        .await
        .unwrap();
    assert!(!stored.contains("Movie night") && !stored.contains("Alice"), "{stored}");

    // Host shares a download: members receive and queue it.
    let stream = StreamItem {
        addon_name: "Torrentio".into(),
        name: "1080p".into(),
        description: "👤 50".into(),
        info_hash: Some("abcdef0123456789abcdef0123456789abcdef01".into()),
        file_idx: Some(2),
        trackers: vec!["udp://tracker:1337".into()],
        filename: Some("ep1.mkv".into()),
        ..Default::default()
    };
    let meta = DownloadMeta {
        title: "Show · S1E1".into(),
        meta_type: "series".into(),
        meta_id: "tt1".into(),
        video_id: "tt1:1:1".into(),
        show_name: "Show".into(),
        season: Some(1),
        episode: Some(1),
        episode_title: Some("Pilot".into()),
        ..Default::default()
    };
    a.share_download(&gid, &stream, &meta);
    wait_for(
        5_000,
        "shared download",
        || b.live_of(&gid).downloads.len() == 1,
        || format!("{:?}", b.live_of(&gid)),
    )
    .await;
    let d = b.live_of(&gid).downloads.remove(0);
    assert_eq!(d.meta, meta);
    assert_eq!(d.stream, stream);
    wait_for(
        3_000,
        "queued on B",
        || {
            b_downloads
                .store
                .items
                .with(|l| l.iter().any(|i| i.video_id.as_deref() == Some("tt1:1:1")))
        },
        || "not queued".into(),
    )
    .await;

    // Watch party: host plays and seeks; the member's player follows.
    let host = FakePlayer::new();
    let guest = FakePlayer::new();
    let media = PartyMedia {
        title: "Show · S1E1".into(),
        meta_type: "series".into(),
        meta_id: "tt1".into(),
        video_id: "tt1:1:1".into(),
        meta_name: "Show".into(),
        stream: Some(stream.clone()),
        ..Default::default()
    };
    host.play();
    let r = party::start(&a, &gid, &media, 0, true);
    wait_for(
        5_000,
        "party on B",
        || b.live_of(&gid).party.is_some_and(|p| p.id == r.party_id),
        || format!("{:?}", b.live_of(&gid).party),
    )
    .await;
    let target = party::join_target(&b, Some(&b_downloads), &gid).unwrap();
    assert_eq!(target.media.stream.as_ref(), Some(&stream));
    assert!(!target.party_ref.host);
    let hs = PartySession::new(r.clone(), host.clone(), a.clone());
    hs.start(&rt);
    let gs = PartySession::new(
        PartyRef {
            host: false,
            ..r.clone()
        },
        guest.clone(),
        b.clone(),
    );
    gs.start(&rt);
    let state = || {
        format!(
            "guest {} {} / host {} {}",
            guest.playing(),
            guest.pos(),
            host.playing(),
            host.pos()
        )
    };
    wait_for(
        8_000,
        "guest follows",
        || guest.playing() && (guest.pos() - host.pos()).abs() < 800,
        state,
    )
    .await;
    host.seek_to(600_000); // the host jumps ahead
    wait_for(8_000, "guest seeks", || (guest.pos() - host.pos()).abs() < 2_500, state).await;
    host.pause();
    wait_for(8_000, "both paused", || !guest.playing() && !host.playing(), state).await;
    host.play();
    wait_for(
        8_000,
        "both playing",
        || guest.playing() && (guest.pos() - host.pos()).abs() < 1_000,
        state,
    )
    .await;
    // The guest buffers: the host holds everyone, then resumes when the guest is ready.
    guest.buffering.store(true, Ordering::SeqCst);
    wait_for(
        8_000,
        "hold",
        || {
            !host.playing()
                && a.live_of(&gid)
                    .party
                    .is_some_and(|p| p.hold_for.as_deref() == Some("Bob"))
        },
        state,
    )
    .await;
    wait_for(
        3_000,
        "guest status",
        || gs.status.get().as_deref() == Some("Waiting for Bob…"),
        || format!("{:?}", gs.status.get()),
    )
    .await;
    guest.buffering.store(false, Ordering::SeqCst);
    wait_for(
        8_000,
        "resume",
        || host.playing() && a.live_of(&gid).party.is_some_and(|p| p.hold_for.is_none()),
        state,
    )
    .await;

    // Chat and reactions reach the other side.
    gs.send_chat("hi!");
    hs.react("🎉");
    wait_for(
        5_000,
        "chat",
        || hs.chat.with(|c| c.iter().any(|l| l.text == "hi!" && l.name == "Bob")),
        || format!("{:?}", hs.chat.get()),
    )
    .await;
    wait_for(
        5_000,
        "reaction",
        || gs.reactions.with(|r| r.iter().any(|x| x.emoji == "🎉")),
        || "none".into(),
    )
    .await;

    // The host leaving ends the party; the guest is told.
    hs.stop();
    wait_for(
        5_000,
        "party ended",
        || b.live_of(&gid).party.is_none(),
        || "still there".into(),
    )
    .await;
    wait_for(
        2_000,
        "status",
        || gs.status.get().as_deref() == Some("The watch party ended"),
        || format!("{:?}", gs.status.get()),
    )
    .await;
    gs.stop();

    // Leaving removes the member and the group.
    b.leave(&gid);
    wait_for(
        5_000,
        "left",
        || a.live_of(&gid).members.len() == 1 && b.groups.get().is_empty(),
        || format!("{:?}", a.live_of(&gid).members),
    )
    .await;

    // Invite codes (legacy groups without a username: 16-byte id, 32-byte key).
    let legacy = kinostash_core::groups::crypto::invite_code(
        &kinostash_core::groups::crypto::b64(&[7u8; 16]),
        &kinostash_core::groups::crypto::b64(&[9u8; 32]),
    );
    let c = b.join_with_code(&legacy).unwrap();
    assert_eq!(b.join_with_code(&legacy).unwrap().id, c.id);
    assert!(b.join_with_code("KS-garbage").is_none());
}
