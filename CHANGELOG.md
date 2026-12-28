# Changelog

## 1.35.0
- **Seasons first.** A series opens with the list of its seasons; pick one to see its episodes. After watching, or looking at an episode's copies, you're back in that same season and not in the first. (Windows)
- **"See all" and Discover work as they should.** Movies, series and anime each have their own lists, with only the choices that work there. After picking another genre it goes on loading as you scroll, and when you come back from a title, everything is as you left it. (phone, Windows)
- **New anime.** "New this season" on Home (TV, too), and every season of the last four years to pick from in "See all". On the phone, "See all" now also has "New" for movies and series, by year.
- The Anime tab has its banner and genres right away, without another addon. (phone, Windows)
- Kitsu's "Top Airing" row is off unless you switch it on (Settings → Home rows): it's everything that still runs, so it always began with One Piece and Detective Conan.
- Installing an addon doesn't move the page under your finger any more. (phone, Windows)
- A download that you open in its very last seconds comes in to its end. With a torrent, the last few MB could stay away for as long as the player was open: it stood still at 97%, for example. (phone, Windows)
- "About" is shorter, and problem reports go to GitHub.

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.34.0
- **How long a repair takes.** While a download is checked or repaired, it says how far that is and how long it still takes: in the Downloads list, in the notification, and in the player: under the title while the film plays on, or in the middle while it waits. When nobody is sending at the moment, it says that. (phone, Windows)
- **Check a download yourself.** ⋮ beside a finished download has "Check for damage", for one episode or all of them (or press and hold it; on Windows, right-click). The file is compared with what's being shared, damaged parts are fetched again, and the list says what came of it. You can stop it any time. (phone, Windows)
- Damage that Kinostash finds by itself while you watch an older download now shows as a repair, and waits for Wi-Fi if need be. It used to be forgotten in that case.
- Without internet, a download that came with its checksums (from 1.33.0 on) can be checked all the same. What's damaged is fetched once you're online again.
- A longer repair isn't cut off any more while the app is closed, and Windows doesn't go to sleep in the middle of one.
- When everybody who shares a torrent leaves just as your download is complete, it no longer waits at 100% for minutes.

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.33.0
- **Downloads come out right, or repair themselves.** Some of the people sharing a torrent send wrong data. That ended up in downloads unnoticed: the player stopped in the middle and said the file was damaged. Now every part of a download is compared with the torrent's own checksums, and only what's wrong is fetched again. (phone, Windows)
- **Downloads that are damaged already:** the player leaves out the damaged spot and goes on, and the download is repaired in the background, only the damaged parts. One from an earlier version is also checked once when you watch it, for damage that only shows as broken pictures. It's in the Downloads list, too: "Repair". (phone, Windows)
- **A film that breaks off isn't over.** When the rest of a download couldn't be read, the phone's player went on without a picture, and Windows started the next episode. Now it's repaired first, and goes on by itself; a stream like that is replaced by another copy. The same when a file never gives a picture: Windows stayed at "Opening…" for good. (phone, TV, Windows)
- **Skipping back and forward is instant while you stream.** The next minutes are loaded ahead (three at first, up to ten when you keep watching), and what you've watched stays until you're done, on the device and only while you watch. No loading ring, and short dropouts of the internet aren't noticed any more. On mobile data it's less. (phone, TV; on Windows for links, torrents already did that)
- **The loading ring no longer stays over a running film.** "47 connected · 1.0 MB/s" could stay there although the film had long gone on. (phone, Windows)
- If the phone goes off in the middle of a download, the download goes on from what's really there, instead of having holes in it.
- A pause pressed at just the wrong moment stays a pause. (downloads)

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.32.0
- **Subtitles you can read.** When you watch something in a language you don't speak, a donghua or an anime for example, Play and Download now go by what a copy's name says about its subtitles, and take one with yours. "Throne of Seal" and "Battle Through the Heavens" used to start as Russian releases, although there are English ones. The list of streams says "English subtitles", "Russian subtitles" or "No subtitles" next to a copy, and those you can't read come last. (It goes by the subtitle language in Settings)
- **Nothing to read after all?** If a copy turns out to have no subtitles in your language, and no addon has any, the player offers another copy that does. The film plays on until that one is ready. And subtitles in a file that don't say their language now come on when there's nothing better
- **The right episode.** Some addons mix up the seasons: for season 1, episode 5 of "Stellar Transformation", 15 of 20 streams were episode 5 of other seasons, and Play took one of them. Kinostash now recognises those by their names, puts them at the end of the list and never plays them by itself
- **Tell me when it's there.** No streams yet, because a film isn't out or your addons don't know a show? Play now offers to tell you, and so does the empty list of streams. Kinostash keeps looking and notifies you once it can be watched, with "Watch" and "Download" right there: on the phone twice a day, also while the app is closed, on Windows while it's open. What you're waiting for is listed under Library → Upcoming, on Windows in the calendar
- When a film can only be watched elsewhere (Netflix, for example), the page says so instead of telling you to get another addon

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.31.0
- **More shows have streams.** A show from a TMDB, TVDB or MyAnimeList catalog that has no IMDb number there used to have none at all, because hardly any stream addon goes by other sites' numbers. Kinostash now finds out by itself what it's called at Kitsu or IMDb: "Tales of Demons and Gods", "Spirit Sword Sovereign", "Supreme God Emperor" and others
- **Many more copies of long Chinese shows.** Their later episodes are mostly released with the episodes counted through all the seasons, and now they're looked for like that, too: "Throne of Seal" episode 70 has 11 copies instead of 2
- **Nothing found? It says why, and what you can do.** Some new shows are on neither IMDb nor Kitsu yet, so no addon can be asked for them. One tap looks on YouTube, where Chinese publishers put many episodes themselves, free and with subtitles. On the phone and on Windows you can also add a magnet or video link of your own for exactly this episode
- **Where else you can watch it.** Addons that know what's on Netflix, Prime Video, YouTube and others (WatchHub, for example) are listed at the end of the streams, and a tap opens the app or page. Until now they were left out without a word
- Links to the releases of Chinese groups, which put everything in [brackets], find their show and episode

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.30.0
- **Donghua (Chinese animation) plays.** Most of it, and much anime, is packed in a way many phones can't show (HEVC with ten bits a colour). Kinostash knows now what your device can show and picks a copy that plays. If one turns out not to play, it goes on to another kind by itself, instead of trying the same kind again
- **Phones play what they couldn't before.** Where your phone has no decoder of its own, Kinostash does it itself: ten-bit pictures, and the sound of films that only have Dolby Digital, Dolby Digital Plus, DTS or TrueHD, which many phones played in silence. On Android TV the sound, too
- **Many more copies of donghua and anime.** Shows go by two numbers, IMDb's and Kitsu's, and addons often list copies under only one of them. Now both are asked for, also for subtitles: some episodes that had no copy at all have twenty now. And the Chinese original comes first for Chinese shows, not a Japanese or English dub
- **Play on any TV at home, without an app on it.** Most TVs by Samsung, LG, Sony, Panasonic, Philips and others play films that are handed to them over the home network, and now Kinostash does that, from the phone and from Windows. Choose Play on TV in the player, or next to Play: the film goes on there from the same moment, with subtitles. Your phone or PC becomes the remote (on the phone also on the lock screen, and the volume keys are the TV's), the next episode follows by itself, and where you stopped is remembered. The phone or PC has to stay on and in the same Wi-Fi, as the TV gets the film from it. (This is new, and there are many kinds of TVs: if yours doesn't play along, please report it with its make and model)
- **See where you're going.** Drag along the seek bar, or swipe across the picture, and a small picture shows what the film has there, before you let go. On Windows it's enough to point at the bar
- **Anime subtitles look the way they were made, on phone and TV:** their own fonts and colours, signs where they belong in the picture, karaoke, and everything that moves. (Windows already had this.) Rather have them plain? Subtitles, "Anime subtitles as they were made"
- **More films play on phone and TV.** Files whose subtitles are packed the way older tools did it (many Blu-ray, DVD and anime copies) were refused altogether, or showed gibberish as subtitles
- **Subtitles too early or too late?** On phone and TV you can now shift all of them, also the ones that are part of the film. And after a jump the first lines aren't missing any more
- **Android TV: finding a place is easy now.** One press of ◀ or ▶ still jumps ten seconds at once. Hold it, and you look for a place, with a picture of what's there, and the film goes there once when you let go, instead of loading anew with every press. OK goes there right away, Back stays where you were
- **Android TV: Back works with the first press.** With the player's buttons on screen it seemed to do nothing, and then the arrow keys didn't work either. When a film can't be played, one press leaves it, too
- **Windows:** anime subtitles from an addon keep their look, too, and the delay you set for all subtitles in Settings counts there now. If your graphics card gives no picture for a film, Kinostash plays it without its help
- Copies whose file ends in ".ts", and some theatrical cuts, are no longer taken for cinema recordings and hidden
- Fixed: in rare cases a title's page kept loading although its addon had answered

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.29.0
- **Watch a download before it's finished.** Press Play on something that's still coming in: it plays from what's already there, and the rest is fetched right where you are. Nothing is loaded twice, and when the film is over it has been downloaded, too. Before, it was streamed from scratch while the download waited. (Not for downloads on a memory card, or when films open in another player app)
- **Also without internet:** as far as a download has come, you can watch it on the train. For that, downloads now come in from start to end instead of at four places at once (and are as fast as before). The seek bar shows how far it's there
- **It goes first:** what you're watching doesn't wait in line, for Wi-Fi hours or to be plugged in, and the speed limit for downloads doesn't hold it up. On mobile data only the next few minutes come in. One you had paused is paused again when you close it
- **The next episode comes in while you watch:** once all of the film you're watching is here, your other downloads go on
- Paused downloads show exactly how much of them is there, and ones that had almost finished go on over several connections again

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.28.0
- **Windows: streaming no longer fills your drive.** By itself, the streaming server puts a whole film on drive C: as fast as it comes in, and goes on until not a byte is left. Now a film there isn't plenty of room for plays from memory, one that's playing while something else fills the drive goes over to memory, and what you've watched is cleared away a few minutes later
- **Windows: a big torrent download needs its room once, not twice**, when the drive doesn't have plenty
- **Phone: torrent downloads keep their speed on fast connections.** When more came in than the storage could take, they dropped to a fraction of it, with parts of the file fetched again and again
- **Films and downloads don't get stuck any more when the streaming server does.** If it stops answering, it's started afresh by itself, and they go on from where they were, within about half a minute. Before, a download could stand still for 8 minutes, and a film until you closed it. (Phone, TV and Windows)
- **Less work in the background:** the streaming server no longer starts other programs just to look at the free space
- **Backups made while a film plays** have the place you're at, not an older one

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.27.0
- **Downloads tell you what they're really doing**, on the title's page and in the list of copies (phone and Windows): waiting for Wi‑Fi, needing space, queued, paused or failed. So far, everything that waited said "Downloading 0%". You can pause, resume and retry right there, too
- **Asking for a download again works**: one you had paused carries on from where it was (it used to say "Downloading" and stay paused), one that failed tries another copy, and one whose file you deleted is fetched again
- **Windows: more than one episode of a season pack.** Once you had one of them, the pack was marked as "Downloaded" for all the others, and its download button was off
- **Windows: a paused film no longer keeps the computer busy.** It took a third of a processor core, now a tenth, and next to nothing while minimized. A film that plays on in a minimized window needs less than a third of what it did
- **Smoother scrolling** on phone and Windows: Home's rows are fetched and put together before you get to them, so there are far fewer moments at which the page stands still

**Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.26.0
- **Phone and TV: Kinostash no longer keeps the device busy for minutes, once a week.** To tell anime from other titles it goes through a list of all of them. On Android that kept the processor at full load for two and a half minutes on a fast test computer, and longer on a phone or a TV, with some 500 megabytes of memory in use. And it began again with every start until it had once got to the end. A warm phone, an empty battery, a TV that stutters: this can have been why. Now it takes three seconds, and while you browse Kinostash needs about 90 MB of memory.
- **Windows: it opens in about half the time.** Kinostash gets its start ready in advance, once for each version, in the background. (After you've installed it by hand, the first start still takes as long as before. What it prepares takes about 70 MB on the disk.)
- **The phone app is 25 MB instead of 69,** and so is every update from now on: everything Kinostash doesn't use is left out. It opens a little faster, too.
- **Years of watched episodes don't slow the start down any more.** On a TV every row of Home went through all of them again.
- **Shared web pages, and streams with very long lists of addresses, open sooner** on phones and TVs.
- **Windows: minimized, Kinostash rests.** The banner on Home went on changing its pictures, though nobody could see it.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.25.0
- **Phone, computer and TV now agree about what you've watched and where you are.** Everything around your Stremio account was gone through again, and tried on thousands of made-up weeks with several devices, some of them offline half of the time. What gets better:
  - **Nothing you've watched gets lost,** also when two devices were offline and come back at the same moment, or when you mark episodes on one and watch on on the other.
  - **Everywhere it goes on where you were last.** An older place on another device can't come back any more, not even when that device's clock is wrong.
  - **On a new phone, computer or TV,** "Continue watching" has what you're in the middle of, right after you sign in.
  - **Taken off "Continue watching" on one device,** it's off on the others, too. And opening an episode you've watched once more doesn't make it unwatched.
  - **The next episode is the one after the one you watched last.** A peek at the finale, or watching a show again from the beginning, doesn't confuse it any more.
  - **You see it sooner:** a title's page asks for the latest when you open it, and while a film plays its place is sent every ten minutes, in case the battery runs out.
  - **Stremio's own apps go on at the right place, too.**
- **Smoother with a long history:** while a film was playing, everything you've ever watched was saved again every ten seconds. With thousands of episodes that could make a TV or an older phone stutter. Now only the place in the film is.
- **Enter sends.** Signing in, adding an addon, naming a profile, typing a code: Enter (or ✓ on the phone's and the TV's keyboard) does what the button does, and Tab or "next" goes to the next field.
- **Auto-delete keeps what you downloaded to watch again:** an episode you had watched before you downloaded it was deleted right away. Now it's only deleted once you've watched the download.
- **Files you open on Windows stay your own business:** their names went to your Stremio account with what you had watched. That's over, and what was sent is taken back.
- **TV:** a title you take off the TV's own "Play next" row stays off, in every case.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.24.0
- **Go on watching without opening Kinostash first.** What you left off in, and the next episode of your shows, is now one step away from playing, right where it stopped:
  - **Phone:** hold Kinostash's icon. The last three titles are there with their posters, and your downloads. You can also drag one of them to your home screen.
  - **Windows:** right-click Kinostash in the taskbar (or in the Start menu). If you pin it there, this works while Kinostash is closed, too.
  - **TV:** Kinostash puts what you're watching in the TV's own "Continue watching" or "Play next" row, with a picture and how far you are. (Some TVs only show certain apps in that row.)
- **It's always up to date:** if you watched on since then, here or on another device with the same Stremio account, it plays the episode you're at now.
- **Take something off that row on the TV,** and it stays off until you watch it again.
- **Rather not have your titles there?** Settings → General → "Go on from…" turns it off, and they're gone from those places at once.
- **Windows: Kinostash could freeze when a film or episode ended,** now and then, mostly on a computer that's busy with something else. That can't happen any more.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.23.0
- **Watch parties go on with the next episode.** Near the end of an episode the host gets the "Up next" card, and it counts for everyone: all players open the next one, wait until everybody is ready, and start together. The chat goes on, too. (On Windows, N starts it for everyone right away.)
- **You play a download, and your friends don't have it?** Now they can watch along: their players stream it from where your download came from. Before, they got "Nothing to play". That goes for movie nights as well.
- **Everyone stays together.** Jumping to another place could take everyone back to the old one, a pause could get lost, and one slow connection could stop the film for everyone again and again. That's sorted out, also with connections that break off and phone calls in the middle of it.
- **While everyone waits for someone,** you can still jump or pause, and Play goes on without them. They catch up by themselves.
- **The host's app closed, or their battery is empty?** Within a minute someone else takes over, and the film goes on.
- **Join late** and you start right where the others are. Nobody has to wait while your film loads for the first time.
- **Parties that were left behind** no longer stay in the group for good, and opening the group doesn't start them any more.
- **Groups on a bad connection:** what you share, vote or plan gets there, even if the connection broke off in that moment. Of more than 30 episodes shared at once, only the first 30 arrived before.
- **Your friends can still have an older version:** you watch together all the same. (Only the next episode doesn't start for them by itself.)
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.22.1
- **Windows: big downloads get going at once,** and the disk writes them once. Kinostash fetches a film in four parts at the same time, and Windows filled the space in front of each part with nothing first: for most of the film, written twice. In a test on a real Windows with a film of 1.5 GB, the first 100 MB were there after 1 second instead of 8, and the disk wrote 1.5 GB instead of 2.6.
- **Not enough room is said before a download begins,** not when the disk is full halfway through it. It waits and carries on by itself once there's room.
- **Two that don't both fit:** one gets finished and the other waits, instead of both stopping halfway.
- **Downloads that wait for room, for their memory card or to be moved don't hold up the others** any more.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.22.0
- **Save downloads on your memory card.** With a card in the phone, Settings → Downloads (or the ⋮ menu of the Downloads page) lets you choose it. What you've downloaded already can move along, and stays watchable meanwhile.
- **Phone nearly full?** The Downloads page tells you when the card has a lot more room, with one tap to save there.
- **The card is out:** its downloads stay in the list, unfinished ones wait and go on where they were once it's back, and new ones go to the phone until then.
- **Films over 4 GB:** most cards up to 32 GB can't hold bigger files. Those are saved on the phone instead, if it has the room.
- **Windows, fixed: changing the download folder.** Deleting a download from before the change left its file on your disk, half-finished ones started over, and their saved subtitles weren't found. Now each download stays in reach wherever it is, and can be moved to the new folder.
- **Windows: get that space back.** If files of deleted downloads are still on your disk, Settings → Downloads shows how much they take and lets you delete them.
- **Windows:** a download you delete right after watching it is now really gone from the disk, too. An external drive that's unplugged is treated like a memory card that's out.
- **Watch party:** when the host's film was stuck for a long time and the others had gone on, everyone was pulled back for a moment once it was over. Now the host catches up instead.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.21.0
- **Films start much sooner when the first copy doesn't.** Some torrents claim to have many people sharing them, but nobody answers. Kinostash waited 45 seconds for such a copy before it tried another one. Now the next best copy is tried alongside after eight seconds, and the one that comes in first plays. In tests with a torrent that nobody shares, the film played after about 13 seconds.
- **Links that never answer** are replaced after about 13 seconds, too. A link that does come in, only slowly (on a slow connection, or an anime that begins with many fonts), is kept.
- **A copy you picked from the list yourself, or a link you added, keeps its full wait** (45 seconds for a torrent, 30 for a link): one that only two people share can take a while.
- **No internet when you play a torrent:** Kinostash says so after about eight seconds instead of 45, and carries on by itself once it's back.
- **Changing the quality of a film with its own subtitles gets ready sooner.** The part the film is at was asked for over and over.
- Copies that turn out not to be needed are let go right away, so they don't slow down the one you're watching.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.20.0
- **Mobile data lasts longer.** The first time you play something without Wi-Fi, Kinostash asks how much it may take, and shows what each choice means for that film: as on Wi-Fi, up to 1 GB an hour (mostly 1080p), up to 500 MB an hour (mostly 720p), or as little as possible. From then on Play and the next episode choose a copy that fits. You can change it in Settings → General.
- **Leaving Wi-Fi with a film on:** it goes on in a smaller copy by itself.
- **Windows, on a phone's hotspot** (or any connection that Windows calls metered): the same choice. And a torrent now comes in about five minutes ahead of you instead of the whole film at once, so stopping halfway no longer costs the other half.
- With a limit, nothing of a torrent is passed on to others while you're on mobile data.
- **On the TV:** Settings → On a phone's hotspot.
- **Downloads through a VPN:** with some VPNs "Download on Wi-Fi only" waited for Wi-Fi forever, although you were on it. Fixed.
- **Small downloads are the right film.** The lists sometimes have another film's file of a few MB among the copies. With a size limit for downloads, that one could be picked. Not any more.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.19.0
- **Notifications you can act on (phone).** When a download is done, "Ready to watch" has a **Watch** button that starts it right away. Episodes of one show are told together ("3 episodes: S1E4, S1E5, S1E6") instead of one notification each.
- **New episodes: Watch or Download from the notification.** Watch starts the episode you're up to, even if you're a few behind. Download works for an episode that has only just come out: if nobody has a copy yet, Kinostash keeps looking for a day and a half.
- **Windows tells you too.** When Kinostash is behind other windows or minimised, Windows' own notification says when a download is done and when a new episode of a show in your library is out. A click on it brings you there.
- **No question at the very first start any more (phone).** Android asks whether Kinostash may notify you when there's a reason: your first download, or the first show you add. If you said no before, Settings → Library says so, with a button to allow it.
- An episode that downloaded itself isn't announced a second time as new.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.18.0
- **Films and shows play in the right language.** Many copies are dubs: Russian, Italian, Spanish, Hindi, French. Kinostash took the best shared one, whatever language it was in. Now Play, the next episode, downloads and quality changes take a copy with the original sound, and if a file has several sound tracks, the player starts with the right one. (In 4K this mattered most: the best shared copies of The Matrix, Oppenheimer and The Lord of the Rings are Russian releases.)
- **Prefer dubs? Choose your language** in Settings → General → Sound (on the TV: Settings → Sound). When there's no copy in it, you get the original, and Kinostash tells you.
- **The lists say what language a copy is in**, and those in other languages come last. Pick one of them by hand, and the show's next episodes come in that language too.
- **A stuck download is no longer replaced by a dub.** Kinostash looked for a better shared copy of it, in any language.
- **Copies with their size in GiB** count for your download size limit now.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.17.0
- **Subtitles made for your copy come on by themselves.** A subtitle made for the DVD or for TV is seconds, sometimes minutes, off on a BluRay or streaming copy, and Kinostash used to take the first one in the list. Now it looks for the ones made for the copy you're watching (same release, same kind of source, same cut of the film), compares the timing of a few, and takes the one that agrees best with the others. Tried on 14 films and episodes in 13 languages, one with the right timing came on in 87% of the cases, instead of 42%.
- **Made for exactly your file, if there is one.** With torrents Kinostash used to ask for these too early. Now it asks as soon as the film's first and last pieces are in, and changes over. A subtitle you picked, or moved earlier or later yourself, always stays.
- **The list says what each subtitle was made for**: "English · made for this file", "English · BluRay CtrlHD".
- **Downloads save the well-timed ones**, and downloads you already have get better ones the next time you play them with internet.
- **One subtitle addon that doesn't answer no longer keeps the others' subtitles from you.**
- **TV: "Audio & subtitles" no longer closes the app** in films with two tracks of the same name, such as two English subtitles.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.16.0
- **Links that used to end in "This video couldn't be played" now play.** Some addons give links to sites that only answer when they're told where you come from (certain "headers"). Kinostash tells them now, on the phone, Windows and TV, for whole films and for ones that come in pieces, and in downloads.
- **Subtitles that come with a stream** are in the list, at the top, and come on by themselves when they're in your language. Downloads save them, too.
- **Subtitles in French, German, Dutch, Persian and Chinese come on by themselves.** OpenSubtitles writes these languages with other codes than Kinostash expected, so it didn't recognise them as yours, and didn't save them with downloads. The same goes for Greek, Czech, Romanian and others, and Brazilian Portuguese now counts as Portuguese.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.15.0
- **The next episode comes from the same release.** Kinostash remembers which season pack or which group's release you're watching a show in, and takes the next episode from it: the same picture, the same audio and subtitles. From a season pack it also starts sooner, because the people who share it are connected already.
  - It only does that when the copy is in the quality you want and well shared; otherwise you get the best copy, as before.
  - If you pick a copy yourself from the list, the show goes on in that one, whatever its quality, until you choose another quality in Settings. The lists mark it "★ Same release".
- **Downloading a season** takes it from one release too, where that has all the episodes.
- **Up next starts sooner**: a minute before the end, Kinostash already looks for the people who share the next episode (on Wi-Fi).
- **File sizes** now show for addons that give them separately, like AniScraper.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.14.0
- **Change the quality without a break in the film.** When you pick another quality or copy, the film now plays on while the new one gets ready in the background, and then changes over by itself, in well under a second on Windows. Until now you looked at a loading screen for as long as the new torrent needed.
  - A small note says "4K is getting ready", with "Change now" if you don't want to wait, and ✕ to stay with what you have.
  - If the other copy doesn't come in fast enough to play without stopping, or nobody who has it answers, nothing changes: the film stays as it is, and Kinostash says so.
  - If the copy you changed to gets stuck later on, Kinostash goes back to the one that played well.
- **Windows: carrying on in the middle of a film starts sooner.** For every torrent that doesn't start at 0:00, the player used to wait for parts of the file nobody needs.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.13.0
- **Slow addons get more time, and you don't have to wait for them.** When an addon doesn't answer, Kinostash asks it again by itself while you look at the list, and its streams join the list as soon as they come in. On the phone, Windows and TV, in the player's "Quality and source" too.
  - "Try again" asks only the addons that are missing, instead of all of them from the start.
- **Play doesn't give up so quickly.** When no other addon has the film, the one that didn't answer is asked once more before it says "No streams found". The same goes for downloads.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.12.0
- **Change the quality while you watch.** The player's button now says which quality is on, and opens a choice of every quality there is: 4K, 1080p, 720p and so on, each with its size and how quickly it should start. One tap changes to the best shared copy in that quality, and the film goes on from the same moment. All copies are still listed below.
  - On the phone it's the button with the two arrows at the top, on Windows the same button or the **Q** key, on the TV "Quality · 1080p" next to "Audio & subtitles".
  - The next episodes come in the quality you changed to, and so does the replacement when a copy gets stuck. It counts for that show until you close Kinostash; your setting stays as it is.
- **Fixed: changing the copy in the player wasn't remembered.** "Continue watching" went back to the copy you had left. Now it carries on with the one you changed to.
- **Windows, if you're on 1.10.2 or older: please install this version by hand once** (download the .msi below and open it). The updater in those versions can fail while it replaces its own files; from 1.11.0 on it works by itself.

## 1.11.0
- **Windows: please install this version by hand once.** Updating from 1.10.2 or earlier can stop with "The last attempt to update didn't finish". Download the .msi from github.com/969Furqan/kinostash/releases/latest and open it. From then on updates install by themselves again, also when your Windows user name has letters like ë or 水, and they stay in the folder you chose.
- **Open magnet links and links to videos** on the phone, Windows and TV. Paste one into search, tap it or share it to Kinostash on the phone, or click it in your browser on Windows. Kinostash works out which film or episode it is and opens its page with your copy at the top. One that no catalog knows gets a page of its own, with its files as episodes.
- **Windows, opening and closing**:
  - Starting Kinostash while it's already open brings it to the front. It used to open a second one, and the two got in each other's way.
  - "Open with" works for video files with any letters in their name.
  - The window closes at once when you close it.
  - "Open in another app" works with every link, and only shows when another program can open it.
- **Where you stopped reaches your other devices** even when you close the app right after leaving a film.
- **Search**: "Rocky 2" finds "Rocky II", and the other way round.
- **Streams**: copies that an addon hands out as magnet links play now.
- **Home on the TV**: the name of a row is no longer cut off at the top when animations are turned off.

## 1.10.2
- **Phone and TV: copies that come in pieces (.m3u8 links) play now.** Opening one used to close the app. Jumping and carrying on where you stopped work as with any other copy.
- **Live channels** say "Live" instead of showing a time bar that meant nothing. They go on with what's on now after a long pause, and don't end up in Continue watching.
- **Torrents play while Stremio is open or asleep on the same phone, TV or computer.** Kinostash said "The streaming engine didn't start", or used Stremio's own engine and changed its settings. Now each keeps to its own.
- **Home on the TV**:
  - The name of the row you're in stays in sight. It used to slide away as soon as you went down.
  - Rows with nothing in them no longer leave a gap, and the next rows are fetched ahead.
  - An addon that's slow or asleep doesn't hold up the rows below its own. Its row takes its place once it's there.
- **Home everywhere**: Up next, Because you watched and Unwatched in your library appear as soon as there's something for them. After being empty they could take ten minutes. Refreshing while rows still load no longer hides them.
- **Downloads** pass over copies that can only be streamed. If you pick one yourself, it says so.
- **"Resumed at … Start over"**: on the phone it stays until the film has been on for ten seconds; with a slow copy it was gone before the film began. On Windows it goes away by itself now.
- **Windows**: after you've paused with the space bar or the mouse, the keyboard's play key is free for other apps right away.

## 1.10.1
- **Windows: Kinostash no longer closes just as a film opens.** Now and then its window went away with a short "Error", while the film played on unseen until you ended it in the Task Manager. If anything ever goes wrong like that again, the film stops, your place is kept, and Kinostash offers to start again.
- **Windows: nothing covers a film by itself.** The question about a new version and "What's new" wait until you've closed the film.

## 1.10.0
- **When the internet drops out**: the film stays where it is, says "No internet", and carries on from the same moment once you're back online. Before, it tried one copy after another and gave up. A broken connection is picked up again with "Switch copies automatically" off, too.
- **Calls, headphones and other apps (phone and TV)**:
  - The film waits while the phone rings, during a call, for an alarm or the assistant, and goes on by itself afterwards. On a call with a friend you're watching with? Press play and it plays along, without touching the call.
  - Music or a video started in another app pauses the film, and so does unplugging your headphones.
  - The buttons on headphones, a watch, a car or the TV's remote work: play, pause, back, and next, which skips the intro or credits, or goes to the next episode when it's offered.
- **Coming back to a film (phone and TV)**:
  - Leaving a film with the Home button and opening Kinostash again brings you back to it. Tapping the app's icon used to close it.
  - If Android closed Kinostash meanwhile, the film is still there at the same moment. Before, it was gone.
  - Dark mode, another text size, or connecting a keyboard or gamepad no longer starts the film over.
  - Leaving while a film still loads no longer lets it start talking in the background.
- **Pause means pause**: you can pause while a film loads, and it stays paused when its copy is reconnected or replaced. Picking another copy yourself plays it. On the phone and TV the screen may go off five minutes after pausing, and right away after the sleep timer.
- **Your player settings stay**: whether the picture fits, fills or stretches is remembered per show, and the brightness you set (phone) stays for the next episode.
- **Phone**: with the screen locked, Back shows "Tap to unlock" instead of closing the film, and pulling down the notifications no longer changes the brightness or volume.
- **Windows**:
  - The volume you set is kept. It went back to 100% with every film and episode.
  - Play, pause, next and stop keys on the keyboard or a headset work, with another window in front as well.
  - Double-clicking for full screen no longer pauses the film.
  - Your place is safe: a copy that hangs while it opens no longer sets it back to the start, and another copy carries on where the first one stopped.
  - A connection that breaks for good no longer counts as the end of the film, which closed it or went on to the next episode. A file that itself ends halfway makes room for another copy, or says so.
- **Downloads**:
  - They make way only while you really watch: they go on when you leave a film open in another app or pause it for more than a minute, and no longer compete with the next episode when it starts by itself.
  - Phone: when Android stops Kinostash halfway through a download, it goes on by itself within seconds. Before, it could take 20 minutes.
- **Notifications (phone)**: tapping "New episode" opens the show. It could open Downloads instead.
- **Emulators and Chromebooks**: torrents play there now. The streaming server couldn't start.
- **Watch parties**:
  - When the host's film stops to load, everyone waits for it, for up to half a minute, instead of being pulled back every 20 seconds.
  - If you go to another app, the others can carry on without you, and you join them where they are when you're back. Your film no longer plays along in the background.
- **Search**:
  - Coming back from a title finds the results where you left them, also when an addon was still answering or you'd added the title to your library.
  - "Top result" no longer shows a forgotten title because its details were slow to load: "Past Lives" brought up an unknown series from 2003 instead of the film.

## 1.9.1
- **Links and messages**:
  - Two kinds of links could close the app: Wikipedia's front page, and pages whose name is nothing but a dash. An endlessly long shared text could freeze it. All three are fixed.
  - A title that's found is opened even when another addon is slow, hangs or fails. Only an answer that's certain is remembered, so a bad moment doesn't stick.
  - Anime links (MyAnimeList, AniList, Kitsu, AniDB) open the right title without an anime addon too, and a link to an anime's episode opens that episode.
  - A link that says "series" no longer ends up at a film with the same name, or the other way round.
  - A page that's too busy right now says so, with "Try again", instead of "no title found".
  - Phone and TV: a link typed by hand is left alone while you type. What it's for is shown below, and "Search for it" or the keyboard's Search key takes you there.
  - Windows: Ctrl+V only opens something when all you copied is a link. Copied text that merely contains one stays where it is.
- **Addons**:
  - Phone: a link that adds an addon asks first, and shows what the addon is, where it's from and what it does. Any web page could add one before.
  - Without a connection on the first start, Home showed a loading circle forever (on the TV, nothing at all). It now says what's missing, and the first addons come by themselves once you're online. "Try again" is there too.
  - Closing the app during its first start no longer leaves out the addons that weren't in yet.
  - "Install default addons" in Settings does what it says after you've removed them all. It did nothing.
  - An addon that's added again with other settings keeps its place in the order. That includes Torrentio when you switch a debrid account on or off.
- **Downloads (phone)**: a download that started just as the app was letting go of its notification could make Kinostash close, and one could stand still for up to 20 minutes after Android's daily download time was used up. Both are fixed.

## 1.9.0
- **Open a movie or series from a link**:
  - Phone: share a link or message with Kinostash and its title opens. It knows IMDb, Letterboxd, TMDB, Trakt, JustWatch, Rotten Tomatoes, Netflix, Prime Video, Disney+, Apple TV, YouTube trailers, Wikipedia, MyAnimeList, AniList and many more, reviews in the news, and what friends share from Kinostash.
  - Phone: select a name in another app and choose "Find in Kinostash".
  - Phone, Windows and TV: paste such a link, or an IMDb number, into search. On Windows, Ctrl+V opens a copied link from anywhere in the app.
  - When a link only says what the title is called, Kinostash searches for that name. When it leads nowhere, it says why.
  - Phone: Stremio's own links open their movie, series or episode too, not just addons.
- **Search**:
  - Names are recognised without their apostrophe ("oceans eleven"), with "and" for "&" ("deadpool and wolverine") and with the year after them ("dune 2021"), in your library too.
  - Phone: tapping a search in the Library's history runs that search. It could show the one from before instead.
- **Phone**: turning the phone after opening Kinostash from a notification no longer jumps back to Downloads or the Library.

## 1.8.0
- **New episodes download by themselves**:
  - For one show: open it, tap the download button and choose "New episodes automatically". Each new episode downloads in your quality once it's out, and the one you're at is kept ready too.
  - Smart downloads (Settings → Downloads) now keep up with a weekly show: an episode that isn't out yet downloads when it is. Episodes you watched on another device count, and one you deleted isn't fetched again.
  - Soon after an episode is out there are often only poor copies: for half a day it waits for one in your quality. With no copy at all yet, it tries again by itself.
  - Settings → Downloads lists these shows, what's next for each, and a switch to stop one.
  - On the phone this works with Kinostash closed too. On Windows it has to be open.
- **Downloads go on in the background (phone)**:
  - With Kinostash closed, or after the phone restarts, unfinished downloads carry on a bit at a time: once there's Wi-Fi, or the phone is plugged in, or your download hours begin, whichever you asked for. Before, they waited until you opened the app.
  - When Android ends the app's download time for the day (it allows about six hours since Android 15), they go on that way too.
  - While nothing can download, the "Downloads" notification goes away after ten minutes instead of staying.
- **Downloads**:
  - A finished file that can't be saved right away (on Windows a virus scanner may have it open) is no longer downloaded all over again.
  - Resume, Start now and Retry start straight away, without waiting out the pause after a failed try.
  - Making way for something you're watching, download hours or unplugging the charger no longer counts as a failed try.
- **New episode notifications (phone)**: an episode that's listed days late is announced after all, and one you've already watched isn't.

## 1.7.13
- **Play and copies**:
  - Play no longer waits for every addon. With a good copy in the quality you asked for, one that's slow or down holds the film up for 3 seconds at most, counted from when you opened the title, so mostly not at all (it could take 30). Carrying on with a video still waits a little longer for the copy you were watching.
  - A copy that fails is replaced with one that's already there, instead of first waiting for a slow addon.
  - "Change source" in the player lists copies as each addon answers and says who didn't, instead of waiting for the slowest one first.
  - Lists of copies stay at the top as better ones come in, and "Try again" keeps the ones already there.
  - When nothing can play or download, the message says which addon didn't answer, or that you're offline. An addon that simply doesn't have the title no longer counts as not answering.
- **Search and details**:
  - Two films or shows with the same name are both shown (a second "Alone" or "One Piece" could be missing), and the top result is the one more people watch.
  - When an addon doesn't answer, search says so and offers to try again. It carries on by itself once you're back online.
  - Recent searches keep what you looked for, without the half-typed words. Back clears the search before it leaves the page (phone).
  - Coming back from a title finds the results where you left them.
  - A title's page picks up new episodes after half an hour, also while the app stays open, and shows what it had when an addon is down.
- **Subtitles**:
  - Phone and TV: choosing an addon's subtitles no longer reloads the video.
  - Subtitles in older encodings, gzipped or oddly made ones now read right; one that can't be read is passed over for the next.
  - Your subtitles and audio language stay when you switch to another copy, and "off" stays off on Windows.
- **Your data**: a file damaged by a crash or a full disk no longer empties your library, history, addons, ratings, groups or downloads; the last good copy is used instead.
- **TV**:
  - Copies: the remote stays in the list, starts on the best copy even when that comes in late, and goes back to where you opened the list from.
  - Search goes straight to the first result, keeps the old results while you type, and has the top result and your own titles first.
  - The arrows and OK work in text boxes with every remote, also ones over HDMI.
  - Opening a slow title can't open it twice any more, and it can be tried again when it doesn't load. Settings keep your place when you change one.

## 1.7.12
- **Up next, sleep timer and offline downloads (QA review)**:
  - Up next: pausing during the countdown now holds it; the next episode no longer starts while you're paused.
  - Up next: choosing "Stop after this episode" while the countdown shows puts the card away instead of playing on.
  - Up next: if the episode ends while the next one is still opening, the player no longer closes under it.
  - Sleep timer: a timer that ran out after you closed the player no longer pauses the next thing you play.
  - Offline subtitles: UTF-16 subtitle files (common for older ones) are now saved too; better-timed ones found when a download finishes replace the earlier ones cleanly instead of being listed alongside them; a deleted download's folder no longer reappears.
  - Auto-delete: two clean-ups at the same moment no longer delete the same downloads twice.
  - Smart downloads: episodes with no release date yet are no longer tried.

## 1.7.11
- **TV app, watch parties and progress (QA review)**:
  - TV: "Other copies" could crash when one torrent held the episode more than once (season packs); fixed on the title page and in the player.
  - TV: switching seasons now starts that season's episodes at episode 1, instead of keeping the old scroll position.
  - TV: "Other copies" is hidden for a series with nothing out yet (it looked up the series instead of an episode).
  - TV: the on-screen ±10 s buttons no longer teach Skip intro a wrong intro; the player title no longer shows blank for Play on TV.
  - Movie nights: someone whose video is still being found no longer counts as ready, so the countdown waits for them (it still starts after 45 s at most).
  - Short videos (extras, shorts under ~12 minutes) are no longer marked watched the moment they start; their last quarter counts as the end.

## 1.7.10
- **Addons and streams (QA review)**:
  - Addons that compress their replies (most self-hosted ones): an empty "no streams yet" answer was kept for 10 minutes; now it's asked again, so streams show up as soon as the addon has them.
  - Films whose title is a junk tag word ("Cam" (2018), "Sample") no longer have every stream hidden by the junk filter.
  - Preferred quality: a torrent whose addon doesn't show a seeder count is no longer treated as barely shared and passed over.
  - One malformed item in an addon's reply no longer loses all of that addon's streams, catalogs or the addon itself; older manifests listing extras as plain names work.
  - An addon could stay skipped ("Not responding") for good after its test call was cancelled; it's now tested again.
  - If the first launch's default addons didn't all install (network dropped), the missing ones are installed on the next launch.
  - Reinstalling an addon fetches its manifest fresh, so new catalogs or settings show up; it also works while the addon is in a cool-down.
  - Adding, removing and reordering addons at the same moment can no longer undo each other; one damaged entry in the addon list no longer resets it to the defaults.
- **Backup, calendar and profiles (QA review)**:
  - Restoring a backup is all or nothing: a damaged backup or a full disk changes nothing and says so, instead of crashing or leaving half the data restored.
  - Release calendar: refreshes from Home, Library and Settings at once no longer clash; a series removed during a refresh disappears from it.
  - Calendar export (.ics): show names with emoji no longer come out garbled.
  - Library CSV export: titles that start like a spreadsheet formula are written so they can't run as one.
  - Removing a profile can only ever delete that profile's own data.

## 1.7.9
- **Player and groups robustness (QA review)**:
  - Desktop: Skip intro is no longer offered while a resumed episode is still seeking to where you left off.
  - Desktop: closing the player while VLC was still starting could crash or leave the engine running; it is now released exactly once.
  - Desktop: closing the player while a torrent was still being found no longer starts playback in the background.
  - Desktop: the external player (mpv/VLC) now starts where you left off, same as the built-in one.
  - A "Play on TV" handover only applies to the next video started within two minutes, so an old one can't make a later video jump.
  - Retrying a stream no longer lists the same saved subtitles twice.
  - Groups: one damaged entry in the groups file no longer loses every group (a copy is kept), and two changes at the same moment can't overwrite each other.

## 1.7.8
- **Stremio sync can't damage your account (QA review of sync)**:
  - A network blip while sending a watched mark could replace a title in your Stremio library with an empty "removed" entry, losing it there. Now nothing is written unless Stremio actually answered.
  - Library removals made on a shaky connection no longer get dropped (the title used to come back on the next sync).
  - One change Stremio won't take no longer stops all syncing: it waits, and everything else still syncs both ways.
  - Unmarking a movie in Stremio now reaches Kinostash; movies you'd watched only here are sent on the first sync instead of possibly being unmarked later.
  - Watched episodes that couldn't be brought in (the meta addon was down) are tried again next sync instead of being skipped for good.
  - Adding or removing a title during a sync can no longer be undone by that sync.
  - Signing in to another Stremio account (or signing out on the TV) starts fresh: nothing pending from the old account is sent to the new one.
- The subtitle delay says so when the chosen addon subtitle's format can't be re-timed, instead of claiming it moved.

## 1.7.7
- **Downloads hold on to their progress (QA review of the download engine)**:
  - A large download fetched over several connections no longer starts over from zero after one brief server error (busy, rate-limited), or after a resume whose first check timed out. It retries and keeps what it has; only a host that keeps refusing parts on two separate tries is switched to a single connection.
  - Saved progress of a split download can no longer come out inconsistent (which made a resume start over).
  - Pausing and quickly resuming can no longer start two transfers writing the same file.
  - A download that keeps failing now gives up and gets swapped for another copy, instead of retrying forever.
  - A download waiting before its next retry no longer holds up the whole queue; the next one starts meanwhile.
  - "Start now" works for downloads waiting for download hours or charging.
  - Deleting a running download stops it first, so its partial file is really removed (on Windows it could stay behind).
  - Windows: a download added just as the queue went idle no longer sits there unstarted; two download loops can no longer run at once; the streaming server's speed limits are restored properly after downloads; where you stopped in a downloaded video is saved when the player closes.
  - One damaged entry in the downloads list no longer wipes the whole list; an unreadable list is kept aside.

## 1.7.6
- **QA fixes from an in-depth review**:
  - TV sign-in: a new code shown soon after an earlier one could be expired or cut off by the earlier one's timers ("No TV is showing that code"). Fixed.
  - TV sign-in: pressing Back on the TV while it said "Signing in from…" left the phone reporting a failure though the TV was signed in. Fixed.
  - TV sign-in: the code can no longer be worked out from what the relay sees.
  - TV sign-in: an abandoned attempt no longer leaves the sealed sign-in on the relay.
  - Profiles: a downloaded episode now resumes from your own progress, not from wherever the last person on the device stopped.
  - Profiles: one person signing in to Stremio now adds their addons instead of replacing everyone's, and a debrid service stays connected after any Stremio sign-in.
  - Play on TV for what the TV is already playing now starts from the phone's moment, not the TV's old one.
  - Anime with Kitsu or MyAnimeList ids shows as started in the library once you've watched an episode.
  - Addon subtitles in UTF-16, or in a form the new delay can't read, show again; the player handles them itself.
  - The Library header no longer keeps Surprise me after the library empties.
  - Play on TV reconnects by itself after the relay restarts (tested).

## 1.7.5
- **Fixed: your library or history could be wiped if the app was killed while saving**: saves wrote straight over the file, so if Android closed Kinostash mid-save (low memory, swiping it away), the file was left cut short, read back as empty, and the next save made the loss permanent. Every store (library, categories, watch history, ratings, searches, addons, groups, the release calendar, downloaded subtitles) now writes a complete new copy and swaps it in, so a save either happens completely or not at all (phone, Windows and TV).
- Big libraries (thousands of titles and episodes) work out watched states several times faster.

## 1.7.4
- **Fixed: subtitle delay on phone and TV**: the delay buttons (and the default delay in Settings › Subtitles) now move addon subtitles straight away, with no reload of the video. Before, each change rewrote the subtitle file and reloaded the whole stream, which on a torrent could stall and didn't always come back on the same subtitle. WebVTT subtitles without hours in their times were never moved at all.
  - Each press says how far the subtitles have moved ("Subtitles 0.50 s later").
  - If the chosen subtitle is part of the video file, which can't be re-timed, the player says so instead of doing nothing.
  - The TV player's Audio & subtitles panel now has Earlier / Later / Reset too.

## 1.7.3
- **Tidier Library header**:
  - Windows: the Library / History tabs sit on the left with Find, Surprise me and Select on the right. Below, the filters (type, category, watched) sit on the left with Sort on the right. Every pill, menu and search box is the same height and style, and each side wraps by itself in a narrow window instead of mixing together.
  - Phone: Find, Surprise me and Select are icons beside the Library title, so they no longer run off the screen. The row below is just sort and filters.

## 1.7.2
- **Fixed: Skip intro when carrying on mid-episode**: picking an episode back up from where you stopped no longer shows "Skip intro" (or skips it by itself, with an Undo that would take you back to the start) while it loads. Before the video loaded, the player reported 0:00 and the button went by that. It now only appears once the video is playing, and only when you're actually in the intro (phone, Windows and TV).

## 1.7.1
- **Windows: Resume and Watch play straight away**: on a series page, "Resume S1E1" / "Watch S1E2" now starts playing (your downloaded copy, the copy you were watching, or the best pick) instead of only opening the list of copies. The list still opens on the right if you want another one.
- **Resume uses the copy you were watching**: carrying on with an episode or film now picks the same copy you played last time, when it's still offered, so you land back at the right moment in the same file (phone, Windows and TV).

## 1.7.0
- **Sign in your TV with your phone**: on the TV, Settings › Sign in with your phone shows a code. Type it on your phone or computer (Settings › Profiles & Stremio account › Your TV) and the TV gets your Stremio account, or your addons if you don't use one, plus your debrid service. No email or password with the remote. The code works for 10 minutes and only opens a short-lived, end-to-end encrypted room on the relay, which never sees your sign-in.
- **Play on TV**: once linked, a "Play on <your TV>" button sits under Play on the stream list (phone and Windows), and the player has a cast button that moves what you're watching to the TV from the same moment. The TV and phone don't need to be on the same Wi-Fi; Kinostash has to be open on the TV. A downloaded file is played from the TV's own best copy.
- **Phone as a remote**: while the TV plays, the phone (or PC) shows what's on with play/pause, ±10 s, a seek bar, next episode and stop. Open it any time from Settings › Your TV › Remote.

## 1.6.0
- **Profiles**: everyone who uses a phone, PC or TV gets their own Continue watching, progress and history, watched marks, library (My List), ratings, searches, per-show audio/subtitle choices and Stremio account. Addons, settings and downloads stay shared. Add people in Settings › Profiles & Stremio account (on TV: Settings › Profiles). With more than one person, Kinostash asks "Who's watching?" when it opens (this can be turned off). Switching restarts Kinostash so everything loads that person's things. On TV, your badge at the top of the side menu switches person.
  - Nothing moves for one-person devices: the first profile keeps your existing data.
  - Auto-delete of watched downloads now keeps a download someone else on the device is partway through.

## 1.5.0
- **Debrid account in Settings**: have Real-Debrid, AllDebrid, Premiumize or TorBox? Settings › Addons › Debrid service: pick it, paste its API key, done. Kinostash checks the key with the service (and shows your premium status), then sets Torrentio up with it, keeping your other Torrentio options. Copies the service already has start instantly at full speed with no peers needed, and "Play best" prefers them. TorrentsDB keeps offering ordinary torrents for anything the service doesn't have yet. Disconnect puts Torrentio back as it was (phone, Windows and TV).

## 1.4.0
- **Kinostash for Android TV**: a new, lightweight TV app (about 23 MB, against 71 MB for the phone app) driven entirely by the remote, laid out like Crunchyroll's TV app:
  - A side menu (Search, Home, My List, Settings) that opens as you move into it.
  - Home has a large header for the title in focus (backdrop, logo, facts, summary) with Play, My List and Details, and rows of cards underneath. Continue watching carries on where you stopped.
  - Title pages have one button that does the obvious thing (Play, Start watching S1 E1, Resume S2 E4 · 12m left), seasons and episode cards with progress, and "Other copies" to pick the stream yourself.
  - The player: OK pauses, ◀ ▶ jump 10 s (faster when held), Skip intro and Up next take OK straight away, and panels for audio, subtitles and other copies. Stalled copies are switched like on the phone.
  - Search with the TV's keyboard or voice, My List (watchlist and history), and Settings (Stremio sign-in, quality, subtitles, addons, updates).
  - It has your library, Stremio sync, addons and the phone's player engine, but no downloads.
  - Install `kinostash-tv-<version>-arm32.apk` (most TVs and sticks) or `-arm64.apk`. It updates itself.

## 1.3.1
- **Fixed: streams that appear a minute later**: when an addon answered "nothing yet" (some look streams up in the background and have them a minute later), that empty answer was kept for 10 minutes, so the streams never showed. Empty answers are no longer kept (phone and Windows).
- **Fixed: one broken catalog no longer hides an addon**: an addon that answered with an error for one catalog or title was marked "Not responding" after three tries and skipped everywhere, its streams included. Now only an addon that doesn't answer at all, or whose host says it's overloaded, is skipped for a while.

## 1.3.0
- **Playback recovers from more stalls**: besides a copy that fails or won't start, the player now also moves on from one that keeps stopping to buffer (to a lighter copy, or a direct link of the same quality), from a torrent stuck mid-film (to a better-shared copy, or any other if there isn't one) and from a direct link that stops sending data. It reconnects first where that helps, continues from the same moment, never goes back to a copy it already tried and makes at most 3 switches per video. Time spent paused never counts as a stall (phone and Windows).
- **Addons that are slow or down no longer hold things up**: a dropped connection is tried again, an addon that keeps failing is skipped for a while (Settings › Addons says which, and "Check now" really asks it), and what it showed last time stays on screen instead of an empty row. Stream lists say when an addon didn't answer, with Try again (phone and Windows).
- **Quality reads the same everywhere**: the player's source list and messages say "4K" and "1080p" like the rest of the app instead of "2160P". Release names written with underscores (Movie_2160p_HDR), UHD and FHD are recognised, and "1080p UHD BluRay" counts as 1080p.

## 1.2.0
- **Subtitles timed for your exact copy**: Kinostash now tells subtitle addons which file you're playing (its OpenSubtitles hash, size and name, like Stremio does), and subtitles made for that exact release come first, so the one picked automatically is far more likely to be in sync. Only 128 KB of a stream is read to work this out, not the video (phone and Windows).
- **Downloads get matching subtitles**: when a download finishes, its saved subtitles are replaced with ones timed for the downloaded file, if there are any.

## 1.1.2
- **1440p is a quality now**: pick it as your preferred quality (Settings), and streams marked 1440p, 2K or QHD are recognised, labelled and sorted between 4K and 1080p instead of being treated as "unknown quality" (phone and Windows).
- **Player menus on a landscape phone**: the sleep timer, speed and subtitle lists scroll instead of squeezing their last rows, which showed options with no label ("End of this episode" was the blank one).

## 1.1.1
- **Windows: updates install without a command window.** Installing an update no longer opens a cmd window while it works; it installs completely out of sight and Kinostash reopens when it's done. (This applies to updates installed from this version on, so the update to 1.1.1 itself may still show it one last time.)

## 1.1.0
- **Works properly offline**: without internet, a bar says you're offline and takes you to your downloads, which still play. If you open Kinostash with no connection, it starts on Downloads instead of an empty Home. When the internet comes back, Home reloads, episode dates refresh, Stremio syncs and waiting downloads continue, all by themselves (phone and Windows).
- Windows now notices "connected to Wi‑Fi but no internet" too, instead of only checking whether a network adapter is on.

## 1.0.0
**Kinostash 1.0: built to keep playing, keep downloading and keep in sync.** Everything below is on both phone and Windows.

**Playback that recovers by itself**
- If a copy fails or doesn't start in time, the player switches to the next best copy and continues from the same moment (same quality first, up to 3 copies, never one it already tried). A short note says which copy it switched to.
- A connection that drops mid-film is reconnected first. A torrent that stays stuck after a better copy was suggested switches to that copy after 30 seconds.
- You can turn this off in Settings › Player › "Switch copies automatically".

**Downloads you can leave alone**
- When a download keeps failing or its link is dead, it switches to another copy of the same episode or movie and keeps its place in line.
- Finished files are checked before they're kept. An error page or a few kilobytes of nothing is never saved as your film.
- Dead links (404 and similar) are given up on quickly instead of retried 8 times. Time offline no longer counts as failed attempts; downloads wait and carry on when the internet is back.
- Phone: when Android's daily limit for background downloads runs out, downloads wait instead of pausing, and continue the next time you open Kinostash. After a restart, a notification takes you straight back to unfinished downloads.

**Stremio sync you can trust**
- Changes made while offline (library adds and removals, watched marks, resume points) are kept and sent once you're back online. A title you removed no longer comes back.
- Syncs when Kinostash opens, when you come back to it, and every 10 minutes, fetching only the titles that changed.
- Settings › Account shows when it last synced and anything waiting to be sent. "Sync now" runs a full sync.

**Also**
- Windows: Settings now includes the Library & backup page (backup and restore, list import and export), which was missing before.

## 0.21.139
- **Find in your library**: once your Library has a few titles, tap "Find" (phone) or type in the box (Windows) to narrow it down by name. Accents and punctuation don't matter ("amelie" finds Amélie), and it works together with your type, category and watched filters.

## 0.21.138
- **Rate what you watch**: every title page has five stars (tap a star, tap again for a half star, again to clear). Sort your Library by "Your rating", see your stars under each poster, and your ratings travel with backups and list exports. Importing an IMDb ratings export brings your IMDb ratings in too (phone and Windows).

## 0.21.137
- **Select several titles in your Library**: tap "Select" on the Library (phone and Windows), pick titles, then mark them all watched, add them to a category, or remove them in one go, with a single Undo.

## 0.21.136
- **Export your library as a list**: Settings → Library → Import or export a list → "Export my library…" saves your movies and series as a CSV in IMDb's list format, which Trakt and other sites can import (and Kinostash can read back) (phone and Windows).

## 0.21.135
- **Largest file to download** (Settings → Downloads): set a size limit (2, 5, 10 or 20 GB) and one-tap downloads (the Download button, whole seasons, Smart downloads, movie nights) pick the best copy under it instead of, say, a 60 GB 4K REMUX. If nothing fits, the smallest copy is used. Choosing a stream yourself still lets you take any size (phone and Windows).

## 0.21.134
- **Start now**: a download waiting for your download hours or for a charger has a "Start now" button that lets just that one go (and moves it to the front), without changing your settings. Title cards with several waiting episodes get one "Start now" for all of them (phone and Windows).

## 0.21.133
- **Import a list into your library**: Settings → Library → Import a list takes an IMDb list or watchlist export (on IMDb: your list → ⋯ → Export), a Trakt CSV, or any CSV/text file with IMDb links. You see how many movies and series it found and how many you already have, then add them in one tap. Episodes and other non-titles are left out, and new series show up in Upcoming (phone and Windows).

## 0.21.132
- **Upcoming episodes in your calendar**: Library → Upcoming (phone) and Calendar (Windows) have an "Add to your calendar" button that saves every announced episode of the shows you follow as one .ics file for Google Calendar, Outlook or Apple Calendar. Exporting again later updates the same events instead of duplicating them. On Windows the file opens straight in your calendar app.
- Windows: the save dialog no longer calls every file a "backup" or forces a .json ending.

## 0.21.131
- **Download hours**: Settings → Downloads → "Only during set hours" lets downloads run only in a time window you choose (say 01:00–07:00 for off-peak or unmetered night data; windows past midnight work too). Outside it, downloads show "Scheduled" and start by themselves when the hours begin; the phone's notification says when (phone and Windows).
- The Downloads summary now says "3 waiting" rather than "3 downloading" while nothing is actually transferring yet.

## 0.21.130
- New **Bolder text** option (Settings → General → Appearance): ordinary text a step heavier, easier to read on small or dim screens (phone and Windows).

## 0.21.129
- Smoother Continue watching: removing a title from the row slides the others over to fill the gap instead of jumping (phone and Windows; with Reduce motion on they simply move).

## 0.21.128
- Windows: a poster whose title is too long for its line ("The Shawshank …") shows the full title in a tooltip when you rest the mouse on it.

## 0.21.127
- Clearer poster badges: the "watched" tick and "downloaded" mark on posters are now a little bigger and filled with your accent colour, so they stand out on dark and bright artwork alike (phone and Windows).

## 0.21.126
- First run: the Welcome screen now starts with **Pick a look**, the six theme presets, so a new install can be Ocean, Cosy, Neon and so on from the first minute. The screen recolours as you tap (phone and Windows).

## 0.21.125
- Reduce motion, finished: lists (Library, Downloads, streams, episodes, catalog grids) no longer glide items around when they reorder, and on the phone the featured banner on Home stays on a title until you swipe instead of sliding by itself.

## 0.21.124
- Retry all: when two or more downloads have failed, a bar at the top of Downloads says so with one **Retry all** button, instead of retrying each title by hand (phone and Windows).

## 0.21.123
- Update safety: every release is now checked before it's published to make sure your phone will accept it as an update (same signing key as the version you have, and a higher version number). Nothing to do on your side; it just stops a broken update from ever reaching you.

## 0.21.122
- Theme presets: Settings → General → Appearance now starts with six ready-made looks that pair an accent with a background: Cinema, Ocean, Cosy, Neon, Dusk and Grove. One tap and the whole app fades over; you can still fine-tune the colour and background below (phone and Windows).

## 0.21.121
- Fixed: scrolling back up on Home (phone) and the board (Windows) could get stuck with many addons installed. Rows whose addon returned nothing kept reappearing as empty placeholders, asking the addon again, then collapsing, which swallowed the scroll. Those rows are now left out (Home checks them again after 10 minutes or when you pull to refresh).
- Easier-to-read stream lists: release names like "The.Shawshank.Redemption.1994.2160p.BluRay.mkv" now read "The Shawshank Redemption 1994 2160p BluRay" and wrap between words (phone and Windows).

## 0.21.120
- The featured banner at the top of Home (phone) and the board (Windows) now takes its colour from each title's artwork, like title pages do: the Details button and page dots glide to the new colour as the banner moves on. Follows the "Colour from the artwork" setting.

## 0.21.119
- Reduce motion now covers everything that pops up too: the Undo bar, the Up next card, the Skip intro button, back-to-top and the Downloads pause/resume button just fade in and out (phone and Windows).

## 0.21.118
- New **Reduce motion** option (Settings → General → Appearance, on phone and Windows): pages change with a quick fade instead of sliding and zooming, the tab bar fades rather than slides, and posters no longer grow under the mouse or sink when tapped. Search Settings for "motion" to find it.

## 0.21.117
- Long download queues now say when they'll be finished: the Downloads summary (and the phone's download notification) reads e.g. "about 3 h 10 min left · done by 23:15", or "done by tomorrow 07:20" overnight. Whole hours read "2 h left" instead of "2 h 0 min left".

