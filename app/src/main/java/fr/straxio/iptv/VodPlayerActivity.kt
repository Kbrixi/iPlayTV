package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load

/**
 * Lecture d'un film ou d'un épisode : options (audio, sous-titres, format, vitesse, veille),
 * épisode suivant pendant le générique, écran de fin avec la suite et des suggestions.
 */
@OptIn(UnstableApi::class)
class VodPlayerActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())

    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var error: TextView
    private lateinit var seekHint: TextView
    private lateinit var skipToNext: TextView
    private lateinit var optPanel: View
    private lateinit var optPanelTitle: TextView
    private lateinit var optPanelList: RecyclerView
    private lateinit var endScreen: View
    private lateinit var endPlayNext: TextView
    private lateinit var optPrev: View
    private lateinit var optNext: View
    private lateinit var optSeries: View

    private var player: ExoPlayer? = null

    // Contenu
    private var urls: Array<String> = emptyArray()
    private var titles: Array<String> = emptyArray()
    private var subtitles: Array<String> = emptyArray()
    private var images: Array<String> = emptyArray()
    private var plots: Array<String> = emptyArray()
    private var poster: String? = null
    private var seriesId: String? = null
    private var category: String? = null
    private var fromSeries = false
    private var index = 0
    private lateinit var skipIntro: TextView
    /** Génériques et résumé de l'épisode en cours (TheIntroDB), null tant qu'inconnus. */
    private var segments: List<Intros.Segment>? = null
    private var segmentsFor = -1
    private var currentSegment: Intros.Segment? = null
    private val segExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var resumeMs = -1L
    private var askResume = true
    private var noResume = false
    private var fallbacks: ArrayDeque<String> = ArrayDeque()

    // Options
    private var resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var speed = 1f
    private var sleepAt = 0L
    private val sleepCheck = object : Runnable {
        override fun run() {
            if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
                savePosition(); finish(); return
            }
            main.postDelayed(this, 30_000)
        }
    }

    // Fin
    private var countdown = 0
    private val countdownTick = object : Runnable {
        override fun run() {
            if (countdown <= 0) { playIndex(index + 1); return }
            endPlayNext.text = "ÉPISODE SUIVANT ($countdown)"
            countdown--
            main.postDelayed(this, 1000)
        }
    }
    private val progressWatch = object : Runnable {
        override fun run() {
            updateSkipButton()
            main.postDelayed(this, 1000)
        }
    }
    private val hideSeekHint = Runnable { seekHint.visibility = View.GONE }

    private val isSeries get() = seriesId != null
    private val hasNext get() = isSeries && index + 1 < urls.size
    private val hasPrev get() = isSeries && index > 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vod_player)
        prefs = Prefs(this)

        playerView = findViewById(R.id.vodPlayerView)
        topBar = findViewById(R.id.vodTopBar)
        title = findViewById(R.id.vodTitle)
        subtitle = findViewById(R.id.vodSubtitle)
        error = findViewById(R.id.vodError)
        seekHint = findViewById(R.id.seekHint)
        skipToNext = findViewById(R.id.skipToNext)
        skipIntro = findViewById(R.id.skipIntro)
        optPanel = findViewById(R.id.optPanel)
        optPanelTitle = findViewById(R.id.optPanelTitle)
        optPanelList = findViewById(R.id.optPanelList)
        optPanelList.layoutManager = LinearLayoutManager(this)
        endScreen = findViewById(R.id.endScreen)
        endPlayNext = findViewById(R.id.endPlayNext)
        optPrev = findViewById(R.id.optPrev)
        optNext = findViewById(R.id.optNext)
        optSeries = findViewById(R.id.optSeries)

        urls = intent.getStringArrayExtra(EXTRA_URLS) ?: emptyArray()
        titles = intent.getStringArrayExtra(EXTRA_TITLES) ?: emptyArray()
        subtitles = intent.getStringArrayExtra(EXTRA_SUBTITLES) ?: emptyArray()
        images = intent.getStringArrayExtra(EXTRA_IMAGES) ?: emptyArray()
        plots = intent.getStringArrayExtra(EXTRA_PLOTS) ?: emptyArray()
        poster = intent.getStringExtra(EXTRA_POSTER)
        seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        category = intent.getStringExtra(EXTRA_CATEGORY)
        fromSeries = intent.getBooleanExtra(EXTRA_FROM_SERIES, false)
        noResume = intent.getBooleanExtra(EXTRA_NO_RESUME, false)
        fallbacks = ArrayDeque((intent.getStringArrayExtra(EXTRA_FALLBACKS) ?: emptyArray()).toList())
        if (noResume) askResume = false
        index = savedInstanceState?.getInt(EXTRA_INDEX) ?: intent.getIntExtra(EXTRA_INDEX, 0)
        resumeMs = savedInstanceState?.getLong(KEY_POS, -1L) ?: -1L
        askResume = savedInstanceState == null
        val startExtra = intent.getLongExtra(EXTRA_START, -1L)
        if (savedInstanceState == null && startExtra >= 0) {
            resumeMs = startExtra
            askResume = false
        }
        if (urls.isEmpty()) { finish(); return }
        index = index.coerceIn(0, urls.size - 1)

        playerView.keepScreenOn = true
        playerView.setControllerShowTimeoutMs(5000)
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            if (optPanel.visibility != View.VISIBLE) topBar.visibility = v
        })

        // Barre d'options
        findViewById<View>(R.id.optAudio).setOnClickListener { showTrackPanel(C.TRACK_TYPE_AUDIO) }
        findViewById<View>(R.id.optSubs).setOnClickListener { showTrackPanel(C.TRACK_TYPE_TEXT) }
        findViewById<View>(R.id.optFormat).setOnClickListener { showFormatPanel() }
        findViewById<View>(R.id.optSpeed).setOnClickListener { showSpeedPanel() }
        findViewById<View>(R.id.optSleep).setOnClickListener { showSleepPanel() }
        optPrev.setOnClickListener { playIndex(index - 1) }
        optNext.setOnClickListener { playIndex(index + 1) }
        optSeries.setOnClickListener { backToSeries() }
        skipToNext.setOnClickListener { playIndex(index + 1) }
        skipIntro.setOnClickListener {
            val s = currentSegment ?: return@setOnClickListener
            player?.seekTo(s.endMs)
            skipIntro.visibility = View.GONE
        }
        // Tant qu'une option a le focus, les commandes restent affichées.
        for (id in listOf(R.id.optAudio, R.id.optSubs, R.id.optFormat, R.id.optSpeed, R.id.optSleep,
            R.id.optPrev, R.id.optNext, R.id.optSeries)) {
            findViewById<View>(id).setOnFocusChangeListener { _, has ->
                playerView.setControllerShowTimeoutMs(if (has) 0 else 5000)
                if (has) playerView.showController()
            }
        }

        // Écran de fin
        endPlayNext.setOnClickListener { playIndex(index + 1) }
        endPlayNext.setOnFocusChangeListener { _, has -> if (!has) stopCountdown() }
        findViewById<View>(R.id.endReplay).setOnClickListener { hideEndScreen(); player?.seekTo(0); player?.play() }
        findViewById<View>(R.id.endToSeries).setOnClickListener { backToSeries() }
        findViewById<View>(R.id.endClose).setOnClickListener { finish() }
        findViewById<RecyclerView>(R.id.endReco).layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        updateEpisodeButtons()
    }

    override fun onStart() {
        super.onStart()
        if (urls.isEmpty()) return
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
        val p = ExoPlayer.Builder(this, Players.renderers(this))
            .setTrackSelector(Players.trackSelector(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                // Replay : autre format d'adresse en secours.
                val alt = fallbacks.removeFirstOrNull()
                if (alt != null) {
                    urls = urls.copyOf().also { it[index] = alt }
                    loadCurrent(0)
                    return
                }
                error.text = "Lecture impossible\n(${e.errorCodeName})"
                error.visibility = View.VISIBLE
                playerView.showController()
            }

            // Les commandes s'affichent au démarrage puis disparaissent au bout de 5 s.
            // (L'affichage automatique de Media3 les laissait visibles en permanence
            // quand la lecture démarrait en pause ou après la question de reprise.)
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (optPanel.visibility == View.VISIBLE || endScreen.visibility == View.VISIBLE) return
                if (!anyOptionFocused()) playerView.setControllerShowTimeoutMs(5000)
                playerView.showController()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) error.visibility = View.GONE
                if (state == Player.STATE_ENDED) {
                    prefs.saveResumePosition(urls[index], 0, 0)
                    if (!noResume) prefs.setWatched(urls[index], true)
                    showEndScreen()
                }
            }
        })
        playerView.player = p
        p.playbackParameters = PlaybackParameters(speed)
        player = p
        playerView.resizeMode = resizeMode
        loadCurrent(resumeMs)
        main.post(progressWatch)
        main.post(sleepCheck)
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        main.removeCallbacks(progressWatch)
        main.removeCallbacks(sleepCheck)
        stopCountdown()
        player?.release()
        player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_INDEX, index)
        outState.putLong(KEY_POS, player?.currentPosition ?: resumeMs)
    }

    // ---------------- Lecture ----------------

    /** Charge l'élément courant. startMs < 0 : propose de reprendre là où on s'était arrêté. */
    private fun loadCurrent(startMs: Long) {
        val p = player ?: return
        hideEndScreen()
        error.visibility = View.GONE
        skipToNext.visibility = View.GONE
        skipIntro.visibility = View.GONE
        segments = null
        segmentsFor = -1
        val saved = prefs.resumePosition(urls[index])
        p.setMediaItem(MediaItem.Builder().setUri(urls[index]).setMediaId(urls[index]).build(), startMs.coerceAtLeast(0))
        p.prepare()
        title.text = titles.getOrNull(index) ?: ""
        subtitle.text = subtitles.getOrNull(index) ?: ""
        updateEpisodeButtons()

        if (startMs < 0 && askResume && saved > 0) {
            askResume = false
            p.playWhenReady = false
            AlertDialog.Builder(this)
                .setTitle(titles.getOrNull(index) ?: "")
                .setItems(arrayOf("Reprendre à ${SeriesActivity.formatTime(saved)}", "Reprendre depuis le début")) { _, which ->
                    if (which == 0) p.seekTo(saved)
                    p.play()
                }
                .setOnCancelListener { p.seekTo(saved); p.play() }
                .show()
        } else {
            askResume = false
            p.playWhenReady = true
        }
        playerView.requestFocus()
        playerView.showController()
    }

    private fun anyOptionFocused(): Boolean = findViewById<View>(R.id.vodChips).hasFocus()

    private fun playIndex(i: Int) {
        if (i !in urls.indices) return
        stopCountdown()
        savePosition()
        index = i
        resumeMs = -1L
        askResume = true
        loadCurrent(-1L)
    }

    private fun savePosition() {
        if (noResume) return
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED || p.playbackState == Player.STATE_IDLE) return
        prefs.saveResumePosition(
            urls[index], p.currentPosition, p.duration,
            titles.getOrNull(index), images.getOrNull(index)?.ifBlank { null } ?: poster,
            subtitles.getOrNull(index) ?: "", seriesId, category
        )
        resumeMs = p.currentPosition
    }

    private fun updateEpisodeButtons() {
        optPrev.visibility = if (hasPrev) View.VISIBLE else View.GONE
        optNext.visibility = if (hasNext) View.VISIBLE else View.GONE
        optSeries.visibility = if (isSeries) View.VISIBLE else View.GONE
    }

    /** « Épisode suivant » pendant les 2 min 30 de la fin (générique). */
    private fun updateSkipButton() {
        val p = player ?: return
        val d = p.duration
        val pos = p.currentPosition
        val left = d - pos
        loadSegments(d)
        updateIntroButton(pos)
        // Générique de fin connu : le bouton apparaît à son début, sinon 2 min 30 avant la fin.
        val credits = segments?.lastOrNull { it.kind == "credits" && it.startMs > d / 2 }
        val inCredits = if (credits != null) pos >= credits.startMs else left in 1..150_000
        val show = hasNext && d > 0 && left > 0 && inCredits && endScreen.visibility != View.VISIBLE
        if (show && skipToNext.visibility != View.VISIBLE) {
            skipToNext.visibility = View.VISIBLE
            if (!playerView.isControllerFullyVisible) skipToNext.requestFocus()
        } else if (!show && skipToNext.visibility == View.VISIBLE) {
            skipToNext.visibility = View.GONE
        }
    }

    /** Récupère une fois par épisode les moments des génériques. */
    private fun loadSegments(durationMs: Long) {
        if (!isSeries || segmentsFor == index || durationMs <= 0) return
        segmentsFor = index
        val i = index
        val sid = seriesId ?: return
        val ep = Intros.parse(subtitles.getOrNull(i)) ?: return
        segExecutor.execute {
            val tmdb = Vod.seriesTmdb(prefs, sid)
            val list = if (tmdb == null) emptyList() else Intros.fetch(tmdb, ep.first, ep.second, durationMs)
            main.post { if (index == i) segments = list }
        }
    }

    private fun updateIntroButton(pos: Long) {
        val seg = segments?.firstOrNull { it.kind != "credits" && pos >= it.startMs && pos < it.endMs - 2000 }
        currentSegment = seg
        if (seg != null && endScreen.visibility != View.VISIBLE) {
            skipIntro.text = if (seg.kind == "recap") "PASSER LE RÉSUMÉ ⏭" else "PASSER LE GÉNÉRIQUE ⏭"
            if (skipIntro.visibility != View.VISIBLE) {
                skipIntro.visibility = View.VISIBLE
                if (!playerView.isControllerFullyVisible) skipIntro.requestFocus()
            }
        } else if (skipIntro.visibility == View.VISIBLE) {
            skipIntro.visibility = View.GONE
        }
    }

    private fun backToSeries() {
        savePosition()
        val id = seriesId ?: return
        if (!fromSeries) Vod.series.firstOrNull { it.id == id }?.let { SeriesActivity.start(this, it) }
        finish()
    }

    // ---------------- Fin ----------------

    private fun showEndScreen() {
        playerView.hideController()
        skipToNext.visibility = View.GONE
        skipIntro.visibility = View.GONE
        optPanel.visibility = View.GONE
        endScreen.visibility = View.VISIBLE
        findViewById<TextView>(R.id.endTitle).text = if (isSeries) "Fin de l'épisode" else "Fin du film"
        findViewById<TextView>(R.id.endSubtitle).text = titles.getOrNull(index) ?: ""

        findViewById<View>(R.id.endNextBlock).visibility = if (hasNext) View.VISIBLE else View.GONE
        endPlayNext.visibility = if (hasNext) View.VISIBLE else View.GONE
        findViewById<View>(R.id.endToSeries).visibility = if (isSeries) View.VISIBLE else View.GONE
        showRecommendations()
        if (hasNext) {
            val n = index + 1
            findViewById<TextView>(R.id.endNextTitle).text =
                listOfNotNull(subtitles.getOrNull(n), titles.getOrNull(n)).joinToString(" · ")
            findViewById<TextView>(R.id.endNextPlot).text = plots.getOrNull(n) ?: ""
            val img = images.getOrNull(n)?.ifBlank { null } ?: poster
            val iv = findViewById<ImageView>(R.id.endNextImage)
            if (img != null) iv.load(img) else iv.dispose()
            endPlayNext.requestFocus()
            countdown = 10
            main.post(countdownTick)
        } else {
            findViewById<View>(if (isSeries) R.id.endToSeries else R.id.endReplay).requestFocus()
        }
    }

    private fun hideEndScreen() {
        endScreen.visibility = View.GONE
        stopCountdown()
    }

    private fun stopCountdown() {
        main.removeCallbacks(countdownTick)
        endPlayNext.text = "ÉPISODE SUIVANT"
    }

    private fun showRecommendations() {
        val items: List<Any> = if (isSeries) {
            val cat = category ?: Vod.series.firstOrNull { it.id == seriesId }?.category
            if (cat == null) emptyList() else Vod.similarSeries(cat, seriesId, 15)
        } else {
            val cat = category
            if (cat == null) emptyList() else Vod.similarMovies(cat, urls[index], 15)
        }
        val row = findViewById<RecyclerView>(R.id.endReco)
        val visible = items.isNotEmpty()
        row.visibility = if (visible) View.VISIBLE else View.GONE
        val label = findViewById<TextView>(R.id.endRecoTitle)
        label.visibility = if (visible) View.VISIBLE else View.GONE
        label.text = if (isSeries) "Séries du même genre" else "Films du même genre"
        row.adapter = RecoAdapter(items)
    }

    inner class RecoAdapter(private val items: List<Any>) : RecyclerView.Adapter<RecoAdapter.VH>() {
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
            val item = items[position]
            val name: String
            val img: String?
            val badge: String?
            when (item) {
                is Movie -> { name = item.name; img = item.poster; badge = item.rating?.let { "★ $it" } ?: item.year }
                is Series -> { name = item.name; img = item.poster; badge = item.rating?.let { "★ $it" } }
                else -> return
            }
            h.title.text = name
            h.badge.text = badge ?: ""
            h.badge.visibility = if (badge.isNullOrBlank()) View.GONE else View.VISIBLE
            h.placeholder.text = if (img == null) name else ""
            if (img != null) h.image.load(img) else { h.image.dispose(); h.image.setImageDrawable(null) }
            h.itemView.setOnClickListener {
                when (val it2 = items.getOrNull(h.bindingAdapterPosition)) {
                    is Movie -> { MovieActivity.open(this@VodPlayerActivity, it2); finish() }
                    is Series -> { SeriesActivity.start(this@VodPlayerActivity, it2); finish() }
                }
            }
        }
    }

    // ---------------- Panneau d'options ----------------

    private class Option(val label: String, val checked: Boolean, val action: () -> Unit)

    private fun showPanel(panelTitle: String, options: List<Option>) {
        optPanelTitle.text = panelTitle
        optPanelList.adapter = OptionAdapter(options)
        optPanel.visibility = View.VISIBLE
        playerView.hideController()
        topBar.visibility = View.GONE
        val checked = options.indexOfFirst { it.checked }.coerceAtLeast(0)
        optPanelList.post {
            (optPanelList.findViewHolderForAdapterPosition(checked)?.itemView ?: optPanelList.getChildAt(0))?.requestFocus()
        }
    }

    private fun hidePanel() {
        optPanel.visibility = View.GONE
        playerView.setControllerShowTimeoutMs(5000)
        playerView.showController()
        playerView.requestFocus()
    }

    private inner class OptionAdapter(private val items: List<Option>) : RecyclerView.Adapter<OptionAdapter.VH>() {
        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val o = items[position]
            h.text.text = (if (o.checked) "✓  " else "     ") + o.label
            h.text.isSelected = o.checked
            h.text.setOnClickListener { o.action(); hidePanel() }
        }
    }

    private fun showTrackPanel(type: Int) {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == type }
        val options = ArrayList<Option>()
        if (type == C.TRACK_TYPE_TEXT) {
            val off = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) ||
                groups.none { it.isSelected }
            options += Option("Désactivés", off) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                prefs.subtitleLanguage = null
            }
        }
        var n = 0
        for (g in groups) {
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                n++
                val f = g.getTrackFormat(i)
                options += Option(Players.trackLabel(f, n), g.isTrackSelected(i)) {
                    if (type == C.TRACK_TYPE_AUDIO && f.language != null) prefs.audioLanguage = f.language
                    if (type == C.TRACK_TYPE_TEXT) prefs.subtitleLanguage = f.language ?: "und"
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        val audio = type == C.TRACK_TYPE_AUDIO
        if (n == 0) {
            Toast.makeText(this, if (audio) "Aucune piste audio détectée" else "Aucun sous-titre disponible", Toast.LENGTH_SHORT).show()
            return
        }
        showPanel(if (audio) "Piste audio" else "Sous-titres", options)
    }

    private fun showFormatPanel() {
        val modes = listOf(
            "Adapter à l'écran" to AspectRatioFrameLayout.RESIZE_MODE_FIT,
            "Remplir (étirer)" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
            "Zoomer (rogner)" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        )
        showPanel("Format d'image", modes.map { (l, m) ->
            Option(l, m == resizeMode) { resizeMode = m; playerView.resizeMode = m }
        })
    }

    private fun showSpeedPanel() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        showPanel("Vitesse de lecture", speeds.map { s ->
            val label = if (s == 1f) "Normale" else "×" + s.toString().removeSuffix(".0").replace('.', ',')
            Option(label, s == speed) { speed = s; player?.playbackParameters = PlaybackParameters(s) }
        })
    }

    private fun showSleepPanel() {
        val choices = listOf(0, 15, 30, 60, 90, 120)
        val remaining = if (sleepAt > 0) ((sleepAt - System.currentTimeMillis()) / 60_000).toInt() + 1 else 0
        showPanel("Minuterie de veille" + if (remaining > 0) " · $remaining min" else "", choices.map { m ->
            Option(if (m == 0) "Désactivée" else "Dans $m minutes", m == 0 && sleepAt == 0L) {
                sleepAt = if (m == 0) 0L else System.currentTimeMillis() + m * 60_000L
                if (m > 0) Toast.makeText(this, "La lecture s'arrêtera dans $m minutes", Toast.LENGTH_SHORT).show()
            }
        })
    }

    // ---------------- Télécommande ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val overlay = optPanel.visibility == View.VISIBLE || endScreen.visibility == View.VISIBLE
        if (!overlay && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            playerView.showController()
            findViewById<View>(R.id.optAudio).requestFocus()
            return true
        }
        if (!overlay && !playerView.isControllerFullyVisible && !skipToNext.hasFocus()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> { player?.seekBack(); flashSeek("−10 s") }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> { player?.seekForward(); flashSeek("+30 s") }
                            else -> {
                                playerView.showController()
                                findViewById<View>(R.id.optAudio).requestFocus()
                            }
                        }
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun flashSeek(text: String) {
        val p = player ?: return
        seekHint.text = "$text   ${SeriesActivity.formatTime(p.currentPosition)}" +
            if (p.duration > 0) " / ${SeriesActivity.formatTime(p.duration)}" else ""
        seekHint.visibility = View.VISIBLE
        main.removeCallbacks(hideSeekHint)
        main.postDelayed(hideSeekHint, 1500)
    }

    @Deprecated("Activity sans AndroidX : la touche Retour passe par ici.")
    override fun onBackPressed() {
        when {
            optPanel.visibility == View.VISIBLE -> hidePanel()
            endScreen.visibility != View.VISIBLE && playerView.isControllerFullyVisible -> playerView.hideController()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        const val EXTRA_URLS = "urls"
        const val EXTRA_TITLES = "titles"
        const val EXTRA_SUBTITLES = "subtitles"
        const val EXTRA_IMAGES = "images"
        const val EXTRA_PLOTS = "plots"
        const val EXTRA_INDEX = "index"
        const val EXTRA_POSTER = "poster"
        const val EXTRA_SERIES_ID = "seriesId"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_FROM_SERIES = "fromSeries"
        const val EXTRA_START = "startMs"
        const val EXTRA_NO_RESUME = "noResume"
        const val EXTRA_FALLBACKS = "fallbacks"

        /** Replay d'un programme TV depuis son début. */
        fun startCatchup(ctx: Context, urls: List<String>, title: String, subtitle: String, poster: String?) {
            ctx.startActivity(
                Intent(ctx, VodPlayerActivity::class.java)
                    .putExtra(EXTRA_URLS, arrayOf(urls.first()))
                    .putExtra(EXTRA_FALLBACKS, urls.drop(1).toTypedArray())
                    .putExtra(EXTRA_TITLES, arrayOf(title))
                    .putExtra(EXTRA_SUBTITLES, arrayOf(subtitle))
                    .putExtra(EXTRA_POSTER, poster)
                    .putExtra(EXTRA_NO_RESUME, true)
            )
        }
        private const val KEY_POS = "pos"

        /** Un film. */
        fun start(ctx: Context, m: Movie, startMs: Long = -1L) {
            ctx.startActivity(
                Intent(ctx, VodPlayerActivity::class.java)
                    .putExtra(EXTRA_START, startMs)
                    .putExtra(EXTRA_URLS, arrayOf(m.url))
                    .putExtra(EXTRA_TITLES, arrayOf(m.name))
                    .putExtra(EXTRA_SUBTITLES, arrayOf(listOfNotNull(m.year, m.category).joinToString(" · ")))
                    .putExtra(EXTRA_POSTER, m.poster)
                    .putExtra(EXTRA_CATEGORY, m.category)
            )
        }

        /** Les épisodes d'une série, en commençant par l'épisode [index]. */
        fun startEpisodes(ctx: Context, s: Series, episodes: List<Episode>, index: Int, fromSeries: Boolean) {
            ctx.startActivity(
                Intent(ctx, VodPlayerActivity::class.java)
                    .putExtra(EXTRA_URLS, episodes.map { it.url }.toTypedArray())
                    .putExtra(EXTRA_TITLES, episodes.map { "${s.name} · ${it.title}" }.toTypedArray())
                    .putExtra(EXTRA_SUBTITLES, episodes.map { "Saison ${it.season} · Épisode ${it.number}" }.toTypedArray())
                    .putExtra(EXTRA_IMAGES, episodes.map { it.image ?: "" }.toTypedArray())
                    .putExtra(EXTRA_PLOTS, episodes.map { it.plot ?: "" }.toTypedArray())
                    .putExtra(EXTRA_INDEX, index)
                    .putExtra(EXTRA_POSTER, s.poster)
                    .putExtra(EXTRA_SERIES_ID, s.id)
                    .putExtra(EXTRA_CATEGORY, s.category)
                    .putExtra(EXTRA_FROM_SERIES, fromSeries)
            )
        }

        /** Reprise depuis la rangée « Reprendre la lecture » de l'accueil. */
        fun resume(ctx: Context, e: ResumeEntry) {
            ctx.startActivity(
                Intent(ctx, VodPlayerActivity::class.java)
                    .putExtra(EXTRA_URLS, arrayOf(e.url))
                    .putExtra(EXTRA_TITLES, arrayOf(e.title))
                    .putExtra(EXTRA_SUBTITLES, arrayOf(e.subtitle))
                    .putExtra(EXTRA_POSTER, e.poster)
                    .putExtra(EXTRA_SERIES_ID, e.seriesId)
                    .putExtra(EXTRA_CATEGORY, e.category)
            )
        }
    }
}
