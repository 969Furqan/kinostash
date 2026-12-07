//! Kinostash's shared logic, used by the Android and desktop apps.

pub mod addon_client;
pub mod addons;
pub mod anime_ids;
pub mod bitfield;
pub mod history;
pub mod http;
pub mod library;
pub mod models;
pub mod picker;
pub mod platform;
pub mod prefs;
pub mod search_history;
pub mod settings;
pub mod state;
pub mod util;

pub use models::*;
pub use platform::Platform;
pub use prefs::{Prefs, PrefsStore};
pub use state::State;
