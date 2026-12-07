//! Downloads: every offline download, grouped by title, with live progress and actions.

use std::cell::RefCell;
use std::collections::HashMap;
use std::path::Path;
use std::rc::{Rc, Weak};

use kinostash_core::downloads::autoclean::available_space;
use kinostash_core::downloads::{format_bytes, DownloadItem, DownloadStatus};
use slint::{ComponentHandle, Image, Model, ModelRc, VecModel};

use super::menus::Item;
use super::{toast, App};
use crate::{DownloadRowData, DownloadsState};

/// What a row of the list stands for.
enum Target {
    Group(String, Vec<String>),
    Item(Box<DownloadItem>),
}

#[derive(Default)]
pub struct Downloads {
    app: RefCell<Weak<App>>,
    rows: Rc<VecModel<DownloadRowData>>,
    targets: RefCell<Vec<Target>>,
}

/// Downloads grouped by title, the most recently added first; each group in episode order.
pub fn groups(items: &[DownloadItem]) -> Vec<Vec<DownloadItem>> {
    let mut by_key: HashMap<String, Vec<DownloadItem>> = HashMap::new();
    for d in items {
        by_key.entry(d.group_key()).or_default().push(d.clone());
    }
    let mut groups: Vec<Vec<DownloadItem>> = by_key.into_values().collect();
    for g in &mut groups {
        g.sort_by_key(|d| (d.season.unwrap_or(0), d.episode.unwrap_or(0), d.added_at));
    }
    groups.sort_by_key(|g| std::cmp::Reverse(g.iter().map(|d| d.added_at).max().unwrap_or(0)));
    groups
}

/// "S1E2 · Title" for an episode, else the download's title.
pub fn item_label(d: &DownloadItem) -> String {
    match d.episode {
        Some(e) => {
            let mut s = format!("S{}E{e}", d.season.unwrap_or(0));
            if let Some(t) = d.episode_title.as_deref().filter(|t| !t.is_empty()) {
                s.push_str(" · ");
                s.push_str(t);
            }
            s
        }
        None => d.title.clone(),
    }
}

fn pct(d: &DownloadItem) -> String {
    format!("{}%", (d.progress() * 100.0) as i32)
}

/// What a download is doing, in a line.
pub fn status_line(d: &DownloadItem) -> String {
    let size = if d.bytes_total > 0 {
        format!("{} / {}", format_bytes(d.bytes_done), format_bytes(d.bytes_total))
    } else {
        format_bytes(d.bytes_done)
    };
    let err = d.error.clone().filter(|e| !e.is_empty());
    let join = |parts: Vec<Option<String>>| parts.into_iter().flatten().collect::<Vec<_>>().join(" · ");
    match d.status {
        DownloadStatus::Completed => {
            let mut parts = vec![Some("Ready".into()), Some(format_bytes(d.bytes_total))];
            if d.position_ms > 60_000 {
                parts.push(Some(format!("resume at {} min", d.position_ms / 60_000)));
            }
            join(parts)
        }
        DownloadStatus::Downloading if d.bytes_done > 0 && d.speed > 0 => join(vec![
            Some(pct(d)),
            Some(size),
            Some(format!("{}/s", format_bytes(d.speed))),
            (d.peers >= 0).then(|| format!("{} peers", d.peers)),
        ]),
        DownloadStatus::Downloading if err.is_some() => err.unwrap_or_default(),
        DownloadStatus::Downloading if d.peers > 0 => {
            format!("Connecting · {} peers · {}/s", d.peers, format_bytes(d.torrent_speed))
        }
        DownloadStatus::Downloading if d.peers == 0 => "Searching for peers…".into(),
        DownloadStatus::Downloading if d.bytes_done > 0 => join(vec![Some(pct(d)), Some(size)]),
        DownloadStatus::Downloading => "Starting…".into(),
        DownloadStatus::Queued => join(vec![Some("Queued".into()), (d.bytes_done > 0).then_some(size), err]),
        DownloadStatus::WaitingForWifi => join(vec![Some("Waiting for a network connection".into()), Some(pct(d))]),
        DownloadStatus::Paused => join(vec![Some("Paused".into()), Some(pct(d)), err]),
        DownloadStatus::Failed => format!(
            "Failed: {} · click ↻ to retry",
            err.unwrap_or_else(|| "unknown error".into())
        ),
    }
}

