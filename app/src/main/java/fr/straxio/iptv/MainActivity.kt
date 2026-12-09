package fr.straxio.iptv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var categoryList: RecyclerView
    private lateinit var channelList: RecyclerView
    private lateinit var header: TextView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var btnRetry: Button
    private lateinit var btnSettings2: Button

    private val categoryAdapter = CategoryAdapter()
    private val channelAdapter = ChannelAdapter()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var loadingNow = false
    private var setupOpenedAutomatically = false
    private var currentCategory = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        categoryList = findViewById(R.id.categoryList)
        channelList = findViewById(R.id.channelList)
        header = findViewById(R.id.channelHeader)
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        btnRetry = findViewById(R.id.btnRetry)
        btnSettings2 = findViewById(R.id.btnSettings2)

        categoryList.layoutManager = LinearLayoutManager(this)
        categoryList.adapter = categoryAdapter
        channelList.layoutManager = LinearLayoutManager(this)
        channelList.adapter = channelAdapter

        findViewById<Button>(R.id.btnSettings).setOnClickListener { openSetup() }
        btnSettings2.setOnClickListener { openSetup() }
        btnRetry.setOnClickListener { loadChannels() }
    }

    override fun onResume() {
        super.onResume()
        if (!prefs.isConfigured) {
            if (setupOpenedAutomatically) { finish(); return }
            setupOpenedAutomatically = true
            openSetup()
            return
        }
        if (!ChannelRepo.loaded) loadChannels()
        else if (categoryAdapter.itemCount == 0) showData()
        else channelAdapter.notifyDataSetChanged() // rafraîchit les étoiles
    }

    private fun openSetup() {
        startActivity(Intent(this, SetupActivity::class.java))
    }

    private fun loadChannels() {
        if (loadingNow) return
        loadingNow = true
        loading.visibility = View.VISIBLE
        loadingText.text = "Chargement des chaînes…"
        btnRetry.visibility = View.GONE
        btnSettings2.visibility = View.GONE
        executor.execute {
            val err = runCatching { ChannelRepo.load(prefs) }.exceptionOrNull()
            main.post {
                loadingNow = false
                if (isFinishing) return@post
                if (err == null) {
                    loading.visibility = View.GONE
                    showData()
                } else {
                    loadingText.text = "Erreur de chargement : " + (err.message ?: err.javaClass.simpleName)
                    btnRetry.visibility = View.VISIBLE
                    btnSettings2.visibility = View.VISIBLE
                    btnRetry.requestFocus()
                }
            }
        }
    }

    private fun showData() {
        val cats = ArrayList<String>()
        cats.add(FAVORITES)
        cats.add(ALL)
        cats.addAll(ChannelRepo.groups)
        categoryAdapter.items = cats
        categoryAdapter.notifyDataSetChanged()

        val start = prefs.lastCategory.takeIf { cats.contains(it) }
            ?: if (prefs.favorites().isNotEmpty()) FAVORITES else ALL
        selectCategory(start)
        val pos = cats.indexOf(start)
        categoryList.scrollToPosition(pos)
        categoryList.post {
            categoryList.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
        }
    }

    private fun channelsFor(category: String): List<Channel> = when (category) {
        ALL -> ChannelRepo.channels
        FAVORITES -> {
            val favs = prefs.favorites()
            ChannelRepo.channels.filter { favs.contains(it.group + "|" + it.name) }
        }
        else -> ChannelRepo.channels.filter { it.group == category }
    }

    private fun selectCategory(category: String) {
        if (category == currentCategory && channelAdapter.itemCount > 0) return
        currentCategory = category
        prefs.lastCategory = category
        val list = channelsFor(category)
        header.text = "$category  (${list.size})"
        channelAdapter.items = list
        channelAdapter.notifyDataSetChanged()
        channelList.scrollToPosition(0)
        // Mettre à jour la surbrillance sans reconstruire la liste (garde le focus).
        for (i in 0 until categoryList.childCount) {
            val child = categoryList.getChildAt(i) as? TextView ?: continue
            child.isSelected = child.text == category
        }
    }

    private fun play(list: List<Channel>, index: Int) {
        ChannelRepo.playlist = list
        startActivity(
            Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_INDEX, index)
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    // ---- Adaptateurs ----

    inner class CategoryAdapter : RecyclerView.Adapter<CategoryAdapter.VH>() {
        var items: List<String> = emptyList()

        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView
            return VH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val cat = items[position]
            holder.text.text = cat
            holder.text.isSelected = cat == currentCategory
            holder.text.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    val c = items.getOrNull(holder.bindingAdapterPosition) ?: return@setOnFocusChangeListener
                    selectCategory(c)
                }
            }
            holder.text.setOnClickListener {
                // OK sur une catégorie : passer à la liste des chaînes.
                channelList.post { channelList.getChildAt(0)?.requestFocus() }
            }
        }
    }

    inner class ChannelAdapter : RecyclerView.Adapter<ChannelAdapter.VH>() {
        var items: List<Channel> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val number: TextView = v.findViewById(R.id.channelNumber)
            val logo: ImageView = v.findViewById(R.id.channelLogo)
            val name: TextView = v.findViewById(R.id.channelName)
            val fav: TextView = v.findViewById(R.id.channelFav)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
            return VH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = items[position]
            holder.number.text = (position + 1).toString()
            holder.name.text = ch.name
            holder.fav.visibility = if (prefs.isFavorite(ch)) View.VISIBLE else View.INVISIBLE
            if (ch.logo != null) {
                holder.logo.load(ch.logo) { crossfade(false) }
            } else {
                holder.logo.dispose()
                holder.logo.setImageDrawable(null)
            }
            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) play(items, pos)
            }
            holder.itemView.setOnLongClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener true
                val c = items[pos]
                val added = prefs.toggleFavorite(c)
                Toast.makeText(
                    this@MainActivity,
                    if (added) "${c.name} ajoutée aux favoris" else "${c.name} retirée des favoris",
                    Toast.LENGTH_SHORT
                ).show()
                notifyItemChanged(pos)
                true
            }
        }
    }

    companion object {
        const val FAVORITES = "★ Favoris"
        const val ALL = "Toutes les chaînes"
    }
}
