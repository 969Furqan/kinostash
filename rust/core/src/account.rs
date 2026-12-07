//! Optional sign-in to a Stremio account (api.strem.io): import addons, sync the library and
//! watched state. Only the auth key is stored (prefs "stremio_account").

use std::sync::Arc;

use anyhow::{anyhow, bail, Result};
use serde_json::{json, Value};

use crate::library::LibraryItem;
use crate::prefs::Prefs;
use crate::state::State;
use crate::util::{iso_from_ms, now_ms, opt_bool, opt_str, opt_string};

const API: &str = "https://api.strem.io/api";

pub struct StremioAccount {
    prefs: Arc<Prefs>,
    pub email: State<Option<String>>,
}

impl StremioAccount {
    pub fn new(prefs: Arc<Prefs>) -> Self {
        let email = State::new(prefs.get_string("email"));
        Self { prefs, email }
    }

    fn auth_key(&self) -> Option<String> {
        self.prefs.get_string("authKey")
    }

    fn need_key(&self) -> Result<String> {
        self.auth_key().ok_or_else(|| anyhow!("Not signed in"))
    }

    pub fn is_signed_in(&self) -> bool {
        self.auth_key().is_some()
    }

    async fn call(&self, method: &str, body: Value) -> Result<Value> {
        let r = crate::http::client()
            .post(format!("{API}/{method}"))
            .json(&body)
            .send()
            .await?;
        let status = r.status();
        let text = r.text().await.unwrap_or_default();
        let json: Value = serde_json::from_str(&text).unwrap_or(json!({}));
        if let Some(err) = json.get("error").filter(|e| e.is_object()) {
            bail!(
                "{}",
                opt_str(err, "message").unwrap_or_else(|| "Stremio API error".into())
            );
        }
        if !status.is_success() {
            bail!("HTTP {}", status.as_u16());
        }
        Ok(json)
    }

    fn signed_in(&self, key: &str, email: &str) {
        self.prefs.edit(|e| {
            e.put_string("authKey", Some(key)).put_string("email", Some(email));
        });
        self.email.set(Some(email.to_string()));
    }

    pub async fn login(&self, email: &str, password: &str) -> Result<()> {
        let res = self
            .call(
                "login",
                json!({"type": "Login", "email": email, "password": password, "facebook": false}),
            )
            .await?;
        let result = res
            .get("result")
            .filter(|r| r.is_object())
            .ok_or_else(|| anyhow!("Unexpected response"))?;
        let key = opt_str(result, "authKey").ok_or_else(|| anyhow!("Login failed"))?;
        self.signed_in(&key, email);
        Ok(())
    }

    /// Create a Stremio account (Stremio's own sign-up API). The user must accept Stremio's Terms
    /// and Privacy Policy; `marketing` is opt-in.
    pub async fn register(&self, email: &str, password: &str, marketing: bool) -> Result<()> {
        let consent = json!({"tos": true, "privacy": true, "marketing": marketing, "time": iso_from_ms(now_ms()), "from": "kinostash"});
        let res = self
            .call(
                "register",
                json!({"type": "Register", "email": email, "password": password, "gdpr_consent": consent}),
            )
            .await?;
        let result = res
            .get("result")
            .filter(|r| r.is_object())
            .ok_or_else(|| anyhow!("Unexpected response"))?;
        let key = opt_str(result, "authKey").ok_or_else(|| anyhow!("Sign-up failed"))?;
        self.signed_in(&key, email);
        Ok(())
    }

    pub fn logout(&self) {
        self.prefs.clear();
        self.email.set(None);
    }

    async fn addon_collection(&self, key: &str) -> Result<Vec<Value>> {
        let res = self
            .call(
                "addonCollectionGet",
                json!({"type": "AddonCollectionGet", "authKey": key, "update": true}),
            )
            .await?;
        Ok(res
            .pointer("/result/addons")
            .and_then(|a| a.as_array())
            .cloned()
            .unwrap_or_default())
    }

    /// Your Stremio account's addons as (transportUrl, manifest).
    pub async fn addons(&self) -> Result<Vec<(String, Value)>> {
        let key = self.need_key()?;
        Ok(self
            .addon_collection(&key)
            .await?
            .into_iter()
            .filter_map(|a| {
                let url = opt_string(&a, "transportUrl");
                let m = a.get("manifest").filter(|m| m.is_object())?.clone();
                url.starts_with("http").then_some((url, m))
            })
            .collect())
    }