## 0.21.116
- Clearer search results: sections are now headed simply "Movies · Cinemeta" or "Series · Cinemeta" instead of "Popular · Movie · Cinemeta". Catalog names only show when one addon has several different sections for the same type.

## 0.21.115
- "Only while charging" now works on Windows laptops too: downloads wait while the laptop runs on battery and carry on once it's plugged in. (Desktops without a battery don't show the option.)

## 0.21.114
- New on phone: "Only while charging" (Settings › Downloads › Network). Downloads wait until the phone is plugged in, tagged "Plug in", and start by themselves once it is, which is handy for queuing a whole season overnight without draining the battery.
- The download notification now also says when downloads are waiting to be plugged in or waiting for free space.

## 0.21.113
- Background themes are now picked from little previews: each tile shows the background with a card and a button in your accent colour, so you can see how a theme looks before choosing. The chosen theme's description shows underneath.

## 0.21.112
- More compact settings: "Open the app on", "Preferred quality" and "Auto-delete watched" now use rows of chips too (auto-delete reads "Delete a download this long after you finish watching it: Never · Right away · 1 day · …"), matching Text size and making Settings quicker to scan.

## 0.21.111
- Tidier Downloads settings: "Downloads at once", "Smart downloads" and "Download speed" are now a row of chips each instead of long lists of radio buttons, so the page is about half as long and easier to scan.

