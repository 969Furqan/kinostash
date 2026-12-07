//! Video frames from mpv's software renderer, drawn on a thread of their own at the size of the
//! player and handed to the UI as images.

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::JoinHandle;
use std::time::Duration;

use kinostash_core::player::mpv::Mpv;
use slint::{Rgba8Pixel, SharedPixelBuffer};

pub type Frame = SharedPixelBuffer<Rgba8Pixel>;

#[derive(Default)]
struct Shared {
    width: AtomicU32,
    height: AtomicU32,
    /// The UI still has the last frame to show: don't send another yet.
    pending: AtomicBool,
    stop: AtomicBool,
    wake: (Mutex<bool>, Condvar),
}

impl Shared {
    fn notify(&self) {
        *self.wake.0.lock().unwrap() = true;
        self.wake.1.notify_one();
    }
}

pub struct VideoOutput {
    shared: Arc<Shared>,
    thread: Option<JoinHandle<()>>,
}

impl VideoOutput {
    /// Start drawing; `on_frame` is called (on the render thread) with each new frame.
    pub fn start(mpv: &Arc<Mpv>, on_frame: impl Fn(Frame) + Send + 'static) -> anyhow::Result<Self> {
        let shared = Arc::new(Shared::default());
        let s = shared.clone();
        let mut renderer = mpv.software_renderer(move || s.notify())?;
        let s = shared.clone();
        let thread = std::thread::Builder::new().name("video".into()).spawn(move || {
            let mut size = (0, 0);
            let mut dirty = false;
            let mut buf: Vec<u8> = Vec::new();
            loop {
                {
                    let (lock, cv) = &s.wake;
                    let mut woken = lock.lock().unwrap();
                    if !*woken {
                        woken = cv.wait_timeout(woken, Duration::from_millis(100)).unwrap().0;
                    }
                    *woken = false;
                }
                if s.stop.load(Ordering::SeqCst) {
                    break;
                }
                let want = (s.width.load(Ordering::SeqCst), s.height.load(Ordering::SeqCst));
                // Reading the flag clears it: remember a frame we couldn't draw yet.
                dirty |= renderer.needs_frame();
                if want.0 == 0 || want.1 == 0 || !(dirty || want != size) || s.pending.load(Ordering::SeqCst) {
                    continue;
                }
                dirty = false;
                size = want;
                buf.resize(want.0 as usize * want.1 as usize * 4, 0);
                if renderer.render(want.0, want.1, &mut buf).is_err() {
                    continue;
                }
                // "rgb0" leaves the fourth byte undefined; make every pixel opaque.
                for px in buf.as_chunks_mut::<4>().0 {
                    px[3] = 255;
                }
                s.pending.store(true, Ordering::SeqCst);
                on_frame(SharedPixelBuffer::clone_from_slice(&buf, want.0, want.1));
            }
            drop(renderer);
        })?;
        Ok(Self {
            shared,
            thread: Some(thread),
        })
    }

    /// The size to draw at, in physical pixels.
    pub fn resize(&self, width: u32, height: u32) {
        self.shared.width.store(width, Ordering::SeqCst);
        self.shared.height.store(height, Ordering::SeqCst);
        self.shared.notify();
    }

    /// The UI has shown the last frame.
    pub fn shown(&self) {
        self.shared.pending.store(false, Ordering::SeqCst);
        self.shared.notify();
    }
}

impl Drop for VideoOutput {
    fn drop(&mut self) {
        self.shared.stop.store(true, Ordering::SeqCst);
        self.shared.notify();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}
