//! Groups: your groups, one group's page (invite, members, shared downloads, parties), creating
//! and joining groups, and the "someone started a watch party" banner.

use std::cell::RefCell;
use std::collections::HashSet;
use std::rc::{Rc, Weak};

use kinostash_core::downloads::DownloadStatus;
use kinostash_core::groups::{Access, Group, GroupLive};
use kinostash_core::util::day_label;
use slint::{ComponentHandle, ModelRc, VecModel};

use super::menus::Item;
use super::{on_ui, toast, App, Screen};
use crate::{CredentialsState, GroupCardData, GroupsState, MemberData, ShareData};

const ONLINE_MS: i64 = 5 * 60_000;

#[derive(Default)]
pub struct Groups {
    app: RefCell<Weak<App>>,
    /// The groups in the list, in order.
    listed: RefCell<Vec<Group>>,
    /// The group whose page is open.
    open: RefCell<Option<String>>,
    /// Shared downloads on the open page (newest first), by row.
    shares: RefCell<Vec<kinostash_core::groups::GroupDownload>>,
    /// Party ids whose banner was dismissed (or joined).
    dismissed: RefCell<HashSet<String>>,
    /// The group of the party in the banner.
    invite: RefCell<Option<String>>,
}

fn name_of(g: &Group, l: Option<&GroupLive>) -> String {
    l.and_then(|l| l.name.clone()).unwrap_or_else(|| g.name.clone())
}

