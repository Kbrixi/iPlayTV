package fr.straxio.iptv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.text.Normalizer
import java.util.concurrent.Executors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class MainActivity : Activity() {

    enum class Section { TV, MOVIES, SERIES, FAV, RECENT, SEARCH }

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    // Vues
    private lateinit var root: FrameLayout
    private lateinit var browse: LinearLayout
    private lateinit var navTv: View
    private lateinit var navMovies: View
    private lateinit var navSeries: View
    private lateinit var posterGrid: RecyclerView
    private lateinit var previewPanel: View
    private lateinit var navFav: View
    private lateinit var navRecent: View
    private lateinit var navSearch: View
    private lateinit var navSettings: View
    private lateinit var categoryPanel: View
    private lateinit var categoryList: RecyclerView
    private lateinit var channelList: RecyclerView
    private lateinit var listTitle: TextView
    private lateinit var listCount: TextView
    private lateinit var emptyText: TextView
    private lateinit var searchBox: View
    private lateinit var searchInput: EditText
    private lateinit var previewSlot: View
    private lateinit var previewLogo: ImageView
    private lateinit var previewName: TextView
    private lateinit var previewDetail: TextView
    private lateinit var playerFrame: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var errorText: TextView
    private lateinit var infoBar: View
    private lateinit var infoLogo: ImageView
    private lateinit var infoName: TextView
    private lateinit var infoDetail: TextView
    private lateinit var infoFav: View
    private lateinit var infoHints: View
    private lateinit var miniPanel: View
    private lateinit var miniTitle: TextView
    private lateinit var miniList: RecyclerView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var loadingSpinner: View
    private lateinit var loadingButtons: View

    private val categoryAdapter = CategoryAdapter()
    private val channelAdapter = ChannelAdapter(compact = false)
    private val miniAdapter = ChannelAdapter(compact = true)
    private val posterAdapter = PosterAdapter()
    private var movieCategory = ALL_MOVIES
    private var seriesCategory = ALL_SERIES
    private var vodLoading = false

    // État
    private var section = Section.TV
    private var currentCategory = ALL
    private var loadingNow = false
    private var setupOpenedAutomatically = false
    private var fullscreen = false
    private var initialized = false
    private var backToHomeFromFullscreen = false

    private var player: ExoPlayer? = null
    private var playing: Channel? = null
    private var playingList: List<Channel> = emptyList()
    private var playingIndex = 0
    private var playingTitle = ""
    private var attempt = 0

    private var digits = ""
    private val hideInfo = Runnable { hideInfoBar() }

    private fun hideInfoBar() {
        infoBar.visibility = View.GONE
        findViewById<View>(R.id.zapSides)?.visibility = View.GONE
    }
    private val applyDigits = Runnable { jumpToNumber() }
    private val runSearch = Runnable { showSection(Section.SEARCH, force = true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        bindViews()

        setupNav(navTv, R.drawable.ic_tv, "TV")
        setupNav(navMovies, R.drawable.ic_movie, "Films")
        setupNav(navSeries, R.drawable.ic_series, "Séries")
        setupNav(navFav, R.drawable.ic_star, "Favoris")
        setupNav(navRecent, R.drawable.ic_history, "Récents")
        setupNav(navSearch, R.drawable.ic_search, "Recherche")
        setupNav(navSettings, R.drawable.ic_settings, "Réglages")
        navSettings.setOnClickListener { openSetup() }

        categoryList.layoutManager = LinearLayoutManager(this)
        categoryList.adapter = categoryAdapter
        channelList.layoutManager = LinearLayoutManager(this)
        channelList.adapter = channelAdapter
        channelList.itemAnimator = null
        posterGrid.layoutManager = GridLayoutManager(this, 5)
        posterGrid.adapter = posterAdapter
        posterGrid.itemAnimator = null
        miniList.layoutManager = LinearLayoutManager(this)
        miniList.adapter = miniAdapter
        miniList.itemAnimator = null

        // Le menu latéral : quand on y entre, on arrive sur la rubrique active ;
        // quand on s'y déplace, la rubrique change.
        root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null || fullscreen) return@addOnGlobalFocusChangeListener
            val navs = listOf(navTv, navMovies, navSeries, navFav, navRecent, navSearch)
            if (new in navs) {
                val fromRail = old != null && (old in navs || old == navSettings)
                if (!fromRail && new != navFor(section)) {
                    main.post { navFor(section).requestFocus() }
                } else if (fromRail && new != navSearch) {
                    showSection(sectionFor(new))
                }
            }
        }

        // Garder le lecteur aligné sur la zone d'aperçu.
        previewSlot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncPlayerFrame() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                main.removeCallbacks(runSearch)
                main.postDelayed(runSearch, 250)
            }
        })
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                showSection(Section.SEARCH, force = true)
                channelList.post { channelList.getChildAt(0)?.requestFocus() }
                true
            } else false
        }

        findViewById<Button>(R.id.btnRetry).setOnClickListener { loadChannels() }
        findViewById<Button>(R.id.btnSetup).setOnClickListener { openSetup() }
    }

    private fun bindViews() {
        root = findViewById(R.id.root)
        browse = findViewById(R.id.browse)
        navTv = findViewById(R.id.navTv)
        navMovies = findViewById(R.id.navMovies)
        navSeries = findViewById(R.id.navSeries)
        posterGrid = findViewById(R.id.posterGrid)
        previewPanel = findViewById(R.id.previewPanel)
        navFav = findViewById(R.id.navFav)
        navRecent = findViewById(R.id.navRecent)
        navSearch = findViewById(R.id.navSearch)
        navSettings = findViewById(R.id.navSettings)
        categoryPanel = findViewById(R.id.categoryPanel)
        categoryList = findViewById(R.id.categoryList)
        channelList = findViewById(R.id.channelList)
        listTitle = findViewById(R.id.listTitle)
        listCount = findViewById(R.id.listCount)
        emptyText = findViewById(R.id.emptyText)
        searchBox = findViewById(R.id.searchBox)
        searchInput = findViewById(R.id.searchInput)
        previewSlot = findViewById(R.id.previewSlot)
        previewLogo = findViewById(R.id.previewLogo)
        previewName = findViewById(R.id.previewName)
        previewDetail = findViewById(R.id.previewDetail)
        playerFrame = findViewById(R.id.playerFrame)
        playerView = findViewById(R.id.playerView)
        errorText = findViewById(R.id.errorText)
        infoBar = findViewById(R.id.infoBar)
        infoLogo = findViewById(R.id.infoLogo)
        infoName = findViewById(R.id.infoName)
        infoDetail = findViewById(R.id.infoDetail)
        infoFav = findViewById(R.id.infoFav)
        infoHints = findViewById(R.id.infoHints)
        miniPanel = findViewById(R.id.miniPanel)
        miniTitle = findViewById(R.id.miniTitle)
        miniList = findViewById(R.id.miniList)
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        loadingSpinner = findViewById(R.id.loadingSpinner)
        loadingButtons = findViewById(R.id.loadingButtons)
    }

    private fun setupNav(v: View, icon: Int, label: String) {
        v.findViewById<ImageView>(R.id.railIcon).setImageResource(icon)
        v.findViewById<TextView>(R.id.railLabel).text = label
        v.setOnClickListener {
            if (v == navSearch) {
                startActivity(Intent(this, SearchActivity::class.java))
                return@setOnClickListener
            }
            // OK sur une rubrique : entrer dans la liste.
            if (section == Section.SEARCH) searchInput.requestFocus()
            else if (section == Section.MOVIES || section == Section.SERIES) focusCategories()
            else focusList()
        }
    }

    private fun navFor(s: Section) = when (s) {
        Section.TV -> navTv
        Section.MOVIES -> navMovies
        Section.SERIES -> navSeries
        Section.FAV -> navFav
        Section.RECENT -> navRecent
        Section.SEARCH -> navSearch
    }

    private fun sectionFor(v: View) = when (v) {
        navMovies -> Section.MOVIES
        navSeries -> Section.SERIES
        navFav -> Section.FAV
        navRecent -> Section.RECENT
        navSearch -> Section.SEARCH
        else -> Section.TV
    }

    // ---------------- Cycle de vie ----------------

    override fun onResume() {
        super.onResume()
        // Le lecteur ne vit qu'au premier plan (voir onPause) : une seule connexion à la fois.
        createPlayer()
        if (playing != null && isLiveSection()) startMedia()
        if (!prefs.isConfigured) {
            if (setupOpenedAutomatically) { finish(); return }
            setupOpenedAutomatically = true
            openSetup()
            return
        }
        if (!ChannelRepo.loaded) {
            initialized = false
            stopPlayback()
            loadChannels()
        } else if (!initialized) {
            onDataReady()
        }
        if (section == Section.MOVIES) posterAdapter.notifyItemRangeChanged(0, posterAdapter.itemCount)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(stallWatch)
        player?.release()
        player = null
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun openSetup() {
        startActivity(Intent(this, SetupActivity::class.java))
    }

    // ---------------- Chargement ----------------

    private fun loadChannels() {
        if (loadingNow) return
        loadingNow = true
        loading.visibility = View.VISIBLE
        loadingSpinner.visibility = View.VISIBLE
        loadingButtons.visibility = View.GONE
        loadingText.text = "Chargement des chaînes…"
        executor.execute {
            val err = runCatching { ChannelRepo.load(prefs) }.exceptionOrNull()
            main.post {
                loadingNow = false
                if (isFinishing) return@post
                if (err == null) {
                    loading.visibility = View.GONE
                    onDataReady()
                } else {
                    loadingSpinner.visibility = View.GONE
                    loadingText.text = "Impossible de charger la liste.\n" + (err.message ?: err.javaClass.simpleName)
                    loadingButtons.visibility = View.VISIBLE
                    findViewById<View>(R.id.btnRetry).requestFocus()
                }
            }
        }
    }

    private fun onDataReady() {
        initialized = true
        val cats = listOf(ALL) + Categories.visible(Categories.LIVE, ChannelRepo.groups)
        currentCategory = prefs.lastCategory.takeIf { cats.contains(it) } ?: ALL

        // Rubrique demandée par l'accueil.
        val target = when (intent.getStringExtra(EXTRA_SECTION)) {
            "movies" -> Section.MOVIES
            "series" -> Section.SERIES
            "fav" -> Section.FAV
            else -> Section.TV
        }
        section = target
        showSection(target, force = true)

        // Chaîne à lancer : celle choisie sur l'accueil, sinon la dernière regardée.
        val requested = intent.getStringExtra(EXTRA_PLAY)?.let { ChannelRepo.byKey[it] }
        val ch = requested ?: ChannelRepo.byKey[prefs.lastChannel]
        if (ch != null && target == Section.TV) {
            val list = ChannelRepo.channels.filter { it.group == ch.group }
            startPlayback(list, list.indexOf(ch).coerceAtLeast(0), ch.group)
        }

        when {
            requested != null && intent.getBooleanExtra(EXTRA_FULLSCREEN, false) -> {
                backToHomeFromFullscreen = true
                enterFullscreen()
            }
            target == Section.SEARCH -> searchInput.requestFocus()
            target == Section.TV -> {
                val pos = cats.indexOf(currentCategory)
                categoryList.scrollToPosition(pos)
                categoryList.post { categoryList.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
            }
            else -> navFor(target).requestFocus()
        }
    }

    // ---------------- Rubriques et listes ----------------

    private fun isLiveSection() = section != Section.MOVIES && section != Section.SERIES

    private fun showSection(s: Section, force: Boolean = false) {
        if (s == section && !force) return
        val wasLive = isLiveSection()
        section = s
        for (v in listOf(navTv, navMovies, navSeries, navFav, navRecent, navSearch)) v.isSelected = v == navFor(s)
        val vod = !isLiveSection()
        if (!vod) Backdrop.hide(findViewById(R.id.backdrop))
        categoryPanel.visibility = if (s == Section.TV || vod) View.VISIBLE else View.GONE
        searchBox.visibility = if (s == Section.SEARCH) View.VISIBLE else View.GONE
        channelList.visibility = if (vod) View.GONE else View.VISIBLE
        posterGrid.visibility = if (vod) View.VISIBLE else View.GONE
        previewPanel.visibility = if (vod) View.GONE else View.VISIBLE

        // Pas de son de la TV pendant qu'on parcourt les films et séries.
        if (vod) {
            player?.pause()
            playerFrame.visibility = View.INVISIBLE
        } else if (!wasLive || force) {
            if (playing != null) {
                playerFrame.visibility = View.VISIBLE
                val p = player
                if (p != null && p.mediaItemCount == 0) startMedia() else p?.play()
            }
        }

        when (s) {
            Section.TV -> {
                setCategories(listOf(ALL) + Categories.visible(Categories.LIVE, ChannelRepo.groups), currentCategory)
                if (categoryBlocked(currentCategory)) showBlocked(currentCategory)
                else setList(catLabel(currentCategory), channelsForCategory(currentCategory), "")
            }
            Section.MOVIES, Section.SERIES -> showVod(s)
            Section.FAV -> {
                val favs = prefs.favorites()
                setList("Favoris", ChannelRepo.channels.filter { favs.contains(it.key) },
                    "Aucun favori pour l'instant.\nFais un appui long sur OK sur une chaîne pour l'ajouter.")
            }
            Section.RECENT -> setList("Récemment regardées",
                prefs.recents().mapNotNull { ChannelRepo.byKey[it] },
                "Aucune chaîne regardée récemment.")
            Section.SEARCH -> {
                val q = normalize(searchInput.text.toString())
                if (q.isBlank()) setList("Recherche", emptyList(), "Tape le nom d'une chaîne.", countLabel = "")
                else setList("Recherche",
                    ChannelRepo.channels.filter { normalize(it.name).contains(q) }.take(500),
                    "Aucun résultat pour « ${searchInput.text} ».", results = true)
            }
        }
    }

    /** Nombre de chaînes, films ou séries par catégorie, affiché à côté du nom. */
    private var catCounts: Map<String, Int> = emptyMap()

    private fun setCategories(cats: List<String>, selected: String) {
        catCounts = runCatching {
            when (section) {
                Section.MOVIES -> Vod.movies.groupingBy { it.category }.eachCount() + (ALL_MOVIES to Categories.allowedMovies().size)
                Section.SERIES -> Vod.series.groupingBy { it.category }.eachCount() + (ALL_SERIES to Categories.allowedSeries().size)
                else -> ChannelRepo.channels.groupingBy { it.group }.eachCount() + (ALL to Categories.allowedChannels().size)
            }
        }.getOrDefault(emptyMap())
        categoryAdapter.items = cats
        categoryAdapter.notifyDataSetChanged()
        categoryList.scrollToPosition(cats.indexOf(selected).coerceAtLeast(0))
    }

    private fun focusCategories() {
        val idx = categoryAdapter.items.indexOf(currentCategoryFor(section)).coerceAtLeast(0)
        categoryList.scrollToPosition(idx)
        categoryList.post {
            (categoryList.findViewHolderForAdapterPosition(idx)?.itemView ?: categoryList.getChildAt(0))?.requestFocus()
        }
    }

    private fun currentCategoryFor(s: Section) = when (s) {
        Section.MOVIES -> movieCategory
        Section.SERIES -> seriesCategory
        else -> currentCategory
    }

    // ---------------- Films et séries ----------------

    private fun showVod(s: Section) {
        val movies = s == Section.MOVIES
        val loaded = if (movies) Vod.moviesLoaded else Vod.seriesLoaded
        if (!loaded) {
            setCategories(emptyList(), "")
            listTitle.text = if (movies) "Films" else "Séries"
            listCount.text = ""
            posterAdapter.items = emptyList()
            posterAdapter.notifyDataSetChanged()
            emptyText.text = if (movies) "Chargement des films…" else "Chargement des séries…"
            emptyText.visibility = View.VISIBLE
            if (vodLoading) return
            vodLoading = true
            executor.execute {
                val err = runCatching { if (movies) Vod.loadMovies(prefs) else Vod.loadSeries(prefs) }.exceptionOrNull()
                main.post {
                    vodLoading = false
                    if (isFinishing) return@post
                    if (err != null) {
                        emptyText.text = "Impossible de charger le catalogue.\n" + (err.message ?: "")
                    } else if (section == s) {
                        showVod(s)
                    }
                }
            }
            return
        }
        val all = if (movies) ALL_MOVIES else ALL_SERIES
        val cats = listOf(all) + (if (movies) Categories.visible(Categories.MOVIES, Vod.movieCategories)
            else Categories.visible(Categories.SERIES, Vod.seriesCategories))
        var cat = currentCategoryFor(s)
        if (!cats.contains(cat)) cat = all
        if (movies) movieCategory = cat else seriesCategory = cat
        setCategories(cats, cat)
        showVodCategory(s, cat)
    }

    private fun showVodCategory(s: Section, cat: String) {
        val movies = s == Section.MOVIES
        if (categoryBlocked(cat)) { showBlocked(cat); return }
        val items: List<Any> = if (movies) {
            if (cat == ALL_MOVIES) Categories.allowedMovies() else Vod.movies.filter { it.category == cat }
        } else {
            if (cat == ALL_SERIES) Categories.allowedSeries() else Vod.series.filter { it.category == cat }
        }
        listTitle.text = catLabel(cat)
        listCount.text = "${items.size} " + when {
            movies -> if (items.size > 1) "films" else "film"
            else -> if (items.size > 1) "séries" else "série"
        }
        posterAdapter.items = items
        posterAdapter.notifyDataSetChanged()
        posterGrid.scrollToPosition(0)
        emptyText.text = if (movies) "Aucun film dans ta liste." else "Aucune série dans ta liste."
        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setList(title: String, list: List<Channel>, empty: String,
                        countLabel: String? = null, results: Boolean = false) {
        listTitle.text = title
        listCount.text = countLabel ?: when {
            results -> "${list.size} résultat" + if (list.size > 1) "s" else ""
            else -> "${list.size} chaîne" + if (list.size > 1) "s" else ""
        }
        channelAdapter.items = list
        channelAdapter.notifyDataSetChanged()
        channelList.scrollToPosition(0)
        emptyText.text = empty
        emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun channelsForCategory(cat: String) =
        if (cat == ALL) Categories.allowedChannels()
        else if (categoryBlocked(cat)) emptyList()
        else ChannelRepo.channels.filter { it.group == cat }

    private fun catKind() = when (section) {
        Section.MOVIES -> Categories.MOVIES
        Section.SERIES -> Categories.SERIES
        else -> Categories.LIVE
    }

    private fun catAll() = when (section) {
        Section.MOVIES -> Vod.movieCategories
        Section.SERIES -> Vod.seriesCategories
        else -> ChannelRepo.groups
    }

    private fun isAllCat(cat: String) = cat == ALL || cat == ALL_MOVIES || cat == ALL_SERIES

    /** Catégorie protégée par code parental et pas encore déverrouillée. */
    private fun categoryBlocked(cat: String) =
        !isAllCat(cat) && !Categories.unlocked && Categories.isLocked(catKind(), cat, catAll())

    private fun catLabel(cat: String) =
        if (isAllCat(cat)) cat else Categories.label(catKind(), cat) + if (categoryBlocked(cat)) "  🔒" else ""

    private fun showBlocked(cat: String) {
        listTitle.text = catLabel(cat)
        listCount.text = ""
        channelAdapter.items = emptyList(); channelAdapter.notifyDataSetChanged()
        posterAdapter.items = emptyList(); posterAdapter.notifyDataSetChanged()
        emptyText.text = "🔒 Catégorie protégée.\nAppuie sur OK pour saisir le code parental."
        emptyText.visibility = View.VISIBLE
    }

    private fun selectCategory(cat: String) {
        if (section == Section.MOVIES || section == Section.SERIES) {
            if (cat == currentCategoryFor(section)) return
            if (section == Section.MOVIES) movieCategory = cat else seriesCategory = cat
            showVodCategory(section, cat)
            markSelectedCategory(cat)
            return
        }
        if (cat == currentCategory && section == Section.TV && channelAdapter.items.isNotEmpty()) return
        currentCategory = cat
        prefs.lastCategory = cat
        if (section == Section.TV) {
            if (categoryBlocked(cat)) showBlocked(cat) else setList(catLabel(cat), channelsForCategory(cat), "")
        }
        markSelectedCategory(cat)
    }

    private fun markSelectedCategory(cat: String) {
        for (i in 0 until categoryList.childCount) {
            val child = categoryList.getChildAt(i) as? TextView ?: continue
            child.isSelected = child.tag == cat
        }
    }

    private fun focusList() {
        channelList.post {
            val target = channelList.getChildAt(0)
            if (target != null) target.requestFocus()
        }
    }

    private fun listTitleForPlayback(): String = when (section) {
        Section.TV, Section.MOVIES, Section.SERIES -> currentCategory
        Section.FAV -> "Favoris"
        Section.RECENT -> "Récents"
        Section.SEARCH -> "Recherche"
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").trim()

    // ---------------- Lecture ----------------

    private fun createPlayer() {
        if (player != null) return
        val p = Players.livePlayer(this)
        PlayerLog.attach(p)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Flux HLS trop en retard sur le direct : on revient simplement au direct.
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    p.seekToDefaultPosition(); p.prepare(); return
                }
                retryOrFail(error.errorCodeName)
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (infoBar.visibility == View.VISIBLE) updateBadges()
            }

            override fun onPlaybackStateChanged(state: Int) {
                main.removeCallbacks(stallWatch)
                when (state) {
                    Player.STATE_READY -> {
                        errorText.visibility = View.GONE; stableSince = System.currentTimeMillis()
                        playing?.let { workingFormat[it.key] = currentIsHls }
                    }
                    // Image figée : si la chaîne ne repart pas d'elle-même, on se reconnecte.
                    Player.STATE_BUFFERING -> if (p.playWhenReady && stableSince > 0) rebuffers++
                    else -> {}
                }
                when (state) {
                    Player.STATE_BUFFERING -> main.postDelayed(stallWatch, Players.stallMs(this@MainActivity))
                    // Un direct ne « finit » pas : fin de flux = coupure côté serveur.
                    Player.STATE_ENDED -> if (playing != null) retryOrFail("fin de flux")
                    else -> {}
                }
            }
        })
        playerView.player = p
        player = p
    }

    private fun startPlayback(list: List<Channel>, index: Int, title: String) {
        if (list.isEmpty()) return
        playingList = list
        playingIndex = index.coerceIn(0, list.size - 1)
        playingTitle = title
        val ch = list[playingIndex]
        playing = ch
        prefs.addRecent(ch)
        attempt = 0
        rebuffers = 0
        errorText.visibility = View.GONE
        playerFrame.visibility = View.VISIBLE
        syncPlayerFrame()
        startMedia()

        previewName.text = ch.name
        previewDetail.text = ch.group + " · en aperçu"
        loadLogo(previewLogo, ch.logo)
        findViewById<View>(R.id.previewEpg).visibility = View.GONE
        Epg.request(prefs, ch) { list -> if (playing?.key == ch.key) showPreviewEpg(list) }
        refreshIndicators()
        if (fullscreen) showInfoBar()
    }

    // ---------------- Reprise automatique ----------------

    private var stableSince = 0L
    private var currentIsHls = false
    /** Chaîne → true si elle marche en HLS, false en MPEG-TS (mémorisé pendant la session). */
    private val workingFormat = HashMap<String, Boolean>()
    /** Coupures depuis le début de la chaîne (affichées dans Options de la chaîne). */
    private var rebuffers = 0
    private val stallWatch = Runnable {
        val p = player
        if (p != null && playing != null && p.playbackState == Player.STATE_BUFFERING && p.playWhenReady) {
            retryOrFail("chaîne bloquée")
        }
    }

    /**
     * Reconnexion progressive : 1er essai au même format, puis en HLS, puis encore en alternant,
     * avec une courte attente. Un flux resté stable plus d'une minute remet le compteur à zéro.
     */
    private fun retryOrFail(reason: String) {
        if (playing == null) return
        if (stableSince > 0 && System.currentTimeMillis() - stableSince > 60_000) attempt = 0
        stableSince = 0
        if (attempt >= 4) {
            errorText.text = "Lecture impossible\n($reason)"
            errorText.visibility = View.VISIBLE
            return
        }
        attempt++
        errorText.text = "Reconnexion…"
        errorText.visibility = View.VISIBLE
        main.postDelayed({ if (playing != null) startMedia() }, if (attempt <= 1) 300L else 1500L)
    }

    private fun startMedia() {
        pausedAt = 0L
        val p = player ?: return
        val ch = playing ?: return
        // HLS : le serveur envoie des morceaux de quelques secondes plus vite que la lecture, ce qui
        // permet une vraie réserve. MPEG-TS arrive au rythme réel : la moindre lenteur coupe l'image.
        // Les essais suivants alternent entre les deux formats.
        val hls = Diagnostics.hlsUrl(ch.url)
        // Format qui a marché pour cette chaîne pendant la session, sinon le réglage.
        val preferHls = workingFormat[ch.key] ?: (prefs.liveFormat == 0)
        val useHls = hls != null && (if (attempt % 2 == 0) preferHls else !preferHls)
        currentIsHls = useHls
        val item = if (useHls) MediaItem.Builder().setUri(hls).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            else MediaItem.Builder().setUri(Diagnostics.tsUrl(ch.url)).build()
        PlayerLog.reset(item.localConfiguration?.uri?.toString() ?: "")
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    private fun stopPlayback() {
        player?.stop()
        playing = null
        playingList = emptyList()
        playerFrame.visibility = View.INVISIBLE
        previewName.text = "Aucune chaîne en cours"
        previewDetail.text = "Choisis une chaîne et appuie sur OK"
        previewLogo.setImageDrawable(null)
        if (fullscreen) exitFullscreen()
    }

    private fun refreshIndicators() {
        channelAdapter.notifyItemRangeChanged(0, channelAdapter.itemCount, PAYLOAD)
        miniAdapter.notifyItemRangeChanged(0, miniAdapter.itemCount, PAYLOAD)
    }

    private fun syncPlayerFrame() {
        val lp = playerFrame.layoutParams as FrameLayout.LayoutParams
        if (fullscreen) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            lp.leftMargin = 0
            lp.topMargin = 0
        } else {
            val slot = IntArray(2)
            val base = IntArray(2)
            previewSlot.getLocationInWindow(slot)
            root.getLocationInWindow(base)
            lp.width = previewSlot.width
            lp.height = previewSlot.height
            lp.leftMargin = slot[0] - base[0]
            lp.topMargin = slot[1] - base[1]
        }
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        playerFrame.layoutParams = lp
    }

    private fun enterFullscreen() {
        if (playing == null) return
        fullscreen = true
        browse.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        browse.visibility = View.INVISIBLE
        syncPlayerFrame()
        showInfoBar()
    }

    private fun exitFullscreen() {
        fullscreen = false
        miniPanel.visibility = View.GONE
        findViewById<View>(R.id.langPanel).visibility = View.GONE
        hideInfoBar()
        main.removeCallbacks(hideInfo)
        browse.visibility = View.VISIBLE
        browse.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        syncPlayerFrame()
        // Revenir sur la chaîne en cours dans la liste, si elle y est.
        val idx = channelAdapter.items.indexOfFirst { it.key == playing?.key }
        if (idx >= 0) {
            channelList.scrollToPosition(idx)
            channelList.post { channelList.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }
        } else focusList()
    }

    private fun zap(delta: Int) {
        if (playingList.isEmpty()) return
        val n = playingList.size
        startPlayback(playingList, (playingIndex + delta + n) % n, playingTitle)
    }

    private fun showInfoBar(hints: Boolean = true) {
        val ch = playing ?: return
        infoName.text = "${playingIndex + 1}.  ${ch.name}"
        infoDetail.text = ch.group
        infoFav.visibility = if (prefs.isFavorite(ch)) View.VISIBLE else View.GONE
        infoHints.visibility = if (hints) View.VISIBLE else View.GONE
        loadLogo(infoLogo, ch.logo)
        findViewById<View>(R.id.infoEpg).visibility = View.GONE
        Epg.request(prefs, ch) { list -> if (playing?.key == ch.key) showInfoEpg(list) }
        updateBadges()
        // Chaînes précédente / suivante, comme sur Wavvy.
        if (fullscreen && playingList.size > 1) {
            val prev = playingList[(playingIndex - 1 + playingList.size) % playingList.size]
            val next = playingList[(playingIndex + 1) % playingList.size]
            findViewById<TextView>(R.id.zapPrevName).text = prev.name
            findViewById<TextView>(R.id.zapNextName).text = next.name
            loadLogo(findViewById(R.id.zapPrevLogo), prev.logo)
            loadLogo(findViewById(R.id.zapNextLogo), next.logo)
            findViewById<View>(R.id.zapSides).visibility = View.VISIBLE
        }
        infoBar.visibility = View.VISIBLE
        main.removeCallbacks(hideInfo)
        main.postDelayed(hideInfo, 5000)
    }

    /** Badges langue du son et définition de l'image (🔊 FR · 1080P). */
    private fun updateBadges() {
        val p = player ?: return
        var lang: String? = null
        for (g in p.currentTracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) {
            for (i in 0 until g.length) if (g.isTrackSelected(i)) lang = g.getTrackFormat(i).language
        }
        findViewById<TextView>(R.id.infoAudio).apply {
            val code = lang?.takeIf { it.isNotBlank() && it != "und" }?.take(3)?.uppercase()?.let { if (it == "FRA" || it == "FRE") "FR" else if (it == "ENG") "EN" else it }
            text = "🔊 " + (code ?: "")
            visibility = if (code != null) View.VISIBLE else View.GONE
        }
        val h = p.videoSize.height.takeIf { it > 0 } ?: p.videoFormat?.height ?: 0
        findViewById<TextView>(R.id.infoRes).apply {
            text = when { h >= 2000 -> "4K"; h >= 1000 -> "1080P"; h >= 700 -> "720P"; h > 0 -> "${h}P"; else -> "" }
            visibility = if (h > 0) View.VISIBLE else View.GONE
        }
    }

    // ---------------- Guide des programmes ----------------

    private fun nowAndNext(list: List<Program>): Pair<Program?, Program?> {
        val now = System.currentTimeMillis()
        val cur = list.firstOrNull { it.start <= now && it.end > now }
        val next = list.firstOrNull { it.start >= (cur?.end ?: now) && it !== cur }
        return cur to next
    }

    private fun showPreviewEpg(list: List<Program>) {
        val (cur, next) = nowAndNext(list)
        val box = findViewById<View>(R.id.previewEpg)
        if (cur == null && next == null) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        findViewById<TextView>(R.id.previewNowLabel).text =
            if (cur != null) "MAINTENANT  ·  ${cur.hours()}" else "À SUIVRE"
        findViewById<TextView>(R.id.previewNow).text = (cur ?: next)?.title ?: ""
        val bar = findViewById<android.widget.ProgressBar>(R.id.previewProgress)
        bar.visibility = if (cur != null) View.VISIBLE else View.GONE
        bar.progress = cur?.progress() ?: 0
        val n = if (cur != null) next else null
        findViewById<TextView>(R.id.previewNext).apply {
            text = n?.let { "Ensuite  ${it.startHour()}  ${it.title}" } ?: ""
            visibility = if (n != null) View.VISIBLE else View.GONE
        }
    }

    private fun showInfoEpg(list: List<Program>) {
        val (cur, next) = nowAndNext(list)
        val box = findViewById<View>(R.id.infoEpg)
        if (cur == null && next == null) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        findViewById<TextView>(R.id.infoNow).text = if (cur != null) cur.title else "À suivre : ${next?.title}"
        findViewById<TextView>(R.id.infoHours).text = (cur ?: next)?.hours() ?: ""
        val bar = findViewById<android.widget.ProgressBar>(R.id.infoProgress)
        bar.visibility = if (cur != null) View.VISIBLE else View.GONE
        bar.progress = cur?.progress() ?: 0
        findViewById<TextView>(R.id.infoDesc).apply {
            val d = (cur ?: next)?.description?.trim()
            text = d ?: ""
            visibility = if (d.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val n = if (cur != null) next else null
        findViewById<TextView>(R.id.infoNext).apply {
            text = n?.let { "Ensuite : ${it.title} · ${it.startHour()}" } ?: ""
            visibility = if (n != null) View.VISIBLE else View.GONE
        }
    }

    private fun showMiniList() {
        miniTitle.text = "${playingTitle.uppercase()} · ${playingList.size} CHAÎNES"
        miniAdapter.items = playingList
        miniAdapter.notifyDataSetChanged()
        hideInfoBar()
        miniPanel.visibility = View.VISIBLE
        (miniList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(playingIndex, 120)
        miniList.post {
            (miniList.findViewHolderForAdapterPosition(playingIndex)?.itemView ?: miniList.getChildAt(0))?.requestFocus()
        }
    }

    private fun hideMiniList() {
        miniPanel.visibility = View.GONE
    }

    private fun jumpToNumber() {
        val n = digits.toIntOrNull()
        digits = ""
        if (n != null && n in 1..playingList.size) startPlayback(playingList, n - 1, playingTitle)
        else hideInfoBar()
    }

    private fun toggleFavorite(c: Channel) {
        val added = prefs.toggleFavorite(c)
        Toast.makeText(
            this,
            if (added) "${c.name} ajoutée aux favoris" else "${c.name} retirée des favoris",
            Toast.LENGTH_SHORT
        ).show()
        refreshIndicators()
    }

    // ---------------- Langue de diffusion ----------------

    /** Ligne du panneau : un titre de section (action nulle) ou un choix. */
    private class LangRow(val label: String, val checked: Boolean, val action: (() -> Unit)?)

    private fun showLanguagePanel() {
        val p = player ?: return
        val audio = ArrayList<LangRow>()
        val subs = ArrayList<LangRow>()
        var n = 0
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO && g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                n++
                val f = g.getTrackFormat(i)
                val override = androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i)
                if (g.type == C.TRACK_TYPE_AUDIO) {
                    audio += LangRow(Players.trackLabel(f, n), g.isTrackSelected(i)) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setOverrideForType(override)
                            .apply { f.language?.let { setPreferredAudioLanguage(it) } }
                            .build()
                        // Retenue pour les chaînes suivantes qui proposent cette langue.
                        f.language?.let { prefs.audioLanguage = it }
                    }
                } else {
                    val label = f.label ?: Players.languageName(f.language) ?: "Sous-titres $n"
                    subs += LangRow(label, g.isTrackSelected(i)) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(override)
                            .setPreferredTextLanguage(f.language)
                            .build()
                        prefs.subtitleLanguage = f.language ?: "und"
                    }
                }
            }
        }
        // Retour au début du programme en cours (replay du fournisseur).
        val ch = playing
        val cur = ch?.let { Epg.nowPlaying(it) }
        val catchup = if (ch != null && cur != null) Epg.catchupUrls(prefs, ch, cur) else null
        val restartRows = ArrayList<LangRow>()
        if (cur != null) {
            restartRows += LangRow("PROGRAMME", false, null)
            restartRows += if (catchup != null) LangRow("⏮  Revoir depuis le début : ${cur.title}", false) {
                restartFromBeginning(ch!!, cur, catchup)
            } else LangRow("Retour au début indisponible sur cette chaîne", false, null)
        }
        val rows = ArrayList<LangRow>()
        rows += restartRows
        rows += LangRow("AUDIO", false, null)
        if (audio.isEmpty()) rows += LangRow("Aucune piste audio détectée", false, null)
        rows += audio
        rows += LangRow("SOUS-TITRES", false, null)
        if (subs.isEmpty()) {
            rows += LangRow("Aucun sous-titre sur cette chaîne", false, null)
        } else {
            val off = subs.none { it.checked }
            rows += LangRow("Désactivés", off) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                prefs.subtitleLanguage = null
            }
            rows += subs
        }
        // Mémoire tampon : plus grande = démarrage un peu plus lent mais moins de coupures.
        val reserve = ((p.bufferedPosition - p.currentPosition).coerceAtLeast(0) / 1000)
        rows += LangRow("ÉTAT DU FLUX  ·  réserve $reserve s  ·  $rebuffers coupure${if (rebuffers > 1) "s" else ""}", false, null)
        fun rebuild() {
            main.removeCallbacks(stallWatch)
            player?.release(); player = null
            createPlayer()
            attempt = 0; rebuffers = 0
            startMedia()
        }
        rows += LangRow("FORMAT DU FLUX", false, null)
        listOf("HLS (conseillé)", "MPEG-TS").forEachIndexed { i, name ->
            rows += LangRow(name, prefs.liveFormat == i) { if (prefs.liveFormat != i) { prefs.liveFormat = i; rebuild() } }
        }
        rows += LangRow("IDENTITÉ DU LECTEUR (certains fournisseurs ralentissent les applis inconnues)", false, null)
        Diagnostics.AGENT_NAMES.forEachIndexed { i, name ->
            rows += LangRow(name, prefs.userAgentIndex == i) { if (prefs.userAgentIndex != i) { prefs.userAgentIndex = i; rebuild() } }
        }
        rows += LangRow("DIAGNOSTIC", false, null)
        rows += LangRow("📋  Journal de lecture (à photographier)", false) { showPlayerLog() }
        rows += LangRow("🔍  Tester le débit de cette chaîne", false) { runDiagnostic() }
        rows += LangRow("MÉMOIRE TAMPON", false, null)
        Players.BUFFER_NAMES.forEachIndexed { i, name ->
            val hint = when (i) { 0 -> "démarrage rapide"; 1 -> "conseillée"; else -> "connexion instable" }
            rows += LangRow("$name  ($hint)", prefs.liveBuffer == i) {
                if (prefs.liveBuffer != i) { prefs.liveBuffer = i; rebuild() }
            }
        }

        val list = findViewById<RecyclerView>(R.id.langList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false)) {}
            override fun getItemCount() = rows.size
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
                val r = rows[position]
                val tv = h.itemView as TextView
                val header = r.action == null
                tv.isFocusable = !header
                tv.setTextColor(getColor(if (header) R.color.accent else R.color.text))
                tv.textSize = if (header) 12f else 15f
                tv.text = if (header) r.label else (if (r.checked) "✓  " else "     ") + r.label
                tv.isSelected = r.checked
                tv.setOnClickListener(if (header) null else View.OnClickListener { r.action?.invoke(); hideLanguagePanel() })
            }
        }
        hideInfoBar()
        findViewById<View>(R.id.langPanel).visibility = View.VISIBLE
        val sel = rows.indexOfFirst { it.checked && it.action != null }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { it.action != null }
        list.post { list.findViewHolderForAdapterPosition(sel)?.itemView?.requestFocus() }
    }

    // ---------------- Diagnostic ----------------

    private fun showPlayerLog() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        val tv = TextView(this).apply {
            text = PlayerLog.report(prefs, version)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(40, 20, 40, 10)
        }
        android.app.AlertDialog.Builder(this).setTitle("Journal de lecture")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("OK", null).show()
    }

    /** Coupe la lecture (une seule connexion à la fois), mesure le débit du serveur, puis reprend. */
    private fun runDiagnostic() {
        val ch = playing ?: return
        main.removeCallbacks(stallWatch)
        player?.stop()
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Test de « ${ch.name} »")
            .setMessage("Mesure en cours, environ 30 secondes…")
            .setCancelable(false)
            .show()
        Thread {
            val (report, advice) = runCatching { Diagnostics.run(ch.url) }.getOrElse { "Test impossible : ${it.message}" to null }
            main.post {
                runCatching { dialog.dismiss() }
                if (isFinishing) return@post
                val b = android.app.AlertDialog.Builder(this).setTitle("Résultat · ${ch.name}").setMessage(report)
                if (advice != null && advice != prefs.liveFormat) {
                    b.setPositiveButton(if (advice == 0) "Passer en HLS" else "Passer en MPEG-TS") { _, _ ->
                        prefs.liveFormat = advice
                        player?.release(); player = null; createPlayer(); attempt = 0; rebuffers = 0; startMedia()
                    }
                    b.setNegativeButton("Garder le réglage") { _, _ -> attempt = 0; startMedia() }
                } else b.setPositiveButton("OK") { _, _ -> attempt = 0; startMedia() }
                b.setCancelable(false).show()
            }
        }.start()
    }

    // ---------------- Pause du direct ----------------

    private var pausedAt = 0L

    /** Lecture/Pause en direct : à la reprise, on repart du moment de la pause grâce au replay. */
    private fun togglePause() {
        val p = player ?: return
        val ch = playing ?: return
        if (pausedAt == 0L) {
            p.pause()
            pausedAt = System.currentTimeMillis()
            showInfoBar(hints = false)
            infoDetail.text = "⏸  En pause depuis " + SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(pausedAt)) +
                if (ch.archive) "  ·  Lecture pour reprendre là où tu étais" else "  ·  Lecture pour revenir au direct"
            main.removeCallbacks(hideInfo)
            return
        }
        val since = pausedAt
        pausedAt = 0L
        main.postDelayed(hideInfo, 1500)
        if (System.currentTimeMillis() - since < 20_000) { p.play(); return }
        val start = since - 60_000
        val urls = Epg.catchupUrls(prefs, ch, Program("Différé", null, start, start + 4 * 3_600_000L))
        if (urls == null) {
            Toast.makeText(this, "Pas de replay sur cette chaîne : reprise en direct", Toast.LENGTH_SHORT).show()
            startMedia()
            return
        }
        p.pause()
        VodPlayerActivity.startCatchup(this, urls, "${ch.name} · en différé",
            "Reprise depuis " + SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(since)) + " · Retour pour revenir au direct", ch.logo)
    }

    private fun restartFromBeginning(ch: Channel, p: Program, urls: List<String>) {
        player?.pause()
        VodPlayerActivity.startCatchup(this, urls, "${ch.name} · ${p.title}",
            "Depuis le début · ${p.hours()} · Retour pour revenir au direct", ch.logo)
    }

    /** Touche « retour arrière » de la télécommande : revoir le programme depuis le début. */
    private fun restartShortcut() {
        val ch = playing ?: return
        val cur = Epg.nowPlaying(ch)
        val urls = if (cur != null) Epg.catchupUrls(prefs, ch, cur) else null
        if (cur == null || urls == null) {
            Toast.makeText(this, "Retour au début indisponible sur cette chaîne", Toast.LENGTH_SHORT).show()
            return
        }
        restartFromBeginning(ch, cur, urls)
    }

    private fun hideLanguagePanel() {
        findViewById<View>(R.id.langPanel).visibility = View.GONE
    }

    // ---------------- Télécommande ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!fullscreen || miniPanel.visibility == View.VISIBLE ||
            findViewById<View>(R.id.langPanel).visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        val handled = code in listOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY
        ) || code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
        if (!handled) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true

        when (code) {
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> zap(+1)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> zap(-1)
            KeyEvent.KEYCODE_DPAD_LEFT -> showMiniList()
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU -> showLanguagePanel()
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> restartShortcut()
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePause()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (pausedAt == 0L) togglePause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (pausedAt != 0L) togglePause()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                if (digits.length < 5) digits += (code - KeyEvent.KEYCODE_0).toString()
                infoName.text = digits
                infoDetail.text = "Aller à la chaîne…"
                infoFav.visibility = View.GONE
                infoHints.visibility = View.GONE
                infoLogo.dispose()
                infoLogo.setImageDrawable(null)
                infoBar.visibility = View.VISIBLE
                main.removeCallbacks(hideInfo)
                main.removeCallbacks(applyDigits)
                main.postDelayed(applyDigits, 1800)
            }
            else -> showInfoBar()
        }
        return true
    }

    @Deprecated("Activity sans AndroidX : la touche Retour passe par ici.")
    override fun onBackPressed() {
        when {
            miniPanel.visibility == View.VISIBLE -> hideMiniList()
            findViewById<View>(R.id.langPanel).visibility == View.VISIBLE -> hideLanguagePanel()
            fullscreen && backToHomeFromFullscreen -> finish()
            fullscreen -> exitFullscreen()
            loading.visibility == View.VISIBLE -> super.onBackPressed()
            currentFocus?.let { isInRail(it) } != true -> navFor(section).requestFocus()
            else -> super.onBackPressed()
        }
    }

    private fun isInRail(v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p.id == R.id.rail) return true
            p = p.parent as? View
        }
        return false
    }

    private fun loadLogo(view: ImageView, url: String?) {
        if (url != null) view.load(url) { crossfade(false) }
        else { view.dispose(); view.setImageDrawable(null) }
    }

    // ---------------- Adaptateurs ----------------

    inner class CategoryAdapter : RecyclerView.Adapter<CategoryAdapter.VH>() {
        var items: List<String> = emptyList()

        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val cat = items[position]
            val n = catCounts[cat]
            holder.text.text = if (n != null) "${catLabel(cat)}  ($n)" else catLabel(cat)
            holder.text.tag = cat
            holder.text.isSelected = cat == currentCategoryFor(section)
            holder.text.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) items.getOrNull(holder.bindingAdapterPosition)?.let { selectCategory(it) }
            }
            holder.text.setOnClickListener {
                val c = items.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                if (categoryBlocked(c)) {
                    Categories.requireUnlock(this@MainActivity) {
                        categoryAdapter.notifyDataSetChanged()
                        if (section == Section.MOVIES || section == Section.SERIES) showVodCategory(section, c)
                        else setList(catLabel(c), channelsForCategory(c), "")
                    }
                    return@setOnClickListener
                }
                if (section == Section.MOVIES || section == Section.SERIES)
                    posterGrid.post { posterGrid.getChildAt(0)?.requestFocus() }
                else focusList()
            }
        }
    }

    inner class ChannelAdapter(private val compact: Boolean) : RecyclerView.Adapter<ChannelAdapter.VH>() {
        var items: List<Channel> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val number: TextView = v.findViewById(R.id.channelNumber)
            val logo: ImageView = v.findViewById(R.id.channelLogo)
            val name: TextView = v.findViewById(R.id.channelName)
            val playingIcon: View = v.findViewById(R.id.channelPlaying)
            val fav: View = v.findViewById(R.id.channelFav)
            val program: TextView = v.findViewById(R.id.channelProgram)
            val progress: android.widget.ProgressBar = v.findViewById(R.id.channelProgress)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty()) bindIndicators(holder, items[position])
            else onBindViewHolder(holder, position)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = items[position]
            holder.number.text = (position + 1).toString()
            holder.name.text = ch.name
            loadLogo(holder.logo, ch.logo)
            bindIndicators(holder, ch)

            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val c = items[pos]
                if (compact) {
                    startPlayback(playingList, pos, playingTitle)
                    hideMiniList()
                    showInfoBar(hints = false)
                } else if (c.key == playing?.key) {
                    enterFullscreen()
                } else {
                    startPlayback(items, pos, listTitleForPlayback())
                }
            }
            holder.itemView.setOnLongClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) toggleFavorite(items[pos])
                true
            }
        }

        private fun bindIndicators(holder: VH, ch: Channel) {
            val isPlaying = ch.key == playing?.key
            holder.playingIcon.visibility = if (isPlaying) View.VISIBLE else View.GONE
            holder.name.setTextColor(getColor(if (isPlaying) R.color.accent else R.color.text))
            holder.fav.visibility = if (prefs.isFavorite(ch)) View.VISIBLE else View.GONE
            // Programme en cours, demandé au serveur pour les lignes affichées.
            val now = Epg.nowPlaying(ch)
            if (now != null) {
                holder.program.text = "${now.title}  ·  ${now.hours()}"
                holder.program.visibility = View.VISIBLE
                holder.progress.progress = now.progress()
                holder.progress.visibility = View.VISIBLE
            } else {
                holder.program.visibility = View.GONE
                holder.progress.visibility = View.GONE
                if (Epg.cached(ch) == null) Epg.request(prefs, ch) { list ->
                    if (list.isNotEmpty()) {
                        val i = items.indexOfFirst { it.url == ch.url }
                        if (i >= 0) notifyItemChanged(i, PAYLOAD)
                    }
                }
            }
        }
    }

    inner class PosterAdapter : RecyclerView.Adapter<PosterAdapter.VH>() {
        var items: List<Any> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.posterImage)
            val placeholder: TextView = v.findViewById(R.id.posterPlaceholder)
            val badge: TextView = v.findViewById(R.id.posterBadge)
            val title: TextView = v.findViewById(R.id.posterTitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val name: String
            val poster: String?
            val badge: String?
            when (item) {
                is Movie -> {
                    name = item.name; poster = item.poster
                    badge = when {
                        prefs.resumePosition(item.url) > 0 -> "▶ REPRENDRE"
                        item.rating != null -> "★ ${item.rating}"
                        else -> item.year
                    }
                }
                is Series -> { name = item.name; poster = item.poster; badge = item.rating?.let { "★ $it" } }
                else -> return
            }
            holder.title.text = name
            holder.badge.text = badge ?: ""
            holder.badge.visibility = if (badge.isNullOrBlank()) View.GONE else View.VISIBLE
            holder.placeholder.text = if (poster == null) name else ""
            loadLogo(holder.image, poster)
            Backdrop.focusZoom(holder.itemView) { Backdrop.show(findViewById(R.id.backdrop), poster) }
            holder.itemView.setOnClickListener {
                when (val it2 = items.getOrNull(holder.bindingAdapterPosition)) {
                    is Movie -> MovieActivity.open(this@MainActivity, it2)
                    is Series -> SeriesActivity.start(this@MainActivity, it2)
                }
            }
        }
    }

    companion object {
        const val EXTRA_SECTION = "section"
        const val EXTRA_PLAY = "play"
        const val EXTRA_FULLSCREEN = "fullscreen"
        const val ALL = "Toutes les chaînes"
        const val ALL_MOVIES = "Tous les films"
        const val ALL_SERIES = "Toutes les séries"
        private const val PAYLOAD = "indicators"
    }
}
