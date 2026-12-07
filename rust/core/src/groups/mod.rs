//! Groups and their connection to the relay. A person can be in several groups. Each group's data
//! (name, members, shared downloads, watch party) lives encrypted on the relay; the relay only sees
//! ciphertext. While the app is open, groups stay connected and shared downloads are queued.
//!
//! A group has a username (`handle`) and a password: both the encryption key and the relay access
//! token are derived from them on this device. Older groups made with an invite code have no handle.

pub mod crypto;
mod json;
pub mod party;

use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use futures::{SinkExt, StreamExt};
use serde_json::{json, Map, Value};
use tokio::runtime::Handle;
use tokio::sync::{broadcast, mpsc, Notify};
use tokio_tungstenite::tungstenite::Message;

use crate::downloads::{DownloadMeta, DownloadStatus, Downloads};
use crate::models::StreamItem;
use crate::platform::Platform;
use crate::prefs::Prefs;
use crate::state::State;
use crate::util::{now_ms, opt_bool, opt_i64, opt_str, opt_string, write_atomic};

pub use json::{party_from, party_json, stream_from, stream_json};

/// A group you belong to.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Group {
    pub id: String,
    /// AES-256 key (base64), never leaves members' devices.
    pub key: String,
    pub name: String,
    /// Queue the downloads the host shares.
    pub auto_download: bool,
    pub joined_at: i64,
    pub handle: Option<String>,
    /// What the relay checks (it stores only a hash of it).
    pub token: String,
    /// Join this group's watch parties as soon as they start (or when the app opens during one).
    pub auto_join: bool,
}

impl Group {
    pub fn new(id: String, key: String, name: String) -> Self {
        let token = crypto::legacy_token(&key);
        Self {
            id,
            key,
            name,
            auto_download: true,
            joined_at: now_ms(),
            handle: None,
            token,
            auto_join: false,
        }
    }
    /// Share this to invite someone: it contains the group id and key.
    pub fn invite_code(&self) -> String {
        crypto::invite_code(&self.id, &self.key)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Member {
    pub id: String,
    pub name: String,
    pub seen: i64,
    pub device: String,
}

/// A download the group host shared: every member's app queues it.
#[derive(Clone, Debug, PartialEq)]
pub struct GroupDownload {
    pub id: String,
    pub stream: StreamItem,
    pub meta: DownloadMeta,
    pub added_by: String,
    pub added_at: i64,
}

/// The group's current watch party (stored in the group so late joiners can catch up).
#[derive(Clone, Debug, PartialEq)]
pub struct Party {
    pub id: String,
    pub host_id: String,
    pub host_name: String,
    pub title: String,
    pub meta_type: String,
    pub meta_id: String,
    pub video_id: String,
    pub meta_name: String,
    pub poster: Option<String>,
    pub label: Option<String>,
    pub stream: Option<StreamItem>,
    pub playing: bool,
    pub position_ms: i64,
    /// Relay time of `position_ms`.
    pub at: i64,
    pub rate: f32,
    /// Anyone (not just the host) can play/pause/seek.
    pub everyone: bool,
    /// Host paused automatically while this person buffers.
    pub hold_for: Option<String>,
}

impl Party {
    /// Where playback should be at relay time `now`.
    pub fn expected_at(&self, now: i64) -> i64 {
        if self.playing {
            self.position_ms + ((now - self.at) as f64 * self.rate as f64) as i64
        } else {
            self.position_ms
        }
    }
}

/// Live state of one group as seen through the relay.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct GroupLive {
    pub connected: bool,
    pub name: Option<String>,
    pub host_id: Option<String>,
    pub members: Vec<Member>,
    pub downloads: Vec<GroupDownload>,
    pub party: Option<Party>,
    pub error: Option<String>,
}

/// Chat / reactions / party signals: sent to whoever is connected, not stored.
#[derive(Clone, Debug)]
pub struct GroupEvent {
    pub group_id: String,
    pub kind: String,
    pub from: String,
    pub name: String,
    pub data: Value,
    pub at: i64,
}

/// Result of creating or joining a group.
#[derive(Clone, Debug)]
pub enum Access {
    Ok(Group),
    Error(String),
}

/// What [Groups] needs from the rest of the app.
pub struct GroupsDeps {
    pub platform: Arc<dyn Platform>,
    /// The "groups" prefs.
    pub prefs: Arc<Prefs>,
    /// The relay's base URL (from the settings).
    pub relay_url: Box<dyn Fn() -> String + Send + Sync>,
    /// The name to show when the user hasn't set one.
    pub default_name: Box<dyn Fn() -> String + Send + Sync>,
    pub downloads: Option<Arc<Downloads>>,
    pub rt: Handle,
}

type AutoJoin = Arc<dyn Fn(&str) + Send + Sync>;

const ERR_RELAY: &str = "Couldn't reach the relay. Check your connection.";
const ERR_DENIED: &str =
    "Wrong password: the group's password was changed or this device has an old one. Leave and join again.";

pub struct Groups {
    me: Weak<Groups>,
    deps: GroupsDeps,
    file: PathBuf,
    /// This device's member id (the same in every group).
    pub my_id: String,
    pub groups: State<Vec<Group>>,
    pub live: State<HashMap<String, GroupLive>>,
    events: broadcast::Sender<GroupEvent>,
    /// Relay clock minus local clock, for watch-party timing.
    clock_offset: AtomicI64,
    conns: Mutex<HashMap<String, Arc<Conn>>>,
    started: AtomicBool,
    announcing: AtomicBool,
    save_lock: Mutex<()>,
    /// The party this device is watching right now.
    pub current_party: Mutex<Option<String>>,
    auto_joined: Mutex<HashSet<String>>,
    /// Called to join a group's running party when auto-join is on (set by the player).
    on_auto_join: Mutex<Option<AutoJoin>>,
}

impl Groups {
    pub fn new(deps: GroupsDeps) -> Arc<Self> {
        let file = deps.platform.files_dir().join("groups.json");
        let my_id = deps.prefs.get_string("member_id").unwrap_or_else(|| {
            let id = crypto::b64(&crypto::random(12));
            deps.prefs.set_string("member_id", Some(&id));
            id
        });
        let groups = load(&file);
        Arc::new_cyclic(|me| Groups {
            me: me.clone(),
            deps,
            file,
            my_id,
            groups: State::new(groups),
            live: State::default(),
            events: broadcast::channel(64).0,
            clock_offset: AtomicI64::new(0),
            conns: Mutex::new(HashMap::new()),
            started: AtomicBool::new(false),
            announcing: AtomicBool::new(false),
            save_lock: Mutex::new(()),
            current_party: Mutex::new(None),
            auto_joined: Mutex::new(HashSet::new()),
            on_auto_join: Mutex::new(None),
        })
    }