impl Groups {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<GroupsState>();
        macro_rules! on {
            ($state:ident, $setter:ident, |$g:ident, $a:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                $state.$setter(move |$($arg),*| {
                    if let Some($g) = w.upgrade() {
                        if let Some($a) = $g.app() {
                            $body;
                        }
                    }
                });
            }};
        }
        on!(s, on_create, |_g, a| credentials(&a, true));
        on!(s, on_join, |_g, a| credentials(&a, false));
        on!(s, on_set_name, |_g, a| {
            let name = a.core.groups.my_name();
            a.prompt(
                "Your name",
                &name,
                "Shown to your groups",
                |a, v| {
                    let v = v.trim();
                    if !v.is_empty() {
                        a.core.groups.set_my_name(v);
                        a.groups.render();
                    }
                },
                None,
            );
        });
        on!(s, on_set_relay, |_g, a| {
            let url = a.core.settings.relay_url();
            a.prompt(
                "Relay address",
                &url,
                "https://…",
                |a, v| {
                    a.core.settings.set_relay_url(&v);
                    a.core.groups.start();
                    a.groups.render();
                },
                None,
            );
        });
        on!(s, on_open, |g, a, i| {
            let id = g.listed.borrow().get(i as usize).map(|x| x.id.clone());
            if let Some(id) = id {
                a.push(Screen::Group { id });
            }
        });
        on!(s, on_join_party_of, |g, a, i| {
            let id = g.listed.borrow().get(i as usize).map(|x| x.id.clone());
            if let Some(id) = id {
                a.join_party(&id);
            }
        });
        on!(s, on_back, |_g, a| {
            a.back();
        });
        on!(s, on_rename, |g, a| {
            let Some(id) = g.open.borrow().clone() else { return };
            let Some(group) = a.core.groups.group(&id) else { return };
            let name = name_of(&group, Some(&a.core.groups.live_of(&id)));
            a.prompt(
                "Rename group",
                &name,
                "Group name",
                move |a, v| {
                    let v = v.trim();
                    if !v.is_empty() {
                        a.core.groups.rename(&id, v);
                    }
                },
                None,
            );
        });
        on!(s, on_join_party, |g, a| {
            if let Some(id) = g.open.borrow().clone() {
                a.join_party(&id);
            }
        });
        on!(s, on_copied, |_g, a| {
            let st = a.window.global::<GroupsState>();
            a.window.invoke_copy_text(st.get_invite_value());
            let what = if st.get_invite_label().is_empty() {
                "Invite code"
            } else {
                "Group username"
            };
            a.show_snackbar(&format!("{what} copied"), "", 3);
        });
        on!(s, on_share_invite, |g, a| {
            let Some(id) = g.open.borrow().clone() else { return };
            let Some(group) = a.core.groups.group(&id) else { return };
            let text = match &group.handle {
                Some(h) => format!(
                    "Join my Kinostash group: open Kinostash → Groups → Join a group.\nGroup username: {h}\n(I'll send you the password separately.)"
                ),
                None => format!(
                    "Join my Kinostash group \"{}\": open Kinostash → Groups → Join a group → Have an old invite code instead?, and paste:\n{}",
                    name_of(&group, Some(&a.core.groups.live_of(&id))),
                    group.invite_code()
                ),
            };
            a.window.invoke_copy_text(text.into());
            a.show_snackbar("Invitation copied: paste it in a message", "", 4);
        });
        on!(s, on_auto_download_changed, |g, a, on| {
            if let Some(id) = g.open.borrow().clone() {
                a.core.groups.set_auto_download(&id, on);
            }
        });
        on!(s, on_auto_join_changed, |g, a, on| {
            if let Some(id) = g.open.borrow().clone() {
                a.core.groups.set_auto_join(&id, on);
            }
        });
        on!(s, on_share_download, |g, a, i| {
            if let Some(d) = g.shares.borrow().get(i as usize) {
                if a.core.downloads.enqueue(&d.stream, &d.meta).is_some() {
                    super::start_downloads();
                }
            }
        });
        on!(s, on_share_play, |g, a, i| {
            let vid = g.shares.borrow().get(i as usize).map(|d| d.meta.video_id.clone());
            if let Some(d) = vid.and_then(|v| a.core.downloads.completed_for_video(&v)) {
                a.play_download(d);
            }
        });
        on!(s, on_share_remove, |g, a, i| {
            let ids = (
                g.open.borrow().clone(),
                g.shares.borrow().get(i as usize).map(|d| d.id.clone()),
            );
            if let (Some(gid), Some(did)) = ids {
                a.core.groups.unshare_download(&gid, &did);
            }
        });
        on!(s, on_leave, |g, a| {
            let Some(id) = g.open.borrow().clone() else { return };
            let Some(group) = a.core.groups.group(&id) else { return };
            let name = name_of(&group, Some(&a.core.groups.live_of(&id)));
            a.menu(
                &format!("Leave {name}? Downloads you already have stay on this device."),
                vec![Item::new("Leave", move |a| {
                    a.core.groups.leave(&id);
                    a.back();
                })],
            );
        });
        on!(s, on_invite_later, |g, a| {
            g.dismiss_invite(&a);
        });
        on!(s, on_invite_join, |g, a| {
            let id = g.invite.borrow().clone();
            g.dismiss_invite(&a);
            if let Some(id) = id {
                a.join_party(&id);
            }
        });

        let c = app.window.global::<CredentialsState>();
        on!(c, on_cancel, |_g, a| a
            .window
            .global::<CredentialsState>()
            .set_open(false));
        on!(c, on_use_code, |_g, a| {
            a.window.global::<CredentialsState>().set_open(false);
            a.prompt(
                "Join with an invite code",
                "",
                "Invite code (KS-…)",
                |a, v| match a.core.groups.join_with_code(v.trim()) {
                    Some(g) => a.push(Screen::Group { id: g.id }),
                    None => toast("That code isn't valid", false),
                },
                None,
            );
        });
        on!(c, on_submit, |_g, a| submit(&a));

        let core = &app.core;
        super::watch_state(
            core,
            core.groups.groups.subscribe(),
            |l| l.clone(),
            |a| a.groups.render(),
        );
        super::watch_state(core, core.groups.live.subscribe(), |l| l.clone(), |a| a.groups.render());
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| {
                l.iter()
                    .map(|d| (d.id.clone(), d.status, d.bytes_done))
                    .collect::<Vec<_>>()
            },
            |a| {
                if a.groups.open.borrow().is_some() {
                    a.groups.render();
                }
            },
        );
        // Auto-join: the core asks when a party starts in a group that has it on.
        core.groups.set_on_auto_join(|group_id| {
            let id = group_id.to_string();
            on_ui(move |a| a.join_party(&id));
        });
        self.render();
    }

    /// Show the list (the Groups tab).
    pub fn show_list(&self) {
        *self.open.borrow_mut() = None;
        self.render();
    }

    /// Show one group's page; a party running there (that you're not in) is joined.
    pub fn show_group(&self, id: &str) {
        let first = self.open.borrow().as_deref() != Some(id);
        *self.open.borrow_mut() = Some(id.to_string());
        self.render();
        let Some(app) = self.app() else { return };
        if first {
            let l = app.core.groups.live_of(id);
            if let Some(p) = l.party.filter(|p| p.host_id != app.core.groups.my_id) {
                if app.core.groups.current_party.lock().unwrap().as_deref() != Some(p.id.as_str()) {
                    self.dismissed.borrow_mut().insert(p.id);
                    app.join_party(id);
                }
            }
        }
    }

    fn dismiss_invite(&self, app: &Rc<App>) {
        let id = self.invite.borrow().clone();
        if let Some(p) = id.and_then(|g| app.core.groups.live_of(&g).party) {
            self.dismissed.borrow_mut().insert(p.id);
        }
        self.render();
    }

    pub fn render(&self) {
        let Some(app) = self.app() else { return };
        let core = &app.core;
        let s = app.window.global::<GroupsState>();
        let groups = core.groups.groups.get();
        let live = core.groups.live.get();
        let me = core.groups.my_id.clone();
        let now = core.groups.relay_now();

        // The list.
        s.set_needs_relay(core.groups.relay_url().is_empty());
        s.set_my_name(core.groups.my_name().into());
        let cards: Vec<GroupCardData> = groups
            .iter()
            .map(|g| {
                let l = live.get(&g.id);
                let members = l.map_or(0, |l| l.members.len());
                let online = l.map_or(0, |l| l.members.iter().filter(|m| now - m.seen < ONLINE_MS).count());
                let mut parts = vec![
                    format!("{members} members · {online} online"),
                    format!("{} shared downloads", l.map_or(0, |l| l.downloads.len())),
                ];
                if l.and_then(|l| l.host_id.as_deref()) == Some(me.as_str()) {
                    parts.push("you host".into());
                }
                if !l.is_some_and(|l| l.connected) {
                    parts.push("offline".into());
                }
                GroupCardData {
                    name: name_of(g, l).into(),
                    line: parts.join(" · ").into(),
                    party: l
                        .and_then(|l| l.party.as_ref())
                        .map(|p| p.title.chars().take(40).collect::<String>())
                        .unwrap_or_default()
                        .into(),
                }
            })
            .collect();
        s.set_groups(ModelRc::new(VecModel::from(cards)));
        *self.listed.borrow_mut() = groups.clone();

        // The party banner: a party you're not in, that you haven't dismissed.
        let current = core.groups.current_party.lock().unwrap().clone();
        let invite = groups.iter().find_map(|g| {
            let l = live.get(&g.id)?;
            let p = l.party.as_ref()?;
            (!self.dismissed.borrow().contains(&p.id) && current.as_deref() != Some(p.id.as_str()) && p.host_id != me)
                .then_some((g, l, p))
        });
        match invite {
            Some((g, l, p)) => {
                s.set_invite_title(format!("{} started a watch party", p.host_name).into());
                s.set_invite_line(format!("{} · {}", name_of(g, Some(l)), p.title).into());
                *self.invite.borrow_mut() = Some(g.id.clone());
            }
            None => {
                s.set_invite_title("".into());
                *self.invite.borrow_mut() = None;
            }
        }

        // One group.
        let Some(id) = self.open.borrow().clone() else { return };
        let Some(g) = groups.iter().find(|g| g.id == id) else {
            return;
        };
        let l = live.get(&id).cloned().unwrap_or_default();
        let host = l.host_id.as_deref() == Some(me.as_str());
        s.set_name(name_of(g, Some(&l)).into());
        s.set_connected(l.connected);
        s.set_error(l.error.clone().unwrap_or_default().into());
        s.set_host(host);
        match &l.party {
            Some(p) => {
                s.set_party_title(p.title.clone().into());
                s.set_party_line(
                    format!(
                        "Hosted by {} · {}",
                        p.host_name,
                        if p.playing { "playing" } else { "paused" }
                    )
                    .into(),
                );
            }
            None => s.set_party_title("".into()),
        }
        match &g.handle {
            Some(h) => {
                s.set_invite_hint("People join with the group username and its password (Groups → Join a group). Tell them the password privately.".into());
                s.set_invite_label("Group username:".into());
                s.set_invite_value(h.clone().into());
            }
            None => {
                s.set_invite_hint("Anyone with this code can join and read the group. Share it privately.".into());
                s.set_invite_label("".into());
                s.set_invite_value(g.invite_code().into());
            }
        }
        let members: Vec<MemberData> = l
            .members
            .iter()
            .map(|m| {
                let online = now - m.seen < ONLINE_MS;
                let mut name = m.name.clone();
                if m.id == me {
                    name.push_str(" (you)");
                }
                if l.host_id.as_deref() == Some(m.id.as_str()) {
                    name.push_str(" · host");
                }
                MemberData {
                    name: name.into(),
                    line: if online {
                        "online".into()
                    } else {
                        format!("seen {}", day_label(m.seen)).into()
                    },
                    online,
                }
            })
            .collect();
        s.set_members(ModelRc::new(VecModel::from(members)));
        s.set_shares_hint(
            if host {
                "Use “Download for group” on a title's streams or episodes: it downloads here and on every member's device."
            } else {
                "What the host shares downloads to this device automatically while Kinostash is open."
            }
            .into(),
        );
        s.set_auto_download(g.auto_download);
        s.set_auto_join(g.auto_join);
        let mine = core.downloads.store.items.get();
        let shares: Vec<_> = l.downloads.iter().rev().cloned().collect();
        let rows: Vec<ShareData> = shares
            .iter()
            .map(|d| {
                let have = mine
                    .iter()
                    .find(|m| m.video_id.as_deref() == Some(d.meta.video_id.as_str()));
                let done = have.is_some_and(|m| m.status == DownloadStatus::Completed);
                ShareData {
                    title: d.meta.title.clone().into(),
                    line: match have {
                        None => "Not on this device".into(),
                        Some(_) if done => "Downloaded here".into(),
                        Some(m) => format!("Downloading here · {}%", (m.progress() * 100.0) as i32).into(),
                    },
                    here: done,
                    can_download: have.is_none(),
                    can_play: done,
                }
            })
            .collect();
        *self.shares.borrow_mut() = shares;
        s.set_shares(ModelRc::new(VecModel::from(rows)));
    }
}

