//! The app's shared state (same on Android and desktop), set up once at start with [Core::init].

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex, OnceLock, Weak};

use tokio::runtime::Handle;

use crate::account::StremioAccount;
use crate::addons::{AddonRepository, DEFAULT_ADDONS};
use crate::anime_ids;
use crate::downloads::Downloads;
use crate::groups::{Groups, GroupsDeps};
use crate::history::WatchHistory;
use crate::library::Library;
use crate::models::MetaDetail;
use crate::platform::Platform;
use crate::prefs::PrefsStore;
use crate::search_history::SearchHistory;
use crate::server::NodeStreamingServer;
use crate::settings::AppSettings;
use crate::upcoming::Upcoming;
use crate::updates::{DesktopInstaller, Updates};
use crate::watch_sync::WatchSync;

/// Title details already loaded this session (opening a title again is instant).
#[derive(Default)]
pub struct MetaCache(Mutex<HashMap<String, MetaDetail>>);

impl MetaCache {
    pub fn put(&self, m: &MetaDetail) {
        self.0
            .lock()
            .unwrap()
            .insert(format!("{}/{}", m.r#type, m.id), m.clone());
    }
    pub fn get(&self, r#type: &str, id: &str) -> Option<MetaDetail> {
        self.0.lock().unwrap().get(&format!("{type}/{id}")).cloned()
    }
}

pub struct Core {
    pub platform: Arc<dyn Platform>,
    /// For app-wide background work (sync etc.).
    pub rt: Handle,
    pub prefs: PrefsStore,
    pub addons: Arc<AddonRepository>,
    pub account: Arc<StremioAccount>,
    pub history: Arc<WatchHistory>,
    pub library: Arc<Library>,
    pub upcoming: Arc<Upcoming>,
    pub settings: Arc<AppSettings>,
    pub searches: Arc<SearchHistory>,
    pub watch_sync: Arc<WatchSync>,
    pub meta_cache: MetaCache,
    /// Stremio's streaming server (server.js on Node).
    pub server: Arc<NodeStreamingServer>,
    pub downloads: Arc<Downloads>,
    /// Groups, shared downloads and watch parties (through the relay).
    pub groups: Arc<Groups>,
    /// App updates from GitHub Releases.
    pub updates: Arc<Updates>,
}

static CORE: OnceLock<Arc<Core>> = OnceLock::new();

/// The app's [Core] (after [Core::init]).
pub fn core() -> &'static Arc<Core> {
    CORE.get().expect("Core::init not called")
}

/// The app's [Core], if [Core::init] ran.
pub fn try_core() -> Option<&'static Arc<Core>> {
    CORE.get()
}

/// What happened after signing in or creating a Stremio account.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct SignInResult {
    pub addons_added_to_account: usize,
    pub addons_imported: usize,
    pub library_imported: usize,
    pub library_pushed: usize,
    pub watched_synced: usize,
}

