//! The Kinostash app (Slint UI on the shared core).

slint::include_modules!();

#[cfg(target_os = "android")]
mod android;
pub mod crash;
pub mod desktop;
#[cfg(not(target_os = "android"))]
mod gl_video;
mod images;
mod keep_awake;
pub mod ui;
mod video;
