package app.kinostash.android.data

/**
 * A stream's release name as words: "The.Shawshank.Redemption.1994.2160p.BluRay.mkv" reads
 * "The Shawshank Redemption 1994 2160p BluRay", so it wraps between words instead of mid-word.
 * Only the first line of a description (later lines are seeds, size and source, shown as tags).
 */
object ReleaseName {
    private val EXT = Regex("""\.(mkv|mp4|avi|m4v|webm|ts|mov)$""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s{2,}""")

    fun readable(description: String): String {
        val first = description.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        // Leave ordinary titles alone; only names that use dots or underscores for spaces.
        val dotted = first.count { it == '.' || it == '_' }
        if (dotted < 3 || first.count { it == ' ' } > dotted) return first
        val name = EXT.replace(first, "")
        val out = StringBuilder()
        var token = 0 // length of the current word
        name.forEachIndexed { i, c ->
            if (c == '.' || c == '_') {
                // Keep the dot in "5.1", "7.1", "H.264" (one character, then a digit); elsewhere it's a space.
                val keep = c == '.' && token == 1 && name.getOrNull(i + 1)?.isDigit() == true
                out.append(if (keep) '.' else ' '); token = if (keep) token + 1 else 0
            } else { out.append(c); token = if (c == ' ') 0 else token + 1 }
        }
        return SPACES.replace(out, " ").trim()
    }
}