## 0.21.110
- The "Up next" card at the end of an episode now shows what the next episode is about, and its countdown bar fills smoothly instead of jumping once a second.

## 0.21.109
- New: "Download first". A download waiting behind others now has a button to move it to the front of the queue, so it starts right away (downloads already running carry on). Phone: under the download's status. Windows: the ⤒ button on its row.

## 0.21.108
- Less clutter on series pages: the "Long-press an episode for options" tip (and "right-click an episode for options" on Windows) disappears once you've used episode options or Select.

## 0.21.107
- Smoother Library and catalogs: when you sort, filter or remove titles, posters glide to their new places instead of jumping, and new pages of a catalog fade in as they load, on phone and Windows.

## 0.21.106
- Episode lists are easier to scan: each episode you haven't watched shows a two-line summary of what happens, and past episodes show just the date ("21 Jan 2008") instead of a weekday and exact time. Upcoming and just-released episodes keep the time.

## 0.21.105
- Faster title pages: a title's details start loading the moment your finger touches its poster (phone) or the mouse rests on it (Windows), so the page usually opens already filled in instead of showing the loading outline.

## 0.21.104
- Downloads are clearer: unfinished downloads now count towards the space shown ("2.8 GB on disk" instead of "0 B"), and resuming a download uses a download icon and says "Resume download", so it's no longer confused with playing.

