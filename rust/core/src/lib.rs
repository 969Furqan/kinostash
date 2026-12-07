//! Kinostash's shared logic, used by the Android and desktop apps.

pub mod addon_client;
pub mod addons;
pub mod anime_ids;
pub mod http;
pub mod models;
pub mod platform;
pub mod prefs;
pub mod state;
pub mod util;

pub use models::*;
pub use platform::Platform;
pub use prefs::{Prefs, PrefsStore};
pub use state::State;
