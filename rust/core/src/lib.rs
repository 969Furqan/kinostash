//! Kinostash's shared logic, used by the Android and desktop apps.

pub mod account;
pub mod addon_client;
pub mod addons;
pub mod anime_ids;
pub mod background;
pub mod bitfield;
pub mod core;
pub mod downloads;
pub mod groups;
pub mod history;
pub mod home;
pub mod http;
pub mod lang;
pub mod library;
pub mod migrate;
pub mod models;
pub mod picker;
pub mod platform;
pub mod player;
pub mod prefs;
pub mod search_history;
pub mod server;
pub mod settings;
pub mod state;
pub mod title_actions;
pub mod upcoming;
pub mod updates;
pub mod util;
pub mod watch_sync;

pub use crate::core::{core, Core};
pub use models::*;
pub use platform::Platform;
pub use prefs::{Prefs, PrefsStore};
pub use state::State;
