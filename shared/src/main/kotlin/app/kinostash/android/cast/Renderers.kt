package app.kinostash.android.cast

import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonHttp.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A television (or another player) in the home network that plays what it's told to, without an app on it. Most can: it's an old
 * agreement between their makers (DLNA; Samsung's, LG's, Sony's, Panasonic's, Philips' … all follow it). [address]: where it is.
 */
class Renderer internal constructor(
    val id: String, val name: String, val maker: String, val model: String, val address: InetAddress,
    private val transport: String, private val rendering: String?, private val connection: String?,
) {
    /** What it said no with: [code] is one of the agreement's. */
    class Refused(val code: Int, val what: String) : IOException("$code $what")

    enum class State { PLAYING, PAUSED, STOPPED, LOADING, EMPTY }

    /** Where it is in what it plays; [lengthMs] 0: it doesn't say. */
    class Position(val ms: Long, val lengthMs: Long, val url: String?)

    /** (Many look at the film before they answer, and some ask you first whether they may.) */
    suspend fun load(url: String, about: String) { ask(transport, TRANSPORT, "SetAVTransportURI", "CurrentURI" to url, "CurrentURIMetaData" to about, with = patient) }
    suspend fun play() { av("Play", "Speed" to "1") }
    suspend fun pause() { av("Pause") }
    suspend fun stop() { av("Stop") }
    suspend fun seek(ms: Long) { av("Seek", "Unit" to "REL_TIME", "Target" to clock(ms)) }

    suspend fun state(): State {
        val r = ask(transport, TRANSPORT, "GetTransportInfo", with = quick)
        return when (r["CurrentTransportState"]?.uppercase()) {
            "PLAYING", "RECORDING" -> State.PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING" -> State.PAUSED
            "TRANSITIONING" -> State.LOADING
            "NO_MEDIA_PRESENT" -> State.EMPTY
            else -> State.STOPPED
        }
    }

    suspend fun position(): Position {
        val r = ask(transport, TRANSPORT, "GetPositionInfo", with = quick)
        return Position(ms(r["RelTime"]) ?: ms(r["AbsTime"]) ?: 0, ms(r["TrackDuration"]) ?: 0, r["TrackURI"])
    }

    /** From 0 to 100; null: it doesn't say. */
    suspend fun volume(): Int? = rendering?.let { ask(it, RENDERING, "GetVolume", "Channel" to "Master")["CurrentVolume"]?.trim()?.toIntOrNull() }
    suspend fun volume(to: Int) { rendering?.let { ask(it, RENDERING, "SetVolume", "Channel" to "Master", "DesiredVolume" to to.coerceIn(0, 100).toString()) } }

    /** The kinds of files it says it takes ("video/x-matroska"); none when it doesn't say. */
    suspend fun takes(): Set<String> {
        val sink = connection?.let { runCatching { ask(it, CONNECTION, "GetProtocolInfo", instance = false)["Sink"] }.getOrNull() }.orEmpty()
        return sink.split(',').mapNotNull { it.trim().split(':').getOrNull(2)?.lowercase()?.takeIf { t -> '/' in t } }.toSet()
    }

    private suspend fun av(action: String, vararg say: Pair<String, String>) = ask(transport, TRANSPORT, action, *say)

    companion object {
        private const val TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val CONNECTION = "urn:schemas-upnp-org:service:ConnectionManager:1"
        private val XML = "text/xml; charset=\"utf-8\"".toMediaType()
        // (Never through a proxy, and nothing kept: it's a device in the same house.)
        private val http: OkHttpClient by lazy { AddonClient.http.newBuilder().cache(null).proxy(java.net.Proxy.NO_PROXY).connectTimeout(3, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build() }
        private val quick: OkHttpClient by lazy { http.newBuilder().readTimeout(5, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS).build() }
        private val patient: OkHttpClient by lazy { http.newBuilder().readTimeout(40, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build() }

        fun escaped(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").filter { it >= ' ' || it == '\n' || it == '\t' }

        fun clock(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) }

        /** "1:02:03", "00:42:10.500"; null for "NOT_IMPLEMENTED" and the like. */
        fun ms(clock: String?): Long? {
            val p = clock?.trim()?.substringBefore('.')?.split(':')?.map { it.toLongOrNull() ?: return null } ?: return null
            if (p.size != 3 || p.any { it < 0 }) return null
            return ((p[0] * 60 + p[1]) * 60 + p[2]) * 1000 + ((clock.substringAfter('.', "").take(3).padEnd(3, '0').toLongOrNull()) ?: 0)
        }

        private suspend fun ask(url: String, service: String, action: String, vararg say: Pair<String, String>, instance: Boolean = true, with: OkHttpClient = http): Map<String, String> {
            val words = (if (instance) listOf("InstanceID" to "0") else emptyList()) + say
            val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
                "<u:$action xmlns:u=\"$service\">" + words.joinToString("") { (k, v) -> "<$k>${escaped(v)}</$k>" } + "</u:$action></s:Body></s:Envelope>"
            val q = Request.Builder().url(url).header("SOAPACTION", "\"$service#$action\"").header("User-Agent", AGENT).post(body.toByteArray().toRequestBody(XML)).build()
            return with.newCall(q).await { r ->
                val said = r.body?.source()?.let { it.request(MOST); it.buffer.readUtf8(minOf(it.buffer.size, MOST)) }.orEmpty()
                val root = parsed(said)
                if (!r.isSuccessful) {
                    val all = root?.all().orEmpty()
                    throw Refused(all.firstOrNull { it.name() == "errorCode" }?.textContent?.trim()?.toIntOrNull() ?: r.code, all.firstOrNull { it.name() == "errorDescription" }?.textContent?.trim().orEmpty())
                }
                root?.all().orEmpty().filter { e -> e.children().isEmpty() }.associate { it.name() to it.textContent.trim() }
            }
        }

        /** The device that's described at [location], when it's one of these. It has to be where the answer came from: [from]. */
        internal suspend fun at(location: String, from: InetAddress): Renderer? {
            val url = location.toHttpUrlOrNull()?.takeIf { it.host == from.hostAddress } ?: return null
            val text = http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).await { r -> if (r.isSuccessful) r.body?.source()?.let { it.request(MOST); it.buffer.readUtf8(minOf(it.buffer.size, MOST)) } else null } ?: return null
            val root = parsed(text) ?: return null
            // (A device can be inside another: a TV that's a server, too.)
            for (device in root.all().filter { it.name() == "device" }) {
                val services = device.children("serviceList").flatMap { it.children("service") }
                val base = root.children("URLBase").firstOrNull()?.textContent?.trim()?.toHttpUrlOrNull()?.takeIf { it.host == url.host } ?: url
                fun control(kind: String) = services.firstOrNull { it.children("serviceType").firstOrNull()?.textContent.orEmpty().substringBeforeLast(':').endsWith(kind) }
                    ?.children("controlURL")?.firstOrNull()?.textContent?.trim()?.let(base::resolve)?.takeIf { it.host == url.host }?.toString()
                val transport = control(":AVTransport") ?: continue
                fun said(what: String) = device.children(what).firstOrNull()?.textContent?.trim().orEmpty().take(80)
                return Renderer(said("UDN").ifBlank { url.toString() }, said("friendlyName").ifBlank { said("modelName") }.ifBlank { url.host }, said("manufacturer"), said("modelName"), from, transport, control(":RenderingControl"), control(":ConnectionManager"))
            }
            return null
        }

        private const val MOST = 1L shl 20
        private const val AGENT = "Kinostash UPnP/1.0"

        private fun parsed(xml: String): Element? = runCatching {
            val f = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                // Nothing from outside gets in with it.
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                isExpandEntityReferences = false
            }
            if ("<!DOCTYPE" in xml || "<!ENTITY" in xml) return null
            f.newDocumentBuilder().apply { setErrorHandler(null) }.parse(xml.substring(xml.indexOf('<')).byteInputStream()).documentElement
        }.getOrNull()

        private fun Element.name(): String = localName ?: tagName.substringAfter(':')
        private fun Element.children(name: String? = null): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { name == null || it.name() == name }
        private fun Element.all(): List<Element> = listOf(this) + children().flatMap { it.all() }
    }
}

/** Finds the [Renderer]s in the home network. */
object Renderers {
    private const val GROUP = "239.255.255.250"
    private val KINDS = listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1")

    /** This device's addresses in networks at home (not the one of a VPN or the mobile network). */
    fun homes(): List<Pair<NetworkInterface, Inet4Address>> = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { runCatching { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }.getOrDefault(false) }
            .flatMap { n -> n.inetAddresses.asSequence().filterIsInstance<Inet4Address>().map { n to it } }.toList()
            // (Hardly anybody has other addresses at home. Then these will have to do.)
            .let { all -> all.filter { (_, a) -> a.isSiteLocalAddress || a.isLinkLocalAddress }.ifEmpty { all } }
    }.getOrDefault(emptyList())

    /**
     * Asks who's there for [ms]; [found] is told of each as soon as it has said who it is. [also]: where one was before (it's asked
     * by itself, too: some routers don't pass on what's meant for all).
     */
    suspend fun look(ms: Long = 4_000, also: Collection<InetAddress> = emptyList(), port: Int = 1900, homes: List<Pair<NetworkInterface?, InetAddress>> = homes(), found: (Renderer) -> Unit) = withContext(Dispatchers.IO) {
        val seen = java.util.Collections.synchronizedSet(HashSet<String>())
        coroutineScope {
            homes.map { (net, own) -> async {
                val s = runCatching { java.net.MulticastSocket(InetSocketAddress(own, 0)) }.getOrNull() ?: return@async
                s.use {
                    runCatching { if (net != null) s.networkInterface = net }; runCatching { s.timeToLive = 4 }; s.soTimeout = 250
                    val until = System.nanoTime() + ms * 1_000_000
                    val jobs = ArrayList<Job>()
                    // (Three times: nobody notices when one of these gets lost.)
                    jobs += launch { for (wait in longArrayOf(0, 300, 900)) { kotlinx.coroutines.delay(wait); ask(s, port, also) } }
                    val b = ByteArray(8192)
                    while (isActive && System.nanoTime() < until) {
                        val p = DatagramPacket(b, b.size)
                        try { s.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: IOException) { break }
                        val location = said(String(p.data, 0, p.length, Charsets.ISO_8859_1), "location") ?: continue
                        if (!seen.add("${p.address.hostAddress} $location")) continue
                        val from = p.address
                        jobs += launch { runCatching { Renderer.at(location, from) }.getOrNull()?.let { r -> if (seen.add(r.id)) found(r) } }
                    }
                    jobs.forEach { it.join() }
                }
            } }.awaitAll()
        }
    }

    private fun ask(s: DatagramSocket, port: Int, also: Collection<InetAddress>) {
        for (kind in KINDS) for (to in listOf(InetAddress.getByName(GROUP)) + also) {
            val q = "M-SEARCH * HTTP/1.1\r\nHOST: $GROUP:$port\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $kind\r\n\r\n".toByteArray()
            runCatching { s.send(DatagramPacket(q, q.size, to, port)) }
        }
    }

    /** What an answer says under [name]. */
    internal fun said(answer: String, name: String): String? = answer.lineSequence().firstOrNull { it.substringBefore(':').trim().equals(name, true) }?.substringAfter(':')?.trim()?.ifBlank { null }
}