    /// Add these addons (manifest URL -> manifest) to the account's addon collection, keeping what's there.
    pub async fn add_to_account(&self, addons: &[(String, Value)]) -> Result<usize> {
        let key = self.need_key()?;
        let mut current = self.addon_collection(&key).await?;
        let have: Vec<String> = current.iter().map(|a| opt_string(a, "transportUrl")).collect();
        let mut added = 0;
        for (url, manifest) in addons {
            if have.contains(url) {
                continue;
            }
            current.push(
                json!({"transportUrl": url, "manifest": manifest, "flags": {"official": false, "protected": false}}),
            );
            added += 1;
        }
        if added > 0 {
            self.call(
                "addonCollectionSet",
                json!({"type": "AddonCollectionSet", "authKey": key, "addons": current}),
            )
            .await?;
        }
        Ok(added)
    }

    async fn datastore_get(&self, ids: &[String], all: bool) -> Result<Vec<Value>> {
        let Some(key) = self.auth_key() else {
            return Ok(Vec::new());
        };
        let res = self
            .call(
                "datastoreGet",
                json!({"authKey": key, "collection": "libraryItem", "ids": ids, "all": all}),
            )
            .await?;
        Ok(res
            .get("result")
            .and_then(|r| r.as_array())
            .cloned()
            .unwrap_or_default())
    }

    /// Your Stremio library: titles in it, and ids of titles you removed there.
    pub async fn library_snapshot(&self) -> Result<(Vec<LibraryItem>, Vec<String>)> {
        self.need_key()?;
        let mut items = Vec::new();
        let mut removed = Vec::new();
        for o in self.datastore_get(&[], true).await? {
            let id = opt_string(&o, "_id");
            let t = opt_string(&o, "type");
            if id.trim().is_empty() || (t != "movie" && t != "series") || opt_bool(&o, "temp") {
                continue;
            }
            if opt_bool(&o, "removed") {
                removed.push(id);
                continue;
            }
            items.push(LibraryItem {
                id,
                r#type: t,
                name: opt_string(&o, "name"),
                poster: opt_str(&o, "poster"),
                added_at: now_ms(),
            });
        }
        Ok((items, removed))
    }

    /// Every library item on the account, including watched titles not in the library (temp/removed).
    pub async fn all_library_items(&self) -> Result<Vec<Value>> {
        self.datastore_get(&[], true).await
    }

    pub async fn library_item(&self, id: &str) -> Option<Value> {
        self.datastore_get(&[id.to_string()], false)
            .await
            .ok()?
            .into_iter()
            .next()
    }

    pub async fn put_library_item(&self, obj: Value) -> Result<()> {
        let Some(key) = self.auth_key() else { return Ok(()) };
        self.call(
            "datastorePut",
            json!({"authKey": key, "collection": "libraryItem", "changes": [obj]}),
        )
        .await?;
        Ok(())
    }

    /// Add or remove a title in your Stremio library. An existing entry is updated in place (its
    /// watch state is kept); a new one is created with Stremio's library-item fields.
    pub async fn push_library(&self, item: &LibraryItem, removed: bool) -> Result<()> {
        if self.auth_key().is_none() {
            return Ok(());
        }
        let now = iso_from_ms(now_ms());
        let existing = self.library_item(&item.id).await;
        if existing.is_none() && removed {
            return Ok(());
        }
        let mut obj = existing.unwrap_or_else(|| new_library_item(item, &now));
        obj["removed"] = json!(removed);
        obj["temp"] = json!(false);
        obj["_mtime"] = json!(now);
        self.put_library_item(obj).await
    }
}

/// A new entry in Stremio's library-item format.
pub fn new_library_item(item: &LibraryItem, now: &str) -> Value {
    json!({
        "_id": item.id,
        "name": item.name,
        "type": item.r#type,
        "poster": item.poster,
        "posterShape": "poster",
        "_ctime": now,
        "temp": false,
        "state": {
            "lastWatched": null, "timeWatched": 0, "timeOffset": 0, "overallTimeWatched": 0, "timesWatched": 0,
            "flaggedWatched": 0, "duration": 0, "video_id": null, "watched": null, "noNotif": false
        },
        "behaviorHints": {"defaultVideoId": null, "featuredVideoId": null, "hasScheduledVideos": false}
    })
}
