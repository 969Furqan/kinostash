package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.AnimeIds
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.StreamItem
import app.kinostash.android.ui.MetaCache

/** What a film or show should sound like: as you chose for it while watching, else by your setting (the original, or a language). */
object Sound {
    /** For [metaId], of which there are these [copies]: they tell what it was made in (see [SoundWish.original]), which is remembered. [of]: its page, when that's at hand. */
    fun wish(type: String?, metaId: String?, copies: List<StreamItem>, of: MetaDetail? = null): SoundWish {
        if (metaId.isNullOrBlank()) return wish(null, SoundWish.original(emptyList(), copies))
        val known = TrackMemory.original(metaId)
        // The more copies, the surer.
        if (known != null && known.second >= copies.size) return wish(metaId, known.first)
        val page = of ?: type?.let { MetaCache.get(it, metaId) }
        val found = SoundWish.original(page?.countries.orEmpty(), copies, drawn = AnimeIds.isAnime(metaId) || page?.genres.orEmpty().any { it == "Animation" || it == "Anime" })
        // (From where it is may still turn out: then that counts, however many copies there were.)
        if (found.isNotEmpty()) TrackMemory.rememberOriginal(metaId, found, if (page?.countriesGuessed == true) 0 else copies.size)
        return wish(metaId, found.ifEmpty { known?.first.orEmpty() }, foreign = AnimeIds.isAnime(metaId))
    }

    /** With the subtitles you'd need for it, unless it was made in the language you read them in. [foreign]: it surely wasn't. */
    private fun wish(metaId: String?, original: List<String>, foreign: Boolean = false): SoundWish {
        // ("Off" for a title may just mean they're in the picture already.)
        val reads = knownLanguage(metaId?.let(TrackMemory::subtitles)?.takeIf { it != TrackMemory.OFF }) ?: knownLanguage(Core.settings.subtitleLanguage.ifBlank { null })
        return SoundWish(language(metaId), original, reads = reads?.takeIf { if (original.isEmpty()) foreign else it !in original })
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
