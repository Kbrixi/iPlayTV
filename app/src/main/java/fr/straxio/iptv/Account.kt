package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** « Mon abonnement » : état, date d'expiration et connexions simultanées (serveur Xtream). */
object Account {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun show(a: Activity, prefs: Prefs) {
        val c = Epg.credentials(prefs)
        if (c == null) {
            AlertDialog.Builder(a).setTitle("Mon abonnement")
                .setMessage("Ces informations ne sont disponibles qu'avec un abonnement Xtream Codes.")
                .setPositiveButton("OK", null).show()
            return
        }
        executor.execute {
            val text = runCatching {
                fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
                val o = JSONObject(Http.getText("${c.server}/player_api.php?username=${enc(c.user)}&password=${enc(c.pass)}"))
                val u = o.optJSONObject("user_info") ?: throw IllegalStateException("Réponse du serveur incomplète")
                val fmt = SimpleDateFormat("d MMMM yyyy", Locale.FRENCH)
                val exp = u.optString("exp_date").toLongOrNull()?.let { fmt.format(Date(it * 1000)) } ?: "illimitée"
                val created = u.optString("created_at").toLongOrNull()?.let { fmt.format(Date(it * 1000)) }
                val days = u.optString("exp_date").toLongOrNull()?.let { ((it * 1000 - System.currentTimeMillis()) / 86_400_000L) }
                buildString {
                    append("Compte : ${u.optString("username")}\n")
                    append("État : ${when (u.optString("status")) { "Active" -> "actif"; "Expired" -> "expiré"; "Banned" -> "suspendu"; "Disabled" -> "désactivé"; else -> u.optString("status") }}")
                    if (u.optString("is_trial") == "1") append(" (essai)")
                    append("\nExpiration : $exp")
                    if (days != null && days >= 0) append(" (dans $days jours)")
                    append("\nConnexions simultanées autorisées : ${u.optString("max_connections", "?")}")
                    append("\nConnexions en cours : ${u.optString("active_cons", "?")}")
                    if (created != null) append("\nCréé le : $created")
                    o.optJSONObject("server_info")?.optString("timezone")?.takeIf { it.isNotBlank() }?.let { append("\nFuseau du serveur : $it") }
                }
            }.getOrElse { "Impossible de récupérer les informations : ${it.message}" }
            main.post {
                if (a.isFinishing) return@post
                AlertDialog.Builder(a).setTitle("Mon abonnement").setMessage(text).setPositiveButton("OK", null).show()
            }
        }
    }
}
