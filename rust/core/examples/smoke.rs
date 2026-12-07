//! Live check against the real default addons: `cargo run --example smoke`.
use kinostash_core::addons::AddonRepository;

#[tokio::main]
async fn main() {
    let dir = std::env::temp_dir().join("kinostash-smoke");
    let repo = AddonRepository::new(&dir);
    repo.ensure_defaults().await;
    println!("addons: {:?}", repo.list().iter().map(|a| &a.name).collect::<Vec<_>>());
    let found = repo.search("dune", Some("movie")).await;
    for s in &found {
        println!(
            "{} -> {}",
            s.title,
            s.items
                .iter()
                .take(3)
                .map(|m| m.name.as_str())
                .collect::<Vec<_>>()
                .join(", ")
        );
    }
    let meta = repo.meta("series", "tt0903747").await.unwrap();
    println!("{}: {} videos", meta.name, meta.videos.len());
    let streams = repo.streams("movie", "tt15239678").await;
    println!(
        "{} streams, first: {:?} q={:?} seeders={:?}",
        streams.len(),
        streams.first().map(|s| &s.name),
        streams.first().and_then(|s| s.quality()),
        streams.first().and_then(|s| s.seeders())
    );
    println!("{} subtitles", repo.subtitles("movie", "tt15239678").await.len());
}