    pub fn my_name(&self) -> String {
        self.deps
            .prefs
            .get_string("name")
            .unwrap_or_else(|| (self.deps.default_name)())
    }

    pub fn set_my_name(&self, name: &str) {
        let n: String = name.trim().chars().take(40).collect();
        self.deps.prefs.set_string("name", Some(&n));
        for g in self.groups.get() {
            self.announce(&g.id);
        }
    }

    /// Chat, reactions and party signals from other members.
    pub fn events(&self) -> broadcast::Receiver<GroupEvent> {
        self.events.subscribe()
    }

    pub fn relay_now(&self) -> i64 {
        now_ms() + self.clock_offset.load(Ordering::Relaxed)
    }

    pub fn relay_url(&self) -> String {
        (self.deps.relay_url)().trim_end_matches('/').to_string()
    }

    pub fn group(&self, id: &str) -> Option<Group> {
        self.groups.with(|l| l.iter().find(|g| g.id == id).cloned())
    }

    pub fn live_of(&self, id: &str) -> GroupLive {
        self.live.with(|m| m.get(id).cloned().unwrap_or_default())
    }

    pub fn set_on_auto_join(&self, f: impl Fn(&str) + Send + Sync + 'static) {
        *self.on_auto_join.lock().unwrap() = Some(Arc::new(f));
    }

    // --- membership ------------------------------------------------------------------------------

    /// Ask the relay whether a group exists and whether our token fits: 200 yes, 401 wrong password,
    /// 404 no such group, -1 unreachable.
    async fn probe(&self, id: &str, token: &str) -> i32 {
        let base = self.relay_url();
        if base.is_empty() {
            return -1;
        }
        let local = base.contains("://127.0.0.1") || base.contains("://localhost");
        let mut b = reqwest::Client::builder().connect_timeout(Duration::from_secs(15));
        if local {
            b = b.no_proxy();
        }
        let Ok(client) = b.build() else { return -1 };
        match client
            .get(format!("{base}/g/{id}"))
            .bearer_auth(token)
            .timeout(Duration::from_secs(30))
            .send()
            .await
        {
            Ok(r) => r.status().as_u16() as i32,
            Err(_) => -1,
        }
    }

