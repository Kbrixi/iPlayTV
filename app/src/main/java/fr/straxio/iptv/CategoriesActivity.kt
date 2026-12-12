package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Réglages : masquer, renommer, réordonner et protéger les catégories. */
class CategoriesActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var list: RecyclerView
    private val adapter = CatAdapter()
    private var kind = Categories.LIVE
    private var groups: List<String> = emptyList()
    private var counts: Map<String, Int> = emptyMap()
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_categories)
        prefs = Prefs(this)
        list = findViewById(R.id.catList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        val chips = mapOf(
            Categories.LIVE to findViewById<TextView>(R.id.kindLive),
            Categories.MOVIES to findViewById(R.id.kindMovies),
            Categories.SERIES to findViewById(R.id.kindSeries)
        )
        chips.forEach { (k, v) ->
            v.setOnClickListener { select(k); chips.forEach { (k2, v2) -> v2.isSelected = k2 == k } }
        }
        findViewById<View>(R.id.catReset).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("Réafficher toutes les catégories, rétablir leurs noms et leur ordre d'origine ? Les protections par code sont conservées.")
                .setPositiveButton("Réinitialiser") { _, _ -> Categories.reset(kind); reload() }
                .setNegativeButton("Annuler", null).show()
        }
        chips[Categories.LIVE]?.isSelected = true
        // La gestion est elle-même protégée par le code parental, s'il existe.
        if (Categories.pin != null) Categories.requireUnlock(this) { select(Categories.LIVE) } else select(Categories.LIVE)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    private fun select(k: String) {
        kind = k
        when (k) {
            Categories.LIVE -> show(ChannelRepo.groups, ChannelRepo.channels.groupingBy { it.group }.eachCount())
            else -> {
                groups = emptyList(); adapter.notifyDataSetChanged()
                executor.execute {
                    runCatching { if (k == Categories.MOVIES) Vod.loadMovies(prefs) else Vod.loadSeries(prefs) }
                    runOnUiThread {
                        if (kind != k) return@runOnUiThread
                        if (k == Categories.MOVIES) show(Vod.movieCategories, Vod.movies.groupingBy { it.category }.eachCount())
                        else show(Vod.seriesCategories, Vod.series.groupingBy { it.category }.eachCount())
                    }
                }
            }
        }
    }

    private var rawGroups: List<String> = emptyList()

    private fun show(raw: List<String>, c: Map<String, Int>) {
        rawGroups = raw
        counts = c
        reload()
    }

    private fun reload() {
        groups = Categories.ordered(kind, rawGroups)
        adapter.notifyDataSetChanged()
    }

    private fun actions(name: String) {
        val locked = Categories.isLocked(kind, name, rawGroups)
        val items = arrayOf(
            "Renommer",
            "Monter",
            "Descendre",
            "Placer en tête",
            if (locked) "Retirer la protection par code" else "Protéger par code parental"
        )
        AlertDialog.Builder(this)
            .setTitle(Categories.label(kind, name))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> renameDialog(name)
                    1 -> { Categories.move(kind, rawGroups, name, -1); reloadKeepFocus(name) }
                    2 -> { Categories.move(kind, rawGroups, name, +1); reloadKeepFocus(name) }
                    3 -> { Categories.move(kind, rawGroups, name, -rawGroups.size); reloadKeepFocus(name) }
                    4 -> {
                        Categories.setLocked(kind, name, !locked, rawGroups)
                        if (!locked && Categories.pin == null) Toast.makeText(this,
                            "Pense à créer un code parental dans les Réglages", Toast.LENGTH_LONG).show()
                        reloadKeepFocus(name)
                    }
                }
            }.show()
    }

    private fun reloadKeepFocus(name: String) {
        reload()
        val i = groups.indexOf(name)
        list.scrollToPosition(i)
        list.post { list.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() }
    }

    private fun renameDialog(name: String) {
        val field = EditText(this).apply { setText(Categories.label(kind, name)); setSelection(text.length) }
        AlertDialog.Builder(this)
            .setTitle("Renommer « $name »")
            .setView(field)
            .setPositiveButton("Enregistrer") { _, _ -> Categories.rename(kind, name, field.text.toString()); reloadKeepFocus(name) }
            .setNeutralButton("Nom d'origine") { _, _ -> Categories.rename(kind, name, null); reloadKeepFocus(name) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    inner class CatAdapter : RecyclerView.Adapter<CatAdapter.VH>() {
        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView)

        override fun getItemCount() = groups.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val name = groups[position]
            val hidden = name in Categories.hidden(kind)
            val locked = Categories.isLocked(kind, name, rawGroups)
            val label = Categories.label(kind, name)
            h.text.text = buildString {
                append(if (hidden) "◌  " else "●  ")
                append(label)
                if (label != name) append("  ($name)")
                append("  ·  ${counts[name] ?: 0}")
                if (locked) append("   🔒")
                if (hidden) append("   — masquée")
            }
            h.text.alpha = if (hidden) 0.5f else 1f
            h.text.setOnClickListener {
                Categories.setHidden(kind, name, !hidden)
                notifyItemChanged(h.bindingAdapterPosition)
            }
            h.text.setOnLongClickListener { actions(name); true }
        }
    }
}
