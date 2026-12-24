package app.kinostash.desktop

import java.nio.ByteBuffer

/**
 * The picture of a paused film. VLC draws it anew twelve times a second all the same, for nothing: with what it took to copy it and
 * put it on the screen, a third of a core. A picture that's the one on the screen already isn't shown again, and while the film is
 * paused VLC's drawing thread rests after each. It has to be there when VLC is asked for something, though: see [wake].
 */
internal class StillPicture(private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Object()
    private var askedAt = now()

    /** VLC is about to be asked for something (to play on, to jump…): that waits for its drawing thread, so this one goes back to work. */
    fun wake() = synchronized(lock) { askedAt = now(); lock.notifyAll() }

    /** Called on VLC's drawing thread, with the film paused and the same picture again. Not for a while after VLC was asked for something: it may still be at it. */
    fun rest() = synchronized(lock) { if (now() - askedAt >= SETTLES_MS) lock.wait(REST_MS) }

    companion object {
        const val SETTLES_MS = 1_500L
        /** Something may be asked of VLC without [wake], after all: then it waits this long at most. */
        const val REST_MS = 400L

        /** [new] is the picture in [shown]. (Mostly the first few bytes tell: a film's pictures are rarely the same.) */
        fun same(new: ByteBuffer, shown: ByteBuffer): Boolean {
            val a = new.duplicate(); val b = shown.duplicate(); a.rewind(); b.clear()
            val n = minOf(a.remaining(), b.remaining())
            a.limit(n); b.limit(n)
            return n > 0 && a.mismatch(b) == -1
        }
    }
}
