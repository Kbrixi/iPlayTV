package fr.straxio.iptv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.common.Format
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.Locale

@OptIn(UnstableApi::class)
object Players {
    /**
     * Lecteur pour les chaînes en direct.
     * - Mémoire tampon réglable (Options de la chaîne), « Grande » par défaut.
     * - Flux MPEG-TS : détection des images clés plus tolérante, pour démarrer plus vite.
     */
    val BUFFER_NAMES = listOf("Normale", "Grande", "Très grande")

    /**
     * Réglages de mémoire tampon : (attente au démarrage, attente après une coupure, réserve visée).
     * Un direct arrive au rythme réel : la seule réserve possible est celle qu'on laisse se former
     * en attendant un peu avant de lancer l'image. Attendre plus longtemps = moins de coupures.
     */
    private val BUFFERS = listOf(
        Triple(2_500, 5_000, 30_000),
        Triple(6_000, 10_000, 60_000),
        Triple(12_000, 20_000, 120_000)
    )

    /** Durée au-delà de laquelle une mise en mémoire tampon est considérée comme un blocage. */
    fun stallMs(ctx: Context): Long = BUFFERS[Prefs(ctx).liveBuffer].second + 12_000L

    fun livePlayer(ctx: Context, preview: Boolean = false): ExoPlayer {
        val (start, rebuffer, target) = if (preview) Triple(2_000, 5_000, 15_000) else BUFFERS[Prefs(ctx).liveBuffer]
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Diagnostics.AGENTS[Prefs(ctx).userAgentIndex])
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(12_000)
            .setKeepPostFor302Redirects(true)
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs */ target,
                /* maxBufferMs */ target,
                /* bufferForPlaybackMs */ start,
                /* bufferForPlaybackAfterRebufferMs */ rebuffer
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        // En direct, attendre ne sert à rien : une erreur HTTP (504, 403…) fait basculer tout de suite
        // sur l'autre format au lieu de réessayer pendant 15 s sur un flux que le serveur refuse.
        val errors = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(1) {
            override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val e = info.exception
                if (e is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return androidx.media3.common.C.TIME_UNSET
                return if (info.errorCount <= 1) 800L else androidx.media3.common.C.TIME_UNSET
            }
        }
        return ExoPlayer.Builder(ctx, renderers(ctx))
            .setTrackSelector(trackSelector(ctx))
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http, extractors).setLoadErrorHandlingPolicy(errors))
            .build()
    }

    /**
     * Le son est décodé par FFmpeg en priorité : certains épisodes ont une piste
     * Dolby ou DTS que le décodeur de la box ne sait pas lire (vidéo sans son).
     */
    fun renderers(ctx: Context): DefaultRenderersFactory = DefaultRenderersFactory(ctx)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        .setEnableDecoderFallback(true)

    /** Langue audio choisie par l'utilisateur, sinon le français, sinon la piste par défaut. */
    fun trackSelector(ctx: Context) = DefaultTrackSelector(ctx).apply {
        val chosen = Prefs(ctx).audioLanguage
        val langs = (listOfNotNull(chosen) + listOf("fr", "fra", "fre")).distinct().toTypedArray()
        val sub = Prefs(ctx).subtitleLanguage
        setParameters(
            buildUponParameters().setPreferredAudioLanguages(*langs)
                .setPreferredTextLanguage(sub)
        )
    }

    fun languageName(code: String?): String? {
        if (code.isNullOrBlank() || code == "und") return null
        val name = Locale(code).getDisplayLanguage(Locale.FRENCH)
        return if (name.isNotBlank() && !name.equals(code, true)) name.replaceFirstChar { it.uppercase() } else code.uppercase()
    }

    fun trackLabel(f: Format, n: Int): String {
        val mime = f.sampleMimeType ?: ""
        val codec = when {
            mime.contains("eac3") -> "Dolby Digital Plus"
            mime.contains("ac3") -> "Dolby Digital"
            mime.contains("dts") -> "DTS"
            mime.contains("truehd") -> "Dolby TrueHD"
            mime.contains("mp4a") -> "AAC"
            mime.contains("mpeg") -> "MPEG"
            else -> null
        }
        val ch = when (f.channelCount) {
            Format.NO_VALUE, 0 -> null
            1 -> "mono"; 2 -> "stéréo"; 6 -> "5.1"; 8 -> "7.1"
            else -> "${f.channelCount} canaux"
        }
        return listOfNotNull(f.label ?: languageName(f.language) ?: "Piste $n", codec, ch).joinToString(" · ")
    }
}
