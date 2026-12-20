package fr.straxio.iptv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.util.concurrent.Executors
import android.content.ActivityNotFoundException
import android.net.Uri

/** Fiche d'une série façon Wavvy : grand fond, saisons en pastilles, épisodes en cartes, distribution et séries similaires. */
class SeriesActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var series: Series
    private lateinit var trailerBg: TrailerBackground
    private var episodes: List<Episode> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var currentSeason = 1

    private lateinit var seasonList: RecyclerView
    private lateinit var episodeList: RecyclerView
    private lateinit var header: TextView
    private val seasonAdapter = SeasonAdapter()
    private val episodeAdapter = EpisodeAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_series)
        prefs = Prefs(this)
        val id = intent.getStringExtra(EXTRA_ID)
        val s = Vod.series.firstOrNull { it.id == id }
        if (s == null) { finish(); return }
        series = s
        trailerBg = TrailerBackground(findViewById(R.id.trailerBox)) { msg ->
            if (!isFinishing) android.widget.Toast.makeText(this@SeriesActivity, "Bande-annonce : $msg", android.widget.Toast.LENGTH_LONG).show()
        }

        findViewById<TextView>(R.id.seriesName).text = s.name
        findViewById<TextView>(R.id.seriesMeta).text = s.category
        findViewById<TextView>(R.id.seriesPlot).text = s.plot ?: ""
        s.rating?.takeIf { it.isNotBlank() && it != "0" }?.let {
            findViewById<TextView>(R.id.seriesRating).apply { text = "★ $it"; visibility = View.VISIBLE }
        }
        // « NOUVEAU » pour une série ajoutée chez le fournisseur depuis moins de 30 jours.
        if (s.added > 0 && System.currentTimeMillis() / 1000 - s.added < 30L * 86400)
            findViewById<View>(R.id.seriesNew).visibility = View.VISIBLE
        s.poster?.let { findViewById<ImageView>(R.id.seriesPoster).load(it) }
        showBackdrop(s.poster)
        val myList = findViewById<TextView>(R.id.seriesMyList)
        val key = "s:" + s.id
        fun paintMyList() { myList.text = if (prefs.inMyList(key)) "♥  MA LISTE" else "♡  MA LISTE" }
        paintMyList()
        myList.setOnClickListener { prefs.toggleMyList(key); paintMyList() }
        findViewById<View>(R.id.seriesPlay).setOnClickListener { playNext() }
        findViewById<View>(R.id.seriesSeasonsBtn).setOnClickListener {
            val i = seasons.indexOf(currentSeason).coerceAtLeast(0)
            seasonList.post { (seasonList.findViewHolderForAdapterPosition(i)?.itemView ?: seasonList.getChildAt(0))?.requestFocus() }
        }

        seasonList = findViewById(R.id.seasonList)
        episodeList = findViewById(R.id.episodeList)
        header = findViewById(R.id.episodeHeader)
        seasonList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        seasonList.adapter = seasonAdapter
        episodeList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        episodeList.adapter = episodeAdapter
        episodeList.itemAnimator = null

        // Même série dans d'autres langues ou catégories.
        // Versions et séries similaires calculées en arrière-plan (catalogue de plusieurs milliers de titres).
        Thread {
            val versions = runCatching { Versions.series(s) }.getOrDefault(listOf(s))
            val similar = runCatching { Vod.similarSeries(s.category, s.id, 15) }.getOrDefault(emptyList())
            main.post {
                if (isFinishing) return@post
                if (versions.size > 1) findViewById<TextView>(R.id.seriesVersions).apply {
                    text = "VERSIONS (${versions.size})"
                    visibility = View.VISIBLE
                    setOnClickListener {
                        Versions.choose(this@SeriesActivity, versions, s, { Versions.label(it.category, it.name) }) { v -> start(this@SeriesActivity, v); finish() }
                    }
                }
                if (similar.isNotEmpty()) {
                    findViewById<View>(R.id.similarHeader).visibility = View.VISIBLE
                    val rv = findViewById<RecyclerView>(R.id.similarList)
                    rv.layoutManager = LinearLayoutManager(this@SeriesActivity, LinearLayoutManager.HORIZONTAL, false)
                    rv.adapter = SimilarAdapter(similar)
                }
            }
        }.start()

        executor.execute {
            val result = runCatching { Vod.episodes(prefs, s) }
            main.post {
                if (isFinishing) return@post
                result.onSuccess { onEpisodes(it) }.onFailure {
                    findViewById<View>(R.id.seriesSpinner).visibility = View.GONE
                    findViewById<TextView>(R.id.seriesLoadingText).text =
                        "Impossible de charger les épisodes.\n" + (it.message ?: "")
                }
            }
        }
    }

    private fun onEpisodes(list: List<Episode>) {
        findViewById<View>(R.id.seriesLoading).visibility = View.GONE
        episodes = list
        showInfo()
        seasons = list.map { it.season }.distinct().sorted()
        seasonAdapter.notifyDataSetChanged()
        // Ouvrir sur le prochain épisode à regarder : l'épisode entamé, sinon le premier non vu.
        val next = list.firstOrNull { prefs.resumePosition(it.url) > 0 }
            ?: list.indexOfLast { prefs.isWatched(it.url) }.let { i -> if (i >= 0) list.getOrNull(i + 1) else null }
        val season = next?.season ?: seasons.firstOrNull() ?: 1
        selectSeason(season)
        if (next != null) episodeList.scrollToPosition(episodeAdapter.items.indexOf(next))
        paintPlay()
        findViewById<View>(R.id.seriesPlay).requestFocus()
    }

    /** Prochain épisode à regarder : l'épisode entamé, sinon celui après le dernier vu, sinon le premier. */
    private fun nextEpisode(): Episode? = episodes.firstOrNull { prefs.resumePosition(it.url) > 0 }
        ?: episodes.indexOfLast { prefs.isWatched(it.url) }.let { i -> if (i >= 0) episodes.getOrNull(i + 1) else null }
        ?: episodes.firstOrNull()

    private fun paintPlay() {
        val e = nextEpisode()
        val started = e != null && (prefs.resumePosition(e.url) > 0 || episodes.indexOf(e) > 0)
        findViewById<TextView>(R.id.seriesPlay).text =
            if (e == null) "▶  LECTURE" else (if (started) "▶  REPRENDRE  S${e.season} É${e.number}" else "▶  LECTURE  S${e.season} É${e.number}")
    }

    private fun playNext() {
        val e = nextEpisode() ?: return
        VodPlayerActivity.startEpisodes(this, series, episodes, episodes.indexOf(e), fromSeries = true)
    }

    private fun showBackdrop(url: String?) {
        val v = findViewById<ImageView>(R.id.seriesBackdrop)
        if (url == null || v.tag == url) return
        v.tag = url
        v.load(url) { crossfade(500); listener(onSuccess = { _, _ -> v.animate().alpha(0.85f).setDuration(500).start() }) }
    }

    /** Année, genre, note, fond, distribution et bande-annonce fournis par le serveur. */
    private fun showInfo() {
        val info = Vod.seriesInfo[series.id] ?: return
        findViewById<TextView>(R.id.seriesMeta).text =
            listOfNotNull(info.year, info.genre ?: series.category).joinToString("  ·  ")
        (info.rating ?: series.rating)?.takeIf { it.isNotBlank() && it != "0" }?.let {
            findViewById<TextView>(R.id.seriesRating).apply { text = "★ $it"; visibility = View.VISIBLE }
        }
        info.backdrop?.let { showBackdrop(it) }
        if (info.cast.isNotEmpty() || info.director != null) {
            findViewById<View>(R.id.castHeader).visibility = View.VISIBLE
            findViewById<TextView>(R.id.castText).apply {
                text = listOfNotNull(
                    info.director?.let { "Réalisation : $it" },
                    info.cast.takeIf { it.isNotEmpty() }?.let { "Avec : " + it.joinToString(", ") }
                ).joinToString("\n")
                visibility = View.VISIBLE
            }
        }
        val t = info.trailer?.takeIf { it.isNotBlank() } ?: return
        trailerBg.play(t)
        findViewById<View>(R.id.seriesTrailer).apply {
            visibility = View.VISIBLE
            setOnClickListener {
                val url = if (t.startsWith("http")) t else "https://www.youtube.com/watch?v=$t"
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                catch (_: ActivityNotFoundException) {
                    android.widget.Toast.makeText(this@SeriesActivity, "Aucune appli pour lire la bande-annonce (YouTube)", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun selectSeason(season: Int) {
        currentSeason = season
        val eps = episodes.filter { it.season == season }
        header.text = "SAISON $season  ·  ${eps.size} ÉPISODE" + if (eps.size > 1) "S" else ""
        episodeAdapter.items = eps
        episodeAdapter.notifyDataSetChanged()
        episodeList.scrollToPosition(0)
        for (i in 0 until seasonList.childCount) {
            val v = seasonList.getChildAt(i) as? TextView ?: continue
            v.isSelected = v.tag == season
        }
    }

    override fun onResume() {
        super.onResume()
        if (::trailerBg.isInitialized) trailerBg.resume()
        episodeAdapter.notifyItemRangeChanged(0, episodeAdapter.itemCount)
        seasonAdapter.notifyDataSetChanged()
        if (episodes.isNotEmpty()) paintPlay()
    }

    override fun onPause() {
        super.onPause()
        if (::trailerBg.isInitialized) trailerBg.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::trailerBg.isInitialized) trailerBg.stop()
        executor.shutdownNow()
    }

    inner class SeasonAdapter : RecyclerView.Adapter<SeasonAdapter.VH>() {
        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_chip, parent, false) as TextView)

        override fun getItemCount() = seasons.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = seasons[position]
            val eps = episodes.filter { it.season == s }
            val seen = eps.count { prefs.isWatched(it.url) && prefs.resumePosition(it.url) == 0L }
            holder.text.text = if (seen > 0) "Saison $s  ·  $seen/${eps.size} ✓" else "Saison $s"
            holder.text.tag = s
            holder.text.isSelected = s == currentSeason
            holder.text.setOnFocusChangeListener { _, has ->
                if (has) seasons.getOrNull(holder.bindingAdapterPosition)?.let { if (it != currentSeason) selectSeason(it) }
            }
            holder.text.setOnClickListener { episodeList.post { episodeList.getChildAt(0)?.requestFocus() } }
        }
    }

    inner class EpisodeAdapter : RecyclerView.Adapter<EpisodeAdapter.VH>() {
        var items: List<Episode> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.episodeImage)
            val title: TextView = v.findViewById(R.id.episodeTitle)
            val meta: TextView = v.findViewById(R.id.episodeMeta)
            val plot: TextView = v.findViewById(R.id.episodePlot)
            val watched: View = v.findViewById(R.id.episodeWatched)
            val progress: android.widget.ProgressBar = v.findViewById(R.id.episodeProgress)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            holder.title.text = "É${e.number} · ${cleanTitle(e.title)}"
            val resume = prefs.resumePosition(e.url)
            // Durée mémorisée à la lecture, sinon celle annoncée par le fournisseur.
            val total = prefs.resumeDuration(e.url).takeIf { it > 0 } ?: durationMs(e.duration)
            val seen = prefs.isWatched(e.url)
            holder.watched.visibility = if (seen && resume == 0L) View.VISIBLE else View.GONE
            if (resume > 0 && total > 0) {
                holder.progress.visibility = View.VISIBLE
                holder.progress.progress = ((resume * 100) / total).toInt().coerceIn(2, 100)
            } else holder.progress.visibility = View.GONE
            holder.title.alpha = if (seen && resume == 0L) 0.7f else 1f
            Backdrop.focusZoom(holder.itemView)
            holder.meta.text = listOfNotNull(
                formatDate(e.airDate),
                e.duration?.let { shortDuration(it) },
                when {
                    resume > 0 && total > 0 -> "Reprendre à ${formatTime(resume)} · encore ${(total - resume) / 60_000} min"
                    resume > 0 -> "Reprendre à ${formatTime(resume)}"
                    seen -> "Vu"
                    else -> null
                }
            ).joinToString("  ·  ")
            holder.itemView.setOnLongClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener true
                val ep = items[pos]
                val nowSeen = !prefs.isWatched(ep.url) || prefs.resumePosition(ep.url) > 0
                prefs.setWatched(ep.url, nowSeen)
                if (!nowSeen) prefs.saveResumePosition(ep.url, 0, 0)
                android.widget.Toast.makeText(this@SeriesActivity,
                    if (nowSeen) "Marqué comme vu" else "Marqué comme non vu", android.widget.Toast.LENGTH_SHORT).show()
                notifyItemChanged(pos)
                seasonAdapter.notifyDataSetChanged()
                true
            }
            holder.plot.text = e.plot ?: ""
            holder.plot.visibility = if (e.plot.isNullOrBlank()) View.GONE else View.VISIBLE
            if (e.image != null) holder.image.load(e.image) else holder.image.load(series.poster)
            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                // Toute la série est passée au lecteur : l'épisode suivant enchaîne d'une saison à l'autre.
                val e2 = items[pos]
                VodPlayerActivity.startEpisodes(this@SeriesActivity, series, episodes, episodes.indexOf(e2), fromSeries = true)
            }
        }
    }

    /** Affiches des séries similaires. */
    inner class SimilarAdapter(private val items: List<Series>) : RecyclerView.Adapter<SimilarAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.posterImage)
            val title: TextView = v.findViewById(R.id.posterTitle)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, position: Int) {
            val it = items[position]
            h.title.text = it.name
            if (it.poster != null) h.image.load(it.poster) else h.image.setImageDrawable(null)
            Backdrop.focusZoom(h.itemView)
            h.itemView.setOnClickListener { _ -> start(this@SeriesActivity, it); finish() }
        }
    }

    companion object {
        const val EXTRA_ID = "seriesId"

        /** « EN - Moonshiners - S01E01 - Titre » → « Titre ». */
        fun cleanTitle(t: String): String {
            val m = Regex("""S\d{1,2}\s*E\d{1,3}\s*[-–:]\s*(.+)$""", RegexOption.IGNORE_CASE).find(t)
            return m?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: t
        }

        /** « 2011-12-06 » → « 06/12/2011 ». */
        fun formatDate(d: String?): String? {
            val m = d?.let { Regex("""(\d{4})-(\d{2})-(\d{2})""").find(it) } ?: return null
            return "${m.groupValues[3]}/${m.groupValues[2]}/${m.groupValues[1]}"
        }

        /** « 00:43:10 » → « 43 min ». */
        fun shortDuration(d: String): String {
            val ms = durationMs(d)
            return if (ms <= 0) d else if (ms >= 3_600_000) "${ms / 3_600_000} h ${(ms % 3_600_000) / 60_000} min" else "${ms / 60_000} min"
        }

        fun start(ctx: Context, s: Series) {
            ctx.startActivity(Intent(ctx, SeriesActivity::class.java).putExtra(EXTRA_ID, s.id))
        }

        /** « 00:45:12 », « 45:12 », « 45 min » ou « 45 » → millisecondes (0 si illisible). */
        fun durationMs(d: String?): Long {
            if (d.isNullOrBlank()) return 0
            val parts = d.trim().split(":").mapNotNull { it.trim().toIntOrNull() }
            return when {
                parts.size == 3 -> ((parts[0] * 3600L) + parts[1] * 60L + parts[2]) * 1000
                parts.size == 2 -> (parts[0] * 60L + parts[1]) * 1000
                else -> (d.filter { it.isDigit() }.toLongOrNull() ?: 0) * 60_000
            }
        }

        fun formatTime(ms: Long): String {
            val t = ms / 1000
            val h = t / 3600
            val m = (t % 3600) / 60
            val s = t % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
