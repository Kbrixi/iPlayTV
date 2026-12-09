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
import java.util.Locale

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
    private lateinit var skipIntro: TextView
    private var introSkipped = false
    private var pendingIntroStart = -1L

    // Repérage automatique du générique
    private var tap: FingerprintTap? = null
    private lateinit var introStore: IntroStore
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var rec = IntArray(FP_MAX_FRAMES) { FP_INVALID }
    private val live = ArrayDeque<Int>()
    private var seasonRef: IntArray? = null
    private var seasonRefKey: String? = null
    private var autoIntro: Pair<Long, Long>? = null
    @Volatile private var learning = false
    private var lastLearnAt = 0L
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
    private var seasons: IntArray = IntArray(0)
    private var poster: String? = null
    private var seriesId: String? = null
    private var category: String? = null
    private var fromSeries = false
    private var index = 0
    private var resumeMs = -1L
    private var askResume = true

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
            introTick()
            updateIntroButton()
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
        introStore = IntroStore(this)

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
        seasons = intent.getIntArrayExtra(EXTRA_SEASONS) ?: IntArray(0)
        poster = intent.getStringExtra(EXTRA_POSTER)
        seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        category = intent.getStringExtra(EXTRA_CATEGORY)
        fromSeries = intent.getBooleanExtra(EXTRA_FROM_SERIES, false)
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
        skipIntro.setOnClickListener { skipIntroNow() }
        findViewById<View>(R.id.optIntro).setOnClickListener { showIntroPanel() }
        // Tant qu'une option a le focus, les commandes restent affichées.
        for (id in listOf(R.id.optAudio, R.id.optSubs, R.id.optFormat, R.id.optSpeed, R.id.optSleep, R.id.optIntro,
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
        tap = if (isSeries) FingerprintTap() else null
        val p = ExoPlayer.Builder(this, Players.renderers(this, tap))
            .setTrackSelector(Players.trackSelector(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error.text = "Lecture impossible\n(${e.errorCodeName})"
                error.visibility = View.VISIBLE
                playerView.showController()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) error.visibility = View.GONE
                if (state == Player.STATE_ENDED) {
                    prefs.saveResumePosition(urls[index], 0, 0)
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
        saveFingerprint()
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
        introSkipped = false
        resetIntroDetection()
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

    private fun playIndex(i: Int) {
        if (i !in urls.indices) return
        saveFingerprint()
        stopCountdown()
        savePosition()
        index = i
        resumeMs = -1L
        askResume = true
        loadCurrent(-1L)
    }

    private fun savePosition() {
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
        findViewById<View>(R.id.optIntro).visibility = if (isSeries) View.VISIBLE else View.GONE
    }

    // ---------------- Générique de début ----------------

    /** Les repères sont mémorisés par saison : les génériques y sont presque toujours au même endroit. */
    private fun introKey(): String? {
        val id = seriesId ?: return null
        val season = seasons.getOrNull(index) ?: Regex("Saison (\\d+)").find(subtitles.getOrNull(index) ?: "")
            ?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return "$id:$season"
    }

    /** Repères du générique pour l'épisode en cours : automatiques d'abord, sinon manuels. */
    private fun currentIntro(): Pair<Long, Long>? {
        autoIntro?.let { return it }
        prefs.intro("ep:" + urls[index].hashCode())?.let { return it }
        return introKey()?.let { prefs.intro(it) }
    }

    private fun seasonOfCurrent(): Int =
        seasons.getOrNull(index) ?: Regex("Saison (\\d+)").find(subtitles.getOrNull(index) ?: "")
            ?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun resetIntroDetection() {
        rec = IntArray(FP_MAX_FRAMES) { FP_INVALID }
        live.clear()
        tap?.frames?.clear()
        autoIntro = prefs.intro("ep:" + urls[index].hashCode())
        lastLearnAt = 0L
        val id = seriesId ?: return
        val key = "$id:${seasonOfCurrent()}"
        if (key != seasonRefKey) {
            seasonRefKey = key
            seasonRef = introStore.read(introStore.refFile(id, seasonOfCurrent()))
        }
    }

    private fun saveFingerprint() {
        val id = seriesId ?: return
        if (rec.count { it != FP_INVALID } < 30 * FP_RATE) return
        introStore.write(introStore.episodeFile(id, seasonOfCurrent(), urls[index]), rec.copyOf())
    }

    /** Toutes les secondes : récupère les empreintes, reconnaît ou apprend le générique. */
    private fun introTick() {
        val t = tap ?: return
        val p = player ?: return
        val batch = ArrayList<Int>()
        while (true) {
            val v = t.frames.poll() ?: break
            if (v == Int.MIN_VALUE) { batch.clear(); live.clear() } else batch.add(v)
        }
        if (batch.isEmpty() || speed != 1f || !p.isPlaying) return
        val posFrame = (p.currentPosition / (1000 / FP_RATE)).toInt()
        batch.forEachIndexed { i, v ->
            val idx = posFrame - batch.size + i
            if (idx in 0 until FP_MAX_FRAMES) rec[idx] = v
            live.addLast(v)
            if (live.size > 120) live.removeFirst()
        }
        if (autoIntro != null) return

        // Reconnaissance en direct à partir de la référence de la saison.
        val ref = seasonRef
        if (ref != null && live.size >= 80) {
            val k = IntroMatcher.locate(ref, live.toList().takeLast(80).toIntArray())
            if (k > 0) {
                val now = p.currentPosition
                val start = (now - k * 1000L / FP_RATE).coerceAtLeast(0)
                val end = now + (ref.size - k) * 1000L / FP_RATE
                autoIntro = start to end
                prefs.setIntro("ep:" + urls[index].hashCode(), start, end)
            }
            return
        }

        // Apprentissage : comparer avec les autres épisodes déjà vus de la saison.
        val id = seriesId ?: return
        val season = seasonOfCurrent()
        val now = System.currentTimeMillis()
        val valid = rec.count { it != FP_INVALID }
        if (ref == null && !learning && valid >= 90 * FP_RATE && now - lastLearnAt > 30_000 &&
            p.currentPosition < 11 * 60_000) {
            lastLearnAt = now
            learning = true
            val mine = rec.copyOf()
            val myFile = introStore.episodeFile(id, season, urls[index])
            val url = urls[index]
            worker.execute {
                var found: Pair<IntArray, Pair<Long, Long>>? = null
                for (f in introStore.otherEpisodes(id, season, myFile)) {
                    val other = introStore.read(f) ?: continue
                    val c = IntroMatcher.findCommon(other, mine) ?: continue
                    val refFrames = other.copyOfRange(c.aStart, c.aStart + c.length)
                    found = refFrames to ((c.bStart * 1000L / FP_RATE) to ((c.bStart + c.length) * 1000L / FP_RATE))
                    break
                }
                main.post {
                    learning = false
                    val r = found ?: return@post
                    if (isFinishing) return@post
                    introStore.write(introStore.refFile(id, season), r.first)
                    if (seasonRefKey == "$id:$season") seasonRef = r.first
                    if (url == urls[index]) {
                        autoIntro = r.second
                        prefs.setIntro("ep:" + url.hashCode(), r.second.first, r.second.second)
                    }
                    Toast.makeText(this, "Générique repéré pour cette saison", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateIntroButton() {
        val p = player ?: return
        val (start, end) = currentIntro() ?: run { skipIntro.visibility = View.GONE; return }
        val pos = p.currentPosition
        val inIntro = pos >= start - 3_000 && pos < end - 2_000 && endScreen.visibility != View.VISIBLE
        if (inIntro && !introSkipped && prefs.autoSkipIntro && p.isPlaying) {
            skipIntroNow()
            Toast.makeText(this, "Générique passé", Toast.LENGTH_SHORT).show()
            return
        }
        if (inIntro && skipIntro.visibility != View.VISIBLE) {
            skipIntro.visibility = View.VISIBLE
            if (!playerView.isControllerFullyVisible && optPanel.visibility != View.VISIBLE) skipIntro.requestFocus()
        } else if (!inIntro && skipIntro.visibility == View.VISIBLE) {
            skipIntro.visibility = View.GONE
            if (!playerView.isControllerFullyVisible) playerView.requestFocus()
        }
    }

    private fun skipIntroNow() {
        val (_, end) = currentIntro() ?: return
        introSkipped = true
        player?.seekTo(end)
        skipIntro.visibility = View.GONE
        playerView.requestFocus()
    }

    private fun showIntroPanel() {
        val p = player ?: return
        val key = introKey() ?: return
        val now = p.currentPosition
        val current = prefs.intro(key)
        val options = ArrayList<Option>()
        options += Option("Le générique commence ici (${SeriesActivity.formatTime(now)})", false) {
            pendingIntroStart = now
            Toast.makeText(this, "Début noté. Va à la fin du générique puis choisis « se termine ici ».", Toast.LENGTH_LONG).show()
        }
        options += Option("Le générique se termine ici (${SeriesActivity.formatTime(now)})", false) {
            val start = when {
                pendingIntroStart in 0 until now -> pendingIntroStart
                current != null && current.first < now -> current.first
                else -> (now - 120_000).coerceAtLeast(0)
            }
            prefs.setIntro(key, start, now)
            prefs.setIntro("ep:" + urls[index].hashCode(), start, now)
            autoIntro = start to now
            pendingIntroStart = -1
            introSkipped = true
            Toast.makeText(this, "Générique mémorisé pour toute la saison (${SeriesActivity.formatTime(start)} → ${SeriesActivity.formatTime(now)})", Toast.LENGTH_LONG).show()
        }
        options += Option("Passer automatiquement le générique", prefs.autoSkipIntro) {
            prefs.autoSkipIntro = !prefs.autoSkipIntro
            Toast.makeText(this, if (prefs.autoSkipIntro) "Le générique sera passé automatiquement" else "Bouton « Passer le générique » uniquement", Toast.LENGTH_SHORT).show()
        }
        options += Option("Refaire le repérage automatique de la saison", false) {
            val id = seriesId
            if (id != null) {
                introStore.refFile(id, seasonOfCurrent()).delete()
                seasonRef = null
                prefs.clearIntro("ep:" + urls[index].hashCode())
                autoIntro = null
                Toast.makeText(this, "Le générique sera recherché à nouveau", Toast.LENGTH_SHORT).show()
            }
        }
        if (current != null) {
            options += Option("Effacer le repère (${SeriesActivity.formatTime(current.first)} → ${SeriesActivity.formatTime(current.second)})", false) {
                prefs.clearIntro(key)
            }
        }
        showPanel("Générique de début", options)
    }

    /** « Épisode suivant » pendant les 45 dernières secondes (générique). */
    private fun updateSkipButton() {
        val p = player ?: return
        val d = p.duration
        val left = d - p.currentPosition
        val show = hasNext && d > 0 && left in 1..45_000 && endScreen.visibility != View.VISIBLE
        if (show && skipToNext.visibility != View.VISIBLE) {
            skipToNext.visibility = View.VISIBLE
            if (!playerView.isControllerFullyVisible) skipToNext.requestFocus()
        } else if (!show && skipToNext.visibility == View.VISIBLE) {
            skipToNext.visibility = View.GONE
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
            }
        }
        var n = 0
        for (g in groups) {
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                n++
                val f = g.getTrackFormat(i)
                options += Option(trackLabel(f, n), g.isTrackSelected(i)) {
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

    private fun trackLabel(f: Format, n: Int): String {
        val lang = f.language?.let { code ->
            val name = Locale(code).getDisplayLanguage(Locale.FRENCH)
            if (name.isNotBlank() && !name.equals(code, true)) name.replaceFirstChar { it.uppercase() } else code.uppercase()
        }
        val mime = f.sampleMimeType ?: ""
        val codec = when {
            mime.contains("eac3") -> "Dolby Digital Plus"
            mime.contains("ac3") -> "Dolby Digital"
            mime.contains("dts") -> "DTS"
            mime.contains("truehd") -> "Dolby TrueHD"
            mime.contains("mp4a") -> "AAC"
            else -> null
        }
        val ch = when (f.channelCount) {
            Format.NO_VALUE, 0 -> null
            1 -> "mono"; 2 -> "stéréo"; 6 -> "5.1"; 8 -> "7.1"
            else -> "${f.channelCount} canaux"
        }
        return listOfNotNull(f.label ?: lang ?: "Piste $n", codec, ch).joinToString(" · ")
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
        if (!overlay && !playerView.isControllerFullyVisible && !skipToNext.hasFocus() && !skipIntro.hasFocus()) {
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
        worker.shutdown()
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        const val EXTRA_URLS = "urls"
        const val EXTRA_TITLES = "titles"
        const val EXTRA_SUBTITLES = "subtitles"
        const val EXTRA_IMAGES = "images"
        const val EXTRA_PLOTS = "plots"
        const val EXTRA_SEASONS = "seasons"
        const val EXTRA_INDEX = "index"
        const val EXTRA_POSTER = "poster"
        const val EXTRA_SERIES_ID = "seriesId"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_FROM_SERIES = "fromSeries"
        const val EXTRA_START = "startMs"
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
                    .putExtra(EXTRA_SEASONS, episodes.map { it.season }.toIntArray())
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
