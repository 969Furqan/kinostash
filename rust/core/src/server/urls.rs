//! Addresses on the local streaming server (Stremio's server.js), the same on every platform.

pub const BASE_URL: &str = "http://127.0.0.1:11470";

pub fn torrent_url(info_hash: &str, file_idx: Option<i64>, trackers: &[String], download: bool) -> String {
    let mut params = Vec::new();
    if download {
        params.push("download=1".to_string());
    }
    // The addon's trackers let the server find peers much faster than DHT alone.
    params.extend(trackers.iter().map(|t| format!("tr={}", form_encode(t))));
    let base = format!("{BASE_URL}/{info_hash}/{}", file_idx.unwrap_or(-1));
    if params.is_empty() {
        base
    } else {
        format!("{base}?{}", params.join("&"))
    }
}

/// `URLEncoder.encode(s, "UTF-8")`: like percent-encoding, but spaces become '+' and `*-._` stay.
pub fn form_encode(s: &str) -> String {
    let mut out = String::new();
    for b in s.bytes() {
        match b {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'.' | b'-' | b'*' | b'_' => out.push(b as char),
            b' ' => out.push('+'),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn urls() {
        assert_eq!(torrent_url("abc", None, &[], false), "http://127.0.0.1:11470/abc/-1");
        assert_eq!(
            torrent_url("abc", Some(2), &["tracker:udp://t.io:80/announce".into()], true),
            "http://127.0.0.1:11470/abc/2?download=1&tr=tracker%3Audp%3A%2F%2Ft.io%3A80%2Fannounce"
        );
    }
}
