package app.kinostash.android

import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory

/** As if these had been watched on another device: finished ones are marks, of the others the last one is where you are. */
fun WatchHistory.arrives(vararg all: WatchEntry) = all.groupBy { it.metaId }.forEach { (id, l) ->
    fromElsewhere(id, l.filter { it.finished }, emptySet(), l.filter { !it.finished }.maxByOrNull { it.updatedAt }, null)
}
