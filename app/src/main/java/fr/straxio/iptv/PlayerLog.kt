package fr.straxio.iptv

import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal de lecture des chaînes : coupures, débit réel, décodeurs, erreurs.
 * Affiché dans Options de la chaîne pour comprendre d'où viennent les mises en mémoire tampon.
 */
@OptIn(UnstableApi::class)
object PlayerLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.FRENCH)
    var videoDecoder = "?"; var audioDecoder = "?"
    var videoFormat = "?"; var audioFormat = "?"
    var url = ""
    private var bufferingSince = 0L
    private var bytes = 0L
    private var bytesSince = 0L
    var bandwidth = 0L
    var dropped = 0
    var underruns = 0

    @Synchronized fun add(s: String) {
        lines.addLast(fmt.format(Date()) + "  " + s)
        while (lines.size > 40) lines.removeFirst()
    }

    fun reset(newUrl: String) {
        url = newUrl; dropped = 0; underruns = 0; bytes = 0; bytesSince = System.currentTimeMillis()
        add("▶ " + newUrl.substringAfterLast('/').take(40) + if (newUrl.contains(".m3u8")) " (HLS)" else " (MPEG-TS)")
    }

    private fun Format.describe(): String = listOfNotNull(
        sampleMimeType?.substringAfter('/'),
        if (width > 0) "${width}x$height" else null,
        if (frameRate > 0) String.format("%.0f i/s", frameRate) else null,
        if (channelCount > 0) "$channelCount can." else null,
        if (bitrate > 0) "${bitrate / 1000} kb/s" else null
    ).joinToString(" ")

    fun attach(p: ExoPlayer) {
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onPlaybackStateChanged(e: AnalyticsListener.EventTime, state: Int) {
                val reserve = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0) / 100 / 10.0
                when (state) {
                    Player.STATE_BUFFERING -> { bufferingSince = System.currentTimeMillis(); add("⏳ mise en mémoire tampon (réserve $reserve s, débit ${rate()})") }
                    Player.STATE_READY -> if (bufferingSince > 0) {
                        add("✓ lecture après ${(System.currentTimeMillis() - bufferingSince) / 100 / 10.0} s (réserve $reserve s)")
                        bufferingSince = 0
                    }
                    Player.STATE_ENDED -> add("■ fin du flux envoyée par le serveur")
                }
            }
            override fun onLoadCompleted(e: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData) {
                bytes += l.bytesLoaded
            }
            override fun onLoadError(e: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData, err: java.io.IOException, cancelled: Boolean) {
                add("⚠ chargement : ${err.javaClass.simpleName} ${err.message?.take(60) ?: ""}")
            }
            override fun onBandwidthEstimate(e: AnalyticsListener.EventTime, ms: Int, b: Long, est: Long) { bandwidth = est }
            override fun onPlayerError(e: AnalyticsListener.EventTime, error: PlaybackException) {
                add("✗ erreur ${error.errorCodeName} ${error.cause?.message?.take(60) ?: ""}")
            }
            override fun onDroppedVideoFrames(e: AnalyticsListener.EventTime, count: Int, elapsed: Long) {
                dropped += count
                if (count >= 10) add("🎞 $count images perdues (décodage trop lent)")
            }
            override fun onAudioUnderrun(e: AnalyticsListener.EventTime, size: Int, ms: Long, since: Long) {
                underruns++
                if (underruns <= 5 || underruns % 20 == 0) add("🔈 son en manque de données ($underruns)")
            }
            override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, a: Long, b: Long) { videoDecoder = name }
            override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, a: Long, b: Long) { audioDecoder = name }
            override fun onVideoInputFormatChanged(e: AnalyticsListener.EventTime, f: Format, ev: androidx.media3.exoplayer.DecoderReuseEvaluation?) { videoFormat = f.describe() }
            override fun onAudioInputFormatChanged(e: AnalyticsListener.EventTime, f: Format, ev: androidx.media3.exoplayer.DecoderReuseEvaluation?) { audioFormat = f.describe() }
        })
    }

    /** Débit moyen reçu depuis le début de la chaîne. */
    private fun rate(): String {
        val s = (System.currentTimeMillis() - bytesSince) / 1000.0
        if (bytes == 0L && bandwidth > 0) return String.format("≈%.1f Mb/s", bandwidth / 1e6)
        return if (s < 1 || bytes == 0L) "?" else String.format("%.1f Mb/s", bytes * 8 / s / 1e6)
    }

    @Synchronized fun report(p: Prefs, version: String): String = buildString {
        append("iPlayTV $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n")
        append("Format ${if (url.contains(".m3u8")) "HLS" else "MPEG-TS"} · tampon ${Players.BUFFER_NAMES[p.liveBuffer]} · identité ${Diagnostics.AGENT_NAMES[p.userAgentIndex]}\n")
        append("Vidéo : $videoFormat · $videoDecoder\n")
        append("Son : $audioFormat · $audioDecoder\n")
        append("Débit reçu ${rate()} · estimé ${if (bandwidth > 0) String.format("%.1f Mb/s", bandwidth / 1e6) else "?"} · images perdues $dropped · manques son $underruns\n\n")
        lines.toList().takeLast(22).forEach { append(it).append('\n') }
    }
}
