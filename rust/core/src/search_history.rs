//! Recent searches (`search_history.json`, stored on the device only).

use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde_json::Value;

use crate::state::State;
use crate::util::{read_json, write_json};

pub struct SearchHistory {
    file: PathBuf,
    lock: Mutex<()>,
    pub items: State<Vec<String>>,
}

impl SearchHistory {
    pub fn new(files_dir: &Path) -> Self {
        let file = files_dir.join("search_history.json");
        let items = match read_json(&file) {
            Some(Value::Array(a)) => a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect(),
            _ => Vec::new(),
        };
        Self {
            file,
            lock: Mutex::new(()),
            items: State::new(items),
        }
    }

    pub fn add(&self, query: &str) {
        let _g = self.lock.lock().unwrap();
        let q = query.trim();
        if q.chars().count() < 2 {
            return;
        }
        let lower = q.to_lowercase();
        let mut list = vec![q.to_string()];
        list.extend(self.items.get().into_iter().filter(|x| x.to_lowercase() != lower));
        list.truncate(50);
        self.commit(list);
    }

    pub fn remove(&self, query: &str) {
        let _g = self.lock.lock().unwrap();
        let mut list = self.items.get();
        if let Some(i) = list.iter().position(|x| x == query) {
            list.remove(i);
        }
        self.commit(list);
    }

    pub fn clear(&self) {
        let _g = self.lock.lock().unwrap();
        self.commit(Vec::new());
    }

    fn commit(&self, list: Vec<String>) {
        let _ = write_json(&self.file, &serde_json::json!(list));
        self.items.set(list);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_recent_unique() {
        let dir = tempfile::tempdir().unwrap();
        let h = SearchHistory::new(dir.path());
        h.add("dune");
        h.add("x");
        h.add("Office");
        h.add("DUNE ");
        assert_eq!(h.items.get(), vec!["DUNE", "Office"]);
        h.remove("Office");
        assert_eq!(SearchHistory::new(dir.path()).items.get(), vec!["DUNE"]);
    }
}
