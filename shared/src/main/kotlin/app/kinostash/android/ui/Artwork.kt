package app.kinostash.android.ui

/**
 * Artwork straight from Metahub (Stremio's image service) for IMDb ids: no details request needed,
 * so banners and headers can show a backdrop and logo at once. Null for other ids.
 */
object Artwork {
    private fun metahub(kind: String, id: String) = if (id.startsWith("tt")) "https://images.metahub.space/$kind/medium/$id/img" else null
    fun backdrop(id: String) = metahub("background", id)
    fun logo(id: String) = metahub("logo", id)
}
