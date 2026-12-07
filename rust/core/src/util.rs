//! Small helpers shared by the whole core.

use std::io::Write;
use std::path::Path;

use serde_json::Value;

/// Milliseconds since the Unix epoch.
pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// ISO-8601 time ("2026-11-30T04:00:00.000Z") to epoch milliseconds.
pub fn parse_iso_ms(s: &str) -> Option<i64> {
    chrono::DateTime::parse_from_rfc3339(s.trim())
        .ok()
        .map(|d| d.timestamp_millis())
}

/// Epoch milliseconds to ISO-8601 UTC, as Java's `Instant.toString()` writes it.
pub fn iso_from_ms(ms: i64) -> String {
    match chrono::DateTime::from_timestamp_millis(ms) {
        Some(d) if ms % 1000 == 0 => d.format("%Y-%m-%dT%H:%M:%SZ").to_string(),
        Some(d) => d.format("%Y-%m-%dT%H:%M:%S%.3fZ").to_string(),
        None => String::new(),
    }
}

/// Write a file through a temporary file and a rename, so a crash never leaves it half-written.
/// (Replaces the target on Windows too.)
pub fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension(match path.extension() {
        Some(e) => format!("{}.tmp", e.to_string_lossy()),
        None => "tmp".to_string(),
    });
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all().ok();
    }
    replace_file(&tmp, path)
}

/// Move `from` over `to`, replacing it.
pub fn replace_file(from: &Path, to: &Path) -> std::io::Result<()> {
    match std::fs::rename(from, to) {
        Ok(()) => Ok(()),
        Err(_) => {
            // Across file systems: copy, then remove the source.
            std::fs::copy(from, to)?;
            std::fs::remove_file(from)
        }
    }
}

/// Read a JSON file; None if it's missing or unreadable.
pub fn read_json(path: &Path) -> Option<Value> {
    let bytes = std::fs::read(path).ok()?;
    serde_json::from_slice(&bytes).ok()
}

pub fn write_json(path: &Path, value: &Value) -> std::io::Result<()> {
    write_atomic(path, value.to_string().as_bytes())
}

/// Like `JSONObject.optStr` in the Kotlin app: a non-blank string, or None for missing/null/blank.
pub fn opt_str(o: &Value, key: &str) -> Option<String> {
    match o.get(key)? {
        Value::String(s) if !s.trim().is_empty() => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

/// `JSONObject.optString`: the value as text, "" when missing or null.
pub fn opt_string(o: &Value, key: &str) -> String {
    match o.get(key) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Null) | None => String::new(),
        Some(v) => v.to_string(),
    }
}

/// `JSONObject.optLong`: numbers and numeric strings, else 0.
pub fn opt_i64(o: &Value, key: &str) -> i64 {
    match o.get(key) {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(0),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(0),
        _ => 0,
    }
}

/// An integer field that may be missing or null.
pub fn opt_int(o: &Value, key: &str) -> Option<i64> {
    match o.get(key) {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)),
        Some(Value::String(s)) => s.trim().parse().ok(),
        _ => None,
    }
}

pub fn opt_bool(o: &Value, key: &str) -> bool {
    match o.get(key) {
        Some(Value::Bool(b)) => *b,
        Some(Value::String(s)) => s == "true",
        _ => false,
    }
}

/// Non-blank strings of a JSON array (`JSONArray.strings()` in the Kotlin app).
pub fn strings(v: Option<&Value>) -> Vec<String> {
    match v {
        Some(Value::Array(a)) => a
            .iter()
            .filter_map(|x| match x {
                Value::String(s) if !s.trim().is_empty() => Some(s.clone()),
                Value::Number(n) => Some(n.to_string()),
                _ => None,
            })
            .collect(),
        _ => Vec::new(),
    }
}

/// Lowercase hex of a byte slice.
pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn local(ms: i64) -> chrono::DateTime<chrono::Local> {
    use chrono::TimeZone;
    chrono::Local.timestamp_millis_opt(ms).single().unwrap_or_default()
}

/// "Today", "Tomorrow", "Yesterday", or e.g. "Mon 30 Nov" (local time).
pub fn day_label(ms: i64) -> String {
    let day = local(ms).date_naive();
    let today = chrono::Local::now().date_naive();
    match (day - today).num_days() {
        0 => "Today".into(),
        1 => "Tomorrow".into(),
        -1 => "Yesterday".into(),
        _ => local(ms).format("%a %-d %b").to_string(),
    }
}

/// "Mon 30 Nov 2026, 21:00" (local time).
pub fn format_release(ms: i64) -> String {
    local(ms).format("%a %-d %b %Y, %H:%M").to_string()
}

/// "Mon 30 Nov, 21:00" (local time).
pub fn time_label(ms: i64) -> String {
    local(ms).format("%a %-d %b, %H:%M").to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iso_times() {
        assert_eq!(parse_iso_ms("2026-11-30T04:00:00.000Z"), Some(1_796_011_200_000));
        assert_eq!(iso_from_ms(1_796_011_200_000), "2026-11-30T04:00:00Z");
        assert_eq!(iso_from_ms(1_796_011_200_123), "2026-11-30T04:00:00.123Z");
        assert_eq!(parse_iso_ms("nope"), None);
    }

    #[test]
    fn json_helpers() {
        let o: Value = serde_json::json!({"a": " ", "b": "x", "c": null, "n": 5, "arr": ["x", "", null, 3]});
        assert_eq!(opt_str(&o, "a"), None);
        assert_eq!(opt_str(&o, "b").as_deref(), Some("x"));
        assert_eq!(opt_str(&o, "c"), None);
        assert_eq!(opt_int(&o, "n"), Some(5));
        assert_eq!(strings(o.get("arr")), vec!["x", "3"]);
    }
}
