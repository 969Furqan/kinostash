package app.kinostash.android.data

import app.kinostash.android.data.AddonHttp.await
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Reads parts of a video from where a player would: the streaming server, or a link that hands out byte ranges. */
class RangeFile(private val url: String) : FilmIndex.Reader {
    /** How long the file is. (A torrent's isn't known until someone who has it answers: this waits.) */
    suspend fun size(): Long? = get(0, 0) { r ->
        (if (r.code == 206) r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else r.body?.contentLength())?.takeIf { it > 0 }
    }

    override suspend fun read(from: Long, count: Int): ByteArray = get(from, from + count - 1) { r ->
        // (Some servers don't stop where they're told to.)
        val bytes = r.body?.byteStream() ?: return@get ByteArray(0)
        val b = ByteArray(count); var got = 0
        while (got < count) { val n = bytes.read(b, got, count - got); if (n < 0) break; got += n }
        if (got == count) b else b.copyOf(got)
    }

    /** Lets everything from [from] on come in, up to the file's end or until [goOn], told how far it has got, says it's enough. */
    suspend fun skim(from: Long, goOn: (upTo: Long) -> Boolean) = get(from, null) { r ->
        val bytes = r.body?.byteStream() ?: return@get
        val piece = ByteArray(64 * 1024)
        var at = from
        while (goOn(at)) { val n = bytes.read(piece); if (n < 0) break; at += n }
    }

    private suspend fun <T> get(from: Long, to: Long?, read: (Response) -> T): T =
        http.newCall(Request.Builder().url(url).header("Range", "bytes=$from-${to ?: ""}").header("User-Agent", "Kinostash").build()).await { r ->
            // (From the start on, the whole file will do as well.)
            if (r.code != 206 && !(r.code == 200 && from == 0L)) throw IOException("HTTP ${r.code}")
            read(r)
        }

    private companion object {
        /** (Whoever reads decides how long to wait.) */
        val http: OkHttpClient by lazy { AddonClient.http.newBuilder().cache(null).callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build() }
    }
}
