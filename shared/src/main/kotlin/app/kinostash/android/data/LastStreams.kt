package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/** Which stream you last played for each video, so the streams list can show it first. */
class LastStreams(platform: Platform) {
    private val file = File(platform.profileDir, "last_streams.json")
    private val _byVideo = MutableStateFlow(runCatching {
        val o = JSONObject(file.readText()); o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap()))
    /** videoId → stream key (insertion order: oldest first). */
    val byVideo: StateFlow<Map<String, String>> = _byVideo

    @Synchronized fun record(videoId: String, stream: StreamItem?) {
        val key = stream?.key?.takeIf { it.isNotEmpty() } ?: return
        val next = LinkedHashMap(_byVideo.value).apply { remove(videoId); put(videoId, key) }
        while (next.size > MAX) next.remove(next.keys.first())
        _byVideo.value = next
        runCatching { file.writeAtomic(JSONObject(next as Map<*, *>).toString()) }
    }

    companion object {
        const val MAX = 300

        /** [list] with the stream last played ([lastKey]) moved to the front; otherwise unchanged. */
        fun pinFirst(list: List<StreamItem>, lastKey: String?): List<StreamItem> {
            lastKey ?: return list
            val i = list.indexOfFirst { it.key == lastKey }
            return if (i <= 0) list else listOf(list[i]) + list.subList(0, i) + list.subList(i + 1, list.size)
        }
    }
}