    async fn derive(handle: &str, password: &str) -> (String, String, String) {
        let (h, p) = (handle.to_string(), password.to_string());
        tokio::task::spawn_blocking(move || crypto::derive(&h, &p))
            .await
            .expect("derive")
    }

    /// Create a group with a username and password (you become its host).
    pub async fn create(&self, handle_input: &str, password: &str, display_name: &str) -> Access {
        let Some(handle) = crypto::normalize_handle(handle_input) else {
            return Access::Error(
                "Use 3–32 letters, digits, dots, dashes or underscores for the group username.".into(),
            );
        };
        if password.chars().count() < 8 {
            return Access::Error("Use a password of at least 8 characters.".into());
        }
        let (id, key, token) = Self::derive(&handle, password).await;
        match self.probe(&id, &token).await {
            404 => {}
            200 => {
                return Access::Error(format!(
                    "A group called “{handle}” already exists (and that's its password). Use Join instead."
                ))
            }
            401 => return Access::Error(format!("The group username “{handle}” is taken. Pick another.")),
            _ => return Access::Error(ERR_RELAY.into()),
        }
        let name = match display_name.trim() {
            "" => handle.clone(),
            n => n.to_string(),
        };
        let g = Group {
            handle: Some(handle.clone()),
            token,
            ..Group::new(id.clone(), key, name)
        };
        self.save_with(|l| {
            l.retain(|x| x.id != id);
            l.push(g.clone());
        });
        self.connect(&g);
        self.put(
            &g.id,
            "meta",
            json!({"name": g.name, "host": self.my_id, "handle": handle}),
        );
        Access::Ok(g)
    }

    /// Join a group with its username and password.
    pub async fn join(&self, handle_input: &str, password: &str) -> Access {
        let Some(handle) = crypto::normalize_handle(handle_input) else {
            return Access::Error("That isn't a valid group username.".into());
        };
        let (id, key, token) = Self::derive(&handle, password).await;
        if let Some(g) = self.group(&id) {
            return Access::Ok(g);
        }
        match self.probe(&id, &token).await {
            200 => {
                let g = Group {
                    handle: Some(handle.clone()),
                    token,
                    ..Group::new(id, key, handle)
                };
                self.save_with(|l| l.push(g.clone()));
                self.connect(&g);
                Access::Ok(g)
            }
            401 => Access::Error(format!("Wrong password for “{handle}”.")),
            404 => Access::Error(format!("There's no group called “{handle}”.")),
            _ => Access::Error(ERR_RELAY.into()),
        }
    }

    /// Join with an invite code; None if the code isn't valid.
    pub fn join_with_code(&self, code: &str) -> Option<Group> {
        let (id, key) = crypto::parse_invite(code)?;
        if let Some(g) = self.group(&id) {
            return Some(g);
        }
        let g = Group::new(id, key, "Group".into());
        self.save_with(|l| l.push(g.clone()));
        self.connect(&g);
        Some(g)
    }

    pub fn leave(&self, group_id: &str) {
        self.del(group_id, &format!("m:{}", self.my_id));
        let me = self.me.clone();
        let id = group_id.to_string();
        self.deps.rt.spawn(async move {
            tokio::time::sleep(Duration::from_millis(500)).await;
            let Some(g) = me.upgrade() else { return };
            if let Some(c) = g.conns.lock().unwrap().remove(&id) {
                c.close();
            }
            g.save_with(|l| l.retain(|x| x.id != id));
            g.live.update(|m| {
                m.remove(&id);
            });
        });
    }

    pub fn set_auto_download(&self, group_id: &str, on: bool) {
        self.save_with(|l| {
            l.iter_mut()
                .filter(|g| g.id == group_id)
                .for_each(|g| g.auto_download = on)
        });
    }

    pub fn set_auto_join(&self, group_id: &str, on: bool) {
        self.save_with(|l| l.iter_mut().filter(|g| g.id == group_id).for_each(|g| g.auto_join = on));
        if on {
            self.maybe_auto_join(group_id);
        }
    }

