//! The watch party's chat panel beside the video: messages, reactions, and (for the host) who may
//! control playback.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};
use std::sync::Arc;

use kinostash_core::groups::party::PartySession;
use kinostash_core::player::session::PlayerSession;
use kinostash_core::util::now_ms;
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use super::App;
use crate::{ChatData, PartyState, ReactionData};

const EMOJIS: [&str; 8] = ["😂", "😮", "😍", "👏", "🔥", "😱", "😢", "👀"];
/// How long a reaction stays in the panel.
const REACTION_MS: i64 = 4_000;

#[derive(Default)]
pub struct PartyChat {
    app: RefCell<Weak<App>>,
    chat: Rc<VecModel<ChatData>>,
    reactions: Rc<VecModel<ReactionData>>,
    /// What's shown, to skip updates that change nothing.
    shown_chat: Cell<usize>,
    shown_reactions: RefCell<Vec<(String, String, i64)>>,
}

impl PartyChat {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    fn party(&self) -> Option<Arc<PartySession>> {
        self.app()?.player.current()?.party.get()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<PartyState>();
        s.set_chat(ModelRc::from(self.chat.clone()));
        s.set_reactions(ModelRc::from(self.reactions.clone()));
        let emojis: Vec<SharedString> = EMOJIS.iter().map(|e| SharedString::from(*e)).collect();
        s.set_emojis(ModelRc::new(VecModel::from(emojis)));
        let w = Rc::downgrade(self);
        s.on_send(move |text| {
            let Some(c) = w.upgrade() else { return };
            if let Some(p) = c.party() {
                p.send_chat(&text);
            }
            if let Some(app) = c.app() {
                app.window.global::<PartyState>().set_text("".into());
            }
            c.refresh();
        });
        let w = Rc::downgrade(self);
        s.on_react(move |emoji| {
            let Some(c) = w.upgrade() else { return };
            if let Some(p) = c.party() {
                p.react(&emoji);
            }
            c.refresh();
        });
        let w = Rc::downgrade(self);
        s.on_hide(move || {
            if let Some(c) = w.upgrade() {
                c.set_open(false);
            }
        });
        let w = Rc::downgrade(self);
        s.on_everyone_controls_changed(move |on| {
            if let Some(p) = w.upgrade().and_then(|c| c.party()) {
                p.set_everyone_can_control(on);
            }
        });
    }

    pub fn is_open(&self) -> bool {
        self.app().is_some_and(|a| a.window.global::<PartyState>().get_open())
    }

    pub fn set_open(&self, open: bool) {
        let Some(app) = self.app() else { return };
        app.window.global::<PartyState>().set_open(open);
        if open {
            self.shown_chat.set(usize::MAX);
            self.refresh();
        } else {
            app.window.invoke_focus_player();
        }
    }

    /// Copy the party's state to the panel (called by the player's tick, and after sending).
    pub fn refresh(&self) {
        let Some(app) = self.app() else { return };
        let s = app.window.global::<PartyState>();
        let Some(session) = app.player.current() else {
            s.set_open(false);
            return;
        };
        self.update(&session);
    }

    pub fn update(&self, session: &PlayerSession) {
        let Some(app) = self.app() else { return };
        let s = app.window.global::<PartyState>();
        let Some(p) = session.party.get() else {
            if s.get_open() {
                s.set_open(false);
            }
            return;
        };
        if !s.get_open() {
            return;
        }
        p.mark_read();
        let mut label = format!("Party · {} watching", p.watching.get());
        if p.is_host() {
            label += " · you host";
        }
        if let Some(status) = p.status.get() {
            label += &format!(" · {status}");
        }
        s.set_label(label.into());
        s.set_host(p.is_host());
        s.set_everyone_controls(p.everyone_can_control());

        let chat = p.chat.get();
        if chat.len() != self.shown_chat.get() {
            self.shown_chat.set(chat.len());
            self.chat.set_vec(
                chat.iter()
                    .map(|c| ChatData {
                        name: c.name.clone().into(),
                        text: c.text.clone().into(),
                        mine: c.mine,
                    })
                    .collect::<Vec<_>>(),
            );
        }
        let now = now_ms();
        let recent: Vec<(String, String, i64)> = p
            .reactions
            .get()
            .into_iter()
            .filter(|r| now - r.at < REACTION_MS)
            .map(|r| (r.emoji, r.name, r.at))
            .collect();
        let recent = recent[recent.len().saturating_sub(6)..].to_vec();
        if *self.shown_reactions.borrow() != recent {
            self.reactions.set_vec(
                recent
                    .iter()
                    .map(|(e, n, _)| ReactionData {
                        emoji: e.clone().into(),
                        name: n.clone().into(),
                    })
                    .collect::<Vec<_>>(),
            );
            *self.shown_reactions.borrow_mut() = recent;
        }
    }
}
