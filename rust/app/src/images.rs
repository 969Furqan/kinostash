//! Poster and background images: fetched once (kept on disk), decoded and scaled off the UI thread,
//! and kept in memory for the posters on screen. Models register here; when an image arrives,
//! every row showing that URL gets it.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::rc::{Rc, Weak};

use sha2::{Digest, Sha256};
use slint::{Image, Model, Rgba8Pixel, SharedPixelBuffer, VecModel};

use crate::PosterData;

/// How many bytes of decoded images stay in memory (a 1280-wide backdrop is ~3.5 MB, a poster ~0.35 MB).
const MEMORY: usize = 96 << 20;

pub struct Images {
    rt: tokio::runtime::Handle,
    dir: PathBuf,
    cache: RefCell<HashMap<String, Image>>,
    order: RefCell<VecDeque<String>>,
    /// Bytes of the images in `cache`.
    bytes: std::cell::Cell<usize>,
    pending: RefCell<HashSet<String>>,
    models: RefCell<Vec<Weak<VecModel<PosterData>>>>,
    /// Other things waiting for one image (backgrounds, logos).
    waiting: RefCell<Waiters>,
}

/// Decoded pixels, ready to become an [Image] on the UI thread.
type Pixels = SharedPixelBuffer<Rgba8Pixel>;

/// Callbacks waiting for one image.
type Waiters = HashMap<String, Vec<Box<dyn FnOnce(Image)>>>;

fn size_of(img: &Image) -> usize {
    let s = img.size();
    s.width as usize * s.height as usize * 4
}

fn decode(bytes: &[u8], max_w: u32) -> Option<Pixels> {
    let img = image::load_from_memory(bytes).ok()?;
    let img = if img.width() > max_w {
        let h = (img.height() as u64 * max_w as u64 / img.width() as u64).max(1) as u32;
        img.thumbnail(max_w, h)
    } else {
        img
    };
    let rgba = img.to_rgba8();
    Some(SharedPixelBuffer::clone_from_slice(
        rgba.as_raw(),
        rgba.width(),
        rgba.height(),
    ))
}

impl Images {
    pub fn new(rt: tokio::runtime::Handle, cache_dir: PathBuf) -> Rc<Self> {
        let dir = cache_dir.join("img");
        let _ = std::fs::create_dir_all(&dir);
        Rc::new(Self {
            rt,
            dir,
            cache: Default::default(),
            order: Default::default(),
            bytes: Default::default(),
            pending: Default::default(),
            models: Default::default(),
            waiting: Default::default(),
        })
    }

    pub fn get(&self, url: &str) -> Option<Image> {
        self.cache.borrow().get(url).cloned()
    }

    /// Fill in the posters of `model` (now and as they arrive).
    pub fn fill(self: &Rc<Self>, model: &Rc<VecModel<PosterData>>) {
        {
            let mut models = self.models.borrow_mut();
            models.retain(|m| m.strong_count() > 0);
            if !models.iter().any(|m| m.as_ptr() == Rc::as_ptr(model)) {
                models.push(Rc::downgrade(model));
            }
        }
        for i in 0..model.row_count() {
            let Some(mut p) = model.row_data(i) else { continue };
            if p.poster_url.is_empty() || p.poster.size().width > 0 {
                continue;
            }
            match self.get(&p.poster_url) {
                Some(img) => {
                    p.poster = img;
                    model.set_row_data(i, p);
                }
                None => self.request(p.poster_url.to_string(), 240),
            }
        }
    }

    /// Fill in images of any model: `url` reads a row's image URL, `set` stores the image in it.
    pub fn fill_with<T: Clone + 'static>(
        self: &Rc<Self>,
        model: &Rc<VecModel<T>>,
        max_w: u32,
        url: fn(&T) -> slint::SharedString,
        set: fn(&mut T, Image),
    ) {
        for i in 0..model.row_count() {
            let Some(row) = model.row_data(i) else { continue };
            let u = url(&row).to_string();
            if u.is_empty() {
                continue;
            }
            if let Some(img) = self.get(&u) {
                let mut row = row;
                set(&mut row, img);
                model.set_row_data(i, row);
                continue;
            }
            let weak = Rc::downgrade(model);
            self.with(&u.clone(), max_w, move |img| {
                let Some(model) = weak.upgrade() else { return };
                for i in 0..model.row_count() {
                    if let Some(mut row) = model.row_data(i) {
                        if url(&row) == u.as_str() {
                            set(&mut row, img.clone());
                            model.set_row_data(i, row);
                        }
                    }
                }
            });
        }
    }

    /// Call `f` with the image at `url` (maybe straight away).
    pub fn with(self: &Rc<Self>, url: &str, max_w: u32, f: impl FnOnce(Image) + 'static) {
        if url.is_empty() {
            return;
        }
        if let Some(img) = self.get(url) {
            return f(img);
        }
        self.waiting
            .borrow_mut()
            .entry(url.to_string())
            .or_default()
            .push(Box::new(f));
        self.request(url.to_string(), max_w);
    }

    fn request(self: &Rc<Self>, url: String, max_w: u32) {
        if !self.pending.borrow_mut().insert(url.clone()) {
            return;
        }
        let file = self.dir.join(crate::ui::hex(&Sha256::digest(url.as_bytes())));
        self.rt.spawn(async move {
            let bytes = match tokio::fs::read(&file).await {
                Ok(b) => Some(b),
                Err(_) => match kinostash_core::http::get_bytes(&url).await {
                    Ok(b) => {
                        let _ = tokio::fs::write(&file, &b).await;
                        Some(b)
                    }
                    Err(e) => {
                        log::debug!("image {url}: {e}");
                        None
                    }
                },
            };
            let pixels = match bytes {
                Some(b) => tokio::task::spawn_blocking(move || decode(&b, max_w))
                    .await
                    .ok()
                    .flatten(),
                None => None,
            };
            crate::ui::on_ui(move |app| app.images.arrived(url, pixels));
        });
    }

    fn arrived(&self, url: String, pixels: Option<Pixels>) {
        self.pending.borrow_mut().remove(&url);
        let Some(pixels) = pixels else {
            self.waiting.borrow_mut().remove(&url);
            return;
        };
        let img = Image::from_rgba8(pixels);
        {
            let mut cache = self.cache.borrow_mut();
            let mut order = self.order.borrow_mut();
            if let Some(old) = cache.insert(url.clone(), img.clone()) {
                self.bytes.set(self.bytes.get() - size_of(&old));
            } else {
                order.push_back(url.clone());
            }
            self.bytes.set(self.bytes.get() + size_of(&img));
            // Oldest first; the one just added stays.
            while self.bytes.get() > MEMORY && order.len() > 1 {
                if let Some(old) = order.pop_front().and_then(|u| cache.remove(&u)) {
                    self.bytes.set(self.bytes.get() - size_of(&old));
                }
            }
        }
        let models: Vec<Rc<VecModel<PosterData>>> = self.models.borrow().iter().filter_map(Weak::upgrade).collect();
        for m in models {
            for i in 0..m.row_count() {
                if let Some(mut p) = m.row_data(i) {
                    if p.poster_url == url.as_str() {
                        p.poster = img.clone();
                        m.set_row_data(i, p);
                    }
                }
            }
        }
        let waiters = self.waiting.borrow_mut().remove(&url);
        if let Some(waiters) = waiters {
            for f in waiters {
                f(img.clone());
            }
        }
    }
}
