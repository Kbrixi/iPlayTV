package fr.straxio.iptv

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val USER_AGENT = "IPTVPlayer/1.0 (Linux; Android TV)"

data class Channel(
    val name: String,
    val url: String,
    val logo: String?,
    val group: String,
    /** La chaîne propose le replay (retour au début des programmes). */
    val archive: Boolean = false
) {
    /** Identifiant stable (indépendant des identifiants du compte). */
    val key: String get() = "$group|$name"
}

data class ResumeEntry(
    val url: String,
    val title: String,
    val poster: String?,
    val subtitle: String,
    val position: Long,
    val duration: Long,
    val seriesId: String? = null,
    val category: String? = null
)

/** Réglages et favoris, stockés sur la box. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)

    // ---------- Profils ----------
    // Le profil principal (id vide) garde les anciennes clés ; les autres sont préfixés.

    /** Identifiant du profil actif ("" = profil principal). */
    var profileId: String
        get() = sp.getString("profile", "") ?: ""
        set(v) = sp.edit().putString("profile", v).apply()

    private fun k(name: String): String {
        val id = profileId
        return if (id.isEmpty()) name else "p:$id:$name"
    }

    data class Profile(val id: String, val name: String)

    fun profiles(): List<Profile> {
        val arr = runCatching { JSONArray(sp.getString("profiles", "[]")) }.getOrDefault(JSONArray())
        val others = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Profile(it.optString("id"), it.optString("name")) }
        }.filter { it.id.isNotEmpty() }
        return listOf(Profile("", sp.getString("mainProfileName", null) ?: "Principal")) + others
    }

    fun currentProfile(): Profile = profiles().firstOrNull { it.id == profileId } ?: profiles().first()

    private fun saveProfiles(list: List<Profile>) {
        val arr = JSONArray()
        list.filter { it.id.isNotEmpty() }.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        sp.edit().putString("profiles", arr.toString()).apply()
    }

    fun addProfile(name: String): Profile {
        val p = Profile(System.currentTimeMillis().toString(36), name.trim())
        saveProfiles(profiles() + p)
        return p
    }

    fun renameProfile(id: String, name: String) {
        if (id.isEmpty()) { sp.edit().putString("mainProfileName", name.trim()).apply(); return }
        saveProfiles(profiles().map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Supprime un profil secondaire et toutes ses données. */
    fun deleteProfile(id: String) {
        if (id.isEmpty()) return
        saveProfiles(profiles().filter { it.id != id })
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith("p:$id:") }.forEach { e.remove(it) }
        if (profileId == id) e.putString("profile", "")
        e.apply()
    }

    // ---------- Mémoire tampon du direct (propre à chaque appareil) ----------

    /** 0 = normale, 1 = grande (par défaut), 2 = très grande. */
    var liveBuffer: Int
        get() = sp.getInt("liveBuffer", 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt("liveBuffer", v.coerceIn(0, 2)).apply()

    /** Format des chaînes : 0 = HLS en priorité (par défaut), 1 = MPEG-TS en priorité. */
    var liveFormat: Int
        get() = sp.getInt("liveFormat", 0).coerceIn(0, 1)
        set(v) = sp.edit().putInt("liveFormat", v.coerceIn(0, 1)).apply()

    /** Identité annoncée au serveur : 0 = iPlayTV, 1 = VLC. */
    var userAgentIndex: Int
        get() = sp.getInt("uaIndex", 0).coerceIn(0, 1)
        set(v) = sp.edit().putInt("uaIndex", v.coerceIn(0, 1)).apply()

    // ---------- Ma liste (films et séries) ----------

    /** Clés « m:url » (film) ou « s:id » (série), la plus récente en premier. */
    fun myList(): List<String> = (sp.getString(k("myList"), "") ?: "").split('\n').filter { it.isNotBlank() }

    fun inMyList(key: String) = myList().contains(key)

    /** Ajoute ou retire ; retourne true si l'élément est maintenant dans la liste. */
    fun toggleMyList(key: String): Boolean {
        val l = myList().toMutableList()
        val added = if (l.remove(key)) false else { l.add(0, key); true }
        sp.edit().putString(k("myList"), l.take(200).joinToString("\n")).apply()
        return added
    }

    var type: String
        get() = sp.getString("type", "") ?: ""
        set(v) = sp.edit().putString("type", v).apply()
    var server: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v).apply()
    var user: String
        get() = sp.getString("user", "") ?: ""
        set(v) = sp.edit().putString("user", v).apply()
    var pass: String
        get() = sp.getString("pass", "") ?: ""
        set(v) = sp.edit().putString("pass", v).apply()
    var m3uUrl: String
        get() = sp.getString("m3u", "") ?: ""
        set(v) = sp.edit().putString("m3u", v).apply()
    var lastCategory: String
        get() = sp.getString(k("lastCategory"), "") ?: ""
        set(v) = sp.edit().putString(k("lastCategory"), v).apply()

    val isConfigured: Boolean
        get() = when (type) {
            TYPE_XTREAM -> server.isNotBlank() && user.isNotBlank()
            TYPE_M3U -> m3uUrl.isNotBlank()
            else -> false
        }

    fun favorites(): Set<String> = sp.getStringSet(k("favs"), emptySet()) ?: emptySet()

    fun isFavorite(c: Channel) = favorites().contains(c.key)

    var lastChannel: String
        get() = sp.getString(k("lastChannel"), "") ?: ""
        set(v) = sp.edit().putString(k("lastChannel"), v).apply()

    /** Position de reprise d'un film ou d'un épisode (0 si rien à reprendre). */
    fun resumePosition(url: String): Long = sp.getLong(k("pos:" + url.hashCode()), 0L)

    fun saveResumePosition(
        url: String, position: Long, duration: Long,
        title: String? = null, poster: String? = null, subtitle: String? = null,
        seriesId: String? = null, category: String? = null
    ) {
        val keep = position > 30_000 && (duration <= 0 || position < duration - 120_000)
        val e = sp.edit()
        if (keep) e.putLong(k("pos:" + url.hashCode()), position) else e.remove(k("pos:" + url.hashCode()))
        if (keep && duration > 0) e.putLong(k("dur:" + url.hashCode()), duration) else e.remove(k("dur:" + url.hashCode()))
        // Arrivé au générique de fin : l'épisode ou le film compte comme vu.
        if (duration > 0 && position >= duration - 120_000) {
            e.putStringSet(k("watched"), watchedSet() + url.hashCode().toString())
        }
        // Liste « Reprendre la lecture » de l'accueil.
        val list = resumeList().filter { it.url != url }.toMutableList()
        if (keep && title != null) list.add(0, ResumeEntry(url, title, poster, subtitle ?: "", position, duration, seriesId, category))
        val arr = JSONArray()
        list.take(20).forEach {
            arr.put(JSONObject().put("url", it.url).put("title", it.title).put("poster", it.poster ?: "")
                .put("subtitle", it.subtitle).put("pos", it.position).put("dur", it.duration)
                .put("seriesId", it.seriesId ?: "").put("category", it.category ?: ""))
        }
        e.putString(k("resumeList"), arr.toString())
        e.apply()
    }

    fun resumeList(): List<ResumeEntry> = runCatching {
        val arr = JSONArray(sp.getString(k("resumeList"), "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ResumeEntry(o.getString("url"), o.optString("title"), o.optString("poster").ifBlank { null },
                o.optString("subtitle"), o.optLong("pos"), o.optLong("dur"),
                o.optString("seriesId").ifBlank { null }, o.optString("category").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    /** Langue audio préférée (code ISO), choisie dans le lecteur. */
    var audioLanguage: String?
        get() = sp.getString(k("audioLang"), null)
        set(v) = sp.edit().putString(k("audioLang"), v).apply()

    /** Sous-titres préférés : code de langue, ou null pour les désactiver. */
    var subtitleLanguage: String?
        get() = sp.getString(k("subLang"), null)
        set(v) = sp.edit().putString(k("subLang"), v).apply()

    private fun watchedSet(): Set<String> = sp.getStringSet(k("watched"), emptySet()) ?: emptySet()

    fun isWatched(url: String) = watchedSet().contains(url.hashCode().toString())

    fun setWatched(url: String, watched: Boolean) {
        val k = url.hashCode().toString()
        val e = sp.edit().putStringSet(k("watched"), if (watched) watchedSet() + k else watchedSet() - k)
        if (watched) e.remove(k("pos:" + url.hashCode())).remove(k("dur:" + url.hashCode()))
        e.apply()
    }

    /** Durée connue d'un épisode entamé (0 si inconnue). */
    fun resumeDuration(url: String): Long = sp.getLong(k("dur:" + url.hashCode()), 0L)

    fun recents(): List<String> =
        (sp.getString(k("recents"), "") ?: "").split('\n').filter { it.isNotBlank() }

    fun addRecent(c: Channel) {
        val list = recents().toMutableList()
        list.remove(c.key)
        list.add(0, c.key)
        sp.edit().putString(k("recents"), list.take(30).joinToString("\n")).apply()
        lastChannel = c.key
    }

    /** Retourne true si la chaîne est maintenant en favori. */
    fun toggleFavorite(c: Channel): Boolean {
        val set = favorites().toMutableSet()
        val key = c.key
        val added = if (set.contains(key)) { set.remove(key); false } else { set.add(key); true }
        sp.edit().putStringSet(k("favs"), set).apply()
        return added
    }

    companion object {
        const val TYPE_XTREAM = "xtream"
        const val TYPE_M3U = "m3u"
    }
}

/** Liste chargée en mémoire, partagée entre les écrans. */
object ChannelRepo {
    var channels: List<Channel> = emptyList()
    var groups: List<String> = emptyList()
    var byKey: Map<String, Channel> = emptyMap()
    /** Fuseau horaire du serveur Xtream, utilisé pour les adresses de replay. */
    var serverTimeZone: String? = null
    var loaded = false

    fun invalidate() {
        loaded = false
        channels = emptyList()
        groups = emptyList()
        byKey = emptyMap()
        Vod.invalidate()
        Epg.clear()
    }

    /**
     * Charge la copie locale enregistrée au dernier lancement (quasi instantané).
     * Retourne false s'il n'y en a pas. À appeler hors du thread principal.
     */
    fun loadCached(prefs: Prefs): Boolean {
        val list = Cache.loadChannels(prefs) ?: return false
        if (prefs.type == Prefs.TYPE_M3U) {
            Cache.loadMovies(prefs)?.let { Vod.movies = it.first; Vod.movieCategories = it.second; Vod.moviesLoaded = true }
            Cache.loadSeries(prefs)?.let { Vod.series = it.first; Vod.seriesCategories = it.second; Vod.seriesLoaded = true }
        }
        apply(list)
        return true
    }

    private fun apply(list: List<Channel>) {
        channels = list
        groups = list.map { it.group }.distinct()
        byKey = list.associateBy { it.key }
        loaded = true
    }

    /** Téléchargement complet depuis le fournisseur. À appeler hors du thread principal. */
    fun load(prefs: Prefs) {
        val list = when (prefs.type) {
            Prefs.TYPE_XTREAM -> Xtream.load(prefs.server, prefs.user, prefs.pass)
            Prefs.TYPE_M3U -> {
                // Une liste M3U mélange souvent chaînes, films et séries.
                val all = M3u.load(prefs.m3uUrl)
                Vod.fromM3u(all)
                all.filter { !Vod.isVodUrl(it.url) }
            }
            else -> throw IOException("Aucune source configurée")
        }
        if (list.isEmpty() && !Vod.hasM3uContent()) throw IOException("La liste ne contient aucune chaîne")
        apply(list)
        Cache.saveChannels(prefs, list)
        if (prefs.type == Prefs.TYPE_M3U) {
            Cache.saveMovies(prefs, Vod.movies, Vod.movieCategories)
            Cache.saveSeries(prefs, Vod.series, Vod.seriesCategories)
        }
    }
}

object Http {
    fun open(url: String): HttpURLConnection {
        var current = url
        repeat(6) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Redirection invalide")
                current = URL(URL(current), loc).toString()
                conn.disconnect()
            } else if (code >= 400) {
                conn.disconnect()
                throw IOException("Le serveur a répondu $code")
            } else {
                return conn
            }
        }
        throw IOException("Trop de redirections")
    }

    /**
     * Lit un tableau JSON objet par objet, sans charger toute la réponse en mémoire
     * (les catalogues de films dépassent souvent 50 Mo).
     * Chaque objet est aplati : seules les valeurs simples sont gardées, en texte.
     */
    fun streamArray(url: String, onItem: (Map<String, String>) -> Unit) {
        val conn = open(url)
        try {
            JsonReader(InputStreamReader(conn.inputStream.buffered(64 * 1024), Charsets.UTF_8)).use { r ->
                r.isLenient = true
                when (r.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            if (r.peek() == JsonToken.BEGIN_OBJECT) onItem(readFlat(r)) else r.skipValue()
                        }
                        r.endArray()
                    }
                    // Certains serveurs renvoient un objet indexé { "0": {...}, "1": {...} }.
                    JsonToken.BEGIN_OBJECT -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            r.nextName()
                            if (r.peek() == JsonToken.BEGIN_OBJECT) onItem(readFlat(r)) else r.skipValue()
                        }
                        r.endObject()
                    }
                    else -> r.skipValue()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readFlat(r: JsonReader): Map<String, String> {
        val m = HashMap<String, String>(16)
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            when (r.peek()) {
                JsonToken.STRING, JsonToken.NUMBER -> m[name] = r.nextString()
                JsonToken.BOOLEAN -> m[name] = r.nextBoolean().toString()
                else -> r.skipValue()
            }
        }
        r.endObject()
        return m
    }

    fun getText(url: String): String {
        val conn = open(url)
        try {
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}

object M3u {
    private val attr = Regex("""([\w-]+)="([^"]*)"""")

    fun load(url: String): List<Channel> {
        val conn = Http.open(url.trim())
        try {
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { r ->
                return parse(r.lineSequence())
            }
        } finally {
            conn.disconnect()
        }
    }

    fun parse(lines: Sequence<String>): List<Channel> {
        val out = ArrayList<Channel>()
        var name: String? = null
        var logo: String? = null
        var group: String? = null
        var extGroup: String? = null
        var archive = false
        for (raw in lines) {
            val line = raw.trim().removePrefix("﻿")
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val comma = findTitleComma(line)
                    name = if (comma >= 0) line.substring(comma + 1).trim() else attrs["tvg-name"]
                    if (name.isNullOrBlank()) name = attrs["tvg-name"]
                    logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                    group = attrs["group-title"]?.takeIf { it.isNotBlank() }
                    archive = listOf("catchup", "catchup-days", "tvg-rec", "timeshift")
                        .any { k -> attrs[k]?.let { it.isNotBlank() && it != "0" } == true }
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    extGroup = line.substringAfter(":").trim()
                }
                line.startsWith("#") -> Unit
                else -> {
                    if (name != null) {
                        out.add(
                            Channel(
                                name = name!!.ifBlank { "Sans nom" },
                                url = line,
                                logo = logo,
                                group = group ?: extGroup ?: "Autres",
                                archive = archive
                            )
                        )
                    }
                    name = null; logo = null; group = null; extGroup = null; archive = false
                }
            }
        }
        return out
    }

    // La virgule qui sépare les attributs du titre est la première hors guillemets.
    private fun findTitleComma(line: String): Int {
        var inQuotes = false
        for (i in line.indices) {
            val ch = line[i]
            if (ch == '"') inQuotes = !inQuotes
            else if (ch == ',' && !inQuotes) return i
        }
        return -1
    }
}

object Xtream {
    fun normalizeServer(input: String): String {
        var s = input.trim().trimEnd('/')
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
        return s
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun load(serverIn: String, user: String, pass: String): List<Channel> {
        val server = normalizeServer(serverIn)
        val base = "$server/player_api.php?username=${enc(user)}&password=${enc(pass)}"

        val info = Http.getText(base).trim()
        if (info.startsWith("{")) {
            val ui = JSONObject(info).optJSONObject("user_info")
            if (ui != null && ui.optInt("auth", 1) == 0) throw IOException("Identifiants refusés par le serveur")
            if (ui != null && ui.optString("status").equals("Expired", true)) throw IOException("Abonnement expiré")
            JSONObject(info).optJSONObject("server_info")?.optString("timezone")
                ?.takeIf { it.isNotBlank() }?.let { ChannelRepo.serverTimeZone = it }
        }

        val categories = HashMap<String, String>()
        val catOrder = ArrayList<String>()
        runCatching {
            val arr = JSONArray(Http.getText("$base&action=get_live_categories"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("category_id")
                categories[id] = o.optString("category_name", "Autres")
                catOrder.add(id)
            }
        }

        val out = ArrayList<Channel>()
        Http.streamArray("$base&action=get_live_streams") { o ->
            val id = o["stream_id"].orEmpty()
            if (id.isNotBlank()) {
                out.add(
                    Channel(
                        name = o["name"] ?: "Sans nom",
                        url = "$server/live/${enc(user)}/${enc(pass)}/$id.ts",
                        logo = o["stream_icon"]?.takeIf { it.isNotBlank() && it != "null" },
                        group = categories[o["category_id"].orEmpty()] ?: "Autres",
                        archive = o["tv_archive"] == "1"
                    )
                )
            }
        }
        // Garder l'ordre des catégories défini par le fournisseur.
        if (catOrder.isNotEmpty()) {
            val rank = catOrder.mapIndexed { i, id -> (categories[id] ?: "") to i }.toMap()
            out.sortWith(compareBy { rank[it.group] ?: Int.MAX_VALUE })
        }
        return out
    }
}
