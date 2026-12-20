package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog

/**
 * « Choisir une version » façon Wavvy : le même film (ou la même série) présent dans plusieurs
 * catégories du fournisseur — VF, VOSTFR, anglais, 4K… — regroupé par titre et année.
 */
object Versions {
    private val yearRe = Regex("""\b(19|20)\d{2}\b""")

    /** Mots ignorés pour comparer les titres : langues, qualités, balises. */
    private val DROP = hashSetOf(
        "fr", "fra", "fre", "french", "truefrench", "vf", "vff", "vfq", "vostfr", "vost", "vo", "multi", "sub", "subs",
        "en", "eng", "english", "uk", "us", "usa", "de", "ger", "it", "ita", "es", "esp", "ar", "ara", "tr", "tur",
        "pt", "por", "br", "nl", "pl", "ru", "in", "hi", "ex", "yu", "al", "af", "ma", "dz", "tn", "kr", "jp",
        "4k", "uhd", "fhd", "hd", "sd", "hevc", "h265", "x265", "h264", "x264", "hdr", "dolby", "atmos", "vod", "srs"
    )

    private fun fold(c: Char): Char = when (c) {
        'à', 'â', 'ä', 'á', 'ã', 'å' -> 'a'; 'ç' -> 'c'; 'è', 'é', 'ê', 'ë' -> 'e'
        'ì', 'í', 'î', 'ï', 'ı' -> 'i'; 'ñ' -> 'n'; 'ò', 'ó', 'ô', 'ö', 'õ', 'ø' -> 'o'
        'ù', 'ú', 'û', 'ü' -> 'u'; 'ý', 'ÿ' -> 'y'; 'ş' -> 's'; 'ğ' -> 'g'; 'œ' -> 'o'; 'æ' -> 'a'
        else -> c
    }

    /**
     * Titre réduit à l'essentiel pour comparer : mots en minuscules sans accents, sans langue,
     * qualité ni année. Écrit sans expressions régulières pour rester rapide sur des dizaines de
     * milliers de titres.
     */
    fun key(name: String): String {
        val out = StringBuilder(name.length)
        val word = StringBuilder()
        fun flush() {
            if (word.isEmpty()) return
            val w = word.toString()
            val isYear = w.length == 4 && (w.startsWith("19") || w.startsWith("20")) && w.all { it in '0'..'9' }
            if (!isYear && w !in DROP) { if (out.isNotEmpty()) out.append(' '); out.append(w) }
            word.setLength(0)
        }
        for (ch in name) {
            val c = fold(ch.lowercaseChar())
            if (c in 'a'..'z' || c in '0'..'9') word.append(c) else flush()
        }
        flush()
        return out.toString()
    }

    private fun year(name: String, y: String?) = y?.takeIf { it.length >= 4 }?.take(4) ?: yearRe.find(name)?.value

    /** Langue lisible à partir de la catégorie et du titre. */
    fun language(category: String, name: String): String {
        val t = " ${category.uppercase()} ${name.uppercase()} "
        fun has(vararg w: String) = w.any { Regex("""[^A-Z]$it[^A-Z]""").containsMatchIn(t) }
        return when {
            has("VOSTFR", "VOST") -> "VOSTFR"
            has("MULTI") -> "Multi-langues"
            has("FR", "FRA", "FRE", "FRENCH", "TRUEFRENCH", "VF", "VFF", "VFQ", "FRANCE") -> "Français"
            has("EN", "ENG", "ENGLISH", "UK", "US", "USA") -> "Anglais"
            has("DE", "GER", "GERMAN", "DEUTSCH") -> "Allemand"
            has("IT", "ITA", "ITALIAN") -> "Italien"
            has("ES", "ESP", "SPANISH", "LATINO") -> "Espagnol"
            has("AR", "ARA", "ARABIC") -> "Arabe"
            has("PT", "POR", "PORTUGUESE", "BR") -> "Portugais"
            has("TR", "TUR", "TURKISH") -> "Turc"
            else -> "Autre"
        }
    }

