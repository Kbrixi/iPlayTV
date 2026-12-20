package fr.straxio.iptv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

data class Movie(
    val name: String,
    val url: String,
    val poster: String?,
    val category: String,
    val rating: String?,
    val year: String?,
    val added: Long = 0
)

data class MovieInfo(
    val plot: String?,
    val genre: String?,
    val director: String?,
    val cast: String?,
    val duration: String?,
    val releaseDate: String?,
    val rating: String?,
    val backdrop: String?,
    val trailer: String?,
    val cover: String?
)

data class Series(
    val id: String,
    val name: String,
    val poster: String?,
    val category: String,
    val plot: String?,
    val rating: String?,
    /** Déjà connus pour une liste M3U ; chargés à la demande pour Xtream. */
    val episodes: List<Episode>? = null,
    val added: Long = 0
)

data class Episode(
    val season: Int,
    val number: Int,
    val title: String,
    val url: String,
    val image: String?,
    val plot: String?,
    val duration: String?,
    val airDate: String? = null
)

/** Détails d'une série fournis par get_series_info (fond, année, genre, distribution, bande-annonce). */
data class SeriesInfo(
    val backdrop: String?,
    val year: String?,
    val genre: String?,
    val cast: List<String>,
    val director: String?,
    val trailer: String?,
    val rating: String?
)

/** Films et séries, chargés à la demande. */
object Vod {
    var movies: List<Movie> = emptyList()
    var movieCategories: List<String> = emptyList()
    var moviesLoaded = false

    var series: List<Series> = emptyList()
    var seriesCategories: List<String> = emptyList()
    var seriesLoaded = false

    private val episodeCache = HashMap<String, List<Episode>>()
    private val tmdbCache = HashMap<String, String>()
    val seriesInfo = HashMap<String, SeriesInfo>()

    /** Identifiant TMDB d'une série (fourni par get_series_info), ou null. À appeler hors du thread principal. */
    fun seriesTmdb(prefs: Prefs, seriesId: String): String? {
        synchronized(tmdbCache) { tmdbCache[seriesId]?.let { return it.ifEmpty { null } } }
        if (prefs.type == Prefs.TYPE_M3U) return null
        val id = runCatching {
            val (_, b) = base(prefs)
            readTmdb(JSONObject(Http.getText("$b&action=get_series_info&series_id=${enc(seriesId)}")))
        }.getOrNull()
        synchronized(tmdbCache) { tmdbCache[seriesId] = id ?: "" }
        return id
    }

    private fun readTmdb(json: JSONObject): String? {
        val info = json.optJSONObject("info") ?: return null
        val v = info.optString("tmdb").ifBlank { info.optString("tmdb_id") }.trim()
        return v.takeIf { it.isNotEmpty() && it != "0" && it.all { c -> c.isDigit() } }
    }
    private val movieInfoCache = HashMap<String, MovieInfo>()

    fun invalidate() {
        movies = emptyList(); movieCategories = emptyList(); moviesLoaded = false
        series = emptyList(); seriesCategories = emptyList(); seriesLoaded = false
        episodeCache.clear()
        movieInfoCache.clear()
    }

    /** Détails d'un film (Xtream). À appeler hors du thread principal ; null si indisponible. */
    fun movieInfo(prefs: Prefs, m: Movie): MovieInfo? {
        if (prefs.type != Prefs.TYPE_XTREAM || !m.url.contains("/movie/")) return null
        movieInfoCache[m.url]?.let { return it }
        val id = m.url.substringAfterLast('/').substringBefore('.')
        val (_, b) = base(prefs)
        val info = JSONObject(Http.getText("$b&action=get_vod_info&vod_id=${enc(id)}")).optJSONObject("info") ?: return null
        fun s(k: String) = info.optString(k).takeIf { it.isNotBlank() && it != "null" }
        val backdrop = info.optJSONArray("backdrop_path")?.optString(0)?.takeIf { it.isNotBlank() } ?: s("backdrop_path")
        val mi = MovieInfo(
            plot = s("plot") ?: s("description"),
            genre = s("genre"),
            director = s("director"),
            cast = s("cast") ?: s("actors"),
            duration = s("duration"),
            releaseDate = s("releasedate") ?: s("release_date"),
            rating = s("rating")?.takeIf { it != "0" && it != "0.0" },
            backdrop = backdrop,
            trailer = s("youtube_trailer"),
            cover = s("movie_image") ?: s("cover_big")
        )
        movieInfoCache[m.url] = mi
        return mi
    }

    fun isVodUrl(url: String) = url.contains("/movie/") || url.contains("/series/")

    fun hasM3uContent() = movies.isNotEmpty() || series.isNotEmpty()

    // ---------- Liste M3U ----------

    private val episodeName = Regex("""^(.*?)[\s._-]*S(\d{1,2})[\s._-]*E(\d{1,3})\b.*$""", RegexOption.IGNORE_CASE)

