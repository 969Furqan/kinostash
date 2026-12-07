//! Observable values (the Kotlin app's `StateFlow`): read the current value, or subscribe to changes.

use tokio::sync::watch;

pub struct State<T>(watch::Sender<T>);

impl<T: Clone> State<T> {
    pub fn new(value: T) -> Self {
        Self(watch::Sender::new(value))
    }
    /// The current value (a clone).
    pub fn get(&self) -> T {
        self.0.borrow().clone()
    }
    /// Look at the current value without cloning it.
    pub fn with<R>(&self, f: impl FnOnce(&T) -> R) -> R {
        f(&self.0.borrow())
    }
    pub fn set(&self, value: T) {
        self.0.send_replace(value);
    }
    pub fn update(&self, f: impl FnOnce(&mut T)) {
        self.0.send_modify(f);
    }
    /// A receiver that wakes on every change (`changed().await`).
    pub fn subscribe(&self) -> watch::Receiver<T> {
        self.0.subscribe()
    }
}

impl<T: Clone + Default> Default for State<T> {
    fn default() -> Self {
        Self::new(T::default())
    }
}
