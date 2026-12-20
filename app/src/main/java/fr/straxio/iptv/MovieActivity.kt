package fr.straxio.iptv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.util.concurrent.Executors

/** Fiche d'un film : visuels, infos, lecture / reprise, bande-annonce et films du même genre. */
class MovieActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var movie: Movie
    private var trailer: String? = null
    private lateinit var trailerBg: TrailerBackground

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_movie)
        prefs = Prefs(this)
        val url = intent.getStringExtra(EXTRA_URL)
        val m = Vod.movies.firstOrNull { it.url == url }
        if (m == null) { finish(); return }
        movie = m
        trailerBg = TrailerBackground(findViewById(R.id.trailerBox)) { msg ->
            if (!isFinishing) android.widget.Toast.makeText(this@MovieActivity, "Bande-annonce : $msg", android.widget.Toast.LENGTH_LONG).show()
        }

        findViewById<TextView>(R.id.movieTitle).text = m.name
        showMeta(null)
        m.poster?.let {
            findViewById<ImageView>(R.id.moviePoster).load(it)
            findViewById<ImageView>(R.id.movieBackdrop).load(it)
        }
        findViewById<View>(R.id.moviePlay).setOnClickListener {
            VodPlayerActivity.start(this, movie, startMs = prefs.resumePosition(movie.url))
        }
        findViewById<View>(R.id.movieRestart).setOnClickListener {
            VodPlayerActivity.start(this, movie, startMs = 0L)
        }
        findViewById<View>(R.id.movieTrailer).setOnClickListener { openTrailer() }
        val myList = findViewById<TextView>(R.id.movieMyList)
        val key = "m:" + m.url
        fun paintMyList() { myList.text = if (prefs.inMyList(key)) "✓  DANS MA LISTE" else "+  MA LISTE" }
        paintMyList()
        myList.setOnClickListener { prefs.toggleMyList(key); paintMyList() }

        // Même film dans d'autres langues ou catégories.
        // Recherche faite en arrière-plan : le bouton apparaît quand elle est prête.
        Thread {
            val versions = runCatching { Versions.movies(m) }.getOrDefault(listOf(m))
            main.post {
                if (isFinishing || versions.size < 2) return@post
                findViewById<TextView>(R.id.movieVersions).apply {
                    text = "VERSIONS (${versions.size})"
                    visibility = View.VISIBLE
                    setOnClickListener {
                        Versions.choose(this@MovieActivity, versions, m, { Versions.label(it.category, it.name) }) { v -> open(this@MovieActivity, v); finish() }
                    }
                }
            }
        }.start()

        // Films du même genre
        val reco = Vod.similarMovies(m.category, m.url, 15)
        val row = findViewById<RecyclerView>(R.id.movieReco)
        row.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        row.adapter = RecoAdapter(reco)
        val visible = reco.isNotEmpty()
        row.visibility = if (visible) View.VISIBLE else View.GONE
        findViewById<View>(R.id.movieRecoTitle).visibility = if (visible) View.VISIBLE else View.GONE

        findViewById<View>(R.id.moviePlay).requestFocus()

        executor.execute {
            val info = runCatching { Vod.movieInfo(prefs, m) }.getOrNull()
            main.post {
                if (isFinishing) return@post
                findViewById<View>(R.id.movieLoading).visibility = View.GONE
                if (info != null) showInfo(info)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::movie.isInitialized) return
        trailerBg.resume()
        // Bouton « Reprendre » si le film a été commencé.
        val pos = prefs.resumePosition(movie.url)
        val play = findViewById<TextView>(R.id.moviePlay)
        val restart = findViewById<View>(R.id.movieRestart)
        if (pos > 0) {
            play.text = "▶  REPRENDRE À ${SeriesActivity.formatTime(pos)}"
            restart.visibility = View.VISIBLE
        } else {
            play.text = "▶  LECTURE"
            restart.visibility = View.GONE
        }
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

    private fun showMeta(info: MovieInfo?) {
        val year = info?.releaseDate?.take(4) ?: movie.year
        val rating = info?.rating ?: movie.rating
        findViewById<TextView>(R.id.movieMeta).text = listOfNotNull(
            year,
            info?.duration?.let { formatDuration(it) },
            info?.genre ?: movie.category,
            rating?.let { "★ $it" }
        ).joinToString("   ·   ")
    }

    private fun showInfo(info: MovieInfo) {
        showMeta(info)
        findViewById<TextView>(R.id.moviePlot).text = info.plot ?: ""
        findViewById<TextView>(R.id.movieCredits).text = listOfNotNull(
            info.director?.let { "Réalisation : $it" },
            info.cast?.let { "Avec : $it" }
        ).joinToString("\n")
        info.backdrop?.let { findViewById<ImageView>(R.id.movieBackdrop).load(it) }
        trailerBg.play(info.trailer)
        if (movie.poster == null) info.cover?.let { findViewById<ImageView>(R.id.moviePoster).load(it) }
        trailer = info.trailer
        findViewById<View>(R.id.movieTrailer).visibility = if (trailer != null) View.VISIBLE else View.GONE
    }

    private fun formatDuration(d: String): String {
        // Formats rencontrés : « 01:52:30 », « 112 », « 112 min ».
        val parts = d.split(":").mapNotNull { it.trim().toIntOrNull() }
        val minutes = when {
            parts.size >= 2 -> parts[0] * 60 + parts[1]
            else -> d.filter { it.isDigit() }.toIntOrNull() ?: return d
        }
        return if (minutes >= 60) "${minutes / 60} h ${"%02d".format(minutes % 60)}" else "$minutes min"
    }

    private fun openTrailer() {
        val t = trailer ?: return
        val url = if (t.startsWith("http")) t else "https://www.youtube.com/watch?v=$t"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Aucune application YouTube sur la box pour lire la bande-annonce", Toast.LENGTH_LONG).show()
        }
    }

    inner class RecoAdapter(private val items: List<Movie>) : RecyclerView.Adapter<RecoAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.posterImage)
            val placeholder: TextView = v.findViewById(R.id.posterPlaceholder)
            val badge: TextView = v.findViewById(R.id.posterBadge)
            val title: TextView = v.findViewById(R.id.posterTitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false)
            v.layoutParams = RecyclerView.LayoutParams((118 * resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            return VH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val m = items[position]
            h.title.text = m.name
            val badge = m.rating?.let { "★ $it" } ?: m.year
            h.badge.text = badge ?: ""
            h.badge.visibility = if (badge.isNullOrBlank()) View.GONE else View.VISIBLE
            h.placeholder.text = if (m.poster == null) m.name else ""
            if (m.poster != null) h.image.load(m.poster) else { h.image.dispose(); h.image.setImageDrawable(null) }
            h.itemView.setOnClickListener { open(this@MovieActivity, m); finish() }
        }
    }

    companion object {
        const val EXTRA_URL = "movieUrl"

        fun open(ctx: Context, m: Movie) {
            ctx.startActivity(Intent(ctx, MovieActivity::class.java).putExtra(EXTRA_URL, m.url))
        }
    }
}
