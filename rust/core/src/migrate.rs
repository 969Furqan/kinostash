//! Carrying data over from the Kotlin app.
//!
//! Desktop: nothing to do, the Rust app uses the same folders and file formats.
//! Android: the JSON files in the app's files folder are read as they are, but settings were kept
//! in SharedPreferences (`shared_prefs/<name>.xml`). [migrate_shared_prefs] turns each into the
//! `prefs/<name>.properties` file the Rust app reads, once.

use std::collections::BTreeMap;
use std::path::Path;

use crate::prefs::store_properties;
use crate::re;
use crate::util::write_atomic;

/// Separator of string sets in `.properties` prefs (see `prefs.rs`).
const SET_SEP: &str = "\u{1}";

fn unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        rest = &rest[i..];
        let Some(end) = rest.find(';').filter(|&e| e <= 10) else {
            out.push('&');
            rest = &rest[1..];
            continue;
        };
        let ent = &rest[1..end];
        let ch = match ent {
            "amp" => Some('&'),
            "lt" => Some('<'),
            "gt" => Some('>'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            _ => ent
                .strip_prefix("#x")
                .or_else(|| ent.strip_prefix("#X"))
                .and_then(|h| u32::from_str_radix(h, 16).ok())
                .or_else(|| ent.strip_prefix('#').and_then(|d| d.parse().ok()))
                .and_then(char::from_u32),
        };
        match ch {
            Some(c) => {
                out.push(c);
                rest = &rest[end + 1..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

/// The values of one SharedPreferences XML file, as `.properties` prefs store them (numbers and
/// booleans as text, string sets joined).
pub fn shared_prefs_values(xml: &str) -> BTreeMap<String, String> {
    let mut map = BTreeMap::new();
    // <string name="k">v</string>  (also <string name="k" /> for an empty string)
    for c in re!(r#"(?s)<string\s+name="([^"]*)"\s*(?:/>|>(.*?)</string>)"#).captures_iter(xml) {
        let v = c.get(2).map_or("", |m| m.as_str());
        map.insert(unescape(&c[1]), unescape(v));
    }
    // <int|long|float|boolean name="k" value="v" />
    for c in re!(r#"<(?:int|long|float|boolean)\s+name="([^"]*)"\s+value="([^"]*)"\s*/>"#).captures_iter(xml) {
        map.insert(unescape(&c[1]), unescape(&c[2]));
    }
    // <set name="k"><string>a</string>…</set>  (or <set name="k" />)
    for c in re!(r#"(?s)<set\s+name="([^"]*)"\s*(?:/>|>(.*?)</set>)"#).captures_iter(xml) {
        let items: Vec<String> = c.get(2).map_or(Vec::new(), |body| {
            re!(r"(?s)<string>(.*?)</string>")
                .captures_iter(body.as_str())
                .map(|s| unescape(&s[1]))
                .collect()
        });
        map.insert(unescape(&c[1]), items.join(SET_SEP));
    }
    map
}

/// Convert every `shared_prefs/<name>.xml` that has no `prefs/<name>.properties` yet. Returns the
/// names converted. Values only the Kotlin app used are kept too; they do no harm.
pub fn migrate_shared_prefs(shared_prefs_dir: &Path, files_dir: &Path) -> Vec<String> {
    let mut done = Vec::new();
    let Ok(entries) = std::fs::read_dir(shared_prefs_dir) else {
        return done;
    };
    let out_dir = files_dir.join("prefs");
    for e in entries.flatten() {
        let path = e.path();
        if path.extension().and_then(|x| x.to_str()) != Some("xml") {
            continue;
        }
        let Some(name) = path.file_stem().and_then(|n| n.to_str()).map(str::to_string) else {
            continue;
        };
        let target = out_dir.join(format!("{name}.properties"));
        if target.exists() {
            continue;
        }
        let Ok(xml) = std::fs::read_to_string(&path) else {
            continue;
        };
        let values = shared_prefs_values(&xml);
        if values.is_empty() {
            continue;
        }
        let _ = std::fs::create_dir_all(&out_dir);
        match write_atomic(&target, store_properties(&values).as_bytes()) {
            Ok(()) => done.push(name),
            Err(err) => log::warn!("migrating {}: {err}", path.display()),
        }
    }
    done.sort();
    done
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::prefs::Prefs;

    const XML: &str = r#"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="relay_url">https://relay.example/a?x=1&amp;y=2</string>
    <string name="empty" />
    <string name="name">Sam &quot;S&quot; &lt;3 &#233;</string>
    <int name="seek_step" value="15" />
    <long name="last_check" value="1712345678901" />
    <boolean name="auto_resume" value="false" />
    <float name="scale" value="1.5" />
    <set name="keys">
        <string>one</string>
        <string>two &amp; three</string>
    </set>
    <set name="none" />
</map>"#;

    #[test]
    fn reads_shared_prefs_xml() {
        let m = shared_prefs_values(XML);
        assert_eq!(m["relay_url"], "https://relay.example/a?x=1&y=2");
        assert_eq!(m["empty"], "");
        assert_eq!(m["name"], "Sam \"S\" <3 é");
        assert_eq!(m["seek_step"], "15");
        assert_eq!(m["last_check"], "1712345678901");
        assert_eq!(m["auto_resume"], "false");
        assert_eq!(m["scale"], "1.5");
        assert_eq!(m["keys"], "one\u{1}two & three");
        assert_eq!(m["none"], "");
    }

    #[test]
    fn migrates_once() {
        let dir = tempfile::tempdir().unwrap();
        let shared = dir.path().join("shared_prefs");
        let files = dir.path().join("files");
        std::fs::create_dir_all(&shared).unwrap();
        std::fs::write(shared.join("settings.xml"), XML).unwrap();
        std::fs::write(shared.join("notes.txt"), "not prefs").unwrap();
        assert_eq!(migrate_shared_prefs(&shared, &files), vec!["settings".to_string()]);

        let p = Prefs::open(files.join("prefs/settings.properties"));
        assert_eq!(p.get_int("seek_step", 0), 15);
        assert_eq!(p.get_long("last_check", 0), 1712345678901);
        assert!(!p.get_bool("auto_resume", true));
        assert_eq!(p.get_string("relay_url").unwrap(), "https://relay.example/a?x=1&y=2");
        assert_eq!(
            p.get_string_set("keys").unwrap(),
            vec!["one".to_string(), "two & three".to_string()]
        );

        // A second run keeps what the Rust app has written since.
        p.set_int("seek_step", 30);
        assert!(migrate_shared_prefs(&shared, &files).is_empty());
        assert_eq!(
            Prefs::open(files.join("prefs/settings.properties")).get_int("seek_step", 0),
            30
        );
    }
}
