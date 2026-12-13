package fr.straxio.iptv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Écran d'accueil, dans l'esprit de Wavvy : direct, accès rapides et rangées. */
@OptIn(UnstableApi::class)
class HomeActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var liveCard: View
    private lateinit var livePlayer: PlayerView
    private lateinit var liveEmpty: View
    private lateinit var liveLogo: ImageView
    private lateinit var liveName: TextView
    private lateinit var tileTv: View
    private lateinit var tileMovies: View
    private lateinit var tileSeries: View
    private lateinit var loading: View
    private lateinit var loadingText: TextView

    private var player: ExoPlayer? = null
    private var liveChannel: Channel? = null
    private var loadingNow = false
    private var setupOpened = false
    private var firstFocusDone = false

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            clock.text = SimpleDateFormat("HH:mm", Locale.FRENCH).format(now)
            date.text = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH).format(now)
            main.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        prefs = Prefs(this)

        clock = findViewById(R.id.homeClock)
        date = findViewById(R.id.homeDate)
        liveCard = findViewById(R.id.liveCard)
        livePlayer = findViewById(R.id.livePlayer)
        liveEmpty = findViewById(R.id.liveEmpty)
        liveLogo = findViewById(R.id.liveLogo)
        liveName = findViewById(R.id.liveName)
        tileTv = findViewById(R.id.tileTv)
        tileMovies = findViewById(R.id.tileMovies)
        tileSeries = findViewById(R.id.tileSeries)
        loading = findViewById(R.id.homeLoading)
        loadingText = findViewById(R.id.homeLoadingText)

        setupTile(tileTv, R.drawable.ic_tv, "TV EN DIRECT")
        setupTile(tileMovies, R.drawable.ic_movie, "FILMS")
        setupTile(tileSeries, R.drawable.ic_series, "SÉRIES")

        liveCard.setOnClickListener {
            val c = liveChannel
            if (c != null) openBrowse("tv", playKey = c.key, fullscreen = true) else openBrowse("tv")
        }
        tileTv.setOnClickListener { openBrowse("tv") }
        tileMovies.setOnClickListener { openBrowse("movies") }
        tileSeries.setOnClickListener { openBrowse("series") }
        findViewById<View>(R.id.pillSearch).setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        findViewById<View>(R.id.pillSettings).setOnClickListener { openSetup() }
        findViewById<View>(R.id.pillProfile).setOnClickListener { Profiles.choose(this) { onProfileChanged() } }
        findViewById<View>(R.id.pillGuide).setOnClickListener {
            if (ChannelRepo.loaded) startActivity(Intent(this, GuideActivity::class.java))
        }
        findViewById<View>(R.id.homeRetry).setOnClickListener { loadChannels() }
        findViewById<View>(R.id.homeSetup).setOnClickListener { openSetup() }

        for (id in listOf(R.id.rowResume, R.id.rowMyList, R.id.rowFav, R.id.rowMovies, R.id.rowSeries)) {
            findViewById<RecyclerView>(id).apply {
                layoutManager = LinearLayoutManager(this@HomeActivity, LinearLayoutManager.HORIZONTAL, false)
                itemAnimator = null
            }
        }
    }

    private fun setupTile(v: View, icon: Int, title: String) {
        v.findViewById<ImageView>(R.id.tileIcon).setImageResource(icon)
        v.findViewById<TextView>(R.id.tileTitle).text = title
    }

    private fun openBrowse(section: String, playKey: String? = null, fullscreen: Boolean = false) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SECTION, section)
                .putExtra(MainActivity.EXTRA_PLAY, playKey)
                .putExtra(MainActivity.EXTRA_FULLSCREEN, fullscreen)
        )
    }

    private fun openSetup() = startActivity(Intent(this, SetupActivity::class.java))

    // ---------------- Cycle de vie ----------------

    override fun onStart() {
        super.onStart()
        main.post(tick)
    }

    /**
     * L'aperçu du direct n'existe que pendant que l'accueil est au premier plan : il est libéré
     * AVANT que l'écran suivant ne démarre sa chaîne, pour ne jamais ouvrir deux connexions à la
     * fois chez le fournisseur (beaucoup d'abonnements n'en autorisent qu'une).
     */
    private fun startPreviewPlayer() {
        if (player != null) return
        player = Players.livePlayer(this, preview = true).also {
            it.volume = 0f // aperçu muet, comme le mini-lecteur de Wavvy
            livePlayer.player = it
        }
        startLivePreview()
    }

    override fun onPause() {
        super.onPause()
        player?.release()
        player = null
        livePlayer.player = null
    }

    override fun onResume() {
        super.onResume()
        startPreviewPlayer()
        showLastCrash()
        Updater.resumePendingInstall(this)
        if (!prefs.isConfigured) {
            if (setupOpened) { finish(); return }
            setupOpened = true
            openSetup()
            return
        }
        paintProfile()
        // Données des autres appareils (favoris, Ma liste, reprises…).
        Sync.pull { changed -> if (changed && !isFinishing) onProfileChanged() }
        if (!Profiles.chosen && prefs.profiles().size > 1) Profiles.choose(this) { onProfileChanged() }
        else Profiles.chosen = true
        if (!ChannelRepo.loaded) loadChannels() else { refresh(); Updater.checkOnLaunch(this) }
    }

    private fun paintProfile() {
        findViewById<TextView>(R.id.pillProfile).text = "👤  " + prefs.currentProfile().name.uppercase()
    }

    private fun onProfileChanged() {
        Categories.unlocked = false
        paintProfile()
        liveChannel = null
        if (ChannelRepo.loaded) refresh()
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun showLastCrash() {
        val f = App.crashFile(application)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        if (text.isBlank()) return
        android.app.AlertDialog.Builder(this)
            .setTitle("iPlayTV s'est arrêtée lors de la dernière utilisation")
            .setMessage("Prends cet écran en photo et envoie-le pour correction :\n\n" + text.lines().take(14).joinToString("\n"))
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------------- Données ----------------

    private fun loadChannels() {
        if (loadingNow) return
        loadingNow = true
        loading.visibility = View.VISIBLE
        findViewById<View>(R.id.homeSpinner).visibility = View.VISIBLE
        findViewById<View>(R.id.homeLoadingButtons).visibility = View.GONE
        loadingText.text = "Chargement des chaînes…"
        executor.execute {
            // 1. Copie locale : l'accueil s'affiche tout de suite.
            if (ChannelRepo.loadCached(prefs)) {
                main.post {
                    if (isFinishing) return@post
                    loading.visibility = View.GONE
                    refresh()
                    Updater.checkOnLaunch(this)
                }
                // 2. Mise à jour depuis le fournisseur, sans bloquer l'écran.
                val ok = runCatching { ChannelRepo.load(prefs) }.isSuccess
                main.post {
                    loadingNow = false
                    if (ok && !isFinishing) refresh()
                }
                return@execute
            }
            val err = runCatching { ChannelRepo.load(prefs) }.exceptionOrNull()
            main.post {
                loadingNow = false
                if (isFinishing) return@post
                if (err == null) {
                    loading.visibility = View.GONE
                    refresh()
                    Updater.checkOnLaunch(this)
                } else {
                    findViewById<View>(R.id.homeSpinner).visibility = View.GONE
                    loadingText.text = "Impossible de charger la liste.\n" + (err.message ?: err.javaClass.simpleName)
                    findViewById<View>(R.id.homeLoadingButtons).visibility = View.VISIBLE
                    findViewById<View>(R.id.homeRetry).requestFocus()
                }
            }
        }
    }

    private fun loadVodInBackground() {
        if (!Vod.moviesLoaded) executor.execute {
            runCatching { Vod.loadMovies(prefs) }
            main.post { if (!isFinishing) refreshVod() }
        }
        if (!Vod.seriesLoaded) executor.execute {
            runCatching { Vod.loadSeries(prefs) }
            main.post { if (!isFinishing) refreshVod() }
        }
    }

    private fun refresh() {
        // Tuile TV : logos des favoris d'abord, puis des premières chaînes.
        val favs = prefs.favorites()
        val withLogos = Categories.allowedChannels().filter { it.logo != null }
        val tvLogos = (withLogos.filter { favs.contains(it.key) } + withLogos).distinct().take(6).map { it.logo }
        fillMosaic(tileTv, tvLogos, logos = true)
        tileTv.findViewById<TextView>(R.id.tileSubtitle).text =
            "${ChannelRepo.channels.size} chaînes · ${ChannelRepo.groups.size} catégories"

        // Direct : dernière chaîne regardée.
        val last = ChannelRepo.byKey[prefs.lastChannel] ?: prefs.favorites().firstNotNullOfOrNull { ChannelRepo.byKey[it] }
        if (last?.key != liveChannel?.key) {
            liveChannel = last
            startLivePreview()
        }

        // Rangées chaînes.
        val favList = ChannelRepo.channels.filter { favs.contains(it.key) }
        setRow(R.id.rowFavTitle, R.id.rowFav, ChannelRowAdapter(favList))

        refreshVod()
        loadVodInBackground()

        if (!firstFocusDone) {
            firstFocusDone = true
            liveCard.requestFocus()
        }
    }

    private fun refreshVod() {
        val resume = prefs.resumeList()
        setRow(R.id.rowResumeTitle, R.id.rowResume, PosterRowAdapter(resume))

        // Ma liste : films et séries ajoutés depuis leur fiche.
        val moviesByUrl = if (Vod.moviesLoaded) Vod.movies.associateBy { it.url } else emptyMap()
        val seriesById = if (Vod.seriesLoaded) Vod.series.associateBy { it.id } else emptyMap()
        val mine: List<Any> = prefs.myList().mapNotNull {
            when {
                it.startsWith("m:") -> moviesByUrl[it.substring(2)]
                it.startsWith("s:") -> seriesById[it.substring(2)]
                else -> null
            }
        }
        setRow(R.id.rowMyListTitle, R.id.rowMyList, PosterRowAdapter(mine))
        // Rangée toujours visible : vide, elle explique comment l'alimenter.
        findViewById<TextView>(R.id.rowMyListTitle).apply {
            visibility = View.VISIBLE
            text = when {
                mine.isNotEmpty() -> "Ma liste"
                prefs.myList().isNotEmpty() && !(Vod.moviesLoaded && Vod.seriesLoaded) -> "Ma liste · chargement…"
                else -> "Ma liste · vide : ajoute un film ou une série avec « + MA LISTE » sur sa fiche"
            }
        }

        if (Vod.moviesLoaded) {
            val newest = Vod.newestMovies(20)
            setRow(R.id.rowMoviesTitle, R.id.rowMovies, PosterRowAdapter(newest))
            fillMosaic(tileMovies, newest.mapNotNull { it.poster }.take(6), logos = false)
            tileMovies.findViewById<TextView>(R.id.tileSubtitle).text =
                if (Vod.movies.isEmpty()) "Aucun film" else "${Vod.movies.size} films"
        } else {
            tileMovies.findViewById<TextView>(R.id.tileSubtitle).text = "Chargement…"
        }
        if (Vod.seriesLoaded) {
            val newest = Vod.newestSeries(20)
            setRow(R.id.rowSeriesTitle, R.id.rowSeries, PosterRowAdapter(newest))
            fillMosaic(tileSeries, newest.mapNotNull { it.poster }.take(6), logos = false)
            tileSeries.findViewById<TextView>(R.id.tileSubtitle).text =
                if (Vod.series.isEmpty()) "Aucune série" else "${Vod.series.size} séries"
        } else {
            tileSeries.findViewById<TextView>(R.id.tileSubtitle).text = "Chargement…"
        }
    }

    private fun setRow(titleId: Int, rowId: Int, adapter: RecyclerView.Adapter<*>) {
        val row = findViewById<RecyclerView>(rowId)
        val visible = adapter.itemCount > 0
        findViewById<View>(titleId).visibility = if (visible) View.VISIBLE else View.GONE
        row.visibility = if (visible) View.VISIBLE else View.GONE
        // Ne pas remplacer une rangée qui a le focus (on perdrait la position).
        if (row.hasFocus() && row.adapter?.itemCount == adapter.itemCount) {
            row.adapter?.notifyItemRangeChanged(0, adapter.itemCount)
            return
        }
        row.adapter = adapter
    }

    private fun fillMosaic(tile: View, urls: List<String?>, logos: Boolean) {
        val ids = listOf(R.id.m0, R.id.m1, R.id.m2, R.id.m3, R.id.m4, R.id.m5)
        ids.forEachIndexed { i, id ->
            val iv = tile.findViewById<ImageView>(id)
            iv.scaleType = if (logos) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            iv.setPadding(if (logos) 6 else 0, if (logos) 6 else 0, if (logos) 6 else 0, if (logos) 6 else 0)
            val u = urls.getOrNull(i)
            if (u != null) iv.load(u) else { iv.dispose(); iv.setImageDrawable(null) }
        }
    }

    private fun startLivePreview() {
        val p = player ?: return
        val c = liveChannel
        if (c == null) {
            liveEmpty.visibility = View.VISIBLE
            liveName.text = ""
            liveLogo.setImageDrawable(null)
            return
        }
        liveEmpty.visibility = View.GONE
        liveName.text = c.name
        Epg.request(prefs, c) { list ->
            val now = System.currentTimeMillis()
            val cur = list.firstOrNull { it.start <= now && it.end > now }
            if (liveChannel?.key == c.key && cur != null) liveName.text = "${c.name}  ·  ${cur.title}"
        }
        if (c.logo != null) liveLogo.load(c.logo) else liveLogo.setImageDrawable(null)
        val b = MediaItem.Builder().setUri(c.url)
        if (c.url.contains(".m3u8", true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        p.setMediaItem(b.build())
        p.prepare()
        p.playWhenReady = true
    }

    // ---------------- Rangées ----------------

    inner class ChannelRowAdapter(private val items: List<Channel>) : RecyclerView.Adapter<ChannelRowAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val logo: ImageView = v.findViewById(R.id.hcLogo)
            val initials: TextView = v.findViewById(R.id.hcInitials)
            val name: TextView = v.findViewById(R.id.hcName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_home_channel, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val c = items[position]
            h.name.text = c.name
            if (c.logo != null) {
                h.initials.text = ""
                h.logo.load(c.logo)
            } else {
                h.logo.dispose(); h.logo.setImageDrawable(null)
                h.initials.text = c.name.take(4).uppercase()
            }
            h.itemView.setOnClickListener { openBrowse("tv", playKey = c.key, fullscreen = true) }
            Backdrop.focusZoom(h.itemView)
        }
    }

    inner class PosterRowAdapter(private val items: List<Any>) : RecyclerView.Adapter<PosterRowAdapter.VH>() {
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
            val name: String
            val poster: String?
            val badge: String?
            when (val it = items[position]) {
                is Movie -> { name = it.name; poster = it.poster; badge = it.rating?.let { r -> "★ $r" } ?: it.year }
                is Series -> { name = it.name; poster = it.poster; badge = it.rating?.let { r -> "★ $r" } }
                is ResumeEntry -> {
                    name = it.title; poster = it.poster
                    val left = (it.duration - it.position) / 60_000
                    badge = if (it.duration > 0 && left > 0) "Encore $left min" else "▶ Reprendre"
                }
                else -> return
            }
            h.title.text = name
            h.badge.text = badge ?: ""
            h.badge.visibility = if (badge.isNullOrBlank()) View.GONE else View.VISIBLE
            h.placeholder.text = if (poster == null) name else ""
            if (poster != null) h.image.load(poster) else { h.image.dispose(); h.image.setImageDrawable(null) }
            Backdrop.focusZoom(h.itemView) { Backdrop.show(findViewById(R.id.backdrop), poster) }
            h.itemView.setOnClickListener {
                when (val it = items[h.bindingAdapterPosition]) {
                    is Movie -> MovieActivity.open(this@HomeActivity, it)
                    is Series -> SeriesActivity.start(this@HomeActivity, it)
                    is ResumeEntry -> VodPlayerActivity.resume(this@HomeActivity, it)
                }
            }
        }
    }
}