    private val order = listOf("Français", "Multi-langues", "VOSTFR", "Anglais")
    private fun rank(lang: String) = order.indexOf(lang).let { if (it < 0) order.size else it }

    // Index titre réduit → films, recalculé seulement quand le catalogue change.
    @Volatile private var movieIndexFor: List<Movie>? = null
    @Volatile private var movieIndex: Map<String, List<Movie>> = emptyMap()
    @Volatile private var seriesIndexFor: List<Series>? = null
    @Volatile private var seriesIndex: Map<String, List<Series>> = emptyMap()

    // Calcul long (des milliers de titres) : uniquement en arrière-plan, jamais sous verrou,
    // pour ne jamais figer l'écran.
    private fun movieIndex(): Map<String, List<Movie>> {
        val src = Vod.movies
        if (movieIndexFor !== src) { val idx = src.groupBy { key(it.name) }; movieIndex = idx; movieIndexFor = src }
        return movieIndex
    }

    private fun seriesIndex(): Map<String, List<Series>> {
        val src = Vod.series
        if (seriesIndexFor !== src) { val idx = src.groupBy { key(it.name) }; seriesIndex = idx; seriesIndexFor = src }
        return seriesIndex
    }

    /** À appeler une fois en arrière-plan pour que l'ouverture des fiches reste instantanée. */
    fun warmUp() { runCatching { movieIndex(); seriesIndex() } }

    fun movies(m: Movie): List<Movie> {
        val k = key(m.name); if (k.length < 2) return listOf(m)
        val y = year(m.name, m.year)
        val hidden = Categories.hidden(Categories.MOVIES)
        return (movieIndex()[k] ?: listOf(m)).filter {
            it.category !in hidden && (y == null || year(it.name, it.year).let { yy -> yy == null || kotlin.math.abs(yy.toInt() - y.toInt()) <= 1 })
        }.sortedBy { rank(language(it.category, it.name)) }
    }

    fun series(s: Series): List<Series> {
        val k = key(s.name); if (k.length < 2) return listOf(s)
        val hidden = Categories.hidden(Categories.SERIES)
        return (seriesIndex()[k] ?: listOf(s)).filter { it.category !in hidden }.sortedBy { rank(language(it.category, it.name)) }
    }

    fun label(category: String, name: String) =
        "${language(category, name)}  ·  ${Categories.label(Categories.MOVIES, category)}  ·  $name"

    /**
     * Bouton « Versions » : la recherche (des milliers de titres) se fait en arrière-plan à la
     * demande, avec une fenêtre d'attente, puis la liste s'affiche.
     */
    fun <T> open(a: Activity, current: T, find: () -> List<T>, text: (T) -> String, onPick: (T) -> Unit) {
        val wait = android.app.ProgressDialog(a).apply { setMessage("Recherche des autres versions…"); setCancelable(true); show() }
        Thread {
            val list = runCatching { find() }.getOrDefault(listOf(current))
            a.runOnUiThread {
                runCatching { wait.dismiss() }
                if (a.isFinishing) return@runOnUiThread
                if (list.size < 2) android.widget.Toast.makeText(a, "Une seule version disponible pour ce titre", android.widget.Toast.LENGTH_SHORT).show()
                else choose(a, list, current, text, onPick)
            }
        }.apply { priority = Thread.NORM_PRIORITY }.start()
    }

    fun <T> choose(a: Activity, items: List<T>, current: T, text: (T) -> String, onPick: (T) -> Unit) {
        val labels = items.map { (if (it == current) "●  " else "     ") + text(it) }.toTypedArray()
        AlertDialog.Builder(a).setTitle("Choisir une version")
            .setItems(labels) { _, i -> if (items[i] != current) onPick(items[i]) }
            .setNegativeButton("Fermer", null).show()
    }
}
