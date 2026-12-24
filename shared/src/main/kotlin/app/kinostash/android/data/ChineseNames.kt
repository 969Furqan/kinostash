package app.kinostash.android.data

import java.text.Normalizer

/**
 * Whether an anime site's name for a show is Chinese written in our letters: "Shen Yin Wangzuo", "Xian Ni 2nd Season". Those
 * sites don't say where a show is from. All its words must be made of Chinese syllables, and one of them can't be Japanese.
 * (Of 4,800 shows it says yes to, twenty aren't Chinese. Of the Chinese ones a quarter goes by another name, or by one that could be both.)
 */
object ChineseNames {
    fun isOne(name: String): Boolean {
        val plain = MARKS.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "").lowercase().replace(BRACKETS, " ")
        return isOneNow(plain) || isOneNow(plain.substringBefore(':'))
    }

    private fun isOneNow(s: String): Boolean {
        val words = NOT_THE_NAME.replace(s, " ").split(NO_LETTERS).filter { it.isNotEmpty() }
        if (words.sumOf { it.length } < 5 || !words.all(SYLLABLES::matches)) return false
        return words.any { !JAPANESE.matches(it) && ONLY_CHINESE.containsMatchIn(it) && (words.size > 1 || 'x' in it || "zh" in it) }
    }

    private val MARKS = Regex("""[\p{Mn}'’]""")
    private val BRACKETS = Regex("""\([^)]*\)""")
    private val NO_LETTERS = Regex("""[^a-z]+""")
    private val NOT_THE_NAME = Regex("""\b(?:season|part|cour|ova|ona|movie|specials?|the|de|no|\d+(?:st|nd|rd|th)?|[ivx]+|tv|pv|second|third)\b""")
    private val SYLLABLES = Regex(
        "(?:[bp](?:ai?|ang?|ao|ei|eng?|i|ian|iao|ie|ing?|ou?|u)|m(?:ai?|ang?|ao|ei?|eng?|i|ian|iao|ie|ing?|iu|ou?|u)|f(?:a|ang?|ei|eng?|ou?|u)|" +
            "[dt](?:ai?|ang?|ao|ei?|eng?|ia?|ian|iao|ie|ing|iu|ong|ou|u|uan|ui|un|uo)|[nl](?:ai?|ang?|ao|ei?|eng?|ia?|iang?|iao|ie|ing?|iu|ong?|ou|u|uan|un|uo|ue|ve?)|" +
            "[gkh](?:ai?|ang?|ao|ei?|eng?|ong|ou|u|uai?|uang?|ui|un|uo)|[jqx](?:ia?|iang?|iao|ie|ing?|iong|iu|u|uan|ue|un)|(?:zh?|ch?|sh?)(?:ai?|ang?|ao|ei?|eng?|i|ong|ou|u|uai?|uang?|ui|un|uo)|" +
            "r(?:ang?|ao|e|eng?|i|ong|ou|u|ua|uan|ui|un|uo)|y(?:a|ang?|ao|e|i|ing?|ong?|ou|u|uan|ue|un)|w(?:ai?|ang?|ei|eng?|o|u)|ai?|ang?|ao|ei?|eng?|er|ou?)+",
    )
    private val JAPANESE = Regex("(?:(?:[kgnhbpmrj]y|sh|ch|ts|dz|kk|ss|tt|pp|cch|tch|ssh|[kgsztdnhbpmyrwjfcv])?[aeiou]|n)+")
    private val ONLY_CHINESE = Regex("x|q|zh|ng$|ng[^aeiouy]|uo|iao|ian|uang|[^gq]ui|iu|[^aeiou]ue")
}
