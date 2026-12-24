package app.kinostash.android.data

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Stremio's format for which episodes of a series are watched (library item `state.watched`),
 * compatible with stremio-core's `WatchedBitField`:
 *
 *   "<anchor video id>:<anchor length>:<base64(zlib(bits))>"
 *
 * Bit i is video i in Stremio's episode order (season, episode, release date), least significant
 * bit first. The anchor (last watched video and its position) lets the bits be shifted when new
 * episodes are inserted before it.
 */
object WatchedBitfield {
    /** Video ids in the order Stremio uses for the bitfield. */
    fun stremioOrder(videos: List<Video>): List<String> {
        fun info(v: Video) = if (v.season != null && v.episode != null) v.season.toLong() to v.episode.toLong() else Long.MIN_VALUE to Long.MIN_VALUE
        return videos.sortedWith(
            compareBy<Video>({ info(it).first }, { info(it).second }, { it.releasedAt ?: Long.MIN_VALUE }),
        ).map { it.id }
    }

    /** Watched video ids, or null if [serialized] can't be read (with these [videoIds]: the last watched one isn't among them). */
    fun decode(serialized: String, videoIds: List<String>): Set<String>? = runCatching {
        val parts = serialized.split(':').toMutableList()
        if (parts.size < 3) return null
        val packed = parts.removeAt(parts.lastIndex)
        val anchorLength = parts.removeAt(parts.lastIndex).toInt()
        val anchorVideo = parts.joinToString(":")
        val bytes = inflate(Base64.getDecoder().decode(packed))
        fun bit(i: Int) = i >= 0 && i / 8 < bytes.size && (bytes[i / 8].toInt() shr (i % 8)) and 1 == 1
        val anchorIdx = videoIds.indexOf(anchorVideo)
        if (anchorIdx < 0) return null
        val offset = anchorLength - anchorIdx - 1
        videoIds.indices.filter { i -> bit(i + offset) }.map { videoIds[it] }.toSet()
    }.getOrNull()

    fun encode(watched: Set<String>, videoIds: List<String>): String {
        val bytes = ByteArray((videoIds.size + 7) / 8)
        videoIds.forEachIndexed { i, id -> if (id in watched) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte() }
        val last = videoIds.indices.lastOrNull { videoIds[it] in watched } ?: 0
        val anchor = videoIds.getOrNull(last) ?: "undefined"
        return "$anchor:${last + 1}:" + Base64.getEncoder().encodeToString(deflate(bytes))
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(6) // zlib format, as stremio-core
        d.setInput(data); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun inflate(data: ByteArray): ByteArray {
        val i = Inflater()
        i.setInput(data)
        val out = ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!i.finished()) {
            val n = i.inflate(buf)
            if (n == 0 && (i.needsInput() || i.needsDictionary())) break
            out.write(buf, 0, n)
        }
        i.end()
        return out.toByteArray()
    }
}
