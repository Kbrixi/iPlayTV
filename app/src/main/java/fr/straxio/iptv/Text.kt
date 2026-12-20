package fr.straxio.iptv

/** Outils de texte rapides (sans expressions régulières), pour des catalogues de dizaines de milliers de titres. */
object Text {
    fun fold(c: Char): Char = when (c) {
        'à', 'â', 'ä', 'á', 'ã', 'å' -> 'a'; 'ç' -> 'c'; 'è', 'é', 'ê', 'ë' -> 'e'
        'ì', 'í', 'î', 'ï', 'ı' -> 'i'; 'ñ' -> 'n'; 'ò', 'ó', 'ô', 'ö', 'õ', 'ø' -> 'o'
        'ù', 'ú', 'û', 'ü' -> 'u'; 'ý', 'ÿ' -> 'y'; 'ş' -> 's'; 'ğ' -> 'g'; 'œ' -> 'o'; 'æ' -> 'a'
        else -> c
    }

    /** Minuscules sans accents ; tout ce qui n'est ni lettre ni chiffre devient une espace simple. */
    fun simplify(s: String): String {
        val b = StringBuilder(s.length)
        var space = true
        for (ch in s) {
            val c = fold(ch.lowercaseChar())
            if (c.isLetterOrDigit()) { b.append(c); space = false }
            else if (!space) { b.append(' '); space = true }
        }
        if (b.isNotEmpty() && b[b.length - 1] == ' ') b.setLength(b.length - 1)
        return b.toString()
    }

    private val FR = hashSetOf("fr", "fra", "fre", "french", "truefrench", "vf", "vff", "vfq", "france", "multi")
    private val EN = hashSetOf("en", "eng", "english", "uk", "us", "usa", "vo")

    /** 0 si un mot de [s] désigne le français, 1 l'anglais, 2 sinon. */
    private fun rank(s: String): Int {
        var best = 2
        var i = 0
        val n = s.length
        while (i < n) {
            while (i < n && !s[i].isLetterOrDigit()) i++
            val start = i
            while (i < n && s[i].isLetterOrDigit()) i++
            val len = i - start
            if (len in 2..10) {
                val w = s.substring(start, i).lowercase()
                if (w in FR) return 0
                if (w in EN) best = 1
            }
        }
        return best
    }

    /** 0 = version française, 1 = anglaise, 2 = autres (titre prioritaire sur la catégorie). */
    fun langRank(name: String, category: String): Int {
        val r = rank(name)
        if (r != 2) return r
        return rank(category)
    }
}

/**
 * Index de recherche : noms simplifiés calculés une seule fois par catalogue, puis simple
 * recherche de sous-chaîne — quelques millisecondes même sur 50 000 titres.
 */
object SearchIndex {
    private class Idx<T>(val src: List<T>, val names: Array<String>)

    @Volatile private var ch: Idx<Channel>? = null
    @Volatile private var mo: Idx<Movie>? = null
    @Volatile private var se: Idx<Series>? = null

    private fun <T> build(src: List<T>, old: Idx<T>?, name: (T) -> String): Idx<T> =
        if (old != null && old.src === src) old else Idx(src, Array(src.size) { Text.simplify(name(src[it])) })

    fun channels(): Pair<List<Channel>, Array<String>> = build(ChannelRepo.channels, ch) { it.name }.also { ch = it }.let { it.src to it.names }
    fun movies(): Pair<List<Movie>, Array<String>> = build(Vod.movies, mo) { it.name }.also { mo = it }.let { it.src to it.names }
    fun series(): Pair<List<Series>, Array<String>> = build(Vod.series, se) { it.name }.also { se = it }.let { it.src to it.names }

    /** Prépare l'index en arrière-plan (à l'ouverture de la recherche). */
    fun warm() { runCatching { channels(); if (Vod.moviesLoaded) movies(); if (Vod.seriesLoaded) series() } }
}
