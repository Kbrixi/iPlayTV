package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import java.text.Normalizer

/**
 * « Choisir une version » façon Wavvy : le même film (ou la même série) présent dans plusieurs
 * catégories du fournisseur — VF, VOSTFR, anglais, 4K… — regroupé par titre et année.
 */
object Versions {
    private val prefix = Regex("""^\s*(\[[^\]]*]|\([^)]*\)|[A-Z]{2,7}(\s*[|:\-–]\s*|\s+))+""")
    private val tags = Regex("""(?i)[\[(]?\b(4k|uhd|fhd|hd|sd|hevc|h265|multi|vostfr|vost|vf|vff|vfq|truefrench|french|fr|en|eng|de|it|es|ar)\b[\])]?""")
    private val yearRe = Regex("""\b(19|20)\d{2}\b""")

    /** Titre réduit à l'essentiel pour comparer : sans préfixe de langue, balises, année ni accents. */
    fun key(name: String): String {
        var s = name.replace(prefix, "")
        s = s.replace(yearRe, " ").replace(tags, " ")
        s = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return s.replace(Regex("[^a-z0-9]+"), " ").trim()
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
    private var movieIndexFor: List<Movie>? = null
    private var movieIndex: Map<String, List<Movie>> = emptyMap()
    private var seriesIndexFor: List<Series>? = null
    private var seriesIndex: Map<String, List<Series>> = emptyMap()

    @Synchronized private fun movieIndex(): Map<String, List<Movie>> {
        if (movieIndexFor !== Vod.movies) { movieIndex = Vod.movies.groupBy { key(it.name) }; movieIndexFor = Vod.movies }
        return movieIndex
    }

    @Synchronized private fun seriesIndex(): Map<String, List<Series>> {
        if (seriesIndexFor !== Vod.series) { seriesIndex = Vod.series.groupBy { key(it.name) }; seriesIndexFor = Vod.series }
        return seriesIndex
    }

    /** À appeler une fois en arrière-plan pour que l'ouverture des fiches reste instantanée. */
    fun warmUp() { runCatching { movieIndex(); seriesIndex() } }

    fun movies(m: Movie): List<Movie> {
        val k = key(m.name); if (k.length < 2) return listOf(m)
        val y = year(m.name, m.year)
        val hidden = Categories.hidden(Categories.MOVIES)
        return (movieIndex()[k] ?: listOf(m)).filter {
            it.category !in hidden && (y == null || year(it.name, it.year).let { yy -> yy == null || yy == y })
        }.sortedBy { rank(language(it.category, it.name)) }
    }

    fun series(s: Series): List<Series> {
        val k = key(s.name); if (k.length < 2) return listOf(s)
        val hidden = Categories.hidden(Categories.SERIES)
        return (seriesIndex()[k] ?: listOf(s)).filter { it.category !in hidden }.sortedBy { rank(language(it.category, it.name)) }
    }

    fun label(category: String, name: String) =
        "${language(category, name)}  ·  ${Categories.label(Categories.MOVIES, category)}  ·  $name"

    fun <T> choose(a: Activity, items: List<T>, current: T, text: (T) -> String, onPick: (T) -> Unit) {
        val labels = items.map { (if (it == current) "●  " else "     ") + text(it) }.toTypedArray()
        AlertDialog.Builder(a).setTitle("Choisir une version")
            .setItems(labels) { _, i -> if (items[i] != current) onPick(items[i]) }
            .setNegativeButton("Fermer", null).show()
    }
}
