package app.kinostash.android

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.Collections
import kotlin.concurrent.thread

/** A TV that isn't one: says who it is, is told what to play, fetches it the way the real ones do, and has their habits. */
class PretendTv(val name: String = "Living Room", private val maker: String = "LG Electronics", private val takes: String = "http-get:*:video/mp4:*,http-get:*:video/x-matroska:*", private val description: (PretendTv) -> String = PretendTv::usual) : Closeable {
    private val home = InetAddress.getByName("127.0.0.1")
    private val http = MockWebServer()
    private val udp = DatagramSocket(InetSocketAddress(home, 0))
    val port get() = udp.localPort
    val web get() = "http://127.0.0.1:${http.port}"

    /** Everything it was told, in order: "Play", "Seek 0:01:30" … */
    val told: MutableList<String> = Collections.synchronizedList(ArrayList())
    /** What it was answered when it came for the film: the headers of the last answer, by name. */
    @Volatile var answered: Map<String, String> = emptyMap()
    @Volatile var fetched = 0L; @Volatile var words: String? = null
    @Volatile var about = ""; @Volatile var url: String? = null
    @Volatile var state = "NO_MEDIA_PRESENT"
    @Volatile var length = 600_000L
    @Volatile var volume = 20
    /** How fast its clock goes. */
    @Volatile var speed = 1.0
    private var at = 0.0; private var since = System.nanoTime()

    // Its habits.
    @Volatile var deafSeeks = 0; @Volatile var earlyPlays = 0; @Volatile var comes = true; @Volatile var answers = true; @Volatile var tellsLength = true; @Volatile var tellsPlace = true; @Volatile var looksFirst = 0L
    @Volatile var cant: (String) -> Boolean = { false }

    @get:Synchronized val position: Long get() { val now = System.nanoTime(); if (state == "PLAYING") at = (at + (now - since) / 1e6 * speed).coerceAtMost(length.toDouble()); since = now; if (at >= length && state == "PLAYING") { state = "STOPPED"; at = 0.0 }; return at.toLong() }
    @Synchronized fun jump(ms: Long) { position; at = ms.toDouble() }

