//! Key-value settings, stored as Java `.properties` files: the same files the Kotlin desktop app
//! wrote (`<data>/prefs/<name>.properties`), so settings carry over. Every change is written at once.

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use crate::util::write_atomic;

/// Separator the Kotlin app used for string sets.
const SET_SEP: char = '\u{1}';

pub struct Prefs {
    path: PathBuf,
    map: Mutex<BTreeMap<String, String>>,
}

impl Prefs {
    pub fn open(path: impl Into<PathBuf>) -> Self {
        let path = path.into();
        let map = std::fs::read(&path)
            .map(|b| parse_properties(&String::from_utf8_lossy(&b)))
            .unwrap_or_default();
        Self {
            path,
            map: Mutex::new(map),
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn get_string(&self, key: &str) -> Option<String> {
        self.map.lock().unwrap().get(key).cloned()
    }
    pub fn string_or(&self, key: &str, def: &str) -> String {
        self.get_string(key).unwrap_or_else(|| def.to_string())
    }
    pub fn get_int(&self, key: &str, def: i32) -> i32 {
        self.get_string(key).and_then(|v| v.trim().parse().ok()).unwrap_or(def)
    }
    pub fn get_long(&self, key: &str, def: i64) -> i64 {
        self.get_string(key).and_then(|v| v.trim().parse().ok()).unwrap_or(def)
    }
    pub fn get_bool(&self, key: &str, def: bool) -> bool {
        match self.get_string(key).as_deref() {
            Some("true") => true,
            Some("false") => false,
            _ => def,
        }
    }
    pub fn get_string_set(&self, key: &str) -> Option<Vec<String>> {
        self.get_string(key)
            .map(|v| v.split(SET_SEP).filter(|s| !s.is_empty()).map(str::to_string).collect())
    }
    pub fn contains(&self, key: &str) -> bool {
        self.map.lock().unwrap().contains_key(key)
    }
    pub fn keys(&self) -> Vec<String> {
        self.map.lock().unwrap().keys().cloned().collect()
    }

    pub fn set_string(&self, key: &str, value: Option<&str>) {
        self.edit(|e| {
            e.put_string(key, value);
        });
    }
    pub fn set_int(&self, key: &str, value: i32) {
        self.edit(|e| {
            e.put_int(key, value);
        });
    }
    pub fn set_long(&self, key: &str, value: i64) {
        self.edit(|e| {
            e.put_long(key, value);
        });
    }
    pub fn set_bool(&self, key: &str, value: bool) {
        self.edit(|e| {
            e.put_bool(key, value);
        });
    }
    pub fn set_string_set<S: AsRef<str>>(&self, key: &str, value: &[S]) {
        self.edit(|e| {
            e.put_string_set(key, value);
        });
    }
    pub fn remove(&self, key: &str) {
        self.edit(|e| {
            e.remove(key);
        });
    }
    pub fn clear(&self) {
        self.edit(|e| {
            e.clear();
        });
    }

    /// Several changes, written once.
    pub fn edit(&self, f: impl FnOnce(&mut Editor)) {
        let mut map = self.map.lock().unwrap();
        let mut e = Editor { map: &mut map };
        f(&mut e);
        if let Err(err) = write_atomic(&self.path, store_properties(&map).as_bytes()) {
            log::warn!("couldn't save {}: {err}", self.path.display());
        }
    }
}

pub struct Editor<'a> {
    map: &'a mut BTreeMap<String, String>,
}

impl Editor<'_> {
    pub fn put_string(&mut self, key: &str, value: Option<&str>) -> &mut Self {
        match value {
            Some(v) => self.map.insert(key.to_string(), v.to_string()),
            None => self.map.remove(key),
        };
        self
    }
    pub fn put_int(&mut self, key: &str, value: i32) -> &mut Self {
        self.map.insert(key.to_string(), value.to_string());
        self
    }
    pub fn put_long(&mut self, key: &str, value: i64) -> &mut Self {
        self.map.insert(key.to_string(), value.to_string());
        self
    }
    pub fn put_bool(&mut self, key: &str, value: bool) -> &mut Self {
        self.map.insert(key.to_string(), value.to_string());
        self
    }
    pub fn put_string_set<S: AsRef<str>>(&mut self, key: &str, value: &[S]) -> &mut Self {
        let joined: Vec<&str> = value.iter().map(|s| s.as_ref()).collect();
        self.map.insert(key.to_string(), joined.join(&SET_SEP.to_string()));
        self
    }
    pub fn remove(&mut self, key: &str) -> &mut Self {
        self.map.remove(key);
        self
    }
    pub fn clear(&mut self) -> &mut Self {
        self.map.clear();
        self
    }
}

/// One [Prefs] per name, shared (like `Platform.prefs(name)` in the Kotlin app).
pub struct PrefsStore {
    dir: PathBuf,
    open: Mutex<HashMap<String, Arc<Prefs>>>,
}

impl PrefsStore {
    pub fn new(files_dir: &Path) -> Self {
        Self {
            dir: files_dir.join("prefs"),
            open: Mutex::new(HashMap::new()),
        }
    }
    pub fn get(&self, name: &str) -> Arc<Prefs> {
        let mut open = self.open.lock().unwrap();
        open.entry(name.to_string())
            .or_insert_with(|| Arc::new(Prefs::open(self.dir.join(format!("{name}.properties")))))
            .clone()
    }
}

// --- .properties format (java.util.Properties load/store) ---------------------------------------