    /// Join the group's running party if auto-join is on (and we aren't in it or hosting it).
    fn maybe_auto_join(&self, group_id: &str) {
        let Some(g) = self.group(group_id) else { return };
        let Some(p) = self.live_of(group_id).party else { return };
        if !g.auto_join || p.host_id == self.my_id {
            return;
        }
        if self.current_party.lock().unwrap().as_deref() == Some(p.id.as_str()) {
            return;
        }
        if !self.auto_joined.lock().unwrap().insert(p.id.clone()) {
            return;
        }
        let Some(f) = self.on_auto_join.lock().unwrap().clone() else {
            return;
        };
        self.deps
            .platform
            .toast(&format!("Joining {}'s watch party: {}", p.host_name, p.title), false);
        f(group_id);
    }

    pub fn is_host(&self, group_id: &str) -> bool {
        self.live_of(group_id).host_id.as_deref() == Some(self.my_id.as_str())
    }

    pub fn hosted_groups(&self) -> Vec<Group> {
        self.groups.get().into_iter().filter(|g| self.is_host(&g.id)).collect()
    }

    pub fn rename(&self, group_id: &str, name: &str) {
        if !self.is_host(group_id) {
            return;
        }
        let mut meta = json!({"name": name.trim(), "host": self.my_id});
        if let Some(h) = self.group(group_id).and_then(|g| g.handle) {
            meta["handle"] = json!(h);
        }
        self.put(group_id, "meta", meta);
    }

    // --- shared downloads ------------------------------------------------------------------------

    fn have_download(&self, video_id: &str) -> bool {
        self.deps.downloads.as_ref().is_some_and(|d| {
            d.store.items.with(|l| {
                l.iter()
                    .any(|i| i.video_id.as_deref() == Some(video_id) && i.status != DownloadStatus::Failed)
            })
        })
    }

    /// Host: download `stream` here and on every member's device.
    pub fn share_download(&self, group_id: &str, stream: &StreamItem, meta: &DownloadMeta) {
        if let Some(d) = &self.deps.downloads {
            if !self.have_download(&meta.video_id) {
                d.enqueue(stream, meta);
            }
        }
        let src = stream
            .info_hash
            .clone()
            .or_else(|| stream.url.clone())
            .unwrap_or_else(|| "null".into());
        let id: String = crypto::sha(&format!("{}|{src}", meta.video_id))
            .chars()
            .take(20)
            .collect();
        self.put(
            group_id,
            &format!("d:{id}"),
            json!({"stream": stream_json(stream), "meta": json::meta_json(meta), "by": self.my_id, "at": self.relay_now()}),
        );
    }

    pub fn unshare_download(&self, group_id: &str, id: &str) {
        self.del(group_id, &format!("d:{id}"));
    }

    /// Queue the group's shared downloads that aren't on this device yet (each only once).
    fn sync_downloads(&self, group_id: &str) {
        let Some(g) = self.group(group_id) else { return };
        if !g.auto_download {
            return;
        }
        let key = format!("taken:{group_id}");
        let mut done = self.deps.prefs.get_string_set(&key).unwrap_or_default();
        let live = self.live_of(group_id);
        let fresh: Vec<&GroupDownload> = live.downloads.iter().filter(|d| !done.contains(&d.id)).collect();
        if fresh.is_empty() {
            return;
        }
        let mut queued = 0;
        if let Some(dl) = &self.deps.downloads {
            for d in &fresh {
                if !self.have_download(&d.meta.video_id) && dl.enqueue(&d.stream, &d.meta).is_some() {
                    queued += 1;
                }
            }
        }
        done.extend(fresh.iter().map(|d| d.id.clone()));
        self.deps.prefs.set_string_set(&key, &done);
        if queued > 0 {
            let name = live.name.unwrap_or(g.name);
            let s = if queued == 1 { "" } else { "s" };
            self.deps
                .platform
                .toast(&format!("{name}: downloading {queued} shared item{s}"), false);
        }
    }

    // --- watch party -----------------------------------------------------------------------------

    pub fn put_party(&self, group_id: &str, p: &Party) {
        self.put(group_id, "party", party_json(p));
    }

    pub fn end_party(&self, group_id: &str) {
        self.del(group_id, "party");
    }

