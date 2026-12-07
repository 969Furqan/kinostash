//! The shared HTTP client (like the Kotlin app's `AddonClient.http`).

use std::sync::OnceLock;
use std::time::Duration;

use anyhow::{bail, Context, Result};
use serde_json::Value;

pub const USER_AGENT: &str = "Kinostash";

/// One client for the whole app: connection pool, 15 s to connect, 30 s between reads.
pub fn client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .read_timeout(Duration::from_secs(30))
            .user_agent(USER_AGENT)
            .build()
            .expect("HTTP client")
    })
}

/// GET a JSON document; errors on non-2xx.
pub async fn get_json(url: &str) -> Result<Value> {
    let r = client().get(url).send().await.with_context(|| format!("GET {url}"))?;
    if !r.status().is_success() {
        bail!("HTTP {}", r.status().as_u16());
    }
    let bytes = r.bytes().await?;
    if bytes.iter().all(|b| b.is_ascii_whitespace()) {
        return Ok(Value::Object(Default::default()));
    }
    Ok(serde_json::from_slice(&bytes)?)
}

pub async fn get_text(url: &str) -> Result<String> {
    let r = client().get(url).send().await.with_context(|| format!("GET {url}"))?;
    if !r.status().is_success() {
        bail!("HTTP {}", r.status().as_u16());
    }
    Ok(r.text().await?)
}

pub async fn get_bytes(url: &str) -> Result<Vec<u8>> {
    let r = client().get(url).send().await.with_context(|| format!("GET {url}"))?;
    if !r.status().is_success() {
        bail!("HTTP {}", r.status().as_u16());
    }
    Ok(r.bytes().await?.to_vec())
}

/// Percent-encode a path segment or query value (spaces as %20, like the Kotlin app).
pub fn enc(s: &str) -> String {
    urlencoding::encode(s).into_owned()
}
