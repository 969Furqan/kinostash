//! Keeps the display on (and the computer from sleeping) while a video plays. Windows:
//! SetThreadExecutionState from one dedicated thread (the request belongs to the thread that makes
//! it). Other systems: nothing (only Windows is supported).

use std::sync::mpsc::{channel, Sender};
use std::sync::{Mutex, OnceLock};

fn worker() -> &'static Mutex<Sender<bool>> {
    static TX: OnceLock<Mutex<Sender<bool>>> = OnceLock::new();
    TX.get_or_init(|| {
        let (tx, rx) = channel::<bool>();
        std::thread::Builder::new()
            .name("keep-awake".into())
            .spawn(move || {
                while let Ok(on) = rx.recv() {
                    apply(on);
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
fn apply(_on: bool) {}
