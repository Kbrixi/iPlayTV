package fr.straxio.iptv

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * Bande-annonce YouTube jouée sans le son en fond de fiche, comme sur Wavvy.
 * Elle apparaît en fondu après quelques secondes, ne prend jamais le focus de la télécommande,
 * et s'arrête dès qu'on quitte la fiche. Désactivable dans les Réglages.
 */
class TrailerBackground(private val container: FrameLayout, private val onStatus: (String) -> Unit = {}) {
    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private var videoId: String? = null

    companion object {
        /** « https://www.youtube.com/watch?v=abc », « youtu.be/abc » ou « abc » → « abc ». */
        fun idOf(t: String?): String? {
            val s = t?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            Regex("""(?:v=|youtu\.be/|embed/|shorts/)([A-Za-z0-9_-]{11})""").find(s)?.let { return it.groupValues[1] }
            return s.takeIf { Regex("""^[A-Za-z0-9_-]{11}$""").matches(it) }
        }

        fun enabled(): Boolean = App.instance.getSharedPreferences("iptv", 0).getBoolean("trailerBg", true)
        fun setEnabled(v: Boolean) = App.instance.getSharedPreferences("iptv", 0).edit().putBoolean("trailerBg", v).apply()
    }

    /** Lance la bande-annonce [trailer] après [delayMs]. */
    fun play(trailer: String?, delayMs: Long = 2500) {
        if (!enabled()) return
        val id = idOf(trailer) ?: return
        videoId = id
        main.postDelayed({ start(id) }, delayMs)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(id: String) {
        if (web != null || videoId != id) return
        val w = runCatching { WebView(container.context) }.getOrNull() ?: return // pas de WebView sur la box
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        (w as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        w.setBackgroundColor(Color.TRANSPARENT)
        w.alpha = 0f
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false
        w.settings.javaScriptEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.settings.domStorageEnabled = true
        w.webChromeClient = WebChromeClient()
        w.webViewClient = object : WebViewClient() {
            // Si le moteur web de la box s'arrête (mémoire), on abandonne la bande-annonce au lieu
            // de laisser Android fermer toute l'appli.
            @android.annotation.TargetApi(26)
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                main.post { web = null; runCatching { container.removeView(view) }; runCatching { view?.destroy() } }
                return true
            }
        }
        // Lecteur agrandi et centré pour remplir l'écran sans bandes noires ; les signaux du lecteur
        // (lecture, erreur) servent à ne montrer la vidéo qu'une fois qu'elle tourne vraiment.
        val html = """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;overflow:hidden;background:transparent}
#p{position:absolute;top:50%;left:50%;width:177.78vh;height:100vh;min-width:100vw;min-height:56.25vw;transform:translate(-50%,-50%);pointer-events:none}</style></head>
<body><div id="p"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
function onYouTubeIframeAPIReady(){new YT.Player('p',{videoId:'$id',playerVars:{autoplay:1,mute:1,controls:0,loop:1,playlist:'$id',modestbranding:1,rel:0,iv_load_policy:3,playsinline:1,disablekb:1,fs:0,origin:'https://straxio.fr'},
events:{onReady:function(e){document.title='ready';e.target.mute();try{e.target.setPlaybackQuality('medium');}catch(x){}e.target.playVideo();},onStateChange:function(e){if(e.data==1){document.title='playing';}},onError:function(e){document.title='error:'+e.data;}}});}
setTimeout(function(){if(document.title!='playing')document.title='timeout:'+document.title;},15000);
</script></body></html>"""
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                val t = title ?: return
                when {
                    t == "playing" -> w.animate().alpha(1f).setDuration(1200).start()
                    t.startsWith("error:") -> { onStatus(explain(t.removePrefix("error:"))); stop() }
                    t.startsWith("timeout:") -> {
                        onStatus(if (t.endsWith("ready")) "YouTube refuse la lecture automatique sur cette box"
                            else "le lecteur YouTube ne se charge pas (WebView ${webViewVersion()})")
                        stop()
                    }
                }
            }
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                m?.let { PlayerLog.add("🎬 ${it.messageLevel()} ${it.message().take(80)}") }
                return true
            }
        }
        container.addView(w, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        container.visibility = View.VISIBLE
        web = w
        w.loadDataWithBaseURL("https://straxio.fr/", html, "text/html", "utf-8", null)
    }

    private fun explain(code: String) = when (code) {
        "2" -> "identifiant de vidéo invalide"
        "5" -> "vidéo illisible dans le lecteur intégré"
        "100" -> "vidéo supprimée ou privée"
        "101", "150", "152", "153" -> "YouTube interdit la lecture de cette vidéo hors de son site (code $code)"
        else -> "erreur YouTube $code"
    }

    private fun webViewVersion(): String = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage()?.versionName ?: "?" else "?"
    }.getOrDefault("?")

    fun pause() { web?.onPause() }
    fun resume() { web?.onResume() }

    fun stop() {
        videoId = null
        main.removeCallbacksAndMessages(null)
        web?.let { w ->
            runCatching { container.removeView(w); w.loadUrl("about:blank"); w.destroy() }
        }
        web = null
    }
}
