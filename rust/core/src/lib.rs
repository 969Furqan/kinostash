//! Kinostash's shared logic, used by the Android and desktop apps.

pub mod http;
pub mod platform;
pub mod prefs;
pub mod util;

pub use platform::Platform;
pub use prefs::{Prefs, PrefsStore};
