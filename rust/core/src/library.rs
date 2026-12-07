//! Your saved movies and series (`library.json`), and your own lists of them (`library_categories.json`).

use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde_json::{json, Map, Value};

use crate::state::State;
use crate::util::{opt_i64, opt_str, opt_string, read_json, write_json};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LibraryItem {
    pub id: String,
    pub r#type: String,
    pub name: String,
    pub poster: Option<String>,
    pub added_at: i64,
}

/// Category name -> ids of titles in it, in creation order.
pub type Categories = Vec<(String, Vec<String>)>;

type ChangeFn = Box<dyn Fn(&LibraryItem, bool) + Send + Sync>;

pub struct Library {
    file: PathBuf,
    cat_file: PathBuf,
    lock: Mutex<()>,
    pub items: State<Vec<LibraryItem>>,
    pub categories: State<Categories>,
    /// Called after a title is added (true) or removed (false) by the user, e.g. to sync with Stremio.
    on_change: Mutex<Option<ChangeFn>>,
}

impl Library {
    pub fn new(files_dir: &Path) -> Self {
        let file = files_dir.join("library.json");
        let cat_file = files_dir.join("library_categories.json");
        let items = match read_json(&file) {
            Some(Value::Array(a)) => a
                .iter()
                .filter_map(|o| {
                    Some(LibraryItem {
                        id: o.get("id")?.as_str()?.to_string(),
                        r#type: o.get("type")?.as_str()?.to_string(),
                        name: opt_string(o, "name"),
                        poster: opt_str(o, "poster"),
                        added_at: opt_i64(o, "addedAt"),
                    })
                })
                .collect(),
            _ => Vec::new(),
        };
        let categories = match read_json(&cat_file) {
            Some(Value::Object(o)) => o
                .iter()
                .map(|(k, v)| {
                    let ids = v
                        .as_array()
                        .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect());
                    (k.clone(), ids.unwrap_or_default())
                })
                .collect(),
            _ => Vec::new(),
        };
        Self {
            file,
            cat_file,
            lock: Mutex::new(()),
            items: State::new(items),
            categories: State::new(categories),
            on_change: Mutex::new(None),
        }
    }

    pub fn set_on_change(&self, f: impl Fn(&LibraryItem, bool) + Send + Sync + 'static) {
        *self.on_change.lock().unwrap() = Some(Box::new(f));
    }

    fn notify(&self, item: &LibraryItem, added: bool) {
        if let Some(f) = self.on_change.lock().unwrap().as_ref() {
            f(item, added);
        }
    }

    pub fn contains(&self, id: &str) -> bool {
        self.items.with(|l| l.iter().any(|i| i.id == id))
    }

    pub fn get(&self, id: &str) -> Option<LibraryItem> {
        self.items.with(|l| l.iter().find(|i| i.id == id).cloned())
    }

    // --- Categories (your own lists, e.g. "Anime", "Watch later") ------------------------------

    fn save_categories(&self, map: Categories) {
        let mut o = Map::new();
        for (k, v) in &map {
            o.insert(k.clone(), json!(v));
        }
        self.categories.set(map);
        if let Err(e) = write_json(&self.cat_file, &Value::Object(o)) {
            log::warn!("couldn't save categories: {e}");
        }
    }

    pub fn create_category(&self, name: &str) {
        let _g = self.lock.lock().unwrap();
        let n = name.trim();
        let mut map = self.categories.get();
        if !n.is_empty() && !map.iter().any(|(k, _)| k == n) {
            map.push((n.to_string(), Vec::new()));
            self.save_categories(map);
        }
    }

    pub fn delete_category(&self, name: &str) {
        let _g = self.lock.lock().unwrap();
        let mut map = self.categories.get();
        map.retain(|(k, _)| k != name);
        self.save_categories(map);
    }

    pub fn rename_category(&self, old: &str, new: &str) {
        let _g = self.lock.lock().unwrap();
        let n = new.trim();
        let mut map = self.categories.get();
        if n.is_empty() || map.iter().any(|(k, _)| k == n) {
            return;
        }
        let Some(entry) = map.iter_mut().find(|(k, _)| k == old) else {
            return;
        };
        entry.0 = n.to_string();
        self.save_categories(map);
    }

    /// Put `item` in exactly these categories (adds it to the library too).
    pub fn set_categories(&self, item: &LibraryItem, names: &[String]) {
        self.add(item.clone());
        let _g = self.lock.lock().unwrap();
        let mut map = self.categories.get();
        for (k, ids) in map.iter_mut() {
            let want = names.contains(k);
            let has = ids.contains(&item.id);
            if want && !has {
                ids.push(item.id.clone());
            } else if !want && has {
                ids.retain(|i| *i != item.id);
            }
        }
        self.save_categories(map);
    }

    pub fn categories_of(&self, id: &str) -> Vec<String> {
        self.categories.with(|m| {
            m.iter()
                .filter(|(_, ids)| ids.iter().any(|i| i == id))
                .map(|(k, _)| k.clone())
                .collect()
        })
    }

    // --- Items ---------------------------------------------------------------------------------

    pub fn add(&self, item: LibraryItem) {
        {
            let _g = self.lock.lock().unwrap();
            if self.contains(&item.id) {
                return;
            }
            let mut list = vec![item.clone()];
            list.extend(self.items.get());
            self.commit(list);
        }
        self.notify(&item, true);
    }

    pub fn remove(&self, id: &str) {
        let removed = {
            let _g = self.lock.lock().unwrap();
            let removed = self.get(id);
            let mut list = self.items.get();
            list.retain(|i| i.id != id);
            self.commit(list);
            let mut map = self.categories.get();
            if map.iter().any(|(_, ids)| ids.iter().any(|i| i == id)) {
                for (_, ids) in map.iter_mut() {
                    ids.retain(|i| i != id);
                }
                self.save_categories(map);
            }
            removed
        };
        if let Some(item) = removed {
            self.notify(&item, false);
        }
    }

    fn merge_locked(&self, items: &[LibraryItem]) -> usize {
        let mut list = self.items.get();
        let mut added = 0;
        for it in items {
            if !list.iter().any(|i| i.id == it.id) {
                list.push(it.clone());
                added += 1;
            }
        }
        if added > 0 {
            self.commit(list);
        }
        added
    }

    /// Merge items (e.g. from a Stremio account), keeping what's already here.
    pub fn merge(&self, items: &[LibraryItem]) -> usize {
        let _g = self.lock.lock().unwrap();
        self.merge_locked(items)
    }

    /// Apply your Stremio library: add its titles and drop the ones removed there (no push back).
    pub fn apply_remote(&self, items: &[LibraryItem], removed_ids: &[String]) -> usize {
        let _g = self.lock.lock().unwrap();
        let added = self.merge_locked(items);
        let list = self.items.get();
        if !removed_ids.is_empty() && list.iter().any(|i| removed_ids.contains(&i.id)) {
            self.commit(list.into_iter().filter(|i| !removed_ids.contains(&i.id)).collect());
        }
        added
    }

    fn commit(&self, list: Vec<LibraryItem>) {
        let arr: Vec<Value> = list
            .iter()
            .map(|i| {
                let mut o = json!({"id": i.id, "type": i.r#type, "name": i.name, "addedAt": i.added_at});
                if let Some(p) = &i.poster {
                    o["poster"] = json!(p);
                }
                o
            })
            .collect();
        self.items.set(list);
        if let Err(e) = write_json(&self.file, &Value::Array(arr)) {
            log::warn!("couldn't save library: {e}");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn item(id: &str) -> LibraryItem {
        LibraryItem {
            id: id.into(),
            r#type: "movie".into(),
            name: id.to_uppercase(),
            poster: None,
            added_at: 1,
        }
    }

    #[test]
    fn items_and_categories() {
        let dir = tempfile::tempdir().unwrap();
        let lib = Library::new(dir.path());
        let changes = Arc::new(Mutex::new(Vec::new()));
        let c = changes.clone();
        lib.set_on_change(move |i, added| c.lock().unwrap().push((i.id.clone(), added)));
        lib.add(item("tt1"));
        lib.add(item("tt2"));
        lib.add(item("tt1"));
        assert_eq!(
            lib.items.get().iter().map(|i| i.id.as_str()).collect::<Vec<_>>(),
            vec!["tt2", "tt1"]
        );
        lib.create_category("Watch later");
        lib.create_category("Anime");
        lib.create_category(" Anime ");
        lib.set_categories(&item("tt1"), &["Anime".into()]);
        lib.rename_category("Anime", "Cartoons");
        assert_eq!(lib.categories_of("tt1"), vec!["Cartoons"]);
        lib.remove("tt1");
        assert!(lib.categories_of("tt1").is_empty());
        assert_eq!(
            *changes.lock().unwrap(),
            vec![("tt1".into(), true), ("tt2".into(), true), ("tt1".into(), false)]
        );
        assert_eq!(lib.apply_remote(&[item("tt3"), item("tt2")], &["tt2".into()]), 1);
        let again = Library::new(dir.path());
        assert_eq!(
            again.items.get().iter().map(|i| i.id.as_str()).collect::<Vec<_>>(),
            vec!["tt3"]
        );
        assert_eq!(
            again
                .categories
                .get()
                .iter()
                .map(|(k, _)| k.as_str())
                .collect::<Vec<_>>(),
            vec!["Watch later", "Cartoons"]
        );
    }
}
