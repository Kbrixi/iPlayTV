package fr.straxio.iptv

import android.view.View
import android.widget.ImageView
import coil.load
import coil.size.Scale

/**
 * Fond dynamique façon Wavvy : l'affiche du contenu sélectionné, très floue et assombrie,
 * derrière l'écran. L'image est chargée en toute petite taille puis agrandie, ce qui la floute
 * sans calcul (compatible avec toutes les versions d'Android).
 */
object Backdrop {
    fun show(view: ImageView, url: String?) {
        if (url == null) return
        if (view.tag == url) return
        view.tag = url
        view.load(url) {
            size(48, 27)
            scale(Scale.FILL)
            crossfade(600)
            allowHardware(false)
            listener(onSuccess = { _, _ -> view.animate().alpha(0.55f).setDuration(500).start() })
        }
    }

    fun hide(view: ImageView) {
        view.tag = null
        view.animate().alpha(0f).setDuration(300).start()
    }

    /** Léger agrandissement des affiches et cartes au focus. */
    fun focusZoom(v: View, onFocus: (() -> Unit)? = null) {
        v.setOnFocusChangeListener { _, has ->
            v.animate().scaleX(if (has) 1.06f else 1f).scaleY(if (has) 1.06f else 1f).setDuration(150).start()
            v.translationZ = if (has) 8f else 0f
            if (has) onFocus?.invoke()
        }
    }
}