impl Core {
    /// Build the core (without making it the app-wide one: see [Core::init]).
    pub fn new(platform: Arc<dyn Platform>, rt: Handle) -> Arc<Core> {
        let files = platform.files_dir();
        let _ = std::fs::create_dir_all(&files);
        let prefs = PrefsStore::new(&files);
        anime_ids::init(&files);
        let addons = Arc::new(AddonRepository::new(&files));
        let account = Arc::new(StremioAccount::new(prefs.get("stremio_account")));
        let history = Arc::new(WatchHistory::new(&files));
        let library = Arc::new(Library::new(&files));
        let upcoming = Arc::new(Upcoming::new(&files, addons.clone(), library.clone()));
        let settings = Arc::new(AppSettings::new(prefs.get("settings")));
        let searches = Arc::new(SearchHistory::new(&files));
        let watch_sync = WatchSync::new(
            prefs.get("watch_sync"),
            history.clone(),
            account.clone(),
            addons.clone(),
            library.clone(),
            rt.clone(),
        );
        let server = NodeStreamingServer::new(
            files.join("stremio-server"),
            prefs.get("stremio_server_updates"),
            platform.node_launcher(),
        );
        let downloads = Arc::new(Downloads::new(platform.clone(), prefs.get("downloads")));
        let groups = Groups::new(GroupsDeps {
            platform: platform.clone(),
            prefs: prefs.get("groups"),
            relay_url: {
                let s = settings.clone();
                Box::new(move || s.relay_url())
            },
            default_name: {
                let a = account.clone();
                Box::new(move || {
                    a.email
                        .get()
                        .and_then(|e| e.split('@').next().map(str::to_string))
                        .filter(|n| !n.is_empty())
                        .unwrap_or_else(|| "Me".into())
                })
            },
            downloads: Some(downloads.clone()),
            rt: rt.clone(),
        });
        let installer = platform.update_installer().unwrap_or_else(|| {
            Arc::new(DesktopInstaller {
                platform: platform.clone(),
            })
        });
        let updates = Arc::new(Updates::new(
            platform.clone(),
            prefs.get("updater"),
            installer,
            platform.updates_dir(),
        ));
        let core = Arc::new(Core {
            updates,
            groups,
            server,
            downloads,
            platform,
            rt,
            prefs,
            addons,
            account,
            history,
            library,
            upcoming,
            settings,
            searches,
            watch_sync,
            meta_cache: MetaCache::default(),
        });
        let ws: Weak<WatchSync> = Arc::downgrade(&core.watch_sync);
        core.history.set_on_change(move |meta_id| {
            if let Some(ws) = ws.upgrade() {
                ws.on_local_change(meta_id);
            }
        });
        // Stremio account: push library changes.
        let weak: Weak<Core> = Arc::downgrade(&core);
        core.library.set_on_change(move |item, added| {
            let Some(c) = weak.upgrade() else { return };
            if !c.account.is_signed_in() {
                return;
            }
            let item = item.clone();
            let account = c.account.clone();
            c.rt.spawn(async move {
                if let Err(e) = account.push_library(&item, !added).await {
                    log::warn!("library push {}: {e}", item.id);
                }
            });
        });
        core
    }

    /// Build the core, make it the app-wide one and start background work (pull the Stremio account's
    /// library and watched state).
    pub fn init(platform: Arc<dyn Platform>, rt: Handle) -> &'static Arc<Core> {
        let c = CORE.get_or_init(|| Core::new(platform, rt));
        c.start();
        c
    }

    fn start(self: &Arc<Self>) {
        self.groups.start();
        if !self.account.is_signed_in() {
            return;
        }
        let c = self.clone();
        self.rt.spawn(async move {
            if let Ok((items, removed)) = c.account.library_snapshot().await {
                c.library.apply_remote(&items, &removed);
            }
            c.watch_sync.pull().await;
        });
    }

    /// Title details, from this session's cache or the addons.
    pub async fn meta(&self, r#type: &str, id: &str) -> Option<MetaDetail> {
        if let Some(m) = self.meta_cache.get(r#type, id) {
            return Some(m);
        }
        let m = self.addons.meta(r#type, id).await?;
        self.meta_cache.put(&m);
        Some(m)
    }

    /// After signing in or creating a Stremio account.
    pub async fn after_sign_in(&self) -> anyhow::Result<SignInResult> {
        // 1. Make sure the account has the essentials (Cinemeta, Torrentio, OpenSubtitles) and the
        //    addons already installed here, so Stremio on other devices has them too.
        let mut to_account = Vec::new();
        for url in DEFAULT_ADDONS {
            if let Ok(m) = crate::http::get_json(url).await {
                to_account.push((url.to_string(), m));
            }
        }
        to_account.extend(self.addons.raw_entries());
        let mut seen = HashSet::new();
        to_account.retain(|(u, _)| seen.insert(u.clone()));
        let added = self.account.add_to_account(&to_account).await.unwrap_or(0);
        // 2. Use the account's addons here.
        let account_addons = self.account.addons().await?;
        let imported_addons = account_addons.len();
        self.addons.replace_all(account_addons);
        // 3. Library both ways: import the account's titles, then push titles only saved here.
        let (remote, removed) = self.account.library_snapshot().await?;
        let imported = self.library.apply_remote(&remote, &removed);
        let remote_ids: HashSet<String> = remote
            .iter()
            .map(|i| i.id.clone())
            .chain(removed.iter().cloned())
            .collect();
        let mut pushed = 0;
        for item in self.library.items.get().iter().filter(|i| !remote_ids.contains(&i.id)) {
            if self.account.push_library(item, false).await.is_ok() {
                pushed += 1;
            }
        }
        // 4. Watched episodes and resume points, both ways.
        let watched = self.watch_sync.pull().await;
        Ok(SignInResult {
            addons_added_to_account: added,
            addons_imported: imported_addons,
            library_imported: imported,
            library_pushed: pushed,
            watched_synced: watched,
        })
    }
}
