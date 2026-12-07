use std::sync::Arc;

use kinostash_app::{desktop::DesktopPlatform, ui};
use kinostash_core::core::Core;

fn main() -> anyhow::Result<()> {
    let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build()?;
    let platform = match std::env::var_os("KINOSTASH_HOME") {
        Some(dir) => DesktopPlatform::at(dir.into()),
        None => DesktopPlatform::new(),
    };
    let core = Core::init(Arc::new(platform), rt.handle().clone()).clone();
    ui::run(core)
}
