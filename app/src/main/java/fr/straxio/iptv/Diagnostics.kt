package fr.straxio.iptv

import java.net.HttpURLConnection
import java.net.URL

/**
 * Test de débit d'une chaîne : mesure à quelle vitesse le serveur envoie la vidéo par rapport
 * à la vitesse de lecture. Si le serveur envoie moins vite que nécessaire, aucune mémoire
 * tampon ne peut empêcher les coupures. À appeler hors du thread principal.
 */
object Diagnostics {
    val AGENTS = listOf(USER_AGENT, "VLC/3.0.20 LibVLC/3.0.20")
    val AGENT_NAMES = listOf("iPlayTV", "VLC")

    fun hlsUrl(url: String): String? = when {
        url.contains(".m3u8", true) -> url
        url.endsWith(".ts", true) -> url.dropLast(3) + ".m3u8"
        Regex("""/live/[^/]+/[^/]+/\d+$""").containsMatchIn(url) -> "$url.m3u8"
        else -> null
    }

    fun tsUrl(url: String): String = when {
        url.endsWith(".m3u8", true) -> url.dropLast(5) + ".ts"
        else -> url
    }

    private fun open(url: String, ua: String): HttpURLConnection {
        var current = url
        repeat(6) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 12_000
            c.setRequestProperty("User-Agent", ua)
            val code = c.responseCode
            if (code in 300..399) {
                current = URL(URL(current), c.getHeaderField("Location") ?: error("redirection")).toString()
                c.disconnect()
            } else {
                if (code !in 200..299) { c.disconnect(); error("réponse $code") }
                return c
            }
        }
        error("trop de redirections")
    }

    data class Result(val label: String, val mbps: Double?, val factor: Double?, val error: String?)

    /** Flux continu MPEG-TS : débit moyen reçu pendant [ms]. */
    fun testTs(url: String, ua: String, ms: Long = 6_000): Result = runCatching {
        val c = open(url, ua)
        try {
            val buf = ByteArray(64 * 1024)
            val input = c.inputStream
            val t0 = System.nanoTime()
            var total = 0L
            while ((System.nanoTime() - t0) / 1_000_000 < ms) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
            }
            val s = (System.nanoTime() - t0) / 1e9
            Result("MPEG-TS", total * 8 / s / 1e6, null, null)
        } finally { c.disconnect() }
    }.getOrElse { Result("MPEG-TS", null, null, it.message) }

    /** HLS : télécharge un segment et compare sa durée au temps de téléchargement. */
    fun testHls(url: String, ua: String): Result = runCatching {
        var playlistUrl = url
        var text = read(playlistUrl, ua)
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variant = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: error("liste vide")
            playlistUrl = URL(URL(playlistUrl), variant).toString()
            text = read(playlistUrl, ua)
        }
        val lines = text.lines().map { it.trim() }
        val segs = ArrayList<Pair<Double, String>>()
        for (i in lines.indices) if (lines[i].startsWith("#EXTINF:")) {
            val d = lines[i].removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: continue
            val u = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            segs += d to URL(URL(playlistUrl), u).toString()
        }
        if (segs.isEmpty()) error("aucun segment")
        val (dur, segUrl) = segs[maxOf(0, segs.size - 3)]
        val c = open(segUrl, ua)
        try {
            val t0 = System.nanoTime()
            var total = 0L
            val buf = ByteArray(64 * 1024)
            val input = c.inputStream
            while (true) { val n = input.read(buf); if (n < 0) break; total += n }
            val s = (System.nanoTime() - t0) / 1e9
            Result("HLS", total * 8 / s / 1e6, dur / s, null)
        } finally { c.disconnect() }
    }.getOrElse { Result("HLS", null, null, it.message) }

    private fun read(url: String, ua: String): String {
        val c = open(url, ua)
        try { return c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    /** Rapport lisible + format conseillé (0 = HLS, 1 = MPEG-TS), ou null si rien de concluant. */
    fun run(url: String): Pair<String, Int?> {
        val sb = StringBuilder()
        val hls = hlsUrl(url)
        var bestHls = 0.0
        val tsResults = ArrayList<Double>()
        for ((i, ua) in AGENTS.withIndex()) {
            val name = AGENT_NAMES[i]
            if (hls != null) {
                val r = testHls(hls, ua)
                sb.append("HLS (identité $name) : ")
                if (r.error != null) sb.append("indisponible (${r.error})\n")
                else {
                    bestHls = maxOf(bestHls, r.factor ?: 0.0)
                    sb.append(String.format("%.1f Mb/s, %.1f× plus vite que la lecture\n", r.mbps, r.factor))
                }
            }
            val t = testTs(tsUrl(url), ua)
            sb.append("MPEG-TS (identité $name) : ")
            if (t.error != null) sb.append("indisponible (${t.error})\n")
            else { tsResults += t.mbps ?: 0.0; sb.append(String.format("%.1f Mb/s reçus\n", t.mbps)) }
        }
        sb.append('\n')
        val advice: Int? = when {
            bestHls >= 1.5 -> { sb.append("✓ Le serveur envoie assez vite en HLS : ce format est conseillé, il permet une vraie réserve."); 0 }
            bestHls in 0.01..1.1 -> { sb.append("✗ Le serveur envoie la vidéo à peine plus vite (ou moins vite) que la lecture : les coupures viennent du fournisseur ou de la connexion, pas du lecteur."); null }
            tsResults.isNotEmpty() && hls == null -> { sb.append("Ce flux n'existe qu'en MPEG-TS."); 1 }
            else -> { sb.append("Résultat peu concluant : réessaie sur une autre chaîne."); null }
        }
        return sb.toString() to advice
    }
}
