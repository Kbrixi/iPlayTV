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
     * - Mémoire tampon adaptée au direct : démarrage après 2 s, mais 5 s de réserve après une
     *   coupure (au lieu de 50 s visées par défaut, qui retardent la reprise sans aider en direct).
     * - Flux MPEG-TS : détection des images clés plus tolérante, pour démarrer plus vite.
     */
    fun livePlayer(ctx: Context, preview: Boolean = false): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(12_000)
            .setKeepPostFor302Redirects(true)
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs */ if (preview) 8_000 else 15_000,
                /* maxBufferMs */ if (preview) 15_000 else 40_000,
                /* bufferForPlaybackMs */ 2_000,
                /* bufferForPlaybackAfterRebufferMs */ 5_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        return ExoPlayer.Builder(ctx, renderers(ctx))
            .setTrackSelector(trackSelector(ctx))
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http, extractors))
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