    /// Send a signal (chat, react, join…) to the group's connected members.
    pub fn send(&self, group_id: &str, kind: &str, data: Value) {
        let mut data = match data {
            Value::Object(m) => m,
            _ => Map::new(),
        };
        data.insert("type".into(), json!(kind));
        data.insert("from".into(), json!(self.my_id));
        data.insert("name".into(), json!(self.my_name()));
        if let Some(val) = self.encrypt(group_id, &Value::Object(data)) {
            self.send_raw(group_id, json!({"op": "msg", "val": val}));
        }
    }

    // --- connection ------------------------------------------------------------------------------

    /// Connect every group (when the app starts; safe to call again, e.g. after the relay URL changes).
    pub fn start(&self) {
        self.started.store(true, Ordering::SeqCst);
        for (_, c) in self.conns.lock().unwrap().drain() {
            c.close();
        }
        if self.relay_url().is_empty() {
            return;
        }
        for g in self.groups.get() {
            self.connect(&g);
        }
        if !self.announcing.swap(true, Ordering::SeqCst) {
            let me = self.me.clone();
            self.deps.rt.spawn(async move {
                loop {
                    tokio::time::sleep(Duration::from_secs(120)).await;
                    let Some(g) = me.upgrade() else { return };
                    for x in g.groups.get() {
                        g.announce(&x.id);
                    }
                }
            });
        }
    }

    /// Disconnect from the relay.
    pub fn stop(&self) {
        self.started.store(false, Ordering::SeqCst);
        for (_, c) in self.conns.lock().unwrap().drain() {
            c.close();
        }
    }

    fn connect(&self, g: &Group) {
        if !self.started.load(Ordering::SeqCst) || self.relay_url().is_empty() {
            return;
        }
        let conn = Arc::new(Conn {
            group: g.clone(),
            pending: Mutex::new(Pending::default()),
            items: Mutex::new(HashMap::new()),
            closed: AtomicBool::new(false),
            close: Notify::new(),
        });
        if let Some(old) = self.conns.lock().unwrap().insert(g.id.clone(), conn.clone()) {
            old.close();
        }
        let url = self
            .relay_url()
            .replacen("https://", "wss://", 1)
            .replacen("http://", "ws://", 1)
            + "/g/"
            + &g.id;
        self.deps.rt.spawn(run_conn(self.me.clone(), conn, url));
    }

    fn announce(&self, group_id: &str) {
        let v = json!({"name": self.my_name(), "seen": self.relay_now(), "device": self.deps.platform.device_name()});
        self.put(group_id, &format!("m:{}", self.my_id), v);
    }

    fn put(&self, group_id: &str, key: &str, v: Value) {
        if let Some(val) = self.encrypt(group_id, &v) {
            self.send_raw(group_id, json!({"op": "put", "key": key, "val": val}));
        }
    }

    fn del(&self, group_id: &str, key: &str) {
        self.send_raw(group_id, json!({"op": "del", "key": key}));
    }

    fn send_raw(&self, group_id: &str, v: Value) {
        let c = self.conns.lock().unwrap().get(group_id).cloned();
        if let Some(c) = c {
            c.send(v.to_string());
        }
    }

    fn encrypt(&self, group_id: &str, v: &Value) -> Option<String> {
        crypto::encrypt(&self.group(group_id)?.key, &v.to_string())
    }

    fn decrypt(&self, group_id: &str, s: &str) -> Option<Value> {
        let plain = crypto::decrypt(&self.group(group_id)?.key, s)?;
        serde_json::from_str(&plain).ok()
    }

    fn update_live(&self, group_id: &str, f: impl FnOnce(&mut GroupLive)) {
        self.live.update(|m| f(m.entry(group_id.to_string()).or_default()));
    }

