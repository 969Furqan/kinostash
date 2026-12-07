//! Saves what went wrong when the app crashes, so the next start can offer to share it. Nothing is
//! sent anywhere by itself.

use std::path::{Path, PathBuf};
use std::sync::OnceLock;

static FILE: OnceLock<PathBuf> = OnceLock::new();

fn file_in(files_dir: &Path) -> PathBuf {
    files_dir.join("last_crash.txt")
}

/// Record panics in `files_dir/last_crash.txt` (then carry on as before: the app ends).
pub fn install(files_dir: &Path, version: &str, device: &str) {
    let path = file_in(files_dir);
    let _ = FILE.set(path.clone());
    let header = format!(
        "Kinostash {version} · {} {} · {device}",
        std::env::consts::OS,
        std::env::consts::ARCH
    );
    let previous = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let thread = std::thread::current();
        let report = format!(
            "{header}\nThread: {}\n\n{info}\n\n{}",
            thread.name().unwrap_or("?"),
            std::backtrace::Backtrace::force_capture()
        );
        let _ = std::fs::write(&path, report);
        previous(info);
    }));
}

/// The crash report from the previous run, if any (removed once read).
pub fn take_last() -> Option<String> {
    let path = FILE.get()?;
    let text = std::fs::read_to_string(path).ok()?;
    let _ = std::fs::remove_file(path);
    Some(text).filter(|t| !t.trim().is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn report_is_kept_until_read() {
        let dir = std::env::temp_dir().join(format!("kinostash-crash-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        install(&dir, "1.2.3", "test");
        let r = std::panic::catch_unwind(|| panic!("boom"));
        assert!(r.is_err());
        let text = take_last().unwrap();
        assert!(text.starts_with("Kinostash 1.2.3"), "{text}");
        assert!(text.contains("boom"));
        assert!(take_last().is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
