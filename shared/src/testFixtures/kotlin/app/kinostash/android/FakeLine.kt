package app.kinostash.android

import app.kinostash.android.groups.GroupEvent
import app.kinostash.android.groups.GroupLive
import app.kinostash.android.groups.Party
import app.kinostash.android.groups.PartyLine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** A group inside the test: what a player says is known to everyone at once. [now]: the time everyone goes by. */
class FakeLine(private val now: () -> Long) : PartyLine {
    override val myId = "me"
    override val myName = "Me"
    override val live = MutableStateFlow(mapOf(GROUP to GroupLive(connected = true)))
    override val events = MutableSharedFlow<GroupEvent>(extraBufferCapacity = 64)
    /** Everything this device said about the party, and everything else it said. */
    val said = CopyOnWriteArrayList<Party>()
    val words = CopyOnWriteArrayList<String>()
    val toasts = CopyOnWriteArrayList<String>()
    val party get() = live.value.getValue(GROUP).party

    override fun relayNow() = now()
    override fun putParty(groupId: String, p: Party) { said += p; know(p) }
    override fun endParty(groupId: String) = know(null)
    override fun send(groupId: String, type: String, data: JSONObject) { words += type }
    override fun platformToast(text: String) { toasts += text }

    fun know(p: Party?) { live.value = mapOf(GROUP to GroupLive(connected = true, party = p)) }
    /** The party [id] of [host] ("me", or a friend) at [at], as it was started. */
    fun begin(id: String, host: String, at: Long, playing: Boolean = true, everyone: Boolean = true, after: String? = null) =
        know(Party(id, host, host, "Film", "movie", "tt1", "tt1", "Film", null, null, null, playing, at, now(), 1f, everyone, after = after))
    /** A friend plays, pauses or jumps. */
    fun friend(playing: Boolean? = null, to: Long? = null) = party!!.let { p ->
        know(p.copy(playing = playing ?: p.playing, positionMs = to ?: p.expectedAt(now()), at = now(), rev = p.rev + 1, act = "friend ${p.rev}", auto = false))
    }
    fun friendSays(type: String, data: JSONObject = JSONObject()) { events.tryEmit(GroupEvent(GROUP, type, "friend", "Friend", data, now())) }

    companion object { const val GROUP = "g" }
}