    fun fromM3u(all: List<Channel>) {
        val m = all.filter { it.url.contains("/movie/") }.map {
            Movie(it.name, it.url, it.logo, it.group, null, null)
        }
        movies = m
        movieCategories = m.map { it.category }.distinct()
        moviesLoaded = true

        val groups = LinkedHashMap<String, MutableList<Pair<Channel, Episode>>>()
        for (c in all.filter { it.url.contains("/series/") }) {
            val match = episodeName.find(c.name)
            val showName = match?.groupValues?.get(1)?.trim()?.ifBlank { null } ?: c.name
            val ep = Episode(
                season = match?.groupValues?.get(2)?.toIntOrNull() ?: 1,
                number = match?.groupValues?.get(3)?.toIntOrNull() ?: 0,
                title = c.name,
                url = c.url,
                image = c.logo,
                plot = null,
                duration = null
            )
            groups.getOrPut(c.group + "|" + showName) { ArrayList() }.add(c to ep)
        }
        series = groups.map { (key, list) ->
            val first = list.first().first
            Series(
                id = key,
                name = key.substringAfter("|"),
                poster = first.logo,
                category = first.group,
                plot = null,
                rating = null,
                episodes = list.map { it.second }.sortedWith(compareBy({ it.season }, { it.number }))
            )
        }
        seriesCategories = series.map { it.category }.distinct()
        seriesLoaded = true
    }

