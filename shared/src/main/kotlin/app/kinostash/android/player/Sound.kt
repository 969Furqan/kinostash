package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.StreamItem
import app.kinostash.android.ui.MetaCache

/** What a film or show should sound like: as you chose for it while watching, else by your setting (the original, or a language). */
object Sound {
    /** For [metaId], of which there are these [copies]: they tell what it was made in (see [SoundWish.original]), which is remembered. [from]: the countries it's from, when they're at hand. */
    fun wish(type: String?, metaId: String?, copies: List<StreamItem>, from: List<String>? = null): SoundWish {
        if (metaId.isNullOrBlank()) return SoundWish(language(null), SoundWish.original(emptyList(), copies))
        val known = TrackMemory.original(metaId)
        // The more copies, the surer.
        if (known != null && known.second >= copies.size) return SoundWish(language(metaId), known.first)
        val countries = from ?: type?.let { MetaCache.get(it, metaId) }?.countries.orEmpty()
        val found = SoundWish.original(countries, copies)
        if (found.isNotEmpty()) TrackMemory.rememberOriginal(metaId, found, copies.size)
        return SoundWish(language(metaId), found.ifEmpty { known?.first.orEmpty() })
    }

    /** The languages of the sound track to play, the best first; empty: the one its file begins with. */
    fun tracks(metaId: String): List<String> = SoundWish(language(metaId), TrackMemory.original(metaId)?.first.orEmpty()).tracks

    private fun language(metaId: String?): String? = knownLanguage(metaId?.let(TrackMemory::audio)) ?: knownLanguage(Core.settings.soundLanguage.ifBlank { null })

    /** You picked [stream] yourself: one in another language than you'd get says what you want for this title. (Not one that has that, too.) */
    fun picked(metaId: String, stream: StreamItem) {
        if (metaId.isBlank()) return
        val original = TrackMemory.original(metaId)?.first.orEmpty()
        val said = stream.sound
        when {
            SoundWish(language(metaId), original).fit(stream) >= SoundWish.AMONG -> Unit
            SoundWish(language(null), original).fit(stream) >= SoundWish.AMONG -> TrackMemory.forgetAudio(metaId) // back to your setting
            said.languages.size == 1 && !said.several && !said.original -> TrackMemory.rememberAudio(metaId, said.languages.first())
        }
    }
}
