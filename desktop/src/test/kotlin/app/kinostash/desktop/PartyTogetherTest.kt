package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.Video
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.Groups
import app.kinostash.android.groups.MovieNight
import app.kinostash.android.groups.PartyPlayer
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.PartySession
import app.kinostash.android.groups.WatchParties
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.ResumePoint
import app.kinostash.android.player.UpNext
import app.kinostash.android.ui.MetaCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Watching together beyond the one film: whoever doesn't have it gets it, and the next episode starts for everyone. */
class PartyTogetherTest {
    companion object {
        private const val PORT = 18804
        private var relay: Process? = null
        @BeforeClass @JvmStatic fun startRelay() { relay = realRelay(PORT); assumeTrue("needs Node and relay/node_modules", relay != null) }
        @AfterClass @JvmStatic fun stop() { relay?.destroy() }
    }

    private val addons = FakeAddons(); private val played = CopyOnWriteArrayList<PlayRequest>(); private val said = CopyOnWriteArrayList<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var ben: Groups; private var g = ""

    @Before fun setUp() {
        Core.init(object : TestPlatform("together-${System.nanoTime()}") { override fun toast(message: String, long: Boolean) { said += message } })
        Core.settings.relayUrl = "http://127.0.0.1:$PORT"; OfflineDownloads.init()
        Core.player = object : PlayerLauncher {
            // As the real ones do: the next episode of a party is played in the party.
            override fun play(req: PlayRequest) { played += WatchParties.carryOn(req) }
            override fun playDownload(d: DownloadItem) = play(PlayRequest(null, d.title, d.metaType!!, d.metaId!!, d.videoId!!, d.showName!!, null, null, filePath = d.filePath, downloadId = d.id))
        }
        Core.groups.myName = "Ann"; Core.groups.start()
        ben = Groups(TestPlatform("ben-${System.nanoTime()}")).also { it.myName = "Ben"; it.start() }
        val name = "couch-${System.nanoTime() % 1_000_000}"
        g = (runBlocking { Core.groups.create(name, "correct horse battery", name) } as Groups.Access.Ok).group.id
        assertTrue(runBlocking { ben.join(name, "correct horse battery") } is Groups.Access.Ok)
        until("both are there") { ben.live.value[g]?.members?.size == 2 && Core.groups.live.value[g]?.members?.size == 2 }
    }
    @After fun tearDown() { scope.cancel(); addons.close(); WatchParties.current = null; WatchParties.currentGroup = null }