pub fn parse_properties(text: &str) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    // Join continuation lines (an odd number of trailing backslashes).
    let mut logical: Vec<String> = Vec::new();
    let mut cur: Option<String> = None;
    for raw in text.split(['\n', '\r']) {
        let line = if cur.is_some() {
            raw.trim_start_matches([' ', '\t', '\x0c'])
        } else {
            raw
        };
        if cur.is_none() {
            let t = line.trim_start_matches([' ', '\t', '\x0c']);
            if t.is_empty() || t.starts_with('#') || t.starts_with('!') {
                continue;
            }
        }
        let trailing = line.chars().rev().take_while(|&c| c == '\\').count();
        let (body, cont) = if trailing % 2 == 1 {
            (&line[..line.len() - 1], true)
        } else {
            (line, false)
        };
        let s = cur.get_or_insert_with(String::new);
        s.push_str(body);
        if !cont {
            logical.push(cur.take().unwrap());
        }
    }
    if let Some(s) = cur {
        logical.push(s);
    }
    for line in logical {
        let line = line.trim_start_matches([' ', '\t', '\x0c']);
        let chars: Vec<char> = line.chars().collect();
        let mut i = 0;
        let mut key_end = chars.len();
        let mut value_start = chars.len();
        while i < chars.len() {
            match chars[i] {
                '\\' => i += 2,
                '=' | ':' => {
                    key_end = i;
                    value_start = i + 1;
                    break;
                }
                ' ' | '\t' | '\x0c' => {
                    key_end = i;
                    let mut j = i;
                    while j < chars.len() && matches!(chars[j], ' ' | '\t' | '\x0c') {
                        j += 1;
                    }
                    if j < chars.len() && matches!(chars[j], '=' | ':') {
                        j += 1;
                    }
                    value_start = j;
                    break;
                }
                _ => i += 1,
            }
        }
        let key_end = key_end.min(chars.len());
        let key: String = chars[..key_end].iter().collect();
        let mut v = value_start.min(chars.len());
        while v < chars.len() && matches!(chars[v], ' ' | '\t' | '\x0c') {
            v += 1;
        }
        let value: String = chars[v..].iter().collect();
        out.insert(unescape(&key), unescape(&value));
    }
    out
}

fn unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    let mut pending_high: Option<u16> = None;
    while let Some(c) = it.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        match it.next() {
            Some('t') => out.push('\t'),
            Some('n') => out.push('\n'),
            Some('r') => out.push('\r'),
            Some('f') => out.push('\x0c'),
            Some('u') => {
                let hex: String = (0..4).filter_map(|_| it.next()).collect();
                if let Ok(unit) = u16::from_str_radix(&hex, 16) {
                    if (0xD800..0xDC00).contains(&unit) {
                        pending_high = Some(unit);
                        continue;
                    }
                    if let Some(high) = pending_high.take() {
                        if let Some(ch) = char::decode_utf16([high, unit]).next().and_then(Result::ok) {
                            out.push(ch);
                            continue;
                        }
                    }
                    if let Some(ch) = char::from_u32(unit as u32) {
                        out.push(ch);
                    }
                }
            }
            Some(other) => out.push(other),
            None => {}
        }
    }
    out
}

fn escape(s: &str, is_key: bool) -> String {
    let mut out = String::with_capacity(s.len());
    for (i, c) in s.chars().enumerate() {
        match c {
            ' ' if is_key || i == 0 => out.push_str("\\ "),
            '\t' => out.push_str("\\t"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\x0c' => out.push_str("\\f"),
            '=' | ':' | '#' | '!' | '\\' => {
                out.push('\\');
                out.push(c);
            }
            c if (c as u32) < 0x20 || (c as u32) > 0x7e => {
                let mut buf = [0u16; 2];
                for unit in c.encode_utf16(&mut buf) {
                    out.push_str(&format!("\\u{:04X}", unit));
                }
            }
            c => out.push(c),
        }
    }
    out
}

pub fn store_properties(map: &BTreeMap<String, String>) -> String {
    let mut out = String::from("#Kinostash\n");
    for (k, v) in map {
        out.push_str(&escape(k, true));
        out.push('=');
        out.push_str(&escape(v, false));
        out.push('\n');
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_java_properties() {
        let text = "#Mon Dec 07 10:00:00 UTC 2026\nquality=HIGHEST\nsub_color=-1\nhome_row_order=up_next\\ncat\\:x\nname\\ with\\ space = hi\\u00E9\nlong = a\\\n    b\n! comment\nset=a\\u0001b\n";
        let m = parse_properties(text);
        assert_eq!(m["quality"], "HIGHEST");
        assert_eq!(m["sub_color"], "-1");
        assert_eq!(m["home_row_order"], "up_next\ncat:x");
        assert_eq!(m["name with space"], "hié");
        assert_eq!(m["long"], "ab");
        assert_eq!(m["set"], "a\u{1}b");
    }

    #[test]
    fn round_trips() {
        let mut m = BTreeMap::new();
        m.insert("k:1 x".to_string(), " lead=ing #ünïcode 🎬\nnext".to_string());
        m.insert("empty".to_string(), String::new());
        assert_eq!(parse_properties(&store_properties(&m)), m);
    }

    #[test]
    fn prefs_persist() {
        let dir = tempfile::tempdir().unwrap();
        let store = PrefsStore::new(dir.path());
        let p = store.get("settings");
        p.set_int("seek_step", 15);
        p.set_bool("swipe_seek", false);
        p.set_string_set("bad", &["v1", "v2"]);
        let again = Prefs::open(dir.path().join("prefs/settings.properties"));
        assert_eq!(again.get_int("seek_step", 10), 15);
        assert!(!again.get_bool("swipe_seek", true));
        assert_eq!(again.get_string_set("bad").unwrap(), vec!["v1", "v2"]);
        assert_eq!(again.get_long("missing", 7), 7);
    }
}
