//! Stremio's format for which episodes of a series are watched (library item `state.watched`),
//! compatible with stremio-core's `WatchedBitField`:
//!
//!   "<anchor video id>:<anchor length>:<base64(zlib(bits))>"
//!
//! Bit i is video i in Stremio's episode order (season, episode, release date), least significant
//! bit first. The anchor (last watched video and its position) lets the bits be shifted when new
//! episodes are inserted before it.

use std::collections::HashSet;
use std::io::{Read, Write};

use base64::engine::general_purpose::STANDARD;
use base64::Engine;

use crate::models::Video;

/// Video ids in the order Stremio uses for the bitfield.
pub fn stremio_order(videos: &[Video]) -> Vec<String> {
    let mut v: Vec<&Video> = videos.iter().collect();
    v.sort_by_key(|x| {
        let (s, e) = match (x.season, x.episode) {
            (Some(s), Some(e)) => (s, e),
            _ => (i64::MIN, i64::MIN),
        };
        (s, e, x.released_at().unwrap_or(i64::MIN))
    });
    v.into_iter().map(|x| x.id.clone()).collect()
}

/// Watched video ids, or None if `serialized` can't be read.
pub fn decode(serialized: &str, video_ids: &[String]) -> Option<HashSet<String>> {
    let mut parts: Vec<&str> = serialized.split(':').collect();
    if parts.len() < 3 {
        return None;
    }
    let packed = parts.pop()?;
    let anchor_length: i64 = parts.pop()?.parse().ok()?;
    let anchor_video = parts.join(":");
    let bytes = inflate(&STANDARD.decode(packed).ok()?)?;
    let bit = |i: i64| i >= 0 && ((i / 8) as usize) < bytes.len() && (bytes[(i / 8) as usize] >> (i % 8)) & 1 == 1;
    let Some(anchor_idx) = video_ids.iter().position(|v| *v == anchor_video) else {
        return Some(HashSet::new()); // Stremio also starts blank when the anchor is gone
    };
    let offset = anchor_length - anchor_idx as i64 - 1;
    Some(
        (0..video_ids.len())
            .filter(|&i| bit(i as i64 + offset))
            .map(|i| video_ids[i].clone())
            .collect(),
    )
}

pub fn encode(watched: &HashSet<String>, video_ids: &[String]) -> String {
    let mut bytes = vec![0u8; video_ids.len().div_ceil(8)];
    for (i, id) in video_ids.iter().enumerate() {
        if watched.contains(id) {
            bytes[i / 8] |= 1 << (i % 8);
        }
    }
    let last = video_ids.iter().rposition(|id| watched.contains(id)).unwrap_or(0);
    let anchor = video_ids.get(last).map(String::as_str).unwrap_or("undefined");
    format!("{anchor}:{}:{}", last + 1, STANDARD.encode(deflate(&bytes)))
}

fn deflate(data: &[u8]) -> Vec<u8> {
    // zlib format, level 6, as stremio-core
    let mut e = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::new(6));
    e.write_all(data).ok();
    e.finish().unwrap_or_default()
}

fn inflate(data: &[u8]) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    match flate2::read::ZlibDecoder::new(data).read_to_end(&mut out) {
        Ok(_) => Some(out),
        // A truncated stream still yields what was decoded (like Java's Inflater loop).
        Err(_) if !out.is_empty() => Some(out),
        Err(_) => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ids(prefix: &str, n: usize) -> Vec<String> {
        (1..=n).map(|i| format!("{prefix}{i}")).collect()
    }
    fn set(v: &[String]) -> HashSet<String> {
        v.iter().cloned().collect()
    }

    // Vectors from stremio-core's own watched_bitfield tests.
    #[test]
    fn decodes_stremio_value() {
        let ids9 = ids("tt2934286:1:", 9);
        assert_eq!(decode("tt2934286:1:5:5:eJyTZwAAAEAAIA==", &ids9), Some(set(&ids9[..5])));
    }

    #[test]
    fn shifts_when_episodes_are_inserted_before_the_anchor() {
        let ids9 = ids("tt2934286:1:", 9);
        let mut with_special = vec!["tt2934286:0:1".to_string()];
        with_special.extend(ids9.iter().cloned());
        assert_eq!(
            decode("tt2934286:1:5:5:eJyTZwAAAEAAIA==", &with_special),
            Some(set(&ids9[..5]))
        );
    }

    #[test]
    fn round_trips_and_uses_stremio_anchor() {
        let ids9 = ids("tt2934286:1:", 9);
        let watched: HashSet<String> = ["tt2934286:1:1", "tt2934286:1:3", "tt2934286:1:7"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        let s = encode(&watched, &ids9);
        assert!(s.starts_with("tt2934286:1:7:7:"), "{s}");
        assert_eq!(decode(&s, &ids9), Some(watched));
        let ids24 = ids("tt7767422:3:", 24);
        // Anchor "ep 8 at length 24": the 24 set bits end at episode 8, so episodes 1–8 are watched.
        assert_eq!(
            decode("tt7767422:3:8:24:eJz7//8/AAX9Av4=", &ids24),
            Some(set(&ids24[..8]))
        );
    }

    #[test]
    fn orders_like_stremio() {
        let v = |id: &str, s: Option<i64>, e: Option<i64>| Video {
            id: id.into(),
            title: id.into(),
            season: s,
            episode: e,
            ..Default::default()
        };
        let order = stremio_order(&[
            v("b", Some(1), Some(2)),
            v("sp", Some(0), Some(1)),
            v("a", Some(1), Some(1)),
            v("x", None, None),
            v("c", Some(2), Some(1)),
        ]);
        assert_eq!(order, vec!["x", "sp", "a", "b", "c"]);
    }
}