## 0.21.103
- Downloads no longer fill your storage: a download that wouldn't fit (with a small reserve kept free) now waits with the tag "Needs space" and says how much to free, instead of failing over and over. It carries on by itself as soon as there's room. If storage runs out mid-download, it stops and waits the same way.

## 0.21.102
- "Colour from the artwork" now colours the whole title page, not just the Play button: links, chips, icons, switches and (on Windows) the stream list all match the poster, so the page no longer mixes two colours.

## 0.21.101
- Colour fixes: some buttons, menus and dialogs still showed the purple-grey of the standard Android palette (for example the round download buttons in the stream list). They now follow your accent and background colours, in every theme.

## 0.21.100
- Fixed: "Colour from the artwork" missed many posters whose main colour sits between two shades (like a yellow that is half orange), so their pages kept the plain accent. Those posters now tint their page too.

## 0.21.99
- Easier to read: smaller text (descriptions under settings, hints, captions, episode details) no longer has the wide line gaps of full-size text. Lines are now spaced in proportion to their size, so paragraphs read as one block, on phone and Windows.

## 0.21.98
- Changing the accent colour, background or high contrast now fades the whole app smoothly to the new colours instead of switching in one frame.

## 0.21.97
- More colour themes: three new backgrounds, **Mocha** (warm brown, easy on the eyes at night), **Plum** (deep purple) and **Forest** (deep green), and two new accent colours, **Lime** and **Sand**. Settings → General → Appearance.

## 0.21.96
- Smoother loading: while a title's page loads you now see the outline of the page (backdrop, title, buttons, description) with a soft shimmer, instead of a lone spinner. Loading poster rows shimmer the same way, on phone and Windows.

## 0.21.95
- Faster, steadier downloads: when one of a download's parallel connections drops, it now picks up its own part again (up to three times) while the others keep going, instead of stopping the whole download and starting every connection over.
- The download speed shown is steadier: one slow or fast second no longer makes the number jump around, and a stall still shows straight away.

## 0.21.94
- New: each title's page now takes a colour from its own poster. A soft glow behind the page and the Play button pick up the artwork's main colour, fading in smoothly. Grey or black posters keep your chosen accent colour. Turn it off in Settings → Appearance → "Colour from the artwork".

