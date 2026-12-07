// No console window on Windows (logs still go to stderr when started from one).
#![cfg_attr(windows, windows_subsystem = "windows")]

use std::sync::Arc;

use kinostash_app::{desktop::DesktopPlatform, ui};
use kinostash_core::core::Core;

fn main() -> anyhow::Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();
    let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build()?;
    let platform = match std::env::var_os("KINOSTASH_HOME") {
        Some(dir) => DesktopPlatform::at(dir.into()),
        None => DesktopPlatform::new(),
    };
    // A libmpv shipped next to the program (the Windows installer) comes before the system's.
    if let Some(dir) = std::env::current_exe()
        .ok()
        .and_then(|e| e.parent().map(|p| p.to_path_buf()))
    {
        kinostash_core::player::mpv::set_search_dirs(vec![dir]);
    }
    {
        use kinostash_core::Platform;
        kinostash_app::crash::install(&platform.files_dir(), &platform.app_version(), &platform.device_name());
    }
    let core = Core::init(Arc::new(platform), rt.handle().clone()).clone();
    ui::run(core)
}