fn credentials(app: &Rc<App>, create: bool) {
    let c = app.window.global::<CredentialsState>();
    c.set_create(create);
    c.set_handle("".into());
    c.set_name("".into());
    c.set_pass("".into());
    c.set_pass2("".into());
    c.set_busy(false);
    c.set_error("".into());
    c.set_open(true);
}

fn submit(app: &Rc<App>) {
    let c = app.window.global::<CredentialsState>();
    if c.get_busy() {
        return;
    }
    let create = c.get_create();
    let handle = c.get_handle().to_string();
    let name = c.get_name().to_string();
    let pass = c.get_pass().to_string();
    if handle.trim().is_empty() || pass.is_empty() {
        c.set_error("Enter the group username and password.".into());
        return;
    }
    if create && pass != c.get_pass2().as_str() {
        c.set_error("The passwords don't match.".into());
        return;
    }
    c.set_busy(true);
    c.set_error("".into());
    let core = app.core.clone();
    app.core.rt.spawn(async move {
        let r = if create {
            core.groups.create(&handle, &pass, &name).await
        } else {
            core.groups.join(&handle, &pass).await
        };
        on_ui(move |a| {
            let c = a.window.global::<CredentialsState>();
            c.set_busy(false);
            match r {
                Access::Ok(g) => {
                    c.set_open(false);
                    a.push(Screen::Group { id: g.id });
                }
                Access::Error(e) => c.set_error(e.into()),
            }
        });
    });
}
