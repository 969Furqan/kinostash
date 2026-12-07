//! Watch parties: one group watches the same thing together. The host's play/pause/seek go to
//! everyone; others follow: a big difference is fixed by seeking, a small one by playing 5% faster or
//! slower until caught up. If someone buffers, the host's player pauses everyone until they're ready.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::json;
use tokio::runtime::Handle;
use tokio::sync::broadcast::error::RecvError;
use tokio::task::JoinHandle;

use super::{Groups, Party};
use crate::downloads::{DownloadStatus, Downloads};
use crate::models::StreamItem;
use crate::state::State;
use crate::util::{now_ms, opt_bool, opt_string};

/// What a player must offer to take part in a watch party.
pub trait PartyPlayer: Send + Sync {
    fn position_ms(&self) -> i64;
    /// Wants to play (true while buffering too); false only when paused.
    fn is_playing(&self) -> bool;
    fn is_buffering(&self) -> bool;
    fn play(&self);
    fn pause(&self);
    fn seek_to(&self, ms: i64);
    fn set_rate(&self, rate: f32);
}

/// Which party a player belongs to.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PartyRef {
    pub group_id: String,
    pub party_id: String,
    pub host: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChatLine {
    pub from: String,
    pub name: String,
    pub text: String,
    pub at: i64,
    pub mine: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Reaction {
    pub emoji: String,
    pub name: String,
    pub at: i64,
}

/// What is being watched (from the player's request).
#[derive(Clone, Debug, Default, PartialEq)]
pub struct PartyMedia {
    pub title: String,
    pub meta_type: String,
    pub meta_id: String,
    pub video_id: String,
    pub meta_name: String,
    pub poster: Option<String>,
    pub label: Option<String>,
    pub stream: Option<StreamItem>,
}

/// Start a party in `group_id` for what's playing (you become the host).
pub fn start(groups: &Groups, group_id: &str, media: &PartyMedia, position_ms: i64, playing: bool) -> PartyRef {
    let id = crate::downloads::random_id(8);
    groups.put_party(
        group_id,
        &Party {
            id: id.clone(),
            host_id: groups.my_id.clone(),
            host_name: groups.my_name(),
            title: media.title.clone(),
            meta_type: media.meta_type.clone(),
            meta_id: media.meta_id.clone(),
            video_id: media.video_id.clone(),
            meta_name: media.meta_name.clone(),
            poster: media.poster.clone(),
            label: media.label.clone(),
            stream: media.stream.clone(),
            playing,
            position_ms,
            at: groups.relay_now(),
            rate: 1.0,
            everyone: true,
            hold_for: None,
        },
    );
    PartyRef {
        group_id: group_id.to_string(),
        party_id: id,
        host: true,
    }
}

/// What to play to join a group's party: your own downloaded copy when you have it (so nothing is
/// streamed), otherwise the host's stream.
pub struct JoinTarget {
    pub party: Party,
    pub media: PartyMedia,
    /// A finished local copy: (file path, download id).
    pub local: Option<(String, String)>,
    pub party_ref: PartyRef,
}

pub fn join_target(groups: &Groups, downloads: Option<&Downloads>, group_id: &str) -> Option<JoinTarget> {
    let p = groups.live_of(group_id).party?;
    if groups.current_party.lock().unwrap().as_deref() == Some(p.id.as_str()) {
        return None; // already watching it
    }
    let local = downloads.and_then(|d| {
        d.store.items.with(|l| {
            l.iter()
                .find(|i| {
                    i.video_id.as_deref() == Some(p.video_id.as_str())
                        && i.status == DownloadStatus::Completed
                        && i.file_path.as_deref().is_some_and(|f| std::path::Path::new(f).exists())
                })
                .map(|i| (i.file_path.clone().unwrap_or_default(), i.id.clone()))
        })
    });
    let media = PartyMedia {
        title: p.title.clone(),
        meta_type: p.meta_type.clone(),
        meta_id: p.meta_id.clone(),
        video_id: p.video_id.clone(),
        meta_name: p.meta_name.clone(),
        poster: p.poster.clone(),
        label: p.label.clone(),
        stream: if local.is_none() { p.stream.clone() } else { None },
    };
    let party_ref = PartyRef {
        group_id: group_id.to_string(),
        party_id: p.id.clone(),
        host: p.host_id == groups.my_id,
    };
    Some(JoinTarget {
        party: p,
        media,
        local,
        party_ref,
    })
}

#[derive(Default)]
struct Inner {
    last_sent: Option<Party>,
    /// When `last_sent` was published; used until the relay echoes it back (so we don't undo our own change).
    sent_at: i64,
    nudging: bool,
    /// member -> (name, since)
    buffering: HashMap<String, (String, i64)>,
    i_buffer: bool,
    present: HashMap<String, i64>,
    // Our player's state at the previous tick, to recognise the user's own play/pause/seek.
    prev_playing: Option<bool>,
    prev_pos: i64,
    prev_at: i64,
}

/// Keeps one player in sync with its group's party.
pub struct PartySession {
    pub party_ref: PartyRef,
    player: Arc<dyn PartyPlayer>,
    groups: Arc<Groups>,
    pub chat: State<Vec<ChatLine>>,
    pub reactions: State<Vec<Reaction>>,
    /// "Waiting for Sam…" etc.
    pub status: State<Option<String>>,
    pub watching: State<usize>,
    /// New chat messages / reactions since the chat panel was last open.
    pub unread: State<usize>,
    inner: Mutex<Inner>,
    task: Mutex<Option<JoinHandle<()>>>,
}

fn push_capped<T: Clone>(s: &State<Vec<T>>, item: T, cap: usize) {
    s.update(|l| {
        l.push(item);
        let n = l.len();
        if n > cap {
            l.drain(..n - cap);
        }
    });
}

impl PartySession {
    pub fn new(party_ref: PartyRef, player: Arc<dyn PartyPlayer>, groups: Arc<Groups>) -> Arc<Self> {
        Arc::new(Self {
            party_ref,
            player,
            groups,
            chat: State::default(),
            reactions: State::default(),
            status: State::default(),
            watching: State::new(1),
            unread: State::new(0),
            inner: Mutex::new(Inner::default()),
            task: Mutex::new(None),
        })
    }

    pub fn mark_read(&self) {
        self.unread.set(0);
    }

    fn gid(&self) -> &str {
        &self.party_ref.group_id
    }

    fn party_with(&self, inner: &mut Inner) -> Option<Party> {
        let live = self
            .groups
            .live_of(self.gid())
            .party
            .filter(|p| p.id == self.party_ref.party_id);
        if let Some(sent) = &inner.last_sent {
            if now_ms() - inner.sent_at < 3_000 {
                if live.as_ref() == Some(sent) {
                    inner.sent_at = 0;
                } else if live.as_ref().is_none_or(|l| l.id == sent.id) {
                    return Some(sent.clone());
                }
            }
        }
        live
    }

    fn party(&self) -> Option<Party> {
        let mut inner = self.inner.lock().unwrap();
        self.party_with(&mut inner)
    }

    pub fn is_host(&self) -> bool {
        self.party().is_some_and(|p| p.host_id == self.groups.my_id)
    }

    pub fn start(self: &Arc<Self>, rt: &Handle) {
        *self.groups.current_party.lock().unwrap() = Some(self.party_ref.party_id.clone());
        self.groups.send(self.gid(), "join", json!({}));
        let me = self.clone();
        let mut events = self.groups.events();
        let task = rt.spawn(async move {
            let mut tick = tokio::time::interval(Duration::from_millis(400));
            let mut here = tokio::time::interval(Duration::from_secs(15));
            here.tick().await;
            loop {
                tokio::select! {
                    _ = tick.tick() => me.tick(),
                    _ = here.tick() => me.groups.send(me.gid(), "here", json!({})),
                    e = events.recv() => match e {
                        Ok(e) => me.on_event(e),
                        Err(RecvError::Lagged(_)) => {}
                        Err(RecvError::Closed) => return,
                    },
                }
            }
        });
        *self.task.lock().unwrap() = Some(task);
    }

    fn system_line(&self, text: String) {
        push_capped(
            &self.chat,
            ChatLine {
                from: String::new(),
                name: String::new(),
                text,
                at: now_ms(),
                mine: false,
            },
            100,
        );
    }

    fn on_event(&self, e: super::GroupEvent) {
        if e.group_id != self.gid() || e.from == self.groups.my_id {
            return;
        }
        let now = now_ms();
        self.inner.lock().unwrap().present.insert(e.from.clone(), now);
        match e.kind.as_str() {
            "chat" => {
                let line = ChatLine {
                    from: e.from,
                    name: e.name,
                    text: opt_string(&e.data, "text"),
                    at: now,
                    mine: false,
                };
                push_capped(&self.chat, line, 100);
                self.unread.update(|n| *n += 1);
            }
            "react" => {
                let r = Reaction {
                    emoji: opt_string(&e.data, "emoji"),
                    name: e.name,
                    at: now,
                };
                push_capped(&self.reactions, r, 20);
                self.unread.update(|n| *n += 1);
            }
            "join" => {
                self.system_line(format!("{} joined", e.name));
                self.groups.send(self.gid(), "here", json!({}));
            }
            "leave" => {
                {
                    let mut i = self.inner.lock().unwrap();
                    i.present.remove(&e.from);
                    i.buffering.remove(&e.from);
                }
                self.system_line(format!("{} left", e.name));
            }
            "buffer" => {
                let mut i = self.inner.lock().unwrap();
                if opt_bool(&e.data, "on") {
                    i.buffering.insert(e.from, (e.name, now));
                } else {
                    i.buffering.remove(&e.from);
                }
            }
            _ => {}
        }
    }

    fn publish(&self, inner: &mut Inner, p: Party) {
        if inner.last_sent.as_ref() == Some(&p) {
            return;
        }
        self.groups.put_party(self.gid(), &p);
        inner.last_sent = Some(p);
        inner.sent_at = now_ms();
    }

    fn tick(&self) {
        let me = self.groups.my_id.clone();
        let player = &*self.player;
        let mut i = self.inner.lock().unwrap();
        let now = now_ms();
        i.present.retain(|_, t| now - *t <= 40_000);
        self.watching.set(i.present.len() + 1);
        let Some(p) = self.party_with(&mut i) else {
            self.status.set(Some("The watch party ended".into()));
            return;
        };
        let relay_now = self.groups.relay_now();

        // Tell others when we're stuck buffering, so the host can wait for us.
        let buf = player.is_buffering();
        if buf != i.i_buffer {
            i.i_buffer = buf;
            self.groups.send(self.gid(), "buffer", json!({"on": buf}));
        }

        // Host: hold everyone while a member buffers (at most 30 s each), then resume.
        if p.host_id == me {
            i.buffering.retain(|_, (_, since)| now - *since <= 30_000);
            let waiting_for = i.buffering.values().next().map(|(n, _)| n.clone());
            if waiting_for.is_some() && p.playing && p.hold_for.is_none() {
                let pos = player.position_ms();
                self.publish(
                    &mut i,
                    Party {
                        playing: false,
                        position_ms: pos,
                        at: relay_now,
                        hold_for: waiting_for,
                        ..p
                    },
                );
                player.pause();
                i.prev_playing = Some(false);
                i.prev_pos = player.position_ms();
                i.prev_at = now;
                return;
            } else if waiting_for.is_none() && p.hold_for.is_some() {
                let pos = player.position_ms();
                self.publish(
                    &mut i,
                    Party {
                        playing: true,
                        position_ms: pos,
                        at: relay_now,
                        hold_for: None,
                        ..p
                    },
                );
                player.play();
                i.prev_playing = Some(true);
                i.prev_pos = player.position_ms();
                i.prev_at = now;
                return;
            }
        }
        self.status
            .set(p.hold_for.as_ref().map(|n| format!("Waiting for {n}…")));

        let expected = p.expected_at(relay_now);
        let local = player.position_ms();
        let local_playing = player.is_playing();

        // Did the user act on this player since the last tick? (Changes we apply ourselves update
        // prev_*, so they never count as the user's.)
        let prev = i.prev_playing;
        let projected = if prev == Some(true) && !buf {
            i.prev_pos + (now - i.prev_at)
        } else {
            i.prev_pos
        };
        let user_toggled = prev.is_some_and(|pp| pp != local_playing);
        let user_seeked = prev.is_some() && !buf && (local - projected).abs() > 3_000;
        i.prev_playing = Some(local_playing);
        i.prev_pos = local;
        i.prev_at = now;
        if (user_toggled || user_seeked) && p.hold_for.is_none() && (p.host_id == me || p.everyone) {
            self.publish(
                &mut i,
                Party {
                    playing: local_playing,
                    position_ms: local,
                    at: relay_now,
                    ..p
                },
            );
            return;
        }
        // (Not allowed to control: snap back to the party below.)

        // Host keeps the stored position fresh for people who join later.
        if p.host_id == me && p.playing && relay_now - p.at > 20_000 {
            self.publish(
                &mut i,
                Party {
                    position_ms: local,
                    at: relay_now,
                    ..p.clone()
                },
            );
        }

        // Follow the party.
        if p.playing != local_playing {
            if p.playing {
                player.play()
            } else {
                player.pause()
            }
            i.prev_playing = Some(p.playing);
        }
        if buf {
            return;
        }
        let diff = expected - local;
        if diff.abs() > 2_000 {
            player.seek_to(expected);
            player.set_rate(p.rate);
            i.nudging = false;
            i.prev_pos = expected;
        } else if p.playing && diff.abs() > 350 {
            player.set_rate(p.rate * if diff > 0 { 1.05 } else { 0.95 });
            i.nudging = true;
        } else if i.nudging && diff.abs() < 120 {
            player.set_rate(p.rate);
            i.nudging = false;
        }
    }

    pub fn send_chat(&self, text: &str) {
        if text.trim().is_empty() {
            return;
        }
        let t: String = text.chars().take(500).collect();
        self.groups.send(self.gid(), "chat", json!({"text": t}));
        let line = ChatLine {
            from: self.groups.my_id.clone(),
            name: self.groups.my_name(),
            text: text.to_string(),
            at: now_ms(),
            mine: true,
        };
        push_capped(&self.chat, line, 100);
    }

    pub fn react(&self, emoji: &str) {
        self.groups.send(self.gid(), "react", json!({"emoji": emoji}));
        let r = Reaction {
            emoji: emoji.to_string(),
            name: self.groups.my_name(),
            at: now_ms(),
        };
        push_capped(&self.reactions, r, 20);
    }

    pub fn set_everyone_can_control(&self, on: bool) {
        let mut i = self.inner.lock().unwrap();
        if let Some(p) = self.party_with(&mut i).filter(|p| p.host_id == self.groups.my_id) {
            self.publish(&mut i, Party { everyone: on, ..p });
        }
    }

    pub fn everyone_can_control(&self) -> bool {
        self.party().is_some_and(|p| p.everyone)
    }

    /// Leaving: the host ends the party for everyone.
    pub fn stop(&self) {
        {
            let mut cur = self.groups.current_party.lock().unwrap();
            if cur.as_deref() == Some(self.party_ref.party_id.as_str()) {
                *cur = None;
            }
        }
        if let Some(t) = self.task.lock().unwrap().take() {
            t.abort();
        }
        self.groups.send(self.gid(), "leave", json!({}));
        if self.is_host() {
            self.groups.end_party(self.gid());
        }
    }
}
