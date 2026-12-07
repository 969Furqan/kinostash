//! Subtitles: a small SRT/WebVTT parser (for players that draw subtitles themselves), and delay
//! shifting into a local copy (for players without a subtitle-offset setting).

use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

use crate::re;

/// One subtitle line with its time range.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Cue {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
}

fn ms(s: &str) -> Option<i64> {
    let c = re!(r"(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})").captures(s)?;
    let h: i64 = c.get(1).map_or(Ok(0), |m| m.as_str().parse()).ok()?;
    let mi: i64 = c[2].parse().ok()?;
    let se: i64 = c[3].parse().ok()?;
    let f = format!("{:0<3}", &c[4]);
    Some(((h * 60 + mi) * 60 + se) * 1000 + f[..3].parse::<i64>().ok()?)
}

/// Parses SRT or WebVTT; tags like `<i>` and `{\an8}` are stripped. Sorted by start time.
pub fn parse(text: &str) -> Vec<Cue> {
    let text = text.replace("\r\n", "\n").replace('\r', "\n");
    let text = text.trim_start_matches('\u{feff}');
    let mut out = Vec::new();
    for b in re!(r"\n\s*\n").split(text) {
        let lines: Vec<&str> = b.lines().filter(|l| !l.trim().is_empty()).collect();
        let Some(i) = lines.iter().position(|l| l.contains("-->")) else {
            continue;
        };
        let mut parts = lines[i].splitn(2, "-->").map(str::trim);
        let (Some(start), Some(end)) = (parts.next().and_then(ms), parts.next().and_then(ms)) else {
            continue;
        };
        let body = lines[i + 1..].join("\n");
        let body = re!(r"<[^>]+>").replace_all(&body, "");
        let body = re!(r"\{\\[^}]*\}").replace_all(&body, "").into_owned();
        if !body.trim().is_empty() {
            out.push(Cue {
                start_ms: start,
                end_ms: end,
                text: body,
            });
        }
    }
    out.sort_by_key(|c| c.start_ms);
    out
}

/// Cues showing at `position_ms` (binary search over sorted cues).
pub fn at(cues: &[Cue], position_ms: i64) -> Vec<&Cue> {
    let lo = cues.partition_point(|c| c.start_ms <= position_ms);
    cues[lo.saturating_sub(8)..lo]
        .iter()
        .filter(|c| position_ms < c.end_ms)
        .collect()
}

/// Moves every SRT/VTT timestamp by `delay_ms` (never below zero).
pub fn shift(text: &str, delay_ms: i64) -> String {
    re!(r"(\d{1,2}):(\d{2}):(\d{2})([,.])(\d{3})")
        .replace_all(text, |c: &regex::Captures| {
            let n = |i: usize| c[i].parse::<i64>().unwrap_or(0);
            let t = ((((n(1) * 60 + n(2)) * 60 + n(3)) * 1000) + n(5) + delay_ms).max(0);
            format!(
                "{:02}:{:02}:{:02}{}{:03}",
                t / 3_600_000,
                (t / 60_000) % 60,
                (t / 1000) % 60,
                &c[4],
                t % 1000
            )
        })
        .into_owned()
}

/// The path of a decoded `file://` URL ("/C:/x" on Windows is "C:/x").
fn local_path(p: &str) -> PathBuf {
    let b = p.as_bytes();
    if b.len() > 2 && b[0] == b'/' && b[2] == b':' {
        PathBuf::from(&p[1..])
    } else {
        PathBuf::from(p)
    }
}

/// A local copy of the subtitle at `url` (http(s) or file:) shifted by `delay_ms`, or None if it
/// can't be fetched. Originals are cached in `<cache>/subs`.
pub async fn shifted(cache_dir: &Path, url: &str, delay_ms: i64) -> Option<PathBuf> {
    let dir = cache_dir.join("subs");
    std::fs::create_dir_all(&dir).ok()?;
    let key: String = crate::util::hex(&Sha256::digest(url.as_bytes()))[..32].to_string();
    let original = dir.join(format!("{key}.orig"));
    if !original.exists() {
        let bytes = match url.strip_prefix("file://") {
            Some(path) => std::fs::read(local_path(&urlencoding::decode(path).ok()?)).ok()?,
            None => crate::http::get_bytes(url).await.ok()?,
        };
        crate::util::write_atomic(&original, &bytes).ok()?;
    }
    let text = String::from_utf8_lossy(&std::fs::read(&original).ok()?).into_owned();
    let ext = if text.trim_start_matches('\u{feff}').starts_with("WEBVTT") {
        "vtt"
    } else {
        "srt"
    };
    let out = dir.join(format!("{key}.{delay_ms}.{ext}"));
    if !out.exists() {
        let body = if delay_ms == 0 { text } else { shift(&text, delay_ms) };
        crate::util::write_atomic(&out, body.as_bytes()).ok()?;
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    const SRT: &str = "\u{feff}1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\n\r\n2\r\n00:00:02,000 --> 00:00:04,250\r\n{\\an8}Second\r\nline\r\n\r\n3\r\n00:01:00,000 --> 00:01:02,000\r\n \r\n";
    const VTT: &str = "WEBVTT\n\nNOTE hi\n\n00:01.5 --> 00:03.000 align:start\nShort form\n\n01:00:00.000 --> 01:00:01.000\n<c.yellow>Late</c>\n";

    #[test]
    fn parses_srt_and_vtt() {
        let c = parse(SRT);
        assert_eq!(c.len(), 2);
        assert_eq!(
            c[0],
            Cue {
                start_ms: 1500,
                end_ms: 3000,
                text: "Hello".into()
            }
        );
        assert_eq!(c[1].text, "Second\nline");
        assert_eq!(c[1].end_ms, 4250);
        let v = parse(VTT);
        assert_eq!(v.len(), 2);
        assert_eq!((v[0].start_ms, v[0].end_ms), (1500, 3000));
        assert_eq!(v[1].start_ms, 3_600_000);
        assert_eq!(v[1].text, "Late");
    }

    #[test]
    fn finds_cues_at_a_time() {
        let c = parse(SRT);
        assert!(at(&c, 1000).is_empty());
        assert_eq!(at(&c, 1600).len(), 1);
        assert_eq!(at(&c, 2500).len(), 2);
        assert_eq!(at(&c, 3500)[0].text, "Second\nline");
        assert!(at(&c, 5000).is_empty());
        assert!(at(&[], 5).is_empty());
    }

    #[test]
    fn shifts() {
        let s = shift("00:00:01,500 --> 00:00:03,000", 2_000);
        assert_eq!(s, "00:00:03,500 --> 00:00:05,000");
        assert_eq!(
            shift("00:00:01.000 --> 00:59:59.900", -1_500),
            "00:00:00.000 --> 00:59:58.400"
        );
        assert_eq!(shift("00:59:59,500", 1_000), "01:00:00,500");
    }

    #[tokio::test]
    async fn shifted_copy_of_a_local_file() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("a b.srt");
        std::fs::write(&src, SRT).unwrap();
        let url = crate::downloads::subtitles::file_url(&src);
        let out = shifted(&dir.path().join("cache"), &url, 1000).await.unwrap();
        assert!(out.to_string_lossy().ends_with(".1000.srt"));
        assert!(std::fs::read_to_string(out)
            .unwrap()
            .contains("00:00:02,500 --> 00:00:04,000"));
        assert!(shifted(dir.path(), "file:///nope.srt", 0).await.is_none());
    }
}