    /// One frame from the relay.
    fn handle(&self, conn: &Conn, text: &str) {
        let Ok(m) = serde_json::from_str::<Value>(text) else {
            return;
        };
        let gid = &conn.group.id;
        let t = opt_i64(&m, "t");
        if t > 0 {
            // Latency is small next to the sync tolerance.
            self.clock_offset.store(t - now_ms(), Ordering::Relaxed);
        }
        match opt_string(&m, "op").as_str() {
            "hello" => {
                {
                    let mut items = conn.items.lock().unwrap();
                    items.clear();
                    if let Some(o) = m.get("items").and_then(Value::as_object) {
                        for (k, v) in o {
                            if let Some(d) = v.as_str().and_then(|s| self.decrypt(gid, s)) {
                                items.insert(k.clone(), d);
                            }
                        }
                    }
                }
                self.rebuild(conn, Some(true));
            }
            "denied" => {
                conn.closed.store(true, Ordering::SeqCst);
                conn.close.notify_one();
                self.update_live(gid, |l| {
                    l.connected = false;
                    l.error = Some(ERR_DENIED.into());
                });
            }
            "put" => {
                if let (Some(k), Some(d)) = (
                    opt_str(&m, "key"),
                    opt_str(&m, "val").and_then(|s| self.decrypt(gid, &s)),
                ) {
                    conn.items.lock().unwrap().insert(k, d);
                }
                self.rebuild(conn, None);
            }
            "del" => {
                if let Some(k) = opt_str(&m, "key") {
                    conn.items.lock().unwrap().remove(&k);
                }
                self.rebuild(conn, None);
            }
            "msg" => {
                if let Some(e) = opt_str(&m, "val").and_then(|s| self.decrypt(gid, &s)) {
                    let _ = self.events.send(GroupEvent {
                        group_id: gid.clone(),
                        kind: opt_string(&e, "type"),
                        from: opt_string(&e, "from"),
                        name: opt_string(&e, "name"),
                        data: e,
                        at: t,
                    });
                }
            }
            _ => {}
        }
    }

    fn rebuild(&self, conn: &Conn, connected: Option<bool>) {
        let gid = &conn.group.id;
        let snap = conn.items.lock().unwrap().clone();
        let meta = snap.get("meta");
        let mut members: Vec<Member> = snap
            .iter()
            .filter_map(|(k, v)| {
                Some(Member {
                    id: k.strip_prefix("m:")?.to_string(),
                    name: opt_string(v, "name"),
                    seen: opt_i64(v, "seen"),
                    device: opt_string(v, "device"),
                })
            })
            .collect();
        members.sort_by_key(|m| std::cmp::Reverse(m.seen));
        let mut downloads: Vec<GroupDownload> = snap
            .iter()
            .filter_map(|(k, v)| {
                Some(GroupDownload {
                    id: k.strip_prefix("d:")?.to_string(),
                    stream: stream_from(v.get("stream").filter(|s| s.is_object())?),
                    meta: json::meta_from(v.get("meta")?)?,
                    added_by: opt_string(v, "by"),
                    added_at: opt_i64(v, "at"),
                })
            })
            .collect();
        downloads.sort_by_key(|d| d.added_at);
        let name = meta.and_then(|m| opt_str(m, "name"));
        let host = meta.and_then(|m| opt_str(m, "host"));
        let party = snap.get("party").and_then(party_from);
        self.update_live(gid, |l| {
            if let Some(c) = connected {
                l.connected = c;
            }
            l.name = name.clone();
            l.host_id = host;
            l.members = members;
            l.downloads = downloads;
            l.party = party;
        });
        if let Some(n) = name.filter(|n| !n.trim().is_empty()) {
            if self.group(gid).is_some_and(|g| g.name != n) {
                self.save_with(|l| l.iter_mut().filter(|g| &g.id == gid).for_each(|g| g.name = n.clone()));
            }
        }
        self.sync_downloads(gid);
        self.maybe_auto_join(gid);
    }

    // --- storage ---------------------------------------------------------------------------------