/// The line under a group's name: how many, what state, and the size on disk.
pub fn group_line(g: &[DownloadItem]) -> String {
    let n = g.len();
    let episodes = g.iter().any(|d| d.episode.is_some());
    let mut parts = vec![match (episodes, n) {
        (true, 1) => "1 episode".to_string(),
        (true, _) => format!("{n} episodes"),
        (false, 1) => "1 item".to_string(),
        (false, _) => format!("{n} items"),
    }];
    let ready = g.iter().filter(|d| d.status == DownloadStatus::Completed).count();
    if ready > 0 && ready < n {
        parts.push(format!("{ready} ready"));
    }
    let active: Vec<_> = g.iter().filter(|d| d.status.is_active()).collect();
    if !active.is_empty() {
        let (done, total) = active
            .iter()
            .fold((0i64, 0i64), |(a, b), d| (a + d.bytes_done, b + d.bytes_total.max(0)));
        if total > 0 {
            parts.push(format!("downloading {}%", done * 100 / total));
        } else {
            parts.push("downloading".into());
        }
    }
    if g.iter().any(|d| d.status == DownloadStatus::Paused) {
        parts.push("paused".into());
    }
    let failed = g.iter().filter(|d| d.status == DownloadStatus::Failed).count();
    if failed > 0 {
        parts.push(format!("{failed} failed"));
    }
    let on_disk: i64 = g
        .iter()
        .map(|d| {
            if d.status == DownloadStatus::Completed {
                d.bytes_total
            } else {
                d.bytes_done
            }
        })
        .sum();
    parts.push(format_bytes(on_disk));
    parts.join(" · ")
}

fn state_of(d: &DownloadItem) -> &'static str {
    match d.status {
        DownloadStatus::Completed => "done",
        DownloadStatus::Failed => "failed",
        DownloadStatus::Paused => "paused",
        _ => "active",
    }
}

impl Downloads {
    pub fn new() -> Rc<Self> {
        Rc::new(Self::default())
    }

    fn app(&self) -> Option<Rc<App>> {
        self.app.borrow().upgrade()
    }

    pub fn attach(self: &Rc<Self>, app: &Rc<App>) {
        *self.app.borrow_mut() = Rc::downgrade(app);
        let s = app.window.global::<DownloadsState>();
        s.set_rows(ModelRc::from(self.rows.clone()));
        s.set_has_folders(!cfg!(target_os = "android"));
        macro_rules! on {
            ($setter:ident, |$d:ident, $a:ident $(, $arg:ident)*| $body:expr) => {{
                let w = Rc::downgrade(self);
                s.$setter(move |$($arg),*| {
                    if let Some($d) = w.upgrade() {
                        if let Some($a) = $d.app() {
                            $body;
                        }
                    }
                });
            }};
        }
        on!(on_open_folder, |_d, a| {
            let dir = a.core.downloads.root_dir();
            let _ = std::fs::create_dir_all(&dir);
            a.core.platform.open_url(&dir.to_string_lossy());
        });
        on!(on_change_folder, |_d, a| {
            let dir = a.core.downloads.root_dir();
            a.prompt(
                "Where should new downloads go?",
                &dir.to_string_lossy(),
                "Folder",
                |a, path| change_folder(a, path.trim()),
                None,
            );
        });
        on!(on_delete_group, |d, a, i| d.delete_group(&a, i as usize));
        on!(on_play, |d, a, i| {
            if let Some(item) = d.item(i) {
                a.play_download(item);
            }
        });
        on!(on_pause, |d, a, i| {
            if let Some(item) = d.item(i) {
                a.core.downloads.pause(&item.id);
            }
        });
        on!(on_resume, |d, a, i| {
            if let Some(item) = d.item(i) {
                a.core.downloads.resume(&item.id);
                super::start_downloads();
            }
        });
        on!(on_show_file, |d, a, i| {
            if let Some(dir) = d
                .item(i)
                .and_then(|item| item.file_path)
                .and_then(|p| Path::new(&p).parent().map(Path::to_path_buf))
            {
                a.core.platform.open_url(&dir.to_string_lossy());
            }
        });
        on!(on_delete, |d, a, i| {
            if let Some(item) = d.item(i) {
                a.core.downloads.delete(&item.id);
            }
        });
        let core = &app.core;
        super::watch_state(
            core,
            core.downloads.store.items.subscribe(),
            |l| l.clone(),
            |app| app.downloads.render(),
        );
        self.render();
    }

    fn item(&self, i: i32) -> Option<DownloadItem> {
        match self.targets.borrow().get(i as usize) {
            Some(Target::Item(d)) => Some((**d).clone()),
            _ => None,
        }
    }

    fn delete_group(&self, app: &Rc<App>, i: usize) {
        let (name, ids) = match self.targets.borrow().get(i) {
            Some(Target::Group(name, ids)) => (name.clone(), ids.clone()),
            _ => return,
        };
        let n = ids.len();
        let title = format!("Delete {n} download{} of {name}?", if n == 1 { "" } else { "s" });
        app.menu(
            &title,
            vec![Item::new("Delete", move |a| {
                for id in &ids {
                    a.core.downloads.delete(id);
                }
            })],
        );
    }

