//! JSON of what groups store on the relay (same keys as the Kotlin app).

use serde_json::{json, Map, Value};

use super::Party;
use crate::downloads::DownloadMeta;
use crate::models::StreamItem;
use crate::util::{opt_bool, opt_i64, opt_int, opt_str, opt_string, strings};

/// A string field, treating the text "null" (old org.json output) as missing.
fn text(o: &Value, key: &str) -> Option<String> {
    opt_str(o, key).filter(|s| s != "null")
}

fn put_opt<T: Into<Value>>(o: &mut Map<String, Value>, key: &str, v: Option<T>) {
    if let Some(v) = v {
        o.insert(key.into(), v.into());
    }
}

pub fn stream_json(s: &StreamItem) -> Value {
    let mut o = Map::new();
    o.insert("addon".into(), json!(s.addon_name));
    o.insert("name".into(), json!(s.name));
    o.insert("desc".into(), json!(s.description));
    put_opt(&mut o, "hash", s.info_hash.clone());
    put_opt(&mut o, "idx", s.file_idx);
    put_opt(&mut o, "url", s.url.clone());
    o.insert("tr".into(), json!(s.trackers));
    put_opt(&mut o, "file", s.filename.clone());
    Value::Object(o)
}

pub fn stream_from(o: &Value) -> StreamItem {
    StreamItem {
        addon_name: opt_string(o, "addon"),
        name: opt_string(o, "name"),
        description: opt_string(o, "desc"),
        info_hash: text(o, "hash"),
        file_idx: opt_int(o, "idx"),
        url: text(o, "url"),
        trackers: strings(o.get("tr")),
        filename: text(o, "file"),
    }
}

pub(super) fn meta_json(m: &DownloadMeta) -> Value {
    let mut o = Map::new();
    o.insert("title".into(), json!(m.title));
    put_opt(&mut o, "poster", m.poster.clone());
    o.insert("type".into(), json!(m.meta_type));
    o.insert("metaId".into(), json!(m.meta_id));
    o.insert("videoId".into(), json!(m.video_id));
    o.insert("show".into(), json!(m.show_name));
    put_opt(&mut o, "s", m.season);
    put_opt(&mut o, "e", m.episode);
    put_opt(&mut o, "et", m.episode_title.clone());
    Value::Object(o)
}

pub(super) fn meta_from(o: &Value) -> Option<DownloadMeta> {
    let req = |k: &str| o.get(k).and_then(Value::as_str).map(str::to_string);
    Some(DownloadMeta {
        title: req("title")?,
        poster: text(o, "poster"),
        meta_type: req("type")?,
        meta_id: req("metaId")?,
        video_id: req("videoId")?,
        show_name: opt_string(o, "show"),
        season: opt_int(o, "s"),
        episode: opt_int(o, "e"),
        episode_title: text(o, "et"),
    })
}

pub fn party_json(p: &Party) -> Value {
    let mut o = Map::new();
    o.insert("id".into(), json!(p.id));
    o.insert("host".into(), json!(p.host_id));
    o.insert("hostName".into(), json!(p.host_name));
    o.insert("title".into(), json!(p.title));
    o.insert("type".into(), json!(p.meta_type));
    o.insert("metaId".into(), json!(p.meta_id));
    o.insert("videoId".into(), json!(p.video_id));
    o.insert("metaName".into(), json!(p.meta_name));
    put_opt(&mut o, "poster", p.poster.clone());
    put_opt(&mut o, "label", p.label.clone());
    put_opt(&mut o, "stream", p.stream.as_ref().map(stream_json));
    o.insert("playing".into(), json!(p.playing));
    o.insert("pos".into(), json!(p.position_ms));
    o.insert("at".into(), json!(p.at));
    o.insert("rate".into(), json!(p.rate as f64));
    o.insert("everyone".into(), json!(p.everyone));
    put_opt(&mut o, "hold", p.hold_for.clone());
    Value::Object(o)
}

pub fn party_from(o: &Value) -> Option<Party> {
    let req = |k: &str| o.get(k).and_then(Value::as_str).map(str::to_string);
    Some(Party {
        id: req("id")?,
        host_id: req("host")?,
        host_name: opt_string(o, "hostName"),
        title: opt_string(o, "title"),
        meta_type: opt_string(o, "type"),
        meta_id: opt_string(o, "metaId"),
        video_id: opt_string(o, "videoId"),
        meta_name: opt_string(o, "metaName"),
        poster: text(o, "poster"),
        label: text(o, "label"),
        stream: o.get("stream").filter(|s| s.is_object()).map(stream_from),
        playing: opt_bool(o, "playing"),
        position_ms: opt_i64(o, "pos"),
        at: opt_i64(o, "at"),
        rate: o.get("rate").and_then(Value::as_f64).unwrap_or(1.0) as f32,
        everyone: opt_bool(o, "everyone"),
        hold_for: text(o, "hold"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips() {
        let s = StreamItem {
            addon_name: "Torrentio".into(),
            name: "1080p".into(),
            info_hash: Some("abc".into()),
            file_idx: Some(2),
            trackers: vec!["udp://t:1".into()],
            ..Default::default()
        };
        assert_eq!(stream_from(&stream_json(&s)), s);
        let m = DownloadMeta {
            title: "Show · S1E1".into(),
            meta_type: "series".into(),
            meta_id: "tt1".into(),
            video_id: "tt1:1:1".into(),
            show_name: "Show".into(),
            season: Some(1),
            episode: Some(1),
            ..Default::default()
        };
        assert_eq!(meta_from(&meta_json(&m)), Some(m));
        let p = Party {
            id: "p1".into(),
            host_id: "h".into(),
            host_name: "Alice".into(),
            title: "T".into(),
            meta_type: "movie".into(),
            meta_id: "tt2".into(),
            video_id: "tt2".into(),
            meta_name: "T".into(),
            poster: None,
            label: Some("x".into()),
            stream: Some(s),
            playing: true,
            position_ms: 5000,
            at: 1_700_000_000_000,
            rate: 1.0,
            everyone: true,
            hold_for: None,
        };
        assert_eq!(party_from(&party_json(&p)), Some(p.clone()));
        assert_eq!(p.expected_at(p.at + 1500), 6500);
        // Kotlin's org.json wrote JSON nulls for missing values in some versions.
        let k: Value =
            serde_json::from_str(r#"{"id":"p","host":"h","poster":"null","hold":null,"rate":1.05}"#).unwrap();
        let q = party_from(&k).unwrap();
        assert_eq!(q.poster, None);
        assert!((q.rate - 1.05).abs() < 1e-6);
    }
}