    // ---------- Xtream ----------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun base(prefs: Prefs): Pair<String, String> {
        val server = Xtream.normalizeServer(prefs.server)
        return server to "$server/player_api.php?username=${enc(prefs.user)}&password=${enc(prefs.pass)}"
    }

    private fun categories(url: String): Pair<Map<String, String>, List<String>> {
        val map = HashMap<String, String>()
        val order = ArrayList<String>()
        runCatching {
            val arr = JSONArray(Http.getText(url))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("category_id")
                val name = o.optString("category_name", "Autres")
                map[id] = name
                order.add(name)
            }
        }
        return map to order
    }

    private fun JSONObject.str(key: String): String? =
        optString(key).takeIf { it.isNotBlank() && it != "null" }

    private fun Map<String, String>.str(key: String): String? =
        this[key]?.takeIf { it.isNotBlank() && it != "null" }

    /**
     * À appeler hors du thread principal. Copie locale d'abord (instantané),
     * puis rafraîchissement en arrière-plan.
     */
    @Synchronized
    fun loadMovies(prefs: Prefs) {
        if (moviesLoaded) return
        if (prefs.type != Prefs.TYPE_XTREAM) { moviesLoaded = true; return }
        val cached = Cache.loadMovies(prefs)
        if (cached != null) {
            movies = cached.first; movieCategories = cached.second; moviesLoaded = true
            Thread { Versions.warmUp(); runCatching { refreshMovies(prefs) }; Versions.warmUp() }.start()
            return
        }
        refreshMovies(prefs)
    }

    private fun refreshMovies(prefs: Prefs) {
        val (server, b) = base(prefs)
        val (cats, order) = categories("$b&action=get_vod_categories")
        val out = ArrayList<Movie>()
        val u = enc(prefs.user)
        val pw = enc(prefs.pass)
        Http.streamArray("$b&action=get_vod_streams") { o ->
            val id = o["stream_id"].orEmpty()
            if (id.isNotBlank()) {
                val ext = o.str("container_extension") ?: "mp4"
                out.add(
                    Movie(
                        name = o["name"] ?: "Sans titre",
                        url = "$server/movie/$u/$pw/$id.$ext",
                        poster = o.str("stream_icon"),
                        category = cats[o["category_id"].orEmpty()] ?: "Autres",
                        rating = o.str("rating")?.takeIf { it != "0" && it != "0.0" },
                        year = o.str("year") ?: o.str("releaseDate")?.take(4),
                        added = o["added"]?.toLongOrNull() ?: 0
                    )
                )
            }
        }
        out.trimToSize()
        val used = out.mapTo(HashSet()) { it.category }
        val cats2 = (order + used).distinct().filter { it in used }
        movies = out
        movieCategories = cats2
        moviesLoaded = true
        Cache.saveMovies(prefs, out, cats2)
    }

    /** À appeler hors du thread principal. Même principe que [loadMovies]. */
    @Synchronized
    fun loadSeries(prefs: Prefs) {
        if (seriesLoaded) return
        if (prefs.type != Prefs.TYPE_XTREAM) { seriesLoaded = true; return }
        val cached = Cache.loadSeries(prefs)
        if (cached != null) {
            series = cached.first; seriesCategories = cached.second; seriesLoaded = true
            Thread { Versions.warmUp(); runCatching { refreshSeries(prefs) }; Versions.warmUp() }.start()
            return
        }
        refreshSeries(prefs)
    }

    private fun refreshSeries(prefs: Prefs) {
        val (_, b) = base(prefs)
        val (cats, order) = categories("$b&action=get_series_categories")
        val out = ArrayList<Series>()
        Http.streamArray("$b&action=get_series") { o ->
            val id = o["series_id"].orEmpty()
            if (id.isNotBlank()) {
                out.add(
                    Series(
                        id = id,
                        name = o["name"] ?: "Sans titre",
                        poster = o.str("cover"),
                        category = cats[o["category_id"].orEmpty()] ?: "Autres",
                        plot = o.str("plot")?.take(400),
                        rating = o.str("rating")?.takeIf { it != "0" && it != "0.0" },
                        added = o["last_modified"]?.toLongOrNull() ?: 0
                    )
                )
            }
        }
        out.trimToSize()
        val used = out.mapTo(HashSet()) { it.category }
        val cats2 = (order + used).distinct().filter { it in used }
        series = out
        seriesCategories = cats2
        seriesLoaded = true
        Cache.saveSeries(prefs, out, cats2)
    }

    /** Films de la même catégorie (genre), versions françaises d'abord, les plus récents en tête. */
    fun similarMovies(category: String, excludeUrl: String?, n: Int): List<Movie> =
        movies.asSequence().filter { it.category == category && it.url != excludeUrl }
            .sortedWith(compareBy<Movie>({ SearchActivity.langRank(it.name, it.category) }, { -it.added }))
            .take(n).toList()

    fun similarSeries(category: String, excludeId: String?, n: Int): List<Series> =
        series.asSequence().filter { it.category == category && it.id != excludeId }
            .sortedWith(compareBy<Series>({ SearchActivity.langRank(it.name, it.category) }, { -it.added }))
            .take(n).toList()

    fun newestMovies(n: Int): List<Movie> {
        val m = Categories.allowedMovies()
        return if (m.any { it.added > 0 }) m.sortedByDescending { it.added }.take(n) else m.takeLast(n).reversed()
    }

    fun newestSeries(n: Int): List<Series> {
        val l = Categories.allowedSeries()
        return if (l.any { it.added > 0 }) l.sortedByDescending { it.added }.take(n) else l.takeLast(n).reversed()
    }

    /** À appeler hors du thread principal. */
    fun episodes(prefs: Prefs, s: Series): List<Episode> {
        s.episodes?.let { return it }
        episodeCache[s.id]?.let { return it }
        val (server, b) = base(prefs)
        val json = JSONObject(Http.getText("$b&action=get_series_info&series_id=${enc(s.id)}"))
        synchronized(tmdbCache) { tmdbCache[s.id] = readTmdb(json) ?: "" }
        json.optJSONObject("info")?.let { info ->
            val bd = info.optJSONArray("backdrop_path")?.let { a -> (0 until a.length()).map { a.optString(it) }.firstOrNull { it.startsWith("http") } }
                ?: info.optString("backdrop_path").takeIf { it.startsWith("http") }
            val date = info.str("releaseDate") ?: info.str("release_date")
            seriesInfo[s.id] = SeriesInfo(
                backdrop = bd ?: info.str("cover"),
                year = date?.take(4)?.takeIf { y -> y.all { it.isDigit() } },
                genre = info.str("genre"),
                cast = (info.str("cast") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(12),
                director = info.str("director"),
                trailer = info.str("youtube_trailer"),
                rating = info.str("rating")?.takeIf { it != "0" }
            )
        }
        val out = ArrayList<Episode>()
        fun addEpisode(o: JSONObject, seasonHint: Int) {
            val id = o.optString("id")
            if (id.isBlank()) return
            val ext = o.str("container_extension") ?: "mp4"
            val info = o.optJSONObject("info")
            out.add(
                Episode(
                    season = o.optInt("season", seasonHint),
                    number = o.optInt("episode_num", out.size + 1),
                    title = o.str("title") ?: "Épisode ${o.optInt("episode_num")}",
                    url = "$server/series/${enc(prefs.user)}/${enc(prefs.pass)}/$id.$ext",
                    image = info?.str("movie_image"),
                    plot = info?.str("plot"),
                    airDate = info?.str("air_date") ?: info?.str("releasedate") ?: info?.str("release_date"),
                    duration = info?.str("duration") ?: info?.optInt("duration_secs", 0)?.takeIf { it > 0 }?.let {
                        "%d:%02d:%02d".format(it / 3600, (it % 3600) / 60, it % 60)
                    }
                )
            )
        }
        when (val eps = json.opt("episodes")) {
            is JSONObject -> eps.keys().forEach { key ->
                val list = eps.optJSONArray(key) ?: return@forEach
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { addEpisode(it, key.toIntOrNull() ?: 1) }
            }
            is JSONArray -> for (i in 0 until eps.length()) {
                val inner = eps.optJSONArray(i)
                if (inner != null) for (j in 0 until inner.length()) inner.optJSONObject(j)?.let { addEpisode(it, i + 1) }
                else eps.optJSONObject(i)?.let { addEpisode(it, 1) }
            }
        }
        if (out.isEmpty()) throw IOException("Aucun épisode disponible pour cette série")
        val sorted = out.sortedWith(compareBy({ it.season }, { it.number }))
        episodeCache[s.id] = sorted
        return sorted
    }
}