    /// Rebuild the list from the store (keeping rows that didn't change, so posters don't flash).
    pub fn render(&self) {
        let Some(app) = self.app() else { return };
        let items = app.core.downloads.store.items.get();
        let s = app.window.global::<DownloadsState>();
        let ready: Vec<_> = items.iter().filter(|d| d.status == DownloadStatus::Completed).collect();
        let mut summary = format!(
            "{} ready · {}",
            ready.len(),
            format_bytes(ready.iter().map(|d| d.bytes_total).sum())
        );
        if let Some(free) = available_space(&app.core.downloads.root_dir()) {
            summary.push_str(&format!(" · {} free", format_bytes(free)));
        }
        s.set_summary(summary.into());
        s.set_empty(items.is_empty());

        let mut rows = Vec::new();
        let mut targets = Vec::new();
        for g in groups(&items) {
            let head = &g[0];
            let poster = g.iter().find_map(|d| d.poster.clone()).unwrap_or_default();
            rows.push(DownloadRowData {
                kind: "group".into(),
                title: head.group_name().into(),
                line: group_line(&g).into(),
                poster: app.images.get(&poster).unwrap_or_default(),
                poster_url: poster.into(),
                ..Default::default()
            });
            targets.push(Target::Group(
                head.group_name(),
                g.iter().map(|d| d.id.clone()).collect(),
            ));
            let last = g.len() - 1;
            for (i, d) in g.into_iter().enumerate() {
                rows.push(DownloadRowData {
                    kind: "item".into(),
                    title: item_label(&d).into(),
                    line: status_line(&d).into(),
                    progress: d.progress(),
                    state: state_of(&d).into(),
                    last: i == last,
                    ..Default::default()
                });
                targets.push(Target::Item(Box::new(d)));
            }
        }
        *self.targets.borrow_mut() = targets;
        if self.rows.row_count() == rows.len() {
            for (i, r) in rows.into_iter().enumerate() {
                let old = self.rows.row_data(i);
                if old.as_ref() != Some(&r) {
                    self.rows.set_row_data(i, r);
                }
            }
        } else {
            self.rows.set_vec(rows);
        }
        app.images.fill_with(
            &self.rows,
            160,
            |r| r.poster_url.clone(),
            |r, img: Image| r.poster = img,
        );
    }
}

pub(super) fn change_folder(app: &Rc<App>, path: &str) {
    if path.is_empty() {
        return;
    }
    let dir = Path::new(path);
    if !dir.is_absolute() || std::fs::create_dir_all(dir).is_err() {
        toast(&format!("Can't save downloads to {path}"), true);
        return;
    }
    app.core.prefs.get("desktop").set_string("downloads_dir", Some(path));
    toast(&format!("New downloads will be saved to {path}"), true);
    app.downloads.render();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str, meta: &str, season: Option<i64>, episode: Option<i64>, added: i64) -> DownloadItem {
        DownloadItem {
            id: id.into(),
            title: format!("{meta} · x"),
            meta_id: Some(meta.into()),
            show_name: Some(meta.into()),
            season,
            episode,
            added_at: added,
            ..Default::default()
        }
    }

    #[test]
    fn groups_newest_first_in_episode_order() {
        let g = groups(&[
            item("a", "Show", Some(1), Some(2), 1),
            item("b", "Movie", None, None, 5),
            item("c", "Show", Some(1), Some(1), 2),
        ]);
        assert_eq!(g.len(), 2);
        assert_eq!(g[0][0].id, "b");
        assert_eq!(g[1].iter().map(|d| d.id.as_str()).collect::<Vec<_>>(), ["c", "a"]);
        assert_eq!(group_line(&g[1]), "2 episodes · downloading · 0 B");
    }

    #[test]
    fn status_lines() {
        let mut d = item("a", "Show", Some(1), Some(3), 1);
        d.episode_title = Some("Pilot".into());
        assert_eq!(item_label(&d), "S1E3 · Pilot");
        d.status = DownloadStatus::Downloading;
        d.peers = 0;
        assert_eq!(status_line(&d), "Searching for peers…");
        d.status = DownloadStatus::Failed;
        d.error = Some("disk full".into());
        assert_eq!(status_line(&d), "Failed: disk full · click ↻ to retry");
        d.status = DownloadStatus::Completed;
        d.bytes_total = 2048;
        assert_eq!(status_line(&d), "Ready · 2.0 KB");
    }
}
