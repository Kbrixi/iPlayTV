package fr.straxio.iptv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.common.Format
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.Locale

@OptIn(UnstableApi::class)
object Players {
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
