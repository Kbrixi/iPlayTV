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

/** Fiche d'une série : saisons à gauche, épisodes à droite. */
class SeriesActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var series: Series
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

        findViewById<TextView>(R.id.seriesName).text = s.name
        findViewById<TextView>(R.id.seriesMeta).text =
            listOfNotNull(s.category, s.rating?.let { "★ $it" }).joinToString("  ·  ")
        findViewById<TextView>(R.id.seriesPlot).text = s.plot ?: ""
        s.poster?.let { findViewById<ImageView>(R.id.seriesPoster).load(it) }
        val myList = findViewById<TextView>(R.id.seriesMyList)
        val key = "s:" + s.id
        fun paintMyList() { myList.text = if (prefs.inMyList(key)) "✓  DANS MA LISTE" else "+  MA LISTE" }
        paintMyList()
        myList.setOnClickListener { prefs.toggleMyList(key); paintMyList() }

        seasonList = findViewById(R.id.seasonList)
        episodeList = findViewById(R.id.episodeList)
        header = findViewById(R.id.episodeHeader)
        seasonList.layoutManager = LinearLayoutManager(this)
        seasonList.adapter = seasonAdapter
        episodeList.layoutManager = LinearLayoutManager(this)
        episodeList.adapter = episodeAdapter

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
        seasons = list.map { it.season }.distinct().sorted()
        seasonAdapter.notifyDataSetChanged()
        // Ouvrir sur le prochain épisode à regarder : l'épisode entamé, sinon le premier non vu.
        val next = list.firstOrNull { prefs.resumePosition(it.url) > 0 }
            ?: list.indexOfLast { prefs.isWatched(it.url) }.let { i -> if (i >= 0) list.getOrNull(i + 1) else null }
        val season = next?.season ?: seasons.firstOrNull() ?: 1
        selectSeason(season)
        if (next != null) {
            val pos = episodeAdapter.items.indexOf(next)
            episodeList.scrollToPosition(pos)
            episodeList.post { episodeList.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        } else {
            seasonList.post { seasonList.getChildAt(0)?.requestFocus() }
        }
    }

    private fun selectSeason(season: Int) {
        currentSeason = season
        val eps = episodes.filter { it.season == season }
        header.text = "Saison $season  ·  ${eps.size} épisode" + if (eps.size > 1) "s" else ""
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
        episodeAdapter.notifyItemRangeChanged(0, episodeAdapter.itemCount)
        seasonAdapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    inner class SeasonAdapter : RecyclerView.Adapter<SeasonAdapter.VH>() {
        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView)

        override fun getItemCount() = seasons.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = seasons[position]
            val eps = episodes.filter { it.season == s }
            val seen = eps.count { prefs.isWatched(it.url) && prefs.resumePosition(it.url) == 0L }
            holder.text.text = if (seen > 0) "Saison $s  ·  $seen/${eps.size} vus" else "Saison $s  (${eps.size})"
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
            holder.title.text = "${e.number}. ${e.title}"
            val resume = prefs.resumePosition(e.url)
            // Durée mémorisée à la lecture, sinon celle annoncée par le fournisseur.
            val total = prefs.resumeDuration(e.url).takeIf { it > 0 } ?: durationMs(e.duration)
            val seen = prefs.isWatched(e.url)
            holder.watched.visibility = if (seen && resume == 0L) View.VISIBLE else View.GONE
            if (resume > 0 && total > 0) {
                holder.progress.visibility = View.VISIBLE
                holder.progress.progress = ((resume * 100) / total).toInt().coerceIn(2, 100)
            } else holder.progress.visibility = View.GONE
            holder.title.alpha = if (seen && resume == 0L) 0.6f else 1f
            holder.meta.text = listOfNotNull(
                e.duration,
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

    companion object {
        const val EXTRA_ID = "seriesId"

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
