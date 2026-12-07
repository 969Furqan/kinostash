//! The app's settings (stored in the "settings" prefs, with the Kotlin app's keys and values).

use std::sync::Arc;

use crate::picker::QualityPref;
use crate::prefs::Prefs;

/// The project's own relay (users can also enter their own).
pub const DEFAULT_RELAY: &str = "https://kinostash-relay.969-furqan.workers.dev";

macro_rules! named_enum {
    ($(#[$m:meta])* $name:ident { $($(#[$vm:meta])* $v:ident = $key:literal, $label:literal;)* }) => {
        $(#[$m])*
        #[derive(Clone, Copy, Debug, PartialEq, Eq)]
        pub enum $name { $($(#[$vm])* $v),* }
        impl $name {
            pub const ALL: &'static [$name] = &[$($name::$v),*];
            /// Name stored in settings (the Kotlin enum names).
            pub fn name(self) -> &'static str { match self { $($name::$v => $key),* } }
            pub fn label(self) -> &'static str { match self { $($name::$v => $label),* } }
            pub fn from_name(s: &str) -> Option<Self> { Self::ALL.iter().copied().find(|x| x.name() == s) }
        }
    };
}

named_enum! {
    /// How often the app looks for a new Kinostash version.
    UpdateFrequency {
        Launch = "LAUNCH", "Every time the app opens";
        Daily = "DAILY", "Once a day";
        Weekly = "WEEKLY", "Once a week";
    }
}

impl UpdateFrequency {
    pub fn interval_ms(self) -> i64 {
        match self {
            Self::Launch => 0,
            Self::Daily => 24 * 3600 * 1000,
            Self::Weekly => 7 * 24 * 3600 * 1000,
        }
    }
}

named_enum! {
    /// Which player opens streams and downloads.
    PlayerChoice {
        BuiltIn = "BUILT_IN", "Kinostash player";
        Ask = "ASK", "Ask every time";
        Vlc = "VLC", "VLC";
        Mx = "MX", "MX Player";
        MxPro = "MX_PRO", "MX Player Pro";
        Mpv = "MPV", "mpv";
        Just = "JUST", "Just Player";
    }
}

impl PlayerChoice {
    /// Android package of an external player.
    pub fn package_name(self) -> Option<&'static str> {
        match self {
            Self::Vlc => Some("org.videolan.vlc"),
            Self::Mx => Some("com.mxtech.videoplayer.ad"),
            Self::MxPro => Some("com.mxtech.videoplayer.pro"),
            Self::Mpv => Some("is.xyz.mpv"),
            Self::Just => Some("com.brouken.player"),
            Self::BuiltIn | Self::Ask => None,
        }
    }
}

named_enum! {
    /// When watched downloads are deleted automatically.
    AutoDeleteDelay {
        Off = "OFF", "Never";
        Immediately = "IMMEDIATELY", "Right after watching";
        Day = "DAY", "1 day after watching";
        ThreeDays = "THREE_DAYS", "3 days after watching";
        Week = "WEEK", "1 week after watching";
        Month = "MONTH", "1 month after watching";
    }
}

impl AutoDeleteDelay {
    pub fn ms(self) -> i64 {
        const DAY: i64 = 86_400_000;
        match self {
            Self::Off => -1,
            Self::Immediately => 0,
            Self::Day => DAY,
            Self::ThreeDays => 3 * DAY,
            Self::Week => 7 * DAY,
            Self::Month => 30 * DAY,
        }
    }
}

pub struct AppSettings {
    prefs: Arc<Prefs>,
}

fn lines(s: &str) -> Vec<String> {
    s.split('\n')
        .filter(|l| !l.trim().is_empty())
        .map(str::to_string)
        .collect()
}

macro_rules! int_setting {
    ($get:ident, $set:ident, $key:literal, $def:expr) => {
        pub fn $get(&self) -> i32 {
            self.prefs.get_int($key, $def)
        }
        pub fn $set(&self, v: i32) {
            self.prefs.set_int($key, v)
        }
    };
}

macro_rules! bool_setting {
    ($get:ident, $set:ident, $key:literal, $def:expr) => {
        pub fn $get(&self) -> bool {
            self.prefs.get_bool($key, $def)
        }
        pub fn $set(&self, v: bool) {
            self.prefs.set_bool($key, v)
        }
    };
}

macro_rules! string_setting {
    ($get:ident, $set:ident, $key:literal, $def:expr) => {
        pub fn $get(&self) -> String {
            self.prefs.string_or($key, $def)
        }
        pub fn $set(&self, v: &str) {
            self.prefs.set_string($key, Some(v))
        }
    };
}

macro_rules! enum_setting {
    ($get:ident, $set:ident, $key:literal, $ty:ty, $def:expr) => {
        pub fn $get(&self) -> $ty {
            self.prefs
                .get_string($key)
                .and_then(|s| <$ty>::from_name(&s))
                .unwrap_or($def)
        }
        pub fn $set(&self, v: $ty) {
            self.prefs.set_string($key, Some(v.name()))
        }
    };
}

impl AppSettings {
    pub fn new(prefs: Arc<Prefs>) -> Self {
        Self { prefs }
    }

    // --- General -------------------------------------------------------------------------------

    // Tab shown when the app opens: "home", "library" or "downloads".
    string_setting!(start_page, set_start_page, "start_page", "home");
    enum_setting!(quality, set_quality, "quality", QualityPref, QualityPref::Best);

    // --- Player --------------------------------------------------------------------------------

    enum_setting!(player, set_player, "player", PlayerChoice, PlayerChoice::BuiltIn);
    // Double-tap seek: first double-tap jumps seek_step; each further tap adds the same, up to seek_max.
    int_setting!(seek_step_sec, set_seek_step_sec, "seek_step", 10);
    int_setting!(seek_max_sec, set_seek_max_sec, "seek_max", 60);
    bool_setting!(swipe_brightness, set_swipe_brightness, "swipe_brightness", true);
    bool_setting!(swipe_volume, set_swipe_volume, "swipe_volume", true);
    // Swipe left/right anywhere to scrub backwards/forwards.
    bool_setting!(swipe_seek, set_swipe_seek, "swipe_seek", true);
    // Resume where you left off without asking.
    bool_setting!(auto_resume, set_auto_resume, "auto_resume", true);

    // --- Downloads -----------------------------------------------------------------------------

    enum_setting!(
        auto_delete_delay,
        set_auto_delete_delay,
        "auto_delete",
        AutoDeleteDelay,
        AutoDeleteDelay::Off
    );
    bool_setting!(auto_delete_movies, set_auto_delete_movies, "auto_delete_movies", true);
    bool_setting!(
        auto_delete_only_when_low,
        set_auto_delete_only_when_low,
        "auto_delete_low",
        false
    );

    // --- Groups --------------------------------------------------------------------------------

    /// Relay server for groups and watch parties (Cloudflare Worker or self-hosted, see relay/).
    pub fn relay_url(&self) -> String {
        self.prefs
            .get_string("relay_url")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| DEFAULT_RELAY.to_string())
    }
    pub fn set_relay_url(&self, v: &str) {
        self.prefs.set_string("relay_url", Some(v.trim()))
    }

    // --- Details and Home ----------------------------------------------------------------------

    // Episode list filter and sort (names of EpisodeFilter / EpisodeSort).
    string_setting!(episode_filter, set_episode_filter, "ep_filter", "ALL");
    string_setting!(episode_sort, set_episode_sort, "ep_sort", "NUMBER_ASC");
    // Home tab last picked: "" (all), "movie", "series"…
    string_setting!(home_tab, set_home_tab, "home_tab", "");

    /// Home rows: the user's order (row keys).
    pub fn home_row_order(&self) -> Vec<String> {
        lines(&self.prefs.string_or("home_row_order", ""))
    }
    pub fn set_home_row_order(&self, v: &[String]) {
        self.prefs.set_string("home_row_order", Some(&v.join("\n")))
    }
    /// Rows switched off (overriding the defaults).
    pub fn home_rows_off(&self) -> Vec<String> {
        lines(&self.prefs.string_or("home_rows_off", ""))
    }
    pub fn set_home_rows_off(&self, v: &[String]) {
        self.prefs.set_string("home_rows_off", Some(&v.join("\n")))
    }
    /// Rows switched on (overriding the defaults).
    pub fn home_rows_on(&self) -> Vec<String> {
        lines(&self.prefs.string_or("home_rows_on", ""))
    }
    pub fn set_home_rows_on(&self, v: &[String]) {
        self.prefs.set_string("home_rows_on", Some(&v.join("\n")))
    }
    /// Genres shown as rows on Home for a type ("movie", "series"); None until the user changes them.
    pub fn home_genres(&self, r#type: &str) -> Option<Vec<String>> {
        self.prefs.get_string(&format!("home_genres_{type}")).map(|s| lines(&s))
    }
    pub fn set_home_genres(&self, r#type: &str, genres: &[String]) {
        self.prefs
            .set_string(&format!("home_genres_{type}"), Some(&genres.join("\n")))
    }
    pub fn reset_home_rows(&self) {
        self.prefs.edit(|e| {
            e.put_string("home_row_order", Some(""))
                .put_string("home_rows_off", Some(""))
                .put_string("home_rows_on", Some(""))
                .remove("home_genres_movie")
                .remove("home_genres_series");
        });
    }

    // --- Subtitles -----------------------------------------------------------------------------

    // ISO language code ("en", "es"…) or "" for off by default.
    string_setting!(subtitle_language, set_subtitle_language, "sub_lang", "en");
    int_setting!(subtitle_size_percent, set_subtitle_size_percent, "sub_size", 100);
    // ARGB colours, as signed ints like the Kotlin app.
    int_setting!(
        subtitle_text_color,
        set_subtitle_text_color,
        "sub_color",
        0xFFFFFFFFu32 as i32
    );
    int_setting!(subtitle_background_color, set_subtitle_background_color, "sub_bg", 0);
    bool_setting!(subtitle_outline, set_subtitle_outline, "sub_outline", true);
    // Distance from the bottom of the screen, in percent of its height.
    int_setting!(subtitle_position_percent, set_subtitle_position_percent, "sub_pos", 8);
    // Horizontal offset, % of the screen width (− left, + right).
    int_setting!(subtitle_offset_x_percent, set_subtitle_offset_x_percent, "sub_x", 0);
    // Horizontal text scale: below 100 squeezes, above 100 stretches.
    int_setting!(subtitle_width_percent, set_subtitle_width_percent, "sub_w", 100);
    // Default subtitle delay in milliseconds (positive = later, negative = earlier).
    int_setting!(subtitle_delay_ms, set_subtitle_delay_ms, "sub_delay", 0);

    pub fn reset_subtitle_style(&self) {
        self.prefs.edit(|e| {
            e.put_int("sub_size", 100)
                .put_int("sub_color", 0xFFFFFFFFu32 as i32)
                .put_int("sub_bg", 0)
                .put_bool("sub_outline", true)
                .put_int("sub_pos", 8)
                .put_int("sub_x", 0)
                .put_int("sub_w", 100);
        });
    }

    bool_setting!(
        episode_notifications,
        set_episode_notifications,
        "episode_notifications",
        true
    );

    // --- App updates ---------------------------------------------------------------------------

    // Look for new versions automatically (on launch and in the background).
    bool_setting!(auto_check_updates, set_auto_check_updates, "auto_check_updates", true);
    enum_setting!(
        update_frequency,
        set_update_frequency,
        "update_frequency",
        UpdateFrequency,
        UpdateFrequency::Daily
    );
    // Show a system notification when an update is found in the background.
    bool_setting!(notify_updates, set_notify_updates, "notify_updates", true);
    // Download (and verify) updates in the background when on Wi-Fi, so installing is one tap.
    bool_setting!(
        auto_download_updates,
        set_auto_download_updates,
        "auto_download_updates",
        false
    );
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_and_changes() {
        let dir = tempfile::tempdir().unwrap();
        let s = AppSettings::new(Arc::new(Prefs::open(dir.path().join("settings.properties"))));
        assert_eq!(s.quality(), QualityPref::Best);
        assert_eq!(s.subtitle_text_color(), -1);
        assert_eq!(s.relay_url(), DEFAULT_RELAY);
        assert_eq!(s.home_genres("movie"), None);
        s.set_quality(QualityPref::Q1080);
        s.set_auto_delete_delay(AutoDeleteDelay::Week);
        s.set_home_row_order(&["up_next".into(), "cat:x".into()]);
        s.set_relay_url("  ");
        let s2 = AppSettings::new(Arc::new(Prefs::open(dir.path().join("settings.properties"))));
        assert_eq!(s2.quality(), QualityPref::Q1080);
        assert_eq!(s2.auto_delete_delay().ms(), 7 * 86_400_000);
        assert_eq!(s2.home_row_order(), vec!["up_next", "cat:x"]);
        assert_eq!(s2.relay_url(), DEFAULT_RELAY);
        s2.set_home_genres("movie", &[]);
        assert_eq!(s2.home_genres("movie"), Some(vec![]));
        s2.reset_home_rows();
        assert_eq!(s2.home_genres("movie"), None);
        assert_eq!(
            PlayerChoice::from_name("MX_PRO").unwrap().package_name(),
            Some("com.mxtech.videoplayer.pro")
        );
    }
}