    init {
        http.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = reply(request) }
        http.start(home, 0)
        thread(isDaemon = true, name = "pretend-tv") {
            val b = ByteArray(2048)
            while (!udp.isClosed) runCatching {
                val p = DatagramPacket(b, b.size); udp.receive(p); val q = String(p.data, 0, p.length)
                if (!answers || !q.startsWith("M-SEARCH")) return@runCatching
                val st = q.lines().first { it.startsWith("ST:") }.substringAfter(':').trim()
                val a = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLocation: $web/desc.xml\r\nSERVER: Linux/4.4 UPnP/1.0 PretendTv/1.0\r\nST: $st\r\nUSN: uuid:$name::$st\r\n\r\n".toByteArray()
                udp.send(DatagramPacket(a, a.size, p.socketAddress))
            }
        }
    }

    private fun reply(x: RecordedRequest): MockResponse {
        val body = x.body.readUtf8()
        if (!answers) { Thread.sleep(3_000); return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START) }
        fun say(code: Int, text: String) = MockResponse().setResponseCode(code).setBody(text).setHeader("Content-Type", "text/xml")
        if (x.method == "GET") return if (x.path == "/desc.xml") say(200, description(this)) else say(404, "")
        val (service, action) = x.getHeader("SOAPACTION").orEmpty().trim('"').split('#').let { it[0] to it.getOrElse(1) { "" } }
        fun word(n: String) = Regex("<$n>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1).orEmpty().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
        fun ok(vararg say: Pair<String, String>) = say(200, "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:${action}Response xmlns:u=\"$service\">" + say.joinToString("") { (k, v) -> "<$k>$v</$k>" } + "</u:${action}Response></s:Body></s:Envelope>")
        fun no(code: Int, what: String) = say(500, "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>$code</errorCode><errorDescription>$what</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>")
        return when (action) {
            "SetAVTransportURI" -> { url = word("CurrentURI"); about = word("CurrentURIMetaData"); told += "Load"; if (looksFirst > 0) Thread.sleep(looksFirst); state = "STOPPED"; synchronized(this) { at = 0.0 }; ok() }
            "Play" -> {
                told += "Play"
                if (earlyPlays > 0 || url == null) { earlyPlays--; no(701, "Transition not available") } else {
                    if (state == "PAUSED_PLAYBACK") { position; since = System.nanoTime(); state = "PLAYING" } else if (state != "PLAYING") thread(isDaemon = true) { fetch() }
                    ok()
                }
            }
            "Pause" -> { told += "Pause"; if (state != "PLAYING") no(701, "Transition not available") else { position; state = "PAUSED_PLAYBACK"; ok() } }
            "Stop" -> { told += "Stop"; state = "STOPPED"; synchronized(this) { at = 0.0 }; ok() }
            "Seek" -> { val t = word("Target"); told += "Seek $t"; if (deafSeeks > 0) { deafSeeks--; ok() } else { val (h, m, s) = t.split(':').map { it.toLong() }; jump(((h * 60 + m) * 60 + s) * 1000); ok() } }
            "GetTransportInfo" -> { position; ok("CurrentTransportState" to state, "CurrentTransportStatus" to "OK", "CurrentSpeed" to "1") }
            "GetPositionInfo" -> { val p = position; val c = { ms: Long -> "%d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000) }; ok("Track" to "1", "TrackDuration" to if (tellsLength) c(length) else "NOT_IMPLEMENTED", "TrackMetaData" to "", "TrackURI" to url.orEmpty().replace("&", "&amp;"), "RelTime" to if (tellsPlace) c(p) else "0:00:00", "AbsTime" to "NOT_IMPLEMENTED") }
            "GetVolume" -> ok("CurrentVolume" to "$volume")
            "SetVolume" -> { volume = word("DesiredVolume").toInt(); told += "Volume $volume"; ok() }
            "GetProtocolInfo" -> ok("Source" to "", "Sink" to takes)
            else -> no(401, "Invalid Action")
        }
    }

    /** First what it is, then the beginning, then the end (where many files have what's needed to jump), then on from the beginning. */
    private fun fetch() {
        val from = url ?: return; if (!comes) return
        state = "TRANSITIONING"
        fun get(range: String?, method: String = "GET", most: Int = 200_000): ByteArray? = runCatching {
            val c = URI(from).toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection; c.requestMethod = method; range?.let { c.setRequestProperty("Range", it) }; c.setRequestProperty("getcaptionInfo.sec", "1")
            if (c.responseCode !in 200..299) return null
            answered = c.headerFields.filterKeys { it != null }.mapValues { it.value.first() } + ("code" to "${c.responseCode}")
            if (method == "HEAD") ByteArray(0) else c.inputStream.use { it.readNBytes(most) }.also { fetched += it.size }
        }.getOrNull()
        val good = get(null, "HEAD") != null && get("bytes=0-") != null && get("bytes=-500") != null && get("bytes=1000-1999")?.size == 1000
        Regex("CaptionInfoEx[^>]*>([^<]+)<").find(about)?.let { m -> words = runCatching { URI(m.groupValues[1]).toURL().openConnection(java.net.Proxy.NO_PROXY).getInputStream().use { String(it.readBytes()) } }.getOrNull() }
        if (url != from || state != "TRANSITIONING") return
        if (!good || cant(from)) { state = "STOPPED"; return }
        synchronized(this) { since = System.nanoTime(); at = 0.0 }; state = "PLAYING"
    }

    override fun close() { runCatching { http.shutdown() }; udp.close() }

    companion object {
        fun service(kind: String, control: String) = "<service><serviceType>urn:schemas-upnp-org:service:$kind:1</serviceType><serviceId>urn:upnp-org:serviceId:$kind</serviceId><SCPDURL>/$kind.xml</SCPDURL><controlURL>$control</controlURL><eventSubURL>/$kind/event</eventSubURL></service>"
        fun usual(t: PretendTv) = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device><dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>" +
            "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>${t.name.replace("&", "&amp;")}</friendlyName><manufacturer>${t.maker}</manufacturer><modelName>TV-1</modelName><UDN>uuid:${t.name.hashCode()}</UDN><serviceList>" +
            service("RenderingControl", "/RenderingControl/control") + service("ConnectionManager", "/ConnectionManager/control") + service("AVTransport", "/AVTransport/control") + "</serviceList></device></root>"
    }
}
