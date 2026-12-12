package fr.straxio.iptv

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Copie locale des listes (chaînes, films, séries) pour un démarrage instantané :
 * on affiche la copie, puis on la rafraîchit en arrière-plan.
 */
object Cache {
    private const val VERSION = 3

    private fun dir(): File = File(App.instance.filesDir, "cache").apply { mkdirs() }

    private fun signature(prefs: Prefs): Int =
        "${prefs.type}|${prefs.server}|${prefs.user}|${prefs.pass}|${prefs.m3uUrl}".hashCode()

    private fun DataOutputStream.str(s: String?) {
        writeBoolean(s != null)
        if (s != null) writeUTF(s.take(16000))
    }

    private fun DataInputStream.str(): String? = if (readBoolean()) readUTF() else null

    private fun write(name: String, prefs: Prefs, body: (DataOutputStream) -> Unit) {
        runCatching {
            val tmp = File(dir(), "$name.tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 256 * 1024)).use { out ->
                out.writeInt(VERSION)
                out.writeInt(signature(prefs))
                body(out)
            }
            tmp.renameTo(File(dir(), name))
        }
    }

    private fun <T> read(name: String, prefs: Prefs, body: (DataInputStream) -> T): T? = runCatching {
        val f = File(dir(), name)
        if (!f.exists()) return null
        DataInputStream(BufferedInputStream(f.inputStream(), 256 * 1024)).use { inp ->
            if (inp.readInt() != VERSION || inp.readInt() != signature(prefs)) return null
            body(inp)
        }
    }.getOrNull()

    fun clear() { dir().listFiles()?.forEach { it.delete() } }

    // ---------- Chaînes ----------

    fun saveChannels(prefs: Prefs, list: List<Channel>) = write("channels.bin", prefs) { o ->
        o.str(ChannelRepo.serverTimeZone)
        o.writeInt(list.size)
        for (c in list) { o.str(c.name); o.str(c.url); o.str(c.logo); o.str(c.group); o.writeBoolean(c.archive) }
    }

    fun loadChannels(prefs: Prefs): List<Channel>? = read("channels.bin", prefs) { i ->
        i.str()?.let { ChannelRepo.serverTimeZone = it }
        val n = i.readInt()
        ArrayList<Channel>(n).apply {
            repeat(n) { add(Channel(i.str()!!, i.str()!!, i.str(), i.str()!!, i.readBoolean())) }
        }
    }

    // ---------- Films ----------

    fun saveMovies(prefs: Prefs, list: List<Movie>, cats: List<String>) = write("movies.bin", prefs) { o ->
        o.writeInt(cats.size); cats.forEach { o.str(it) }
        o.writeInt(list.size)
        for (m in list) {
            o.str(m.name); o.str(m.url); o.str(m.poster); o.str(m.category); o.str(m.rating); o.str(m.year)
            o.writeLong(m.added)
        }
    }

    fun loadMovies(prefs: Prefs): Pair<List<Movie>, List<String>>? = read("movies.bin", prefs) { i ->
        val cats = List(i.readInt()) { i.str()!! }
        val n = i.readInt()
        val list = ArrayList<Movie>(n)
        repeat(n) { list.add(Movie(i.str()!!, i.str()!!, i.str(), i.str()!!, i.str(), i.str(), i.readLong())) }
        list to cats
    }

    // ---------- Séries ----------

    fun saveSeries(prefs: Prefs, list: List<Series>, cats: List<String>) = write("series.bin", prefs) { o ->
        o.writeInt(cats.size); cats.forEach { o.str(it) }
        o.writeInt(list.size)
        for (s in list) {
            o.str(s.id); o.str(s.name); o.str(s.poster); o.str(s.category); o.str(s.plot); o.str(s.rating)
            o.writeLong(s.added)
            val eps = s.episodes
            o.writeInt(eps?.size ?: -1)
            eps?.forEach { e ->
                o.writeInt(e.season); o.writeInt(e.number); o.str(e.title); o.str(e.url)
                o.str(e.image); o.str(e.plot); o.str(e.duration)
            }
        }
    }

    fun loadSeries(prefs: Prefs): Pair<List<Series>, List<String>>? = read("series.bin", prefs) { i ->
        val cats = List(i.readInt()) { i.str()!! }
        val n = i.readInt()
        val list = ArrayList<Series>(n)
        repeat(n) {
            val id = i.str()!!; val name = i.str()!!; val poster = i.str(); val cat = i.str()!!
            val plot = i.str(); val rating = i.str(); val added = i.readLong()
            val ne = i.readInt()
            val eps = if (ne < 0) null else List(ne) {
                Episode(i.readInt(), i.readInt(), i.str()!!, i.str()!!, i.str(), i.str(), i.str())
            }
            list.add(Series(id, name, poster, cat, plot, rating, eps, added))
        }
        list to cats
    }
}
