//! Keeps the display on (and the computer from sleeping) while a video plays. Windows:
//! SetThreadExecutionState from one dedicated thread (the request belongs to the thread that makes
//! it). Linux: tells the screensaver there's activity every 30 seconds.

use std::sync::mpsc::{channel, RecvTimeoutError, Sender};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

fn worker() -> &'static Mutex<Sender<bool>> {
    static TX: OnceLock<Mutex<Sender<bool>>> = OnceLock::new();
    TX.get_or_init(|| {
        let (tx, rx) = channel::<bool>();
        std::thread::Builder::new()
            .name("keep-awake".into())
            .spawn(move || {
                let mut on = false;
                loop {
                    match rx.recv_timeout(Duration::from_secs(30)) {
                        Ok(v) => {
                            on = v;
                            apply(on);
                        }
                        Err(RecvTimeoutError::Timeout) => {
                            if on && !cfg!(windows) {
                                apply(true);
                            }
                        }
                        Err(RecvTimeoutError::Disconnected) => return,
                    }
                }
            })
            .expect("keep-awake thread");
        Mutex::new(tx)
    })
}

pub fn set(on: bool) {
    let _ = worker().lock().unwrap().send(on);
}

#[cfg(windows)]
fn apply(on: bool) {
    #[link(name = "kernel32")]
    extern "system" {
        fn SetThreadExecutionState(flags: u32) -> u32;
    }
    const ES_CONTINUOUS: u32 = 0x8000_0000;
    const ES_SYSTEM_REQUIRED: u32 = 0x1;
    const ES_DISPLAY_REQUIRED: u32 = 0x2;
    // SAFETY: plain Win32 call with flag constants.
    unsafe {
        SetThreadExecutionState(if on {
            ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED
        } else {
            ES_CONTINUOUS
        });
    }
}

#[cfg(not(windows))]
fn apply(on: bool) {
    if on {
        let _ = std::process::Command::new("xdg-screensaver")
            .arg("reset")
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .status();
    }
}
