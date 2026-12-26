package app.kinostash.android

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** Writes small .mkv files byte by byte, also the odd ones that tools don't make any more. */
internal object Mkv {
    const val SUBTITLES = 0x11
    const val VIDEO = 1

    fun id(id: Long): ByteArray = (3 downTo 0).map { (id shr (8 * it)).toByte() }.dropWhile { it == 0.toByte() }.toByteArray()
    fun el(id: Long, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArrayOutputStream()) { o, p -> o.write(p); o }.toByteArray()
        return id(id) + ByteArray(8) { i -> if (i == 0) 1 else (body.size.toLong() shr (8 * (7 - i))).toByte() } + body
    }
    fun num(id: Long, v: Long) = el(id, (7 downTo 0).map { (v shr (8 * it)).toByte() }.dropWhile { it == 0.toByte() }.ifEmpty { listOf(0.toByte()) }.toByteArray())
    fun str(id: Long, v: String) = el(id, v.toByteArray())
    fun zlib(b: ByteArray): ByteArray { val d = Deflater(); d.setInput(b); d.finish(); val o = ByteArray(b.size + 100); val n = d.deflate(o); d.end(); return o.copyOf(n) }

    /** How a track is packed: [algorithm] null leaves it out (then it's zlib). */
    fun packing(algorithm: Long?, settings: ByteArray? = null) =
        el(0x6D80, el(0x6240, num(0x5031, 0), num(0x5032, 1), num(0x5033, 0), el(0x5034, algorithm?.let { num(0x4254, it) } ?: ByteArray(0), settings?.let { el(0x4255, it) } ?: ByteArray(0))))

    fun track(number: Int, type: Int, codec: String, private: ByteArray? = null, language: String = "eng", vararg more: ByteArray) = el(
        0xAE, num(0xD7, number.toLong()), num(0x73C5, number.toLong()), num(0x83, type.toLong()), num(0x9C, 0), str(0x22B59C, language), str(0x86, codec), private?.let { el(0x63A2, it) } ?: ByteArray(0), *more,
    )
    /** (VP8 needs nothing told about it.) */
    fun film(number: Int = 1) = track(number, VIDEO, "V_VP8", null, "und", el(0xE0, num(0xB0, 64), num(0xBA, 36)))

    fun file(name: String, data: ByteArray, mime: String = "application/x-truetype-font") = el(0x61A7, str(0x466E, name), str(0x4660, mime), el(0x465C, data), num(0x46AE, 1))

    private fun block(track: Int, ms: Int, flags: Int, data: ByteArray) = byteArrayOf(if (track < 0x80) (0x80 or track).toByte() else (0x40 or (track shr 8)).toByte()) +
        (if (track < 0x80) ByteArray(0) else byteArrayOf(track.toByte())) + byteArrayOf((ms shr 8).toByte(), ms.toByte(), flags.toByte()) + data
    /** A picture, [ms] into its cluster. */
    fun picture(ms: Int, track: Int = 1) = el(0xA3, block(track, ms, 0x80, ByteArray(40) { it.toByte() }))
    /** Something that's on for a while. */
    fun line(track: Int, ms: Int, length: Int, data: ByteArray) = el(0xA0, el(0xA1, block(track, ms, 0, data)), num(0x9B, length.toLong()))
    fun cluster(ms: Long, vararg blocks: ByteArray) = el(0x1F43B675, num(0xE7, ms), *blocks)

    private val HEAD = el(0x1A45DFA3, num(0x4286, 1), num(0x42F7, 1), num(0x42F2, 4), num(0x42F3, 8), str(0x4282, "matroska"), num(0x4287, 4), num(0x4285, 2))
    private fun info(seconds: Int) = el(0x1549A966, num(0x2AD7B1, 1_000_000), el(0x4489, java.nio.ByteBuffer.allocate(8).putDouble(seconds * 1_000.0).array()))
    private val INFO = info(60)
    fun mkv(tracks: List<ByteArray>, vararg rest: ByteArray): ByteArray = HEAD + el(0x18538067, INFO, el(0x1654AE6B, *tracks.toTypedArray()), *rest)

    /** With an index, so that one can jump around in it: a cluster for each second. */
    fun mkvWithIndex(tracks: List<ByteArray>, files: ByteArray, clusters: List<ByteArray>, seconds: Int = 60): ByteArray {
        val info = info(seconds)
        fun index(at: List<Long>) = el(0x1C53BB6B, *at.mapIndexed { s, pos ->
            el(0xBB, num(0xB3, s * 1_000L), el(0xB7, num(0xF7, 1), el(0xF1, java.nio.ByteBuffer.allocate(8).putLong(pos).array())))
        }.toTypedArray())
        val described = el(0x1654AE6B, *tracks.toTypedArray())
        var pos = info.size + described.size + files.size + index(clusters.map { 0L }).size.toLong()
        val at = clusters.map { c -> pos.also { pos += c.size } }
        return HEAD + el(0x18538067, info, described, files, index(at), *clusters.toTypedArray())
    }
    /** A film with H.264 pictures and AAC sound, as those from streaming services are: [seconds] long, each second its own cluster of about [size] bytes. */
    fun series(seconds: Int, size: Int, seed: Int = 1): Pair<ByteArray, List<ByteArray>> {
        val r = java.util.Random(seed.toLong())
        // (A picture is made of parts, each with its length before it.)
        fun shot(key: Boolean, n: Int): ByteArray { val o = ByteArrayOutputStream(); var left = n; while (left > 0) { val k = minOf(left, 1 + r.nextInt(n)); val b = ByteArray(k).also(r::nextBytes); b[0] = if (key) 0x65 else 0x41; o.write(java.nio.ByteBuffer.allocate(4).putInt(k).array()); o.write(b); left -= k }; return o.toByteArray() }
        val clusters = (0 until seconds).map { s ->
            val parts = ArrayList<Pair<Int, ByteArray>>()
            for (i in 0 until 24) parts += i * 1000 / 24 to el(0xA3, block(1, i * 1000 / 24, if (i == 0) 0x80 else 0, shot(i == 0, if (i == 0) size / 4 else size * 3 / 4 / 30)))
            for (i in 0 until 46) parts += i * 1000 / 46 to el(0xA3, block(2, i * 1000 / 46, 0x80, ByteArray(size / 5 / 46).also(r::nextBytes)))
            cluster(s * 1_000L, *parts.sortedBy { it.first }.map { it.second }.toTypedArray())
        }
        val avc = "0164000affe1001a6764000aac761111fe7c04400000030040000003008 3c48961180100076 8e8438392c8b0fdf8f800".replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val tracks = listOf(track(1, VIDEO, "V_MPEG4/ISO/AVC", avc, "und", el(0xE0, num(0xB0, 64), num(0xBA, 36))), track(2, 2, "A_AAC", byteArrayOf(0x12, 0x10), "eng", el(0xE1, el(0xB5, java.nio.ByteBuffer.allocate(8).putDouble(44_100.0).array()), num(0x9F, 2))))
        return mkvWithIndex(tracks, ByteArray(0), clusters, seconds) to clusters
    }

    fun attachments(vararg files: ByteArray) = el(0x1941A469, *files)

    val ASS_HEADER = """
        [Script Info]
        ScriptType: v4.00+
        PlayResX: 640
        PlayResY: 360

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
        Style: Default,Test font,40,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,20,1

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    """.trimIndent() + "\n"
}
