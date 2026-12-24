package app.kinostash.android.cast

import app.kinostash.android.data.TvNowPlaying
import app.kinostash.android.data.within
import app.kinostash.android.player.Cue
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.SubtitleParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.InetAddress

/**
 * A film on a TV of the home network ([Renderer]), led from here: it's handed the film ([CastServer]), told when to go where, and
 * asked every second how far it is. All of that one after the other: these devices don't like two at once.
 */
class Casting internal constructor(
    val tv: Renderer, first: PlayRequest, private val from: Long, own: InetAddress, private val scope: CoroutineScope, private val world: World,
    private val pace: Long = 1_000, private val free: Boolean = false,
) {
    /** What it needs from the rest of the app. */
    internal interface World {
        /** Where the film can be read: a file, or an address on this device or elsewhere. [say]: what's being done meanwhile. Null: nowhere. */
        suspend fun find(r: PlayRequest, say: (String) -> Unit): Found?
        suspend fun words(r: PlayRequest): List<Cue>?
        fun progress(r: PlayRequest, at: Long, length: Long, done: Boolean)
        /** Another copy, now that the TV can't play the ones in [tried]. */
        suspend fun other(r: PlayRequest, tried: List<PlayRequest>): PlayRequest?
        suspend fun next(r: PlayRequest): PlayRequest?
        suspend fun hasNext(r: PlayRequest): Boolean = next(r) != null
        /** The copy of it that suits a TV best. */
        suspend fun suited(r: PlayRequest): PlayRequest = r
        /** About to be over: what comes next may get ready. */
        fun soon(r: PlayRequest) {}
        fun resume(r: PlayRequest): Long
        /** What there is to skip at [at] now: an intro, the credits. */
        fun skip(r: PlayRequest, at: Long, length: Long): Skip? = null
        /** The sleep timer has run out. */
        fun asleep(): Boolean = false
        /** It's to end with this episode. */
        fun lastOne(): Boolean = false
        /** Something went wrong that shouldn't have. */
        fun wrong(e: Exception) {}
        /** It's over with [r], or with everything (null). */
        fun left(r: PlayRequest?) {}
        /** Something here may keep others from getting in, until it's told to let them. */
        val firewall: Boolean get() = false
    }

    /** [head]: how the file begins. [length]: how long the film is, for a TV that doesn't say. */
    class Found(val file: File?, val url: String?, val size: Long?, val name: String?, val head: ByteArray, val length: suspend () -> Long? = { null })

    /** "Skip intro", to [to]; [alone]: without being asked, as you've set it. */
    class Skip(val label: String, val to: Long, val alone: Boolean)

    private val _skip = MutableStateFlow<Skip?>(null)
    /** What can be skipped right now. */
    val skip: StateFlow<Skip?> get() = _skip
    val request = MutableStateFlow(first)
    private val _now = MutableStateFlow<TvNowPlaying?>(null)
    /** What's on, and where it is; null until the TV plays. */
    val now: StateFlow<TvNowPlaying?> get() = _now
    private val _note = MutableStateFlow<String?>("Getting it ready…")
    /** What's being done, or what's in the way. */
    val note: StateFlow<String?> get() = _note
    private val _trouble = MutableStateFlow<String?>(null)
    /** Why it can't go on by itself. */
    val trouble: StateFlow<String?> get() = _trouble
    private val _volume = MutableStateFlow<Int?>(null)
    val volume: StateFlow<Int?> get() = _volume
    private val _over = MutableStateFlow(false)
    val over: StateFlow<Boolean> get() = _over
    private val _hasNext = MutableStateFlow(false)

    private sealed interface Wish {
        data object Toggle : Wish; data object Stop : Wish; data object Next : Wish; data object Again : Wish
        class To(val ms: Long) : Wish; class By(val ms: Long) : Wish; class Loud(val by: Int) : Wish; class Play(val r: PlayRequest, val at: Long) : Wish
    }
    private val wishes = Channel<Wish>(Channel.UNLIMITED)
    fun toggle() { wishes.trySend(Wish.Toggle) }
    fun seekTo(ms: Long) { wishes.trySend(Wish.To(ms)) }
    fun seekBy(ms: Long) { wishes.trySend(Wish.By(ms)) }
    fun next() { wishes.trySend(Wish.Next) }
    fun louder(by: Int) { wishes.trySend(Wish.Loud(by)) }
    fun again() { wishes.trySend(Wish.Again) }
    /** (While it's still getting ready nobody listens to wishes: then it just ends.) */
    fun stop() { if (_now.value != null || _trouble.value != null) wishes.trySend(Wish.Stop) else { job.cancel(); tellItToStop() } }
    @Volatile private var told: Job? = null
    private fun tellItToStop() { told = scope.launch(Dispatchers.IO) { runCatching { tv.stop() } } }
    /** It's over, and the TV knows. */
    suspend fun ended() { over.first { it }; told?.join() }
    /** Something else, on the same TV. */
    fun play(r: PlayRequest, at: Long) { wishes.trySend(Wish.Play(r, at)) }

    private val server = CastServer(own)
    private val tried = ArrayList<PlayRequest>()

    /** How it ended with one film. */
    private sealed interface End {
        data object Over : End; data object Stopped : End; data object Lost : End
        class Go(val r: PlayRequest, val at: Long) : End
        class Cant(val why: String, val format: Boolean) : End
    }

    internal val job: Job = scope.launch(Dispatchers.IO) {
        try {
            var r = if (free) safely { world.suited(first) } ?: first else first; var at = from
            while (true) {
                request.value = r; _trouble.value = null; _now.value = null; _skip.value = null
                val end = try { show(r, at) } catch (e: CancellationException) { throw e } catch (e: Renderer.Refused) { End.Cant("${tv.name} doesn't take it (${e.code} ${e.what})".replace(" )", ")"), format = true) } catch (e: IOException) { End.Lost } catch (e: Exception) { world.wrong(e); End.Cant("That didn't work. Try again, or another copy.", format = false) }
                world.left(r)
                when (end) {
                    is End.Go -> { r = end.r; at = end.at; tried.clear() }
                    End.Over -> { _note.value = "Next episode…"; val n = if (_hasNext.value && !world.lastOne()) next(r) else null; if (n == null) break; r = n; at = world.resume(n); tried.clear() }
                    End.Stopped -> break
                    // (Mostly it's been switched off, and that was all: after a while this ends, too.)
                    End.Lost -> { _trouble.value = "${tv.name} doesn't answer. Is it still on, and in the same Wi-Fi?"; when (val w = asked(GONE)) { is End.Go -> { r = w.r; at = w.at } else -> break } }
                    is End.Cant -> {
                        tried += r; val where = _now.value?.positionMs ?: at
                        // (Most often it's the format. There are others.)
                        val o = if (end.format && tried.size < TRIES) { _note.value = "${tv.name} can't play this copy. Trying another one…"; safely { world.other(r, tried) } } else null
                        if (o != null) { r = o; at = where } else { _trouble.value = end.why; when (val w = asked()) { is End.Go -> { r = w.r; at = w.at; tried.clear() } else -> break } }
                    }
                }
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { server.close(); world.left(null); _over.value = true; _note.value = null }
        }
    }

    /** Whatever goes wrong in there: the TV's film doesn't end with it. */
    private suspend fun <T> safely(what: suspend () -> T?): T? = try { what() } catch (e: CancellationException) { throw e } catch (e: Exception) { world.wrong(e); null }
    private suspend fun next(r: PlayRequest) = safely { world.next(r) }

    /** It can't go on by itself: what now? (Nobody says for [patience] seconds: then it's over.) */
    private suspend fun asked(patience: Int = LEFT): End = withTimeoutOrNull(patience * pace) { answer() } ?: End.Stopped
    private suspend fun answer(): End { _note.value = null; while (true) when (val w = wishes.receive()) { Wish.Again -> return End.Go(request.value, world.resume(request.value)); is Wish.Play -> return End.Go(w.r, w.at); Wish.Stop -> return End.Stopped; else -> {} } }

    private suspend fun show(r: PlayRequest, from: Long): End {
        _note.value = "Getting it ready…"
        // (What was meant for the film before. But whoever wanted to stop, or to see something else, still does.)
        while (true) when (val w = wishes.tryReceive().getOrNull() ?: break) { Wish.Stop -> return End.Stopped; is Wish.Play -> return End.Go(w.r, w.at); else -> {} }
        val began = System.currentTimeMillis()
        val words = scope.launchWords(r)
        val f = world.find(r) { _note.value = it } ?: return End.Cant("This copy doesn't answer. Try another one.", format = true)
        val kind = Kind.of(f.head, f.name) ?: return End.Cant("Videos in pieces and live channels can't be sent to a TV like this.", format = false)
        val takes = tv.takes()
        server.give(
            CastServer.Film(kind.typeFor(takes, tv.maker), kind.ending, f.file, f.url),
            withTimeoutOrNull((WORDS_MS - (System.currentTimeMillis() - began)).coerceAtLeast(0)) { words() }?.takeIf { it.isNotEmpty() }?.let { SubtitleParser.toSrt(it).toByteArray() },
        )
        launchNext(r)
        _note.value = "Starting on ${tv.name}…"
        val hint = scope.launch { delay(7 * pace); _note.value = "Starting on ${tv.name}… If it asks whether this device may play something, say yes on the TV." }
        try {
            runCatching { tv.stop() }
            tv.load(server.filmUrl, about(r, f.size))
            start()
            return follow(r, from, f) { hint.cancel() }
        } finally { hint.cancel() }
    }

    /** Some need a moment before they know what they've been given. */
    private suspend fun start() {
        for (n in 1..6) try { return tv.play() } catch (e: Renderer.Refused) { if (n == 6 || e.code !in setOf(701, 705, 716, 500, 501)) throw e; delay(pace / 2) }
    }

    private suspend fun follow(r: PlayRequest, from: Long, f: Found, plays: () -> Unit): End {
        val began = System.currentTimeMillis(); var toGo = from; var sought = 0; var seen = false; var heard = began; var kicked = began
        var at = 0L; var length = 0L; var kept = 0L; var soon = false; var movedAt = 0L
        // A few never say where they are, or how long the film is: then that's reckoned here.
        var tells = false; var reckoned = 0L; var played = 0L; var last = 0L; var measured = false; var soughtAt = 0L; var doubt = false; var skipped = -1L
        /** (On its way to where you were it isn't at the beginning, whatever it says.) */
        fun keep() { if (seen) world.progress(r, if (toGo > 0) toGo else at, length, true) }
        if (_volume.value == null) runCatching { _volume.value = tv.volume() }
        while (true) {
            // What you ask for comes first, right away.
            val w = wishes.within(pace)
            try {
                when (w) {
                    null -> {}
                    // (Nobody waits for the TV's answer to that.)
                    Wish.Stop -> { keep(); tellItToStop(); return End.Stopped }
                    is Wish.Play -> { keep(); return End.Go(w.r, w.at) }
                    Wish.Next -> { next(r)?.let { keep(); return End.Go(it, world.resume(it)) } }
                    Wish.Toggle -> if (_now.value?.playing == true) { tv.pause(); _now.value = _now.value?.copy(playing = false, positionMs = place(), at = System.currentTimeMillis()) } else { tv.play(); _now.value = _now.value?.copy(playing = true, at = System.currentTimeMillis()) }
                    is Wish.To, is Wish.By -> if (seen) {
                        // (Several in a row are one jump.)
                        var to = if (w is Wish.To) w.ms else place() + (w as Wish.By).ms; var more = wishes.tryReceive().getOrNull()
                        while (more is Wish.To || more is Wish.By) { to = if (more is Wish.To) more.ms else to + (more as Wish.By).ms; more = wishes.tryReceive().getOrNull() }
                        if (more != null) wishes.trySend(more)
                        to = to.coerceIn(0, if (length > 0) (length - 2_000).coerceAtLeast(0) else Long.MAX_VALUE)
                        at = to; toGo = 0; reckoned = to; movedAt = System.currentTimeMillis(); _now.value = _now.value?.copy(positionMs = to, at = movedAt); tv.seek(to)
                    }
                    is Wish.Loud -> ((_volume.value ?: tv.volume() ?: 20) + w.by).coerceIn(0, 100).let { tv.volume(it); _volume.value = it }
                    Wish.Again -> tv.play()
                }
            } catch (e: IOException) { /* (not now, it says; or it got lost on the way) */ }
            val s = try { tv.state().also { heard = System.currentTimeMillis() } } catch (e: IOException) {
                val quiet = System.currentTimeMillis() - heard
                if (e is Renderer.Refused) { heard = System.currentTimeMillis(); Renderer.State.LOADING }
                else { if (quiet > LOST * pace) { keep(); return End.Lost }; if (quiet > 6 * pace) _note.value = "${tv.name} doesn't answer…"; continue }
            }
            val t = System.currentTimeMillis()
            when (s) {
                Renderer.State.PLAYING, Renderer.State.PAUSED -> {
                    val p = try { tv.position() } catch (e: IOException) { continue }
                    // Somebody has put on something else, on the TV itself or from another phone.
                    if (seen && p.url != null && p.url.startsWith("http") && p.url != server.filmUrl) { keep(); return End.Stopped }
                    if (!seen) { seen = true; plays() }
                    if (p.ms > 0) tells = true
                    if (last > 0 && s == Renderer.State.PLAYING) { reckoned += t - last; played += t - last }
                    last = t; val silent = !tells && played > 6 * pace; val here = if (silent) reckoned else p.ms
                    if (p.lengthMs > 0) length = p.lengthMs else if (!measured && length == 0L) { measured = true; scope.launch(Dispatchers.IO) { runCatching { f.length() }.getOrNull()?.let { if (length == 0L) length = it } } }
                    // To where you were. (Many only do that once they play, and some not at the first time.)
                    if (toGo > 0) {
                        if (here >= toGo - NEAR_MS || silent && sought > 0) toGo = 0
                        else if (sought >= 5) { if (t - soughtAt > 5 * pace) toGo = 0 }
                        else if (s == Renderer.State.PLAYING && t - soughtAt >= 2 * pace) { sought++; soughtAt = t; runCatching { tv.seek(toGo) }.onSuccess { reckoned = toGo } }
                    }
                    // (At the very end many are at the beginning again before they say they've stopped: only when it's said twice.)
                    val fell = here < 3_000 && at > 10_000 && toGo == 0L && t - movedAt > 3 * pace
                    if (fell && !doubt) { doubt = true; continue }
                    doubt = false
                    // (For a moment after a jump many still say where they were.)
                    if (toGo == 0L && (t - movedAt > 3 * pace || kotlin.math.abs(here - at) < NEAR_MS)) at = here
                    _now.value = TvNowPlaying(r.metaName.ifBlank { r.title }, r.label, r.poster, if (toGo > 0) toGo else at, length, s == Renderer.State.PLAYING, _hasNext.value, t)
                    _note.value = null
                    if (toGo == 0L && t - kept > 5 * pace) { kept = t; world.progress(r, at, length, false) }
                    // (It's offered as long as it's there; what goes by itself goes once.)
                    val offer = if (toGo == 0L && length > 0) world.skip(r, at, length) else null
                    if (offer != null && offer.alone && offer.to != skipped && s == Renderer.State.PLAYING) { skipped = offer.to; wishes.trySend(Wish.To(offer.to)) }
                    _skip.value = offer?.takeIf { !it.alone || skipped != it.to }
                    if (world.asleep()) { keep(); runCatching { tv.stop() }; return End.Stopped }
                    if (!soon && length > 5 * 60_000 && length - at < 3 * 60_000) { soon = true; world.soon(r) }
                }
                Renderer.State.LOADING -> {
                    if (seen) _note.value = "Loading…"
                    if (!seen && t - began > pace * (if (server.askedAt == 0L) COME else LOAD)) return cant()
                }
                Renderer.State.STOPPED, Renderer.State.EMPTY -> {
                    if (seen) {
                        // (It may have been a few seconds more since it last said where it is.)
                        val done = length > 0 && at + (if (_now.value?.playing == true) t - (_now.value?.at ?: t) else 0) >= length - maxOf(20_000, length / 50)
                        if (done) world.progress(r, length, length, true) else keep()
                        return if (done) End.Over else End.Stopped
                    }
                    if (t - began > pace * (if (server.askedAt == 0L) COME else START)) return cant()
                    // (Some have to be told twice.)
                    if (t - kicked > 3 * pace) { kicked = t; runCatching { tv.play() } }
                }
            }
        }
    }

    private fun place(): Long = _now.value?.let { it.positionMs + if (it.playing) System.currentTimeMillis() - it.at else 0 } ?: 0

    private fun cant(): End = when {
        server.askedAt == 0L -> End.Cant("${tv.name} can't get to this device. It has to be in the same network" + (if (world.firewall) ", and Windows' firewall has to let Kinostash through." else "."), format = false)
        server.trouble != null -> End.Cant(server.trouble!! + ". Try another copy.", format = true)
        else -> End.Cant("${tv.name} can't play this copy, or its sound. Try another one.", format = true)
    }

    private fun CoroutineScope.launchWords(r: PlayRequest): suspend () -> List<Cue>? {
        val done = kotlinx.coroutines.CompletableDeferred<List<Cue>?>()
        launch(Dispatchers.IO) { done.complete(try { world.words(r) } catch (e: CancellationException) { null } catch (e: Exception) { null }) }
        return { done.await() }
    }

    private fun launchNext(r: PlayRequest) { _hasNext.value = false; scope.launch(Dispatchers.IO) { val has = runCatching { world.hasNext(r) }.getOrDefault(false); if (request.value === r) _hasNext.value = has } }

    /** What the TV is told about the film. */
    internal fun about(r: PlayRequest, size: Long?): String {
        val film = server.filmUrl; val words = server.wordsUrl; val type = server.film!!.type
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${plain(listOfNotNull(r.metaName.ifBlank { r.title }, r.label).joinToString(" · "))}</dc:title><upnp:class>object.item.videoItem.movie</upnp:class>" +
            (r.poster?.takeIf { it.startsWith("http") && plain(it) == it }?.let { "<upnp:albumArtURI>$it</upnp:albumArtURI>" } ?: "") +
            (if (words != null) "<sec:CaptionInfo sec:type=\"srt\">$words</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">$words</sec:CaptionInfoEx>" else "") +
            "<res protocolInfo=\"http-get:*:$type:${CastServer.FEATURES}\"" + (size?.let { " size=\"$it\"" } ?: "") + (if (words != null) " pv:subtitleFileUri=\"$words\" pv:subtitleFileType=\"SRT\"" else "") + ">$film</res>" +
            (if (words != null) "<res protocolInfo=\"http-get:*:text/srt:*\">$words</res>" else "") + "</item></DIDL-Lite>"
    }

    /** (Without what has a meaning in XML: some take this text apart once too often, and then can't read it.) */
    private fun plain(s: String) = Renderer.escaped(s.replace("&", "and").replace('<', '(').replace('>', ')').replace('"', '\''))

    /** What a file is, by how it begins. */
    internal enum class Kind(val ending: String, vararg val types: String) {
        MKV("mkv", "video/x-matroska", "video/x-mkv", "video/mkv"), MP4("mp4", "video/mp4"), WEBM("webm", "video/webm"), AVI("avi", "video/avi", "video/x-msvideo", "video/x-divx"),
        TS("ts", "video/mpeg", "video/mp2t", "video/vnd.dlna.mpeg-tts"), MPEG("mpg", "video/mpeg"), MOV("mov", "video/quicktime", "video/mp4"), WMV("wmv", "video/x-ms-wmv");

        /** In the words a TV knows: of several for the same thing they often have only one. */
        fun typeFor(takes: Set<String>, maker: String): String =
            types.firstOrNull { it in takes } ?: if (this == MKV && maker.contains("samsung", true)) "video/x-mkv" else types[0]

        companion object {
            fun of(b: ByteArray, name: String?): Kind? {
                fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
                fun hex(vararg v: Int) = b.size >= v.size && v.indices.all { b[it] == v[it].toByte() }
                return when {
                    hex(0x1A, 0x45, 0xDF, 0xA3) -> if (String(b, 0, minOf(b.size, 64), Charsets.ISO_8859_1).contains("webm")) WEBM else MKV
                    at(4, "ftyp") -> if (at(8, "qt  ")) MOV else MP4
                    at(4, "moov") || at(4, "mdat") || at(4, "free") || at(4, "wide") -> MOV
                    at(0, "RIFF") && at(8, "AVI") -> AVI
                    hex(0x47) && b.size > 188 && b[188] == 0x47.toByte() || b.size > 196 && b[4] == 0x47.toByte() && b[196] == 0x47.toByte() -> TS
                    hex(0, 0, 1, 0xBA) || hex(0, 0, 1, 0xB3) -> MPEG
                    hex(0x30, 0x26, 0xB2, 0x75) -> WMV
                    at(0, "#EXTM3U") || at(0, "<?xml") || at(0, "<MPD") -> null
                    // (Damaged at the start, or not a kind that's known here: its name may tell.)
                    else -> entries.firstOrNull { it.ending == name?.substringAfterLast('.', "")?.lowercase() }
                }
            }
        }
    }

    internal companion object {
        const val TRIES = 4
        const val WORDS_MS = 6_000L
        const val NEAR_MS = 15_000L
        /** So many seconds without an answer: it's gone. And so many more until nobody waits for it any longer; or, when it has trouble, for you. */
        const val LOST = 30; const val GONE = 90; const val LEFT = 900
        /** So many seconds it has to come for the film, to get it going, and to load it. */
        const val COME = 15; const val START = 30; const val LOAD = 60
    }
}
