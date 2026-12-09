package fr.straxio.iptv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.text.Normalizer
import java.util.concurrent.Executors

/** Recherche dans les chaînes, films et séries, calculée en arrière-plan. */
class SearchActivity : Activity() {

    enum class Filter { ALL, CHANNELS, MOVIES, SERIES }

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var results: RecyclerView
    private lateinit var chips: Map<Filter, TextView>
    private val adapter = ResultAdapter()

    private var filter = Filter.ALL
    @Volatile private var generation = 0
    private val runSearch = Runnable { search() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        prefs = Prefs(this)
        query = findViewById(R.id.searchQuery)
        status = findViewById(R.id.searchStatus)
        results = findViewById(R.id.searchResults)
        results.layoutManager = GridLayoutManager(this, 7)
        results.adapter = adapter
        results.itemAnimator = null

        chips = mapOf(
            Filter.ALL to findViewById(R.id.chipAll),
            Filter.CHANNELS to findViewById(R.id.chipChannels),
            Filter.MOVIES to findViewById(R.id.chipMovies),
            Filter.SERIES to findViewById(R.id.chipSeries)
        )
        chips.forEach { (f, v) -> v.setOnClickListener { setFilter(f) } }
        setFilter(Filter.ALL, run = false)

        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                main.removeCallbacks(runSearch)
                main.postDelayed(runSearch, 350)
            }
        })
        query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                main.removeCallbacks(runSearch)
                search()
                true
            } else false
        }
        query.requestFocus()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun setFilter(f: Filter, run: Boolean = true) {
        filter = f
        chips.forEach { (k, v) -> v.isSelected = k == f }
        if (run) search()
    }

    private fun search() {
        val q = normalize(query.text.toString())
        val gen = ++generation
        if (q.length < 2) {
            status.text = "Tape au moins 2 lettres"
            adapter.items = emptyList()
            adapter.notifyDataSetChanged()
            return
        }
        status.text = "Recherche…"
        val f = filter
        executor.execute {
            val out = ArrayList<Any>()
            var error: String? = null
            try {
                if (f == Filter.ALL || f == Filter.CHANNELS) {
                    out.addAll(ChannelRepo.channels.asSequence()
                        .filter { normalize(it.name).contains(q) }.take(2000).toList()
                        .sortedBy { langRank(it.name, it.group) }.take(60))
                }
                if (f == Filter.ALL || f == Filter.MOVIES) {
                    if (!Vod.moviesLoaded) Vod.loadMovies(prefs)
                    out.addAll(Vod.movies.asSequence().filter { normalize(it.name).contains(q) }.take(3000).toList()
                        .sortedBy { langRank(it.name, it.category) }.take(120))
                }
                if (f == Filter.ALL || f == Filter.SERIES) {
                    if (!Vod.seriesLoaded) Vod.loadSeries(prefs)
                    out.addAll(Vod.series.asSequence().filter { normalize(it.name).contains(q) }.take(3000).toList()
                        .sortedBy { langRank(it.name, it.category) }.take(120))
                }
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            main.post {
                if (gen != generation || isFinishing) return@post
                adapter.items = out
                adapter.notifyDataSetChanged()
                results.scrollToPosition(0)
                val nCh = out.count { it is Channel }
                val nMo = out.count { it is Movie }
                val nSe = out.count { it is Series }
                status.text = when {
                    error != null && out.isEmpty() -> "Erreur : $error"
                    out.isEmpty() -> "Aucun résultat"
                    else -> listOfNotNull(
                        if (nCh > 0) "$nCh chaîne" + (if (nCh > 1) "s" else "") else null,
                        if (nMo > 0) "$nMo film" + (if (nMo > 1) "s" else "") else null,
                        if (nSe > 0) "$nSe série" + (if (nSe > 1) "s" else "") else null
                    ).joinToString(" · ")
                }
            }
        }
    }

    inner class ResultAdapter : RecyclerView.Adapter<ResultAdapter.VH>() {
        var items: List<Any> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.posterImage)
            val placeholder: TextView = v.findViewById(R.id.posterPlaceholder)
            val badge: TextView = v.findViewById(R.id.posterBadge)
            val title: TextView = v.findViewById(R.id.posterTitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val name: String
            val img: String?
            val badge: String
            var logo = false
            when (val it = items[position]) {
                is Channel -> { name = it.name; img = it.logo; badge = "TV"; logo = true }
                is Movie -> { name = it.name; img = it.poster; badge = "FILM" }
                is Series -> { name = it.name; img = it.poster; badge = "SÉRIE" }
                else -> return
            }
            h.title.text = name
            h.badge.text = badge
            h.badge.visibility = View.VISIBLE
            h.placeholder.text = if (img == null) name else ""
            h.image.scaleType = if (logo) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            val pad = if (logo) (16 * resources.displayMetrics.density).toInt() else 0
            h.image.setPadding(pad, pad, pad, pad)
            if (img != null) h.image.load(img) else { h.image.dispose(); h.image.setImageDrawable(null) }
            h.itemView.setOnClickListener {
                when (val it = items.getOrNull(h.bindingAdapterPosition)) {
                    is Channel -> startActivity(
                        Intent(this@SearchActivity, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_SECTION, "tv")
                            .putExtra(MainActivity.EXTRA_PLAY, it.key)
                            .putExtra(MainActivity.EXTRA_FULLSCREEN, true)
                    )
                    is Movie -> VodPlayerActivity.start(this@SearchActivity, listOf(it.url), listOf(it.name), 0, it.category, it.poster)
                    is Series -> SeriesActivity.start(this@SearchActivity, it)
                }
            }
        }
    }

    companion object {
        private val marks = Regex("\\p{Mn}+")
        private val french = Regex("(^|[^A-Z])(FR|FRA|FRE|FRENCH|TRUEFRENCH|VF|VFF|VFQ|FRANCE|MULTI)([^A-Z]|$)")
        private val english = Regex("(^|[^A-Z])(EN|ENG|ENGLISH|UK|US|USA|VO)([^A-Z]|$)")

        /** 0 = version française, 1 = anglaise, 2 = autres langues (tri stable). */
        fun langRank(name: String, category: String): Int {
            val n = name.uppercase()
            val c = category.uppercase()
            return when {
                french.containsMatchIn(n) -> 0
                english.containsMatchIn(n) -> 1
                french.containsMatchIn(c) -> 0
                english.containsMatchIn(c) -> 1
                else -> 2
            }
        }

        fun normalize(s: String): String =
            marks.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "").trim()
    }
}