## 0.21.93
- New: a welcome screen the first time Kinostash opens on a new device (people updating never see it). Three quick choices: add the anime catalog, the subtitle language (your device's language is suggested), and Wi‑Fi‑only downloads. Plus **"Moving from another device? Restore a backup"**, which brings your library, history, addons and settings over in one step.

## 0.21.92
- Update safety for 1.0: version numbers that Android and Windows use to recognise an update were fixed so they can only go up. Before, release 0.21.100 and 0.22.0 would have looked identical to Android (so the update would refuse to install), and the future 1.0 would have looked *older* than today's version to the Windows installer. Nothing changes for you now; it just means updates keep installing from here to 1.0 and beyond.
- Checked: every release since 0.3.0 is signed with the same key, so updating from any old version works.

## 0.21.91
- New: **Backup and restore** (Settings → Library & backup). "Back up now" saves your library, categories, watch history, search history, addons, per-show choices and settings to one file. On Android it goes wherever you choose (Files, Drive…); on Windows, the usual Save dialog. "Restore…" shows what's in a backup (date, device, how many titles) before replacing anything, then restarts Kinostash to finish.
- Backups move between phone and Windows in either direction. Sign-ins, group identities, folder paths and downloaded videos are left out on purpose.

## 0.21.90
- Playback errors in plain words: instead of codes like "ERROR_CODE_IO_UNSPECIFIED", the player says what happened ("This copy stopped sending data", "This link no longer works", "Your device can't play this video's format"…) with the buttons that help: **Retry** (picks up where it stopped), **Try another source**, or **Open in another player**. The raw code is still one tap away under "Details". Phone and Windows.
- New: **Settings → About → Problem reports**. Playback errors, downloads that give up, and crashes are noted on your device (the last 60). "View and send" shows the report, then **Email to developer** or **Share / copy**. Links, magnets and torrent hashes are blanked out, and nothing is sent unless you send it.

## 0.21.89
- New: **Skip intro / Skip credits**. A button appears at the bottom right during an episode's opening and ending (phone and Windows; press **S** on Windows).
  - Anime: times come from the AniSkip community database, matched to your exact copy's length, and work for IMDb (Cinemeta) and Kitsu episodes, including seasons split into parts.
  - Any other show: skip the opening yourself once (a jump of about a minute or two, double-taps included) and Kinostash offers the same skip on the next episodes.
  - Episodes you queue for download look their times up in advance, so skipping works offline.
  - Settings → Player → Skip intro → "Skip intros automatically" jumps past openings by itself, with an Undo for a few seconds.

## 0.21.88
- Fixed: videos with non-English characters in their subtitles (common in anime releases) stopping after a few seconds with "Playback error: ERROR_CODE_IO_UNSPECIFIED · Out of range: -128". The cause was a bug in the player library's subtitle text reader; the player is updated to a fixed version.
- Safety net: if a subtitle ever fails to parse again, the video carries on without subtitles instead of stopping.
- Loading screen: once people are connected and data is arriving, it moves past "Connecting" to "Buffering" (it used to stay on Connecting); "waiting for data" and reconnecting show as "Finding peers".

## 0.21.87
- Downloads, decluttered: just the title and one status line at the top; the storage card is now a single "used · free" line with a thin bar, and the Wi‑Fi card is gone (it's in the ⋮ menu and in Settings).
- Pause / Resume is now a floating button at the bottom right (it shrinks to an icon as you scroll); inside a title it pauses or resumes just that title.
- New: choose how many downloads run at once (1–5) from the Downloads ⋮ menu or Settings → Downloads → Downloads at once. It used to be fixed at 2.
- Windows: the Downloads page gets the same treatment: folder actions move into the ⋮ menu, and Pause all floats.

## 0.21.86
- Shows: switching seasons, the episode filter or sort order crossfades the episode list instead of swapping it in one frame (phone and Windows).
- Windows: the episode row highlight eases in on hover.

## 0.21.85
- Downloads: progress bars creep forward smoothly between updates instead of stepping once a second, and fade to grey or red when a download pauses or fails (phone and Windows).

## 0.21.84
- Stream lists: rows fade in as each addon answers and glide to their new places when the list re-sorts or a filter changes, instead of jumping (phone and Windows).
- Downloads: titles slide smoothly between sections (Downloading → Ready to watch) as they finish.
- Windows: stream row highlight eases in on hover.

## 0.21.83
- Windows: posters lift smoothly under the mouse — a soft shadow and amber edge fade in, the play button grows in instead of popping, and the card dips when clicked.
- Windows: the scroll arrows on each row fade in and out instead of appearing instantly.

## 0.21.82
- On the phone, the bottom tab bar slides down out of the way when you open a title, and slides back up when you return, instead of disappearing abruptly.
- Posters sink slightly while you press them and spring back, so taps feel answered right away.

## 0.21.81
- Smooth page animations on phone and Windows:
  - Opening a title or its streams slides the new page in from the right, and going back slides it in from the left.
  - Switching tabs (phone) or sidebar sections (Windows) fades through with a slight zoom.
  - Settings pages slide in and out on the phone, and ease in beside the list on Windows.
- The Windows sidebar and settings list highlights fade between items instead of jumping.
- The Home banner's page indicator follows your swipe: the amber pill stretches from one dot to the next as the banner moves.
- Fixed: in Settings, opening another section after scrolling down in one no longer opens it already scrolled down. Every section starts at the top, and going back to the settings menu keeps your place.

## 0.21.80
- Faster playback start: once a title's streams load, the copy "Play" would pick starts finding peers in the background. When you press Play, most of the waiting is already done. This only happens on Wi-Fi or Ethernet while no download is running, and a copy you don't play is stopped again after 2 minutes, so it doesn't use your bandwidth.

## 0.21.79
- New logo: an amber play button dropping into a "stash" tray (watch it, keep it), on the app's dark background. It's the same on Android and Windows:
  - Android: launcher icon, including a single-colour version for Android 13+ themed icons.
  - Windows: installer, Start menu and desktop shortcuts, title bar and taskbar (before, these showed the default Java icon).

## 0.21.78
- Kinostash stays free with no ads. If you'd like to support its development, there's now a "Support Kinostash" section in Settings → About with a link to Patreon, plus an optional "Support Kinostash" button on the "What's new" screen after updates. Nothing else changes and nothing pops up.

## 0.21.77
- Slow torrents are no longer marked "failed" just because the next piece took a long time to arrive. The download shows "Reconnecting" and tries again a few seconds later. Torrents that really are dead are still swapped for a better-shared copy, as before.

## 0.21.76
- Faster torrent downloads: a download now reads four parts of the file at once, the way direct-link downloads already do. More peers send pieces at the same time instead of everyone working near one spot. When one part finishes, its connection helps with the slowest remaining part. Downloads already partway through carry on as before.

## 0.21.75
- "Play" and "Download best" with a preferred quality (for example 1080p) no longer pick a copy almost nobody is sharing. If every copy in that quality has fewer than 5 seeders while a lower quality has 20 or more, the better-shared one is used, so it starts quickly and doesn't stall. If nothing else is well shared, your preferred quality is kept.

## 0.21.74
- Home on small phones with large text: the search bar stays one line tall. It says just "Search" when "Search movies and series" doesn't fit, instead of wrapping onto two lines and taking extra room at the top.
- Every other text box (settings search, addon link, group chat, new category) keeps its hint on one line too.

## 0.21.73
- High contrast now covers more of the app: descriptions and details over posters and backdrops (Home banner, title pages, the loading screen) turn white, and quieter hints such as section counts and the "Ctrl+F" search hint get brighter too.

## 0.21.72
- New in Settings → General → Appearance: **High contrast**. Grey secondary text turns near-white, main text goes pure white, and cards and outlines stand out more from the background. This makes the app easier to read from the sofa, on a TV or in bright light, and works with every accent colour, background and text size.

## 0.21.71
- New in Settings → Downloads: **Download speed**. Cap all downloads together at 1, 2, 5 or 10 MB/s to leave room for someone watching or working on the same connection. The default is no limit, and a change applies right away, even to downloads already running.

## 0.21.70
- "Wi-Fi" no longer splits across two lines ("Wi-" / "Fi") on small screens or with large text, in Downloads and Settings.

## 0.21.69
- Downloads: while a crawling torrent looks for fresh peers, its card says "Reconnecting · Finding more people sharing this file…" instead of "Queued".

## 0.21.68
- Torrent downloads that slow to a crawl partway ("2 peers · 0 B/s" while many more people share the file) now look for fresh peers by themselves. After about a minute and a quarter of crawling, the download restarts its peer search and carries on from where it was, without losing anything already downloaded. This happens at most once every 5 minutes.

## 0.21.67
- Player on smaller phones: speed, sleep timer, fit, lock and "open in another player" move into a ⋮ menu when the top bar runs out of room (for example with the party chat open), so the title stays readable and no button falls off the edge. Wide screens keep every button in the bar.
- Subtitle delay buttons wrap onto a second line with large text instead of squeezing.

## 0.21.66
- Windows: in a narrow window or with large text, the Library filters wrap onto a second line instead of the last one being cut off.

## 0.21.65
- Settings fit on small phones and with the largest text:
  - Addons: names show in full. The move and remove buttons go under the name when there isn't room beside it, and the Add button goes under the link box.
  - Text size: "Extra large" no longer breaks letter by letter.
  - Subtitles: every language and every colour is in view (they wrap onto more lines instead of hiding off the edge).

## 0.21.64
- Catalogs ("Comedy · Movies" and the desktop Discover page): a "Surprise me" button opens a random title from the list. It skips movies you've watched and the last pick, and prefers well-rated ones when there's enough choice.
- Desktop Discover: the filter bar wraps onto a second line in a narrow window instead of being cut off.

## 0.21.63
- Shows you watch together: when the group has moved on without you, the show's card says what to catch up on ("To catch up: 3 episodes (S1E4–S1E6)"), with a button to watch the first of them on your own.

## 0.21.62
- Torrent streams that stall mid-film ("2 peers · 0 B/s" for ages) now fix themselves:
  - After about 15 seconds without data, the player reconnects. The torrent is restarted on the streaming server, which looks for people sharing it from scratch, and playback continues from the same moment. Before, you had to close and reopen the video.
  - If it's still stuck after that, a "Switch to a faster copy" button appears with a better-seeded copy, the same quality when there is one, and continues where you were.
  - The buffering line says what's happening ("Waiting for data · 2 people connected") instead of "2 peers · 0 B/s".

## 0.21.61
- Windows updates restart the app once, not twice:
  - "Install" waits until Kinostash has fully closed before running the installer. Before, it waited a fixed 2 seconds, which could make the first try fail and reopen the old version with the same update prompt.
  - If the installer still fails, it retries up to 3 times. If it never succeeds, the reopened app says why, in words, instead of silently asking again.
  - The installer runs without a command window popping up.
  - The player and streaming server are stopped before installing, the same as when you close the window.

## 0.21.60
- Text no longer squeezes or breaks letter by letter anywhere in the app, on small phones, in narrow windows or with the largest text size:
  - Rows of buttons (such as Play, Add to library, Categories and Trailer on a title's page) wrap onto a new line instead of crushing a button's label.
  - Pairs like Play / Download and Create / Join a group sit side by side when both fit, and stack full-width when they don't.
  - Button labels stay on one line, ending in "…" if there's really no room.
  - Headers (Downloads, Storage) move their buttons below the title when space runs short.
- Downloads: a torrent that finds nobody sharing it within 90 seconds is swapped for a well-seeded copy automatically (once per episode or movie).
- Downloads: the status line leads with the time left, says "Slow right now" when it is, and talks about people sharing the file instead of "peers".

## 0.21.59
- Links that open the browser (trailers, Terms, addon set-up, GitHub, VLC download) no longer freeze the app or leave the button stuck pressed while the browser starts. On Windows a short "Opening in your browser…" note appears straight away, and a double click opens the page only once.
- "Show in folder" and "Open folder" in Downloads no longer hold up the window either.

## 0.21.58
- **"Watch together" row on Home.** Shows you track with a group now get their own row on Home (phone) and the board (desktop), next to Continue watching: each says what the group watches next and with whom ("Next: S1E5 · with Couch crew"), separate from where you are on your own in Continue watching. Tap to open the show, with Watch together now and Plan a night. On the All, Series and Anime tabs.

## 0.21.57
- **Watch a show together and on your own.** For a show you watch with friends, tap **"Watching this with friends? Keep track together"** on its page and pick the group. The show page then keeps two places for you:
  - **Together:** where the group is ("Together you're at S1E4"), which only moves when you watch an episode in that group's watch party, or tap **We watched it** (for the couch or another app).
  - **On your own:** where you are ("You're ahead on your own, at S2E1"), plus where everyone else is ("Ben: S1E6"). Watching ahead alone never moves the group.
  - **Next together** shows the group's next episode (and "(you've seen it)" if you already watched it alone), with **Watch together now** (a party with the ready check, your downloaded copy first) or **Plan a night**.
  - The group page lists **Shows you're watching together** with everyone's progress. **Stop** ends tracking.

## 0.21.56
- **Group watchlist with votes.** Long-press any movie or show (right-click on desktop) → **Suggest to a group's watchlist…**. The group page gets a **Watchlist**: everyone can vote with 👍, the most wanted title is on top ("★ Most wanted"), and **Plan** turns a suggestion into a movie or watch night for that group in two taps. Whoever suggested it, or the host, can remove it. Each person's vote is stored separately, so votes cast at the same time never overwrite each other.

## 0.21.55
- **Watch parties survive the host leaving.** If the host closes the player while others are still watching, the party passes to the person who was most recently active and carries on from the same point, instead of ending for everyone. The chat says "Ben is the host now", and the new host gets a message. The last person to leave ends it.
- **"Waiting for Ben…" on screen.** When the party pauses because someone is buffering, a small banner at the top of the video says who it's waiting for (before, this was only in the top bar when the controls were showing).

## 0.21.54
- **Watch nights for shows and episodes.** Movie nights now work for series too:
  - Long-press a show (right-click on desktop) → **Plan a watch night (next episode)…** plans the next episode you haven't watched.
  - On a show's page, long-press an episode (right-click on desktop) → **Plan a watch night…** plans that exact episode.
  - The group page lists them under **Movie & watch nights** as "Show · S2E3 · Title"; the episode downloads to everyone beforehand, and the party shows the episode in the player.

## 0.21.53
- **Movie nights.** Long-press a movie (right-click on desktop) → **Plan a movie night…**, pick the group and a time (in 1 hour, tonight at 8 or 9, tomorrow, Friday or Saturday at 8). Everyone in the group sees it under **Movie nights** on the group page, with the time, a countdown and whether it's ready on their device. The best stream is shared with the group, so it downloads to everyone beforehand and nobody streams a weak torrent live. While Kinostash is open you get a reminder 15 minutes before and when it starts. From 30 minutes before, **Start party** starts the watch party with the ready check and countdown, playing your own downloaded copy. The planner or the host can cancel it.

## 0.21.52
- **Desktop: the search box no longer wraps.** In a narrower window the hint ("Search movies and series") wrapped onto a second line inside the box. It now always stays on one line, shortens to "Search" when there isn't room, and the box keeps a sensible minimum width.

## 0.21.51
- **Watch parties start together.** Starting a party now opens a ready check: everyone's player loads and waits at the same point, and a card shows "2 of 3 ready · waiting for Ben". When everyone is ready, a 3-2-1 countdown (a ring sweeping like an old film leader) runs on every screen and playback starts at the same moment for all. The host never waits forever: it starts after 15 s if nobody has joined, or after 45 s at most. Joining a party that's already playing works as before. Phone and desktop.

## 0.21.50
- **A new loading screen: the curtain.** While a title loads, its artwork drifts slowly behind cinema-style black bars, and the bars draw back a little with each step until the picture takes over. The steps are named (Connecting → Finding peers → Buffering for torrents; Connecting → Buffering for direct links; Opening for downloads), the current one pulses, and facts about the title rotate underneath while you wait: where you'll pick up, year · runtime · genres, IMDb rating, director, cast. Fades out as the first picture appears. Phone and desktop.

## 0.21.49
- **Stuck torrent? Find a faster copy.** When a torrent download has been crawling for 3 minutes (under 40 KB/s with fewer than 5 peers), or has failed, it shows "⚡ Find a faster copy". One tap looks through your addons for the best-seeded other torrent of the same episode or movie, at the same quality when there is one (at least 20 seeds), and swaps the download for it. Phone and desktop.

## 0.21.48
- **Faster finish for direct downloads.** A download split over several connections used to wait at the end for its slowest connection. Now a connection that finishes its part takes over half of what the slowest one has left, so all connections keep working until the end. In a test with one slow connection the download finished about 30% sooner. Paused downloads still resume where they stopped.

## 0.21.47
- **Downloads in sections.** With the default order, the list is split under headings (Downloading, Ready to watch, Not finished, Failed), each with a count, so you can see at a glance what's ready and what needs a look (phone and desktop).
- **Clearer storage card:** "Downloads use 1.3 GB", a visible "Free" part of the bar, and "1 already watched · Delete them · 1.3 GB" instead of "Free 1.3 GB".
- Download details read "1080p" / "4K" and no longer show the size twice on desktop.

## 0.21.46
- **Streams are easier to compare.** Each stream says how quickly it's likely to start: a green "Fast", "Good", amber "Slow" or red "Few sources", next to the seed count. 2160p is shown as "4K" (tags, filters and the Play button). Codec details (HDR, HEVC, REMUX…) are outlined, so quality, size and speed stand out.

## 0.21.45
- **Downloads keep full speed with the screen off (Android).** While something is downloading, the app keeps the phone and its Wi-Fi from dropping into power saving, which used to slow downloads right down or stall them once the screen turned off. Released as soon as nothing is transferring.
- **Desktop:** the PC doesn't go to sleep halfway through a download (the screen can still turn off).
- The download notification shows the time left for everything ("2 downloading · 4.2 MB/s · about 18 min left").

## 0.21.44
- Settings: the General and Downloads entries show what's set right now (e.g. "Theme: Teal, Midnight · Large text · 1080p", "Wi-Fi only · smart downloads on"), and the other descriptions mention the newer options.

## 0.21.43
- **Smart downloads.** Settings › Downloads › Smart downloads: when you finish watching a downloaded episode, the next 1, 2 or 3 episodes download by themselves, so there's always something ready offline. Off unless you turn it on. Episodes you've already seen or already have are skipped. Pairs well with Auto-delete watched.

## 0.21.42
- Downloads: the top of the page sums up what's in progress, e.g. "2 downloading · 4.2 MB/s · about 18 min left", with one progress bar for all of it (phone). The desktop header says the same.

## 0.21.41
- **Streams: Best pick.** The stream that Play and Download choose for you (your preferred quality, most seeders) is marked "★ Best pick" and listed first, right under the one you played last time, so it's clear which to tap. Phone and desktop.

## 0.21.40
- **Downloads explain themselves.** Each download has a coloured tag (Downloading, Queued, On hold, Retrying, Waiting for Wi-Fi, Paused, Ready, Failed) and a plain line about what's going on: time left while downloading ("12 min left"), "Starts when another download finishes" when queued, "Paused while you stream" during playback.
- Errors are in plain words, e.g. "The source refused the download (its link may have expired)" instead of "HTTP 403", "The connection dropped · retrying" instead of a technical message.

## 0.21.39
- **Text size.** Settings › General › Appearance › Text size: Default, Large or Extra large, across the whole app (on top of your system's own text size).
- Title pages: the Library / Categories / Share buttons wrap onto a second line instead of squeezing the last one when text is large.

## 0.21.38
- **Colour themes.** Settings › General › Appearance: pick an accent colour (Amber, Coral, Rose, Violet, Blue, Teal or Green) and a background (Dark, true Black for OLED screens, or Midnight blue). The whole app recolours straight away, on the phone and the desktop, and remembers your choice.

## 0.21.37
- Downloads keep moving: a download that crawls (under 150 KB/s for 90 seconds, e.g. a torrent with few seeders) no longer holds up the queue. Up to 2 more downloads start alongside it.
- The next torrent in the queue starts finding peers while the current ones download, so it begins at speed when its turn comes.

## 0.21.36
- Faster direct downloads (debrid and other HTTP links): big files are fetched over 4 connections at once when the host allows it, which can be several times faster on hosts that limit each connection. Pausing and resuming keep each part's progress. Hosts that refuse parallel parts fall back to a single connection automatically.

## 0.21.35
- Faster torrent downloads: while downloads run, the streaming server keeps up to 200 peer connections per torrent (up from about 55), and each download starts its torrent with a wider peer search (80–400 peers instead of 40–200 for streaming). Everything goes back to normal when downloads finish.

## 0.21.34
- Removing a title from your library can be undone: an "Undo" bar appears at the bottom for a few seconds and puts it back in the same place and categories. Phone and desktop, from every place you can remove a title.
- The Continue watching undo now uses the same bar.

## 0.21.33
- Downloads: sort the list by Downloading first (as before), Newest, A–Z or Largest, on the phone and the desktop, once you have a few titles. The choice is remembered.

## 0.21.32
- Desktop: a "Back to top" button appears once you're a few screens down Home, Discover, the Library grid and History.

## 0.21.31
- Settings › General › Clear data: "Per-show player choices" shows how many shows have a remembered audio language, subtitles or speed, and can forget them all. Also findable in the settings search.

## 0.21.30
- Player (phone and desktop): the playback speed you pick is remembered per show, so the next episode starts at the same speed. Back to 1× forgets it. Hold-to-2× and watch-party sync don't change the saved speed.

## 0.21.29
- Desktop: press F1 (or Ctrl+/), or the keyboard button in the top bar, for a list of the app's keyboard shortcuts.

## 0.21.28
- Library remembers how you left it: the filter and sort (phone), and the type, category, watched and sort choices (desktop) stay after a restart. A deleted category falls back to All.

## 0.21.27
- Removing a title from Continue watching (phone and desktop) can now be undone: a "Removed … · Undo" bar shows for a few seconds and puts the resume point back.

## 0.21.26
- Library › New episodes (phone) and Calendar (desktop): a "Hide watched" toggle leaves out episodes you've already seen, with a count of what's left to watch. The choice is remembered.

## 0.21.25
- Desktop: the search box's recent-searches popup now also shows your past searches that match while you type.

## 0.21.24

- **Search: suggestions from your recent searches.** While you type on the phone, recent searches that match appear as chips above the results; tap one to search it again.

## 0.21.23

- **Desktop: the window opens where you left it.** Kinostash remembers the main window's size and position (and whether it was maximized) and opens the same way next time. If that spot is on a monitor that's no longer connected, it opens at the default size instead.

## 0.21.22

- **Player (desktop): remembers your languages per show.** Like on Android, the audio language and subtitles you pick (or subtitles off) carry over to the next episodes of that show.

## 0.21.21

- **Player (Android): remembers your languages per show.** Pick an audio track or subtitles (or turn subtitles off) and the next episodes of that show start the same way, e.g. Japanese audio with English subtitles for one anime and the dub for another. Your default subtitle language still applies to everything else.

## 0.21.20

- **Settings → General: Clear data.** Clear your recent searches, or the cached posters, backgrounds and subtitle files (the size is shown). Your library, watch history and downloads aren't affected. Both can also be found with the settings search.

## 0.21.19

- **Downloads: filters.** Once you have a few titles downloaded and they're in different states, chips above the list narrow it to what's Downloading, Ready, or Paused or failed, each with a count. On the phone and the desktop.

## 0.21.18

- **Desktop: Play button for movies.** Movie pages get a main Play button that starts the best stream straight away, like on the phone. It becomes "Resume · 26m left" when you're part-way through, and shows "Finding a stream…" while it picks one. The stream list on the right is still there to choose a different source.

## 0.21.17

- **Resume buttons say how much is left.** On a title's page, Resume shows the time remaining, e.g. "Resume · 26m left" for a movie or "Resume S1E3 · 12m left" for an episode (desktop too).

## 0.21.16

- **Desktop: History by day.** The Library's History tab groups what you watched under Today, Yesterday and earlier dates (with how many titles each), and shows the time you watched each one and whether you finished it.

## 0.21.15

- **Streams: copy or open a link.** Long-press a stream (right-click on the desktop) to copy its magnet link, or the address for direct streams, or to open it in another app. On the phone you can also share it.

## 0.21.14

- **Navigation badges.** The Downloads tab shows how many downloads are running (phone bottom bar and desktop sidebar), and Groups gets a dot while a watch party is on. On the desktop, Calendar shows how many of your episodes air today.
- **Desktop: sidebar tooltips.** Hovering a sidebar item shows its keyboard shortcut (Ctrl+1…8) and, when there is one, what its badge means.

## 0.21.13

- **Library: Surprise me.** Can't decide? Tap "Surprise me" in your Library to open a random title you haven't finished. It respects the filters you've picked (e.g. only Movies or a category) and never picks the same one twice in a row. On the phone and the desktop.

## 0.21.12

- **Share a title.** Title pages have a Share button on the phone and a Copy link button on the desktop. They send the name and year with a link to the title's IMDb page, or its Kitsu page for anime.

## 0.21.11

- **Offline banner.** When there's no internet, Home (phone and desktop) says so instead of leaving rows empty, and shows how many downloads are ready to watch, with a button straight to them. It disappears by itself when you're back online.

## 0.21.10

- **Groups: members.** The Members list shows how many are online ("2 of 5 online"), lists online people and the host first, and says when others were last around in plain terms ("seen 12m ago", "seen 3h ago", "seen yesterday").

## 0.21.9

- **Desktop Settings: search.** The same settings search as the phone, above the section list: type what you're after and click a result to open its section.

## 0.21.8

- **Settings: search.** A search box at the top of Settings finds options by name or by what they do (try "mobile data", "subtitle delay" or "VLC") and opens the page they're on.

## 0.21.7

- **Desktop: keyboard navigation.** Ctrl+F (or Ctrl+K) jumps to the search box; Ctrl+1 to Ctrl+7 open the sidebar's sections in order (Home, Discover, Library, Calendar, Downloads, Groups, Addons) and Ctrl+8 opens Settings. In the search box, Esc clears what you typed.
- **Desktop: recent searches.** Clicking into the empty search box lists your recent searches; click one to search again, or × to forget it.

## 0.21.6

- **Catalogs: Hide watched.** Full catalog grids (phone) and Discover (desktop) get a "Hide watched (N)" chip when movies you've watched are in the list. Turn it on and they're left out, with more pages loading to fill the grid. The choice is remembered for every catalog.

## 0.21.5

- **Player: Sleep timer.** Tap the moon icon (phone: top bar; desktop: control bar) to pause after 15, 30, 45, 60 or 90 minutes, or, for series, to stop at the end of the current episode instead of playing the next one. The timer carries over when Up next starts the next episode, and the icon turns gold while it's on.

## 0.21.4

- **Streams: Last played.** The stream you played last time for a movie or episode is listed first, marked "Last played", so you can go back to the same source in one tap. On the phone and the desktop.

## 0.21.3

- **Downloads: Storage card.** A bar shows how much space your downloads take (watched and unwatched) and how much is left, and warns when the drive is getting full. Downloads you've finished watching can be cleared in one tap, with a confirmation first. On the phone and the desktop.

## 0.21.2

- **Search: Top result.** When a title's name matches what you typed, it gets a card at the top of the results with Open and Library buttons, on the phone and on the desktop.
- **Search: In your library.** Titles you've saved that match the search show first, straight away, before the catalogs answer.

## 0.21.1

- **Desktop player shortcuts:** **[** and **]** change the speed, **0–9** jump to 0 %…90 % of the
  video, **N** plays the next episode, and **H** or **?** (or the new keyboard button) shows every
  shortcut.

## 0.21.0

- **What's new:** after the app updates, it shows once what changed in the new version (the release
  notes), on phone and desktop. Nothing on a fresh install or when offline.
- **Update prompt:** release notes read properly (bold headings, bullets, no stray markdown or
  footer) and scroll when they're long.

## 0.20.7

- **Desktop Calendar:** episodes that have aired get a **Play** button (your download or the best
  stream) and a ✓ once watched, like the phone's New episodes.

## 0.20.6

- **Library → New episodes:** each aired episode has a **Play** button that starts it straight away
  (your download or the best stream), and a ✓ once you've watched it.
- **Library → Upcoming:** a countdown next to each air time ("in 5h", "in 3 days").

## 0.20.5

- **Player: time left / ends at.** Tap (or click) the time at the right of the seek bar to switch
  between the full length, the time left ("−42:10") and when it ends ("Ends 22:41", allowing for
  the playback speed). Your choice is remembered, on phone and desktop.

## 0.20.4

- **Desktop:** press **F5** or **Ctrl+R** to reload Home's rows, banner and episode dates; Continue
  watching shows the time left, like the phone.

## 0.20.3

- **Home: pull to refresh.** Pull down on Home to reload every row, the banner and new-episode
  dates; rows keep showing what they had until the fresh results arrive.
- **Continue watching** shows how much is left ("26m left", "1h 40m left").

## 0.20.2

- **Filter streams by picture and sound:** next to the quality chips there are chips for the tags
  the streams have (DV, HDR10+, HDR, REMUX, HEVC, AV1, 10-bit, Atmos), on phone and desktop; they
  combine with a quality (e.g. 2160p + DV). Tap a chosen chip again to clear it.
- **Desktop streams panel:** the same tags as the phone (quality, size, seeds, HDR/DV/…), and a
  "Downloaded" tag on streams you already have.

## 0.20.1

- **Streams list:** quality, size and seeders are tags that wrap instead of a line that got cut
  off, plus picture and sound tags (HDR, HDR10+, DV, REMUX, HEVC, AV1, 10-bit, Atmos); the sources
  a merged stream came from sit beside its name.
- **Fewer wrong picks:** "Hide cam copies and extras" now also hides featurettes, bonus discs and
  samples that used to show up among the real film's streams.

## 0.20.0

- **Title pages:** Play / Resume now sits right under the title, before the description; long
  descriptions are cut to three lines with **More**; and there's a **Watch trailer** link (phone)
  and **Trailer** button (desktop) when the addon lists one.

## 0.19.9

- **Catalog grids ("See all" and genres):** pages you've already loaded come back instantly when
  you return or switch back to a genre; a failed load says so with a **Retry** button instead of
  "Nothing here"; a **back to top** button appears once you're a few screens down.

## 0.19.8

- **Player (phone): hold for 2×.** Keep a finger on the video to play at double speed; let go to
  return to your speed (not during watch parties, which keep everyone in step).
- **Player (phone): lock.** The new lock button in the top bar ignores every touch (no accidental
  seeks or pauses in bed or when handing the phone over); tap once and choose **Tap to unlock**.

## 0.19.7

- **Settings:** the menu is grouped (Watching, Your stuff, App) into compact lists, so it nearly
  fits on one screen.
- **Addons:** addons without a logo show their initials; each says what it provides in words
  ("Catalogs · Info · v3.0.14", no more stray dot); a paste button fills the link field; removing
  an addon asks first.

## 0.19.6

- **Groups:** coloured initials for you, your groups and members (with an online dot), a row of
  member faces on each group card, and posters on shared downloads with a progress bar, Retry /
  Resume, and **Download all missing**. The group page no longer redraws on every download tick.

## 0.19.5

- **Library: watched status.** Posters say "Watched", "40% watched" or "3 unwatched" (episodes
  aired that you haven't seen), with a progress bar and the ✓ badge on finished titles; a series
  counts as watched once you're caught up. New **Watched** and **Unwatched** filters (phone chips,
  desktop menu) with counts.

## 0.19.4

- **Search:** no more duplicate rows. Addons that answer a search the same way from several
  catalogs (e.g. Kitsu Trending / Popular / Top Rated) show one section, and a title appears only
  once, in the first section that has it, even when another addon lists it under a different id.
- **Desktop library:** sort by next episode, counts in the type and category menus, and a clearer
  message when a filter is empty.
- **Desktop downloads:** titles show "downloading N%" / "paused at N%" and failures, with a
  one-click Retry or Resume; paused and failed bars are grey and red.

## 0.19.3

- **Library:** sort by recently added, A–Z, or next episode; filter chips show how many titles
  each holds; an empty category says how to fill it. **History** is grouped by day, with a
  progress bar on titles you haven't finished.

## 0.19.2

- **Home:** the search box and the tabs stay pinned at the top while you scroll, so search is
  always one tap away (with many addons installed the list could lose its way back up to it).
  Tap the tab you're on to jump back to the top; new search results start at the top.

## 0.19.1

- **Downloads:** paused downloads show how far along they are ("paused at 25%", grey bar), and
  titles have a one-tap **Resume** or **Retry** right on the list without opening them. Progress
  bars are cleaner.

## 0.19.0

- **Search, even quicker:** tapping the search box opens the connection to the search addons
  straight away, so the first search doesn't wait for it, and typing waits 0.15 s. On the Anime
  tab, anime catalogs no longer wait for the anime ID list.
- **Desktop Home banner:** backdrops and logos show immediately (no wait for details, no flash of
  a stretched poster), the next one is loaded ahead, it holds still while your mouse is over it,
  and arrows on the sides step through.
- **"See all" catalogs:** after switching genre, more titles keep loading as you scroll (they
  could stop before), the next page starts loading earlier, and long lists stay smooth.
- **Up next (series):** in the last 30 seconds of an episode, a card counts down from 10 and plays
  the next one (your download, or the best stream). Tap **Play now** or **Cancel**. The next
  episode's streams are fetched a few minutes early so it starts right away. This works in both
  the phone and the desktop player.
- **Instant search.** Results show as each addon answers instead of after the slowest one, typing
  waits 0.2 s instead of 0.45 s, and a search from the last few minutes shows at once. The
  previous results stay up while new ones load.
- **Stream lists load faster.** Torrentio's streams show while slower addons are still answering.
  Opening a title fetches the streams for Play in the background, so Play and the stream list are
  usually ready before you tap. Addon answers are also kept on disk for as long as the addon allows.
- **More streams, one list (built-in aggregator).**
  - **TorrentsDB** (YTS, EZTV, 1337x, TPB, Nyaa…) is now a default source, and is added once to
    existing installs.
  - The same torrent from several addons shows once ("Torrentio +1") and uses every addon's
    trackers.
  - Cam and telesync copies are hidden (you can switch this off).
  - Settings › Addons › Stream sources has one-tap set-up links for MediaFusion, Comet and
    AIOStreams.
- **Faster, smoother streaming.**
  - The streaming server now runs Stremio's **Fast** torrent profile. Its built-in default capped
    torrents at about 3.5 MB/s, which made 4K and remuxes stall. You can change it in
    Settings › Streaming server › Torrent speed.
  - Every torrent also asks big public trackers and DHT for peers. Most addon streams list no
    trackers, so peers used to come from DHT alone.
  - The torrent starts the moment you press Play, while the player is still opening, and the
    server is already running by the time you open a title.
- **Kinostash's own player is the one used.** Settings from older versions that sent videos to
  another app move back to it once. On desktop it decodes on the graphics card, copies each frame
  once at most at screen size, and redraws only the picture, so 4K plays without dropping frames.
  Android starts playing after 1.5 s of buffer instead of 2.5 s.
- **New Home banner:** the top of Home shows a large featured title with its backdrop and logo.
  It moves to the next one every few seconds, or you can swipe. Tap it for details, or add it to
  your library from there.
- **Your devices keep their own downloads.** With the same Stremio account on your phone and your
  laptop (and both in a group), a download shared from one is no longer downloaded on the other;
  other people in the group still get it. The group page marks your other devices.
- **Snappier while downloading:** Home, Library, title pages and stream lists no longer redraw on
  every download progress update, which made scrolling stutter while something downloaded.
- **Downloads:** what's downloading now is at the top (failed ones at the bottom), the header shows
  the speed and free space, and **Pause all / Resume all** stops or restarts everything at once.
- **Streams:** size and seeders always visible, more streams fit on screen, and the list opens
  faster with many streams.
- **Play in one tap:** movies have a **Play** button (your download, or the best stream for your
  quality setting) beside **Choose stream**; series have **Resume** / **Next episode** at the top.
- Posters fade in, are kept on disk so they show at once next time, and use less memory.
- **Try again** when a title or its streams don't load (a dropped connection no longer means going
  back and opening it again), and clearer empty screens.
- **Groups** page fits on phones: your name no longer wraps letter by letter beside the buttons.
- **Remove from Continue watching:** long-press (Android) or right-click (Windows) a title in
  Continue watching. Episodes you watched stay marked.

## 0.18.0

- **Back to the previous apps.** The 0.17 rewrite is withdrawn: this is Kinostash 0.16.2 again (the
  Android and desktop apps from before the rewrite), released as 0.18.0 so it installs over 0.17.x
  like any update. Your library, history, downloads, groups and settings stay where they are.
- **Linux is no longer supported** (Windows and Android only). 0.16.2 is the last Linux release.

## 0.17.4

- **About half the memory.** Home rows from your addons show their first 24 titles (See all has the
  rest), instead of keeping every poster of every catalog in memory; the player keeps a smaller
  buffer, since the streaming server already buffers on disk. On Windows, Home with many addons went
  from about 1.2 GB to under 600 MB, and playing from about 2 GB to under 1 GB.

## 0.17.3

- **Smoother player on Windows:** clicks and the controls respond at once while a video plays, and the
  picture no longer freezes for seconds while the sound goes on.
- **Less memory:** pictures kept in memory are capped, instead of growing to gigabytes over a long session.
- **Android player:** hardware-decoded video stays on the graphics chip, which is lighter on the phone.
- **Linux is no longer supported.** 0.17.2 is the last Linux release; Windows and Android carry on.

## 0.17.2

- **Windows:** updates install again. Updating to 0.17.0 or 0.17.1 stopped with "Windows cannot find
  `\\`". If you have 0.17.0 or 0.17.1, download and run the 0.17.2 installer once by hand
  (`kinostash-0.17.2-windows-x64.msi` from the release page); later updates install on their own.

## 0.17.1

- **Android player:**
  - Videos play in landscape and full screen; the phone goes back to normal when you close the player.
  - Turning the phone while a video plays no longer leaves the picture in a corner.
  - Double-tap on the left or right of the picture skips back or forward again (tap more to skip further).
  - Swiping for brightness or volume is smooth: brightness now changes the screen's brightness.
  - The title on the loading screen no longer runs under the status bar.
- Test builds are labelled (e.g. 0.17.1-test.12), so the release of that version is offered as an
  update to them instead of looking like the version already installed.

## 0.17.0

Kinostash has been rewritten in Rust, on Windows, Linux and Android. This update installs over the
previous version like any other: your library, history, downloads, groups, addons and settings
carry over.

- **Faster and lighter.** The new player draws video with the graphics card (desktop) or straight
  into the screen (Android), with hardware decoding on phones; the app starts faster and uses less
  memory than before.
- **Everything you had:** Home with its rows and tabs, search, titles and episodes, streams,
  downloads, your library and calendar, groups and watch parties (with the chat beside the video),
  Settings, the Stremio account, addons, and automatic updates.
- **Desktop:** keyboard shortcuts (Ctrl+1…5 for the tabs, Ctrl+F or / to search), the download
  progress in the window title, and a link or video file given on the command line plays at once.
- **Android:** new episodes and app updates are notified twice a day even when the app is closed;
  addon links (stremio://…) offer to install the addon.
- If Kinostash ever crashes, the next start offers to share what happened (nothing is sent by itself).
- **Licence:** the source code stays MIT. The apps now include libmpv, FFmpeg and Slint under the
  GPL, so they are distributed under the GNU GPL v3; the full source, the libraries included, comes
  with every release (see THIRD_PARTY_NOTICES.md).

## 0.16.2

- Home no longer jumps while you scroll, most noticeably on the Anime tab:
  - A row that's still loading now takes exactly the space it will have once loaded, so nothing below it moves when it arrives. Poster titles always take two lines on the phone (one on desktop) and the date line is always there, so every row has the same height.
  - "Up next" and "Because you watched …" no longer flash a loading block that then disappears when they have nothing for that tab (e.g. on Anime when you haven't watched anime yet). Their results are remembered, so scrolling back up doesn't load them again.
  - The "Popular anime" rows load their pages all at once instead of one after another, so they fill in sooner.
- Updates are downloaded once and kept until they're installed (or a newer version replaces them). Before, closing and reopening the app without installing downloaded the update again. A download that was cut short (app closed, connection lost) now continues where it stopped. On Android the update is no longer kept in the cache folder, which the system may empty.

## 0.16.1

- Fixed a crash in Discover (desktop) and the full catalog grid (phone) on anime catalogs such as Kitsu Most Popular → Comedy. Kitsu lists each season separately (My Hero Academia 1, 2, 3, …), and those seasons share one IMDb id, so the same title came up more than once. Each title now shows once.
- Whether a title counts as anime no longer changes during a session: the anime list decides. Before, a western show that Kitsu happens to list (e.g. Avatar: The Last Airbender) could vanish from the Series tab once a Kitsu page containing it had loaded.

## 0.16.0

- Home has two new tabs: **Anime** and **Upcoming** (phone: the tab row scrolls; desktop: in the top bar).
- **Anime** gathers all anime in one place, and the Movies and Series tabs no longer show it (Spirited Away, Attack on Titan, One Piece and the like move to Anime). Titles are recognised by their Kitsu/MAL/AniList ids, or by IMDb id through the community anime-lists project (about 6,000 anime, refreshed weekly). The tab has:
  - Up next, new episodes, "Because you watched …" (with Anime Kitsu installed), and unwatched anime in your library.
  - Popular anime series and movies (picked out of Cinemeta, so it works without extra addons).
  - With Anime Kitsu: trending, top airing, most popular and highest rated anime, anime genre chips and genre rows (Settings → Home rows → Anime). Without it, the tab offers a one-tap install.
  - Search on the Anime tab searches anime only.
- **Upcoming** shows movies that aren't out yet, month by month, with each release date on the poster (desktop: "Out Tue, Dec 15, 2026" in the banner). Your library series' next episodes come first.
- The relay serves the upcoming movie list from TMDB (needs a free TMDB key on the relay, see relay/README.md). Without one, Upcoming shows the unreleased titles found in your installed catalogs.
- "See all" and genre chips on Movies and Series also leave anime out; on Anime they show only anime.

## 0.15.0

- Many more rows on Home (All, Movies and Series tabs):
  - **Up next**: the next released episode of shows you're watching.
  - **Because you watched …**: popular titles that share the genres of the movie or series you watched last.
  - **New in 2026** for movies and series.
  - **Genre rows** (Action, Comedy, Horror, Sci-Fi, …): pick which genres get a row in Settings → Home rows.
  - **Unwatched in your library** and **Downloaded**.
  - New episodes now shows on the All tab too.
- Settings → Home rows: switch any row on or off and change the order, including rows from addons.
- Settings → Addons → Recommended catalogs: one-tap install for TMDB (trending, latest releases), Streaming Catalogs (Netflix, Disney+, Prime Video, HBO Max, Apple TV+), Anime Kitsu and Trakt.
- "See all" on rows opens the full catalog (on the phone as a grid with genre filters).
- Titles from TMDB use their IMDb id, so streams, watched marks and Stremio sync work for them.
- Fixed a row titled "null" (an addon catalog without a name now uses the addon's name). Unrated titles no longer show "★ 0.0".

## 0.14.0

- Home has All / Movies / Series tabs (phone: under the search bar, pinned while you scroll; desktop: in the top bar). Movies and Series show only that type's catalogs and "Continue watching", and the app remembers the tab you picked.
- Genre chips on the Movies and Series tabs. On the phone they open a genre grid (switch genres at the top); on desktop they open Discover with that genre picked.
- Series tab: a "New episodes" row with the latest unwatched episode of shows in your library that aired in the last two weeks.
- Search follows the tab: on Movies it searches movies, on Series it searches series. Desktop search results have All / Movies / Series filters.
- Catalog rows no longer reload when you switch tabs or come back from a title.

## 0.13.5

- Desktop player: keyboard shortcuts always reach the player. Pressing Space after clicking a player button (e.g. Mute) now pauses instead of pressing that button again.
- Desktop: keeping the screen awake follows play/pause immediately (verified on Windows: the display is kept on while playing and released when paused).

## 0.13.4

- Desktop: the screen no longer turns off (and the PC doesn't go to sleep) while a video is playing. When you pause or close the player, your normal power settings apply again. (Android already kept the screen on in the player.)

## 0.13.3

- "Download for a group" on every stream, not just the best one: the group icon next to each stream's download button (desktop and Android). With one hosted group it shares straight away; with several you pick the group.

## 0.13.2

- Watch parties: opening a group while its party is running joins it straight away. New per-group switch "Join watch parties automatically": you join as soon as a party starts, or when you open Kinostash during one.
- Desktop: the window opens at a size that fits the screen (it could be bigger than small laptop screens).
- Verified on Windows (automated test on a real Windows machine): fullscreen via the button and F, Alt-Tab out and back, Esc, and mute without pausing.

## 0.13.1

- Desktop fullscreen is now "borderless": a window covering the screen instead of exclusive fullscreen. Alt-Tab works both ways, and Esc (or F, or the button) always leaves fullscreen; the player takes keyboard focus back whenever you return to it.
- The speaker button mutes and unmutes (it used to pause, because the click went through to the video). Clicks on the player's control bars never pause the video anymore.

## 0.13.0

- Much smaller desktop downloads. Unused code is stripped from the app (it used to ship ~2,000 icons to use ~50), and the Windows installer only bundles the parts of VLC needed to play files and streams (not VLC's own interface, encoders, streaming output, visualisations or disc/capture support). Linux package: 96 MB → 50 MB.

## 0.12.3

- Windows: deleted downloads no longer come back after restarting the app. On Windows, saving the downloads list (and some settings) could silently fail after the first save, so changes were lost on restart. Finished downloads whose file name already existed could also fail to save; fixed too.

## 0.12.2

- Desktop: Discover's Movie / Series buttons work again (catalogs with the same name for movies and series, like Cinemeta's "Popular", were treated as one).

## 0.12.1

- Desktop: the player now opens inside the Kinostash window (no separate window). Fullscreen makes the app fullscreen; Esc or ← returns to where you were.
- Desktop: clicking a stream shows the player instantly with a loading screen — the title's artwork and logo, and live progress ("Starting streaming server…", "Finding peers…", "42 peers · 3.1 MB/s") — with a Cancel button. The app no longer freezes while a torrent starts.
- Desktop: `Kinostash <file or http link>` opens that video directly.

## 0.12.0

- **Groups now have a username and password** instead of an invite key. Create a group with a unique username (e.g. `movie-night`) and a password; members join with both. The password also encrypts the group, and the relay now refuses anyone without it (no reading, writing or deleting), with limits on password guessing. Groups made with an old invite code keep working.
- **Everyone in a watch party can play, pause and seek** by default. The host can still restrict control to themselves in the party panel.
- **Desktop updates install silently**: new versions download in the background, install when you close Kinostash (no installer wizard), or right away from the update prompt, which reopens the app afterwards. (The update to this version still shows the wizard one last time.)
- Older app versions can't connect to groups after this update: update every device.

## 0.11.3

- Desktop: fixed a crash when joining a watch party.
- Watch party UI no longer covers the video: the party status is shown under the title in the player's top bar, new messages show as a count on the party button, and the chat opens beside the video (the video shrinks to make room) on desktop and Android.

## 0.11.2

- Desktop: fixed "Failed to Image::makeFromBitmap" errors during playback. Video frames are now written into rotating buffers, so the player never overwrites a frame while the screen is drawing it.

## 0.11.1

- Groups and watch parties now work out of the box: the Kinostash relay is live and built in (a self-hosted relay can still be set in Groups).

## 0.11.0

- **Groups** (Android and desktop): create a group, invite people with a code, be in as many groups as you like. Everything a group shares is end-to-end encrypted with the group's key.
- **Group downloads**: the host uses "Download for a group" (streams, episodes, seasons, right-click on desktop) and it downloads on every member's device as soon as their Kinostash is open. Members can turn this off per group.
- **Watch parties**: start one from the player's party button. Members get a "Join" prompt; anyone who already downloaded the title plays their own copy, others stream it. Play, pause and seek stay in sync (small drift is corrected smoothly), everyone waits if someone is buffering, and there's chat and emoji reactions. The host can let everyone control playback.
- Needs the Kinostash relay (see relay/README.md); a self-hosted relay address can be entered in Groups.

## 0.10.0

- **New: Kinostash for Windows and Linux.** A desktop app with the same features as Android, designed for mouse and keyboard:
  - Sidebar navigation (Home, Discover, Library, Calendar, Downloads, Addons, Settings) and a search bar on top.
  - Home with a featured banner, continue watching and scrollable catalog rows; Discover with type, catalog and genre filters.
  - Title pages with details on the left and episodes or streams on the right; right-click any poster or episode for options (library, categories, watched, downloads).
  - Built-in player (VLC engine): subtitles with full styling, delay and addon subtitles, audio tracks, speed, source switching, resume, fullscreen. Keyboard: Space, ←/→, ↑/↓, F, M, C, Esc. Mouse: double-click sides to skip, drag to seek, wheel for volume.
  - Downloads queue with season / next-unwatched downloads, saved subtitles, auto-delete, a choosable download folder.
  - Stremio account sync, calendar of upcoming episodes, in-app updates.
  - Windows: `kinostash-<version>-windows-x64.msi` (installs per user, no admin needed). Linux: `kinostash-<version>-linux-amd64.deb`.

## 0.9.0

- **Watched episodes sync with Stremio** (when signed in). Episodes and movies you watch or mark here show as watched in Stremio, and the ones watched in Stremio show here, including where you stopped. Uses Stremio's own format, so it works with the official apps.
- Syncs on app start, on **Sync now**, and a few seconds after you mark something or close the player. For each title, the most recent change wins; the first time a title syncs, marks from both sides are combined so nothing is lost.

## 0.8.3

- Watching an unfinished download now always needs internet: it streams from the same source, so the downloaded part starts instantly and seeking works everywhere. The offline "play the downloaded part" mode is removed — it couldn't seek past the downloaded point and some MP4 files wouldn't start. Offline, tapping an unfinished download tells you to connect.

## 0.8.2

- Watch episodes while they download: tap a downloading (or paused) episode, or the ▶ next to it in Downloads. It plays straight from the source being downloaded, so the already-downloaded part starts instantly and the rest streams.
- Offline, an unfinished download plays up to the point it has downloaded, then tells you to reconnect (it isn't marked as watched).

## 0.8.1

- Season chips show your progress: a ✓ on fully watched seasons, and a dot with "12/40" on seasons you're partway through.
- Series open on the season with your next unwatched episode, scrolled into view.

## 0.8.0

- **Auto-delete watched downloads** (Settings → Downloads → Auto-delete watched): never (default), right after watching, or 1 day / 3 days / 1 week / 1 month after. Options to include or skip movies, and to only clean up when less than 5 GB is free. Unwatched and half-watched downloads are never deleted.
- **Delete watched now** button showing how many watched downloads you have and how much space they use.
- Cleanup runs when the app starts and when you close the player, with a short message saying how much space was freed.

## 0.7.2

- Downloads now save subtitles in your default language (Settings → Subtitles → Default language) alongside the video — two versions, since releases are timed differently. They play offline, are on from the first second, and are deleted with the download.
- Downloads made before this update get their subtitles saved the next time you play them while online.

## 0.7.1

- Videos (especially downloads) start much faster. The player used to wait for the subtitle addons and then download up to 40 subtitle files one by one before playing anything; offline this could take a long time. Playback now starts immediately.
- Subtitles in your default language are fetched in the background and added a moment later, only if the video doesn't already have them built in.
- Other languages are listed in the CC menu under "More from addons"; tap one to download and switch to it.

## 0.7.0

- Fixed watched marks disappearing after playing an episode. History was capped at 300 entries, so long series (One Piece has 1100+ episodes) lost the oldest marks. Watched marks are now never dropped. Marks already lost need to be set again once (long-press → Mark all before this as watched).
- Episode list: **filter** (All, Not watched, Watched, Downloaded, Not downloaded) and **sort** (episode number either way, newest/oldest, unwatched first, title). Your choice is remembered.
- Player: **swipe sideways to seek** — slide left/right anywhere, see the target time, release to jump. Toggle in Settings → Player → Gestures.
- Player: the subtitle style panel is wider and readable, hides the player controls while open, and tapping the video closes it.

## 0.6.2

- The download button next to the seasons now opens a menu: **Next unwatched episodes…** (pick how many: 1, 3, 5, 10, any number with −/+, or All; continues after your last watched episode, across seasons), **Unwatched in season**, **Whole season**, and **Select episodes…**. The same options are in the season menu (⋮).
- Episodes that are already downloaded or queued are skipped automatically.

## 0.6.1

- Fixed "Couldn't check for updates: HTTP 403". GitHub's API allows only 60 checks per hour per network (often shared on mobile data); when it refuses, Kinostash now checks the GitHub releases page directly instead, still verifying the download's checksum and signature.

## 0.6.0

- Download many episodes at once: long-press an episode → **Select**, tick as many as you like (across seasons too, or **Select season**), then **Download**. They join the queue and download two at a time; the rest wait their turn.
- **Download season** button next to the season chips, plus **Download all seasons** in the season menu (⋮). Queuing keeps going if you leave the screen.
- "Play best" and "Download best" now pick the stream with the **most peers** by default (fastest to start, least buffering). Prefer resolution? Choose **Highest quality** or a specific quality in Settings → General.

## 0.5.3

- Subtitles keep their size when you switch the video between Fit, Zoom (crop) and Stretch.
- New subtitle style panel in the player (CC → Style): size, text colour, background, outline, vertical and horizontal position, and text width (squeeze or stretch). Changes show live over the video and are saved as your defaults.
- Settings → Subtitles also has the new horizontal position and text width options.

## 0.5.2

- Updates: if the install dialog didn't appear or you closed it, tap **Install again**. The downloaded update is kept (even after restarting the app), so it isn't downloaded twice. "Check now" also works while an install is pending.
- A cancelled or failed install now goes back to "Install" instead of losing the download.

## 0.5.1

- Fixed "Playback error: ERROR_CODE_FAILED_RUNTIME_CHECK" on some releases (MKV files with Blu-ray/DVD image subtitles). The player now decodes those subtitles, and if a file's subtitles still can't be handled it automatically continues without them instead of stopping.
- Playback errors now show the underlying reason, so reports are easier to diagnose.

## 0.5.0
**Stremio account**
- Create a Stremio account right in Kinostash (Settings → Stremio account → Create account).
- Signing in or signing up adds Torrentio, OpenSubtitles and Cinemeta (and the addons you already use here)
  to your Stremio account, then imports the account's addons.
- Your library syncs both ways: titles you add or remove in Kinostash update your Stremio library, titles in
  Stremio are imported, and titles removed in Stremio disappear here when the app starts. "Sync now" any time.

## 0.4.0
**Player**
- Double-tap the left/right side to skip; keep tapping to skip further (step and maximum in Settings → Player).
- Swipe up/down on the left for brightness and on the right for volume.
- Buffering now shows in the middle of the screen with the peer count and speed, and a play/pause button.
- Change the source (torrent) while watching; it continues from the same moment.
- Subtitle styling: default language, size, text colour, background, outline, position and delay (also adjustable while watching).
- Audio track picker, playback speed, fit/zoom/stretch, "Resumed at … · Start over".
- Open streams and downloads in VLC, MX Player, mpv or Just Player (Settings → Player).

**Titles and episodes**
- Episodes and movies show when they're downloaded (and download progress); tapping a downloaded one plays it straight away.
- Long-press an episode, a season's menu or a title to mark it watched / not watched, download it or add it to a category.
- "Download season" and "Download best" pick your preferred quality (falling back to the next best) with the most seeders.
- Movies show their entry (progress, watched, downloaded), director and cast. IMDb ratings on posters.

**App**
- Search bar at the top of Home (the separate Search tab is gone); recent searches as chips.
- Library: your own categories, and a History tab with watch and search history.
- Settings are organised into categories; choose which page the app opens on and your preferred quality.
- About lists the developer and contact.

## 0.3.1
- **Update settings**: Settings → App updates is now at the top, with "Check now", the last-checked time,
  automatic checks (every launch / daily / weekly), update notifications even when the app is closed,
  and optional automatic download on Wi-Fi so installing is one tap.
- Link to the release notes and all versions.

## 0.3.0
- **In-app updates**: Settings → App updates → "Check for updates" downloads and installs new versions
  from GitHub Releases. Kinostash also checks once a day and asks when an update is available.
  Updates are verified (SHA-256 checksum and the Kinostash signing key) before installing.

## 0.2.1
- Fixed a crash when searching.

## 0.2.0
- Library, upcoming-episode calendar, new-episode notifications, Stremio library import.
- Crash reporter.

## 0.1.0
- First release: browse, search, stream through Stremio's streaming server, offline downloads.
