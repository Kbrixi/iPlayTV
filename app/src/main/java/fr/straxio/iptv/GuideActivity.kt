package fr.straxio.iptv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Guide TV en grille : chaînes à gauche, programmes sur une frise horaire. */
class GuideActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var rows: RecyclerView
    private lateinit var hours: FrameLayout
    private val rowAdapter = RowAdapter()
    private var channels: List<Channel> = emptyList()
    private var category = ""

    // Fenêtre affichée : de 30 min avant maintenant à 3 h 30 après (arrondi à la demi-heure).
    private var windowStart = 0L
    private val windowLen = 4 * 60 * 60_000L
    private val channelColDp = 190
    private var pxPerMs = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        prefs = Prefs(this)
        if (!ChannelRepo.loaded) { finish(); return }

        val cal = Calendar.getInstance().apply {
            add(Calendar.MINUTE, -30)
            set(Calendar.MINUTE, if (get(Calendar.MINUTE) < 30) 0 else 30)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        windowStart = cal.timeInMillis

        hours = findViewById(R.id.guideHours)
        rows = findViewById(R.id.guideRows)
        rows.layoutManager = LinearLayoutManager(this)
        rows.adapter = rowAdapter
        rows.itemAnimator = null

        val favs = prefs.favorites()
        val cats = ArrayList<String>()
        if (favs.isNotEmpty()) cats.add(FAVORITES)
        cats.addAll(Categories.visibleGroups(prefs, ChannelRepo.groups).filter {
            Categories.unlocked || !Categories.isLocked(Categories.LIVE, it, ChannelRepo.groups)
        })
        val cl = findViewById<RecyclerView>(R.id.guideCats)
        cl.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        cl.adapter = CatAdapter(cats)

        // Largeur de la frise connue une fois la vue mesurée.
        rows.post {
            val timelineWidth = rows.width - dp(channelColDp)
            pxPerMs = timelineWidth.toFloat() / windowLen
            drawHours()
            selectCategory(cats.firstOrNull() ?: return@post)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun drawHours() {
        hours.removeAllViews()
        val f = SimpleDateFormat("HH:mm", Locale.FRENCH)
        var t = windowStart
        while (t < windowStart + windowLen) {
            val tv = TextView(this).apply {
                text = f.format(Date(t))
                setTextColor(getColor(R.color.text_dim))
                textSize = 12f
            }
            hours.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(channelColDp) + ((t - windowStart) * pxPerMs).toInt()
            })
            t += 30 * 60_000L
        }
        val now = System.currentTimeMillis()
        hours.addView(TextView(this).apply {
            text = f.format(Date(now))
            setTextColor(Color.parseColor("#03201D"))
            setBackgroundResource(R.drawable.watched_badge_bg)
            textSize = 11f
            setPadding(dp(5), 0, dp(5), 0)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(channelColDp) + ((now - windowStart) * pxPerMs).toInt() - dp(20)
        })
    }

    private fun selectCategory(cat: String) {
        if (cat == category) return
        category = cat
        channels = if (cat == FAVORITES) ChannelRepo.channels.filter { prefs.favorites().contains(it.key) }
            else Categories.channelsIn(prefs, cat)
        rowAdapter.notifyDataSetChanged()
        rows.scrollToPosition(0)
    }

    private fun showDetail(ch: Channel, p: Program?) {
        findViewById<ImageView>(R.id.guideLogo).apply { if (ch.logo != null) load(ch.logo) else setImageDrawable(null) }
        val now = System.currentTimeMillis()
        findViewById<TextView>(R.id.guideWhen).text = ch.name.uppercase() + (p?.let {
            "  ·  " + it.hours() + when {
                it.end <= now -> "  ·  TERMINÉ"
                it.start <= now -> "  ·  EN COURS"
                else -> ""
            }
        } ?: "")
        findViewById<TextView>(R.id.guideTitle).text = p?.title ?: "Pas de programme disponible"
        findViewById<TextView>(R.id.guideDesc).text = p?.description ?: ""
    }

    private fun open(ch: Channel, p: Program?) {
        val now = System.currentTimeMillis()
        when {
            p == null || (p.start <= now && p.end > now) -> startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_SECTION, "tv")
                    .putExtra(MainActivity.EXTRA_PLAY, ch.key)
                    .putExtra(MainActivity.EXTRA_FULLSCREEN, true)
            )
            p.end <= now -> {
                val urls = Epg.catchupUrls(prefs, ch, p)
                if (urls != null) VodPlayerActivity.startCatchup(this, urls, "${ch.name} · ${p.title}", "Replay · ${p.hours()}", ch.logo)
                else Toast.makeText(this, "Ce programme n'est pas disponible en replay", Toast.LENGTH_SHORT).show()
            }
            else -> Toast.makeText(this, "Commence à ${p.startHour()}", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------- Lignes ----------------

    inner class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {
        inner class VH(val root: LinearLayout, val logo: ImageView, val name: TextView, val timeline: FrameLayout) :
            RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(4) }
            }
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.live_badge_bg)
                setPadding(dp(8), 0, dp(8), 0)
            }
            val logo = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            val name = TextView(ctx).apply {
                setTextColor(getColor(R.color.text)); textSize = 13f; isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            cell.addView(logo, LinearLayout.LayoutParams(dp(44), dp(28)))
            cell.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            root.addView(cell, LinearLayout.LayoutParams(dp(channelColDp - 6), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(6) })
            val timeline = FrameLayout(ctx)
            root.addView(timeline, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            return VH(root, logo, name, timeline)
        }

        override fun getItemCount() = channels.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val ch = channels[position]
            h.name.text = ch.name
            if (ch.logo != null) h.logo.load(ch.logo) else h.logo.setImageDrawable(null)
            fill(h.timeline, ch, Epg.cached(ch))
            if (Epg.cached(ch) == null) Epg.request(prefs, ch) {
                val i = channels.indexOf(ch)
                if (i >= 0) notifyItemChanged(i)
            }
        }

        private fun fill(timeline: FrameLayout, ch: Channel, list: List<Program>?) {
            timeline.removeAllViews()
            val now = System.currentTimeMillis()
            val end = windowStart + windowLen
            val progs = list.orEmpty().filter { it.end > windowStart && it.start < end }
            if (progs.isEmpty()) {
                // Pas de guide : une case unique pour lancer la chaîne.
                timeline.addView(cell(if (list == null) "Chargement…" else "Pas de programme", true) {
                    open(ch, null)
                }.also { v -> v.setOnFocusChangeListener { _, f -> if (f) showDetail(ch, null) } },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            for (p in progs) {
                val x0 = ((maxOf(p.start, windowStart) - windowStart) * pxPerMs).toInt()
                val x1 = ((minOf(p.end, end) - windowStart) * pxPerMs).toInt()
                val v = cell(p.title, p.start <= now && p.end > now) { open(ch, p) }
                v.setOnFocusChangeListener { _, f -> if (f) showDetail(ch, p) }
                timeline.addView(v, FrameLayout.LayoutParams(maxOf(x1 - x0 - dp(3), dp(14)), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    leftMargin = x0
                })
            }
            // Trait de l'heure actuelle.
            val nowLine = View(this@GuideActivity).apply { setBackgroundColor(getColor(R.color.accent)); isFocusable = false }
            timeline.addView(nowLine, FrameLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                leftMargin = ((now - windowStart) * pxPerMs).toInt()
            })
        }

        private fun cell(text: String, current: Boolean, onClick: () -> Unit) = TextView(this@GuideActivity).apply {
            this.text = text
            setTextColor(getColor(R.color.text))
            textSize = 13f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            setBackgroundResource(R.drawable.guide_cell_bg)
            isActivated = current
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    // ---------------- Catégories ----------------

    inner class CatAdapter(private val cats: List<String>) : RecyclerView.Adapter<CatAdapter.VH>() {
        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = LayoutInflater.from(parent.context).inflate(R.layout.item_chip, parent, false) as TextView
            return VH(tv)
        }

        override fun getItemCount() = cats.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val c = cats[position]
            h.text.text = if (c == FAVORITES) c else Categories.label(Categories.LIVE, c)
            h.text.isSelected = c == category
            h.text.setOnFocusChangeListener { _, f ->
                if (f) { selectCategory(c); notifyDataSetChanged() }
            }
        }
    }

    companion object {
        const val FAVORITES = "★ Favoris"
    }
}
