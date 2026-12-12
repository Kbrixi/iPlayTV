package fr.straxio.iptv

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Un programme du guide TV. Heures en millisecondes. */
data class Program(val title: String, val description: String?, val start: Long, val end: Long) {
    fun progress(now: Long = System.currentTimeMillis()): Int =
        if (end <= start) 0 else (((now - start) * 100) / (end - start)).toInt().coerceIn(0, 100)

    fun hours(): String {
        val f = SimpleDateFormat("HH:mm", Locale.FRENCH)
        return f.format(Date(start)) + " – " + f.format(Date(end))
    }

    fun startHour(): String = SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(start))
}

/**
 * Programme en cours et suivant de chaque chaîne, demandés au serveur Xtream
 * (get_short_epg), y compris pour une liste M3U fournie par un serveur Xtream.
 */
object Epg {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<Program>>>()
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Programmes encore à venir ou en cours, si on les connaît déjà. */
    fun cached(ch: Channel): List<Program>? {
        val (at, list) = cache[ch.url] ?: return null
        val now = System.currentTimeMillis()
        val upcoming = list.filter { it.end > now }
        if (now - at > 15 * 60_000 || (list.isNotEmpty() && upcoming.isEmpty())) return null
        return upcoming
    }

    fun nowPlaying(ch: Channel): Program? =
        cached(ch)?.firstOrNull { it.start <= System.currentTimeMillis() }

    /** Demande le guide de la chaîne ; [onReady] est appelé sur le fil principal. */
    fun request(prefs: Prefs, ch: Channel, onReady: (List<Program>) -> Unit) {
        cached(ch)?.let { onReady(it); return }
        if (!inflight.add(ch.url)) return
        val creds = credentials(prefs)
        val id = streamId(ch.url)
        if (creds == null || id == null) {
            cache[ch.url] = System.currentTimeMillis() to emptyList()
            inflight.remove(ch.url)
            return
        }
        pool.execute {
            val list = runCatching { fetch(creds, id) }.getOrDefault(emptyList())
            cache[ch.url] = System.currentTimeMillis() to list
            inflight.remove(ch.url)
            val now = System.currentTimeMillis()
            main.post { onReady(list.filter { it.end > now }) }
        }
    }

    fun clear() = cache.clear()

    data class Creds(val server: String, val user: String, val pass: String)

    fun credentials(prefs: Prefs): Creds? = when (prefs.type) {
        Prefs.TYPE_XTREAM -> Creds(Xtream.normalizeServer(prefs.server), prefs.user, prefs.pass)
        Prefs.TYPE_M3U -> runCatching {
            // Liste M3U d'un serveur Xtream : http://serveur:port/get.php?username=…&password=…
            val u = Uri.parse(prefs.m3uUrl.trim())
            val user = u.getQueryParameter("username")
            val pass = u.getQueryParameter("password")
            if (user.isNullOrBlank() || pass == null) null
            else Creds(u.scheme + "://" + u.encodedAuthority, user, pass)
        }.getOrNull()
        else -> null
    }

    /** L'identifiant de flux est le dernier segment de l'adresse : …/live/user/pass/12345.ts */
    /**
     * Adresses de replay d'un programme (format Xtream « timeshift »), la seconde en secours.
     * Null si la chaîne ne propose pas le replay.
     */
    fun catchupUrls(prefs: Prefs, ch: Channel, p: Program): List<String>? {
        if (!ch.archive) return null
        val c = credentials(prefs) ?: return null
        val id = streamId(ch.url) ?: return null
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US)
        ChannelRepo.serverTimeZone?.let { fmt.timeZone = java.util.TimeZone.getTimeZone(it) }
        val start = fmt.format(Date(p.start))
        val minutes = ((p.end - p.start) / 60_000 + 5).coerceAtLeast(10)
        val u = enc(c.user)
        val pw = enc(c.pass)
        return listOf(
            "${c.server}/timeshift/$u/$pw/$minutes/$start/$id.ts",
            "${c.server}/streaming/timeshift.php?username=$u&password=$pw&stream=$id&start=$start&duration=$minutes"
        )
    }

    private fun streamId(url: String): String? =
        url.substringBefore('?').substringAfterLast('/').substringBefore('.').takeIf { it.isNotBlank() && it.all(Char::isDigit) }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun fetch(c: Creds, id: String): List<Program> {
        val url = "${c.server}/player_api.php?username=${enc(c.user)}&password=${enc(c.pass)}" +
            "&action=get_short_epg&stream_id=$id&limit=10"
        val arr = JSONObject(Http.getText(url)).optJSONArray("epg_listings") ?: return emptyList()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val out = ArrayList<Program>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val start = o.optString("start_timestamp").toLongOrNull()?.times(1000)
                ?: runCatching { fmt.parse(o.optString("start"))?.time }.getOrNull() ?: continue
            val end = o.optString("stop_timestamp").toLongOrNull()?.times(1000)
                ?: runCatching { fmt.parse(o.optString("end"))?.time }.getOrNull() ?: continue
            val title = decode(o.optString("title"))
            if (title.isBlank()) continue
            out.add(Program(title, decode(o.optString("description")).ifBlank { null }, start, end))
        }
        return out.sortedBy { it.start }
    }

    /** Les titres Xtream sont encodés en base64 ; on garde le texte brut si ce n'est pas le cas. */
    private fun decode(s: String): String {
        if (s.isBlank() || s == "null") return ""
        return runCatching {
            val d = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
            if (d.any { it == '�' || (it.isISOControl() && it != '\n') }) s else d
        }.getOrDefault(s).trim()
    }
}
