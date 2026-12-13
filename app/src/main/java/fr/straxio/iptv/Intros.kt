package fr.straxio.iptv

import org.json.JSONObject
import java.net.URLEncoder

/**
 * Moments du générique de début, du résumé (« précédemment ») et du générique de fin d'un
 * épisode, d'après la base communautaire TheIntroDB (api.theintrodb.org, lecture libre).
 * Rien n'est inventé : sans données pour l'épisode, aucun bouton n'apparaît.
 */
object Intros {
    data class Segment(val kind: String, val startMs: Long, val endMs: Long)

    private const val API = "https://api.theintrodb.org/v4/media"
    private val cache = HashMap<String, List<Segment>>()

    private val episodeRe = Regex("""Saison\s+(\d+)\s*·\s*Épisode\s+(\d+)""")

    /** Saison et numéro d'épisode à partir du sous-titre « Saison 2 · Épisode 5 ». */
    fun parse(subtitle: String?): Pair<Int, Int>? =
        subtitle?.let { episodeRe.find(it) }?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    /** À appeler hors du thread principal. Liste vide si la base ne connaît pas l'épisode. */
    fun fetch(tmdbId: String, season: Int, episode: Int, durationMs: Long): List<Segment> {
        val key = "$tmdbId/$season/$episode"
        synchronized(cache) { cache[key]?.let { return it } }
        val url = buildString {
            append(API).append("?tmdb_id=").append(URLEncoder.encode(tmdbId, "UTF-8"))
            append("&season=").append(season).append("&episode=").append(episode)
            if (durationMs > 0) append("&duration_ms=").append(durationMs)
        }
        val result = runCatching {
            val o = JSONObject(Http.getText(url))
            val out = ArrayList<Segment>()
            for (kind in listOf("recap", "intro", "credits")) {
                val arr = o.optJSONArray(kind) ?: continue
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val start = if (s.isNull("start_ms")) 0L else s.optLong("start_ms")
                    val end = if (s.isNull("end_ms")) (if (kind == "credits") durationMs else -1L) else s.optLong("end_ms")
                    if (end > start + 3000) out.add(Segment(kind, start, end))
                }
            }
            out.sortedBy { it.startMs }
        }.getOrDefault(emptyList())
        synchronized(cache) { cache[key] = result }
        return result
    }
}
