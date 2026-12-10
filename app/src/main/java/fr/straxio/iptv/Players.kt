package fr.straxio.iptv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

@OptIn(UnstableApi::class)
object Players {
    /**
     * Le son est décodé par FFmpeg en priorité : certains épisodes ont une piste
     * Dolby ou DTS que le décodeur de la box ne sait pas lire (vidéo sans son).
     */
    fun renderers(ctx: Context): DefaultRenderersFactory = DefaultRenderersFactory(ctx)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        .setEnableDecoderFallback(true)

    /** Piste audio en français de préférence, sinon celle par défaut du fichier. */
    fun trackSelector(ctx: Context) = DefaultTrackSelector(ctx).apply {
        setParameters(buildUponParameters().setPreferredAudioLanguages("fr", "fra", "fre"))
    }
}