    private fun until(what: String, ms: Long = 8_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Never: $what (played ${played.map { it.videoId }}, said $said)", System.currentTimeMillis() < end); Thread.sleep(30) } }
    private fun party() = ben.live.value[g]?.party
    private fun show(id: String) = MetaDetail(
        id, "series", "Show", null, null, null, null, null, null, emptyList(), null,
        (1..3).map { Video("$id:1:$it", "Part $it", 1, it, "2020-01-0${it}T00:00:00.000Z", null) },
    ).also { MetaCache.put(it) }
    private fun downloaded(id: String, link: String? = null): DownloadItem {
        val file = File.createTempFile("have", ".mkv").apply { writeBytes(ByteArray(10)); deleteOnExit() }
        return DownloadItem(
            "d-$id", "Show · $id", "1080p", null, "series", id.substringBefore(':'), id, link ?: "torrent", if (link == null) "cd".repeat(20) else null, 3, "part.mkv",
            trackers = listOf("udp://t:1"), headers = if (link == null) emptyMap() else mapOf("Referer" to "https://site"), showName = "Show",
            status = DownloadStatus.COMPLETED, bytesTotal = 10, filePath = file.path,
        ).also(OfflineDownloads.store::add)
    }

    /** The host plays a download: friends who don't have it stream it from where it came from, instead of "Nothing to play". */
    @Test fun aDownloadedEpisodeForFriendsWhoDontHaveIt() {
        val d = downloaded("tt801:1:1")
        WatchParties.start(g, PlayRequest(null, d.title, "series", "tt801", "tt801:1:1", "Show", null, null, filePath = d.filePath, downloadId = d.id), 5_000, playing = true, lobby = true)
        until("the party is there") { party()?.videoId == "tt801:1:1" }
        party()!!.stream!!.let { assertEquals("cd".repeat(20), it.infoHash); assertEquals(3, it.fileIdx); assertEquals(listOf("udp://t:1"), it.trackers) }

        // A planned night, for which only the host has it, too; and one from a link that wants to be told something.
        val l = downloaded("tt802:1:1", link = "https://site/part.mkv")
        WatchParties.startNight(g, MovieNight("n", DownloadMeta("Show · S1E1", null, "series", "tt802", "tt802:1:1", "Show", 1, 1, "Part 1"), null, 0, "x", "Ann"))
        until("the night has started") { party()?.videoId == "tt802:1:1" }
        party()!!.stream!!.let { assertEquals("https://site/part.mkv", it.url); assertEquals(mapOf("Referer" to "https://site"), it.headers) }
        assertEquals("the host plays their own", l.filePath, played.single().filePath); assertNull(played.single().stream)
    }

    /** Joining starts where the others are, not at the beginning and not where you once left off. */
    @Test fun joiningStartsWhereTheOthersAre() {
        val stream = StreamItem("T", "1080p", "", "ab".repeat(20), 0, null, emptyList(), "m.mkv")
        fun bens(id: String, stream: StreamItem?) = ben.putParty(g, app.kinostash.android.groups.Party(id, ben.myId, "Ben", "Show · S1E2", "series", "tt803", "tt803:1:2", "Show", null, null, stream, true, 600_000, ben.relayNow(), 1f, true))
        bens("j1", stream); until("Ann knows of it") { Core.groups.live.value[g]?.party?.id == "j1" }
        Thread.sleep(1_500); WatchParties.join(g)
        assertEquals(stream.infoHash, played.single().stream?.infoHash); assertEquals("j1", played.single().party?.partyId)
        ResumePoint.of("tt803:1:2", null, autoResume = true).let { assertTrue("starts at $it", it in 601_000..604_000) }
        assertTrue("left once, it isn't joined again by itself", "j1" in WatchParties.known)

        // The host's app doesn't say where it's from (an older version, say): the best one your addons have.
        show("tt803"); addons.streams("Quick").has("series", "tt803:1:2", "Show S01E02 1080p" to 90); addons.install()
        played.clear(); bens("j2", null); until("Ann knows of it") { Core.groups.live.value[g]?.party?.id == "j2" }
        WatchParties.join(g); until("something plays") { played.isNotEmpty() }
        assertEquals("Show S01E02 1080p", played.single().stream?.name); assertEquals("j2", played.single().party?.partyId)
    }

    /** A player at the end of an episode, as the party sees it. */
    private class AtTheEnd : PartyPlayer { @Volatile var ready = true; override fun isLoaded() = ready; override fun positionMs() = 2_990_000L; override fun isPlaying() = true; override fun isBuffering() = false; override fun isOver() = true; override fun play() {}; override fun pause() {}; override fun seekTo(ms: Long) {}; override fun setRate(rate: Float) {} }

    @Test fun theNextEpisodeStartsForEveryone() {
        show("tt804"); addons.streams("Quick").has("series", "tt804:1:2", "Show S01E02 1080p" to 90); addons.install()
        val first = PlayRequest(StreamItem("T", "1080p", "", "ab".repeat(20), 0, null, emptyList(), "m.mkv"), "Show · S1E1", "series", "tt804", "tt804:1:1", "Show", null, null)
        val ref = WatchParties.start(g, first, 2_960_000, playing = true); until("the party is there") { party()?.id == ref.partyId }
        val anns = PartySession(ref, AtTheEnd(), scope).apply { start() }
        var gone = 0; val bens = PartySession(PartyRef(g, ref.partyId, false), AtTheEnd(), scope, ben, onNext = { gone++ }).apply { start() }
        until("they see each other") { anns.watching.value == 2 && bens.watching.value == 2 }
        anns.sendChat("what a cliffhanger"); until("Ben reads it") { bens.chat.value.any { it.text == "what a cliffhanger" } }

        // Ben's player comes to its end first: it stays open, and it's Ann's that goes on.
        var left = 0
        val upBen = UpNext(first.copy(party = bens.ref), scope, { bens }) { left++ }; val up = UpNext(first.copy(party = ref), scope, { anns }) { }
        until("both know what's next") { up.next.value != null && upBen.next.value != null }
        upBen.onProgress(2_980_000, 3_000_000); Thread.sleep(200); assertNull("only the host has the card", upBen.countdown.value)
        assertTrue("Ben's player stays open", upBen.onEnded())
        up.onProgress(2_980_000, 3_000_000); until("the card is there") { up.countdown.value != null }
        up.playNow()
        until("the next episode opens in the party") { played.any { it.videoId == "tt804:1:2" && it.party?.after == ref.partyId } }
        val next = played.last().party!!
        until("Ben's player makes room for it") { gone == 1 }
        party()!!.let { assertEquals(next.partyId, it.id); assertEquals("tt804:1:2", it.videoId); assertTrue(it.lobby); assertEquals(0, it.positionMs); assertEquals("Show S01E02 1080p", it.stream?.name) }
        assertEquals("from its beginning", 0, ResumePoint.of("tt804:1:2", null, autoResume = true))
        // Both players of the next episode are open before the ones of the first are closed: that doesn't touch the new party.
        val annsNext = PartySession(next, AtTheEnd(), scope).apply { start() }
        assertTrue("the conversation goes on", annsNext.chat.value.any { it.text == "what a cliffhanger" })
        val bensNext = PartySession(PartyRef(g, next.partyId, false, after = ref.partyId), AtTheEnd().apply { ready = false }, scope, ben).apply { start() }
        until("they see each other again") { annsNext.watching.value == 2 && bensNext.watching.value == 2 }
        bens.here(); anns.stop(); bens.stop(); Thread.sleep(1_500)
        assertEquals(next.partyId, party()?.id); assertEquals(Core.groups.myId, party()?.hostId)
        assertEquals("Ann's player still waits for Ben's", listOf("Ben"), annsNext.lobby.value?.waitingFor)
        assertTrue("${annsNext.chat.value}", annsNext.chat.value.none { "left" in it.text })
        assertEquals("nobody's player closed for good", 0, left)
        // Someone who has left isn't pulled into the next episode; someone who hasn't been there is asked.
        assertTrue(!WatchParties.isNew(party()!!)); assertTrue(!WatchParties.isNew(party()!!.copy(id = "x", after = next.partyId))); assertTrue(WatchParties.isNew(party()!!.copy(id = "y", after = "z")))
    }

    /** There's no copy of the next one: it says so, and the party stays as it is. */
    @Test fun noNextEpisodeToBeFound() {
        show("tt805"); addons.streams("Quick"); addons.install()
        val first = PlayRequest(StreamItem("T", "1080p", "", "ab".repeat(20), 0, null, emptyList(), "m.mkv"), "Show · S1E1", "series", "tt805", "tt805:1:1", "Show", null, null)
        val ref = WatchParties.start(g, first, 100_000, playing = true); until("the party is there") { party()?.id == ref.partyId }
        val anns = PartySession(ref, AtTheEnd(), scope).apply { start() }
        val up = UpNext(first.copy(party = ref), scope, { anns }) { }; until("it knows what's next") { up.next.value != null }
        up.playNow(); until("it says so", 15_000) { said.isNotEmpty() }
        Thread.sleep(500); assertEquals(ref.partyId, party()?.id); assertTrue(played.isEmpty()); assertTrue(!anns.handedOver)
        assertNotNull(WatchParties.carryOn(first.copy(videoId = "tt805:1:2")).also { assertNull("nothing to carry on", it.party) })
    }
}