    fn save_with(&self, f: impl FnOnce(&mut Vec<Group>)) {
        let _lock = self.save_lock.lock().unwrap();
        let mut list = self.groups.get();
        f(&mut list);
        let arr: Vec<Value> = list
            .iter()
            .map(|g| {
                let mut o = json!({"id": g.id, "key": g.key, "name": g.name, "auto": g.auto_download,
                    "joined": g.joined_at, "token": g.token, "autojoin": g.auto_join});
                if let Some(h) = &g.handle {
                    o["handle"] = json!(h);
                }
                o
            })
            .collect();
        if let Err(e) = write_atomic(&self.file, Value::Array(arr).to_string().as_bytes()) {
            log::warn!("couldn't save groups: {e}");
        }
        self.groups.set(list);
    }
}

fn load(file: &std::path::Path) -> Vec<Group> {
    let Some(Value::Array(a)) = std::fs::read(file).ok().and_then(|b| serde_json::from_slice(&b).ok()) else {
        return vec![];
    };
    a.iter()
        .filter_map(|o| {
            let key = opt_str(o, "key")?;
            Some(Group {
                id: opt_str(o, "id")?,
                name: opt_string(o, "name"),
                auto_download: o.get("auto").and_then(Value::as_bool).unwrap_or(true),
                joined_at: opt_i64(o, "joined"),
                handle: opt_str(o, "handle"),
                token: opt_str(o, "token").unwrap_or_else(|| crypto::legacy_token(&key)),
                auto_join: opt_bool(o, "autojoin"),
                key,
            })
        })
        .collect()
}

// --- one group's WebSocket -----------------------------------------------------------------------

#[derive(Default)]
struct Pending {
    /// Set while connected and authenticated; frames go straight out.
    out: Option<mpsc::UnboundedSender<String>>,
    /// Frames sent while offline (at most 200), sent after the auth frame on reconnect.
    queue: VecDeque<String>,
}

struct Conn {
    group: Group,
    pending: Mutex<Pending>,
    items: Mutex<HashMap<String, Value>>,
    closed: AtomicBool,
    close: Notify,
}

impl Conn {
    fn send(&self, s: String) {
        let mut p = self.pending.lock().unwrap();
        let s = match &p.out {
            Some(tx) => match tx.send(s) {
                Ok(()) => return,
                Err(e) => e.0,
            },
            None => s,
        };
        if p.queue.len() < 200 {
            p.queue.push_back(s);
        }
    }

    fn close(&self) {
        self.closed.store(true, Ordering::SeqCst);
        self.close.notify_one();
    }
}

async fn run_conn(groups: Weak<Groups>, conn: Arc<Conn>, url: String) {
    let mut backoff = 2_000u64;
    while !conn.closed.load(Ordering::SeqCst) {
        if let Ok((ws, _)) = tokio_tungstenite::connect_async(url.as_str()).await {
            backoff = 2_000;
            let (mut sink, mut stream) = ws.split();
            let (tx, mut rx) = mpsc::unbounded_channel::<String>();
            {
                let mut p = conn.pending.lock().unwrap();
                let _ = tx.send(json!({"op": "auth", "token": conn.group.token}).to_string());
                while let Some(s) = p.queue.pop_front() {
                    let _ = tx.send(s);
                }
                p.out = Some(tx);
            }
            match groups.upgrade() {
                Some(g) => g.announce(&conn.group.id),
                None => return,
            }
            let mut ping = tokio::time::interval(Duration::from_secs(20));
            ping.tick().await;
            loop {
                tokio::select! {
                    out = rx.recv() => match out {
                        Some(s) => if sink.send(Message::text(s)).await.is_err() { break },
                        None => break,
                    },
                    msg = stream.next() => match msg {
                        Some(Ok(Message::Text(t))) => match groups.upgrade() {
                            Some(g) => g.handle(&conn, t.as_str()),
                            None => return,
                        },
                        Some(Ok(Message::Close(_))) | Some(Err(_)) | None => break,
                        Some(Ok(_)) => {}
                    },
                    _ = ping.tick() => if sink.send(Message::Ping(Vec::new())).await.is_err() { break },
                    _ = conn.close.notified() => {
                        // Send what's queued (e.g. leaving the group), then close.
                        while let Ok(s) = rx.try_recv() {
                            let _ = sink.send(Message::text(s)).await;
                        }
                        let _ = sink.send(Message::Close(None)).await;
                        break;
                    }
                }
            }
            conn.pending.lock().unwrap().out = None;
        }
        let Some(g) = groups.upgrade() else { return };
        // (A connection that was replaced by a newer one leaves the group's state alone.)
        let current = g
            .conns
            .lock()
            .unwrap()
            .get(&conn.group.id)
            .is_some_and(|c| Arc::ptr_eq(c, &conn));
        if current {
            g.update_live(&conn.group.id, |l| l.connected = false);
        }
        drop(g);
        if conn.closed.load(Ordering::SeqCst) {
            return;
        }
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_millis(backoff)) => {}
            _ = conn.close.notified() => return,
        }
        backoff = (backoff * 2).min(30_000);
    }
}
