package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Mise à jour intégrée : au lancement, on regarde la dernière version publiée sur GitHub.
 * Si elle est plus récente, on propose de la télécharger et de l'installer.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/Kbrixi/iPlayTV/releases/latest"
    private const val CHECK_EVERY = 3 * 60 * 60 * 1000L // au plus toutes les 3 heures
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pendingApk: File? = null

    private class Release(val code: Long, val name: String, val apkUrl: String, val notes: String, val size: Long = 0)

    private fun currentCode(a: Activity): Long {
        val info = a.packageManager.getPackageInfo(a.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    /** Vérification discrète (rien ne s'affiche s'il n'y a rien de neuf ou en cas d'erreur). */
    fun checkOnLaunch(a: Activity) {
        val sp = a.getSharedPreferences("iptv", Activity.MODE_PRIVATE)
        val last = sp.getLong("updateCheckedAt", 0)
        if (System.currentTimeMillis() - last < CHECK_EVERY) return
        sp.edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply()
        check(a, manual = false)
    }

    /** Vérification demandée par l'utilisateur (Paramètres). */
    fun checkNow(a: Activity) = check(a, manual = true)

    private fun check(a: Activity, manual: Boolean) {
        val current = currentCode(a)
        executor.execute {
            val r = runCatching { fetchLatest() }
            main.post {
                if (a.isFinishing) return@post
                val rel = r.getOrNull()
                when {
                    rel == null -> if (manual) Toast.makeText(a, "Impossible de vérifier les mises à jour", Toast.LENGTH_LONG).show()
                    rel.code > current -> propose(a, rel)
                    manual -> Toast.makeText(a, "iPlayTV est à jour (version 1.0.$current)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun fetchLatest(): Release? {
        val o = JSONObject(SafeNet.getText(LATEST))
        val tag = o.optString("tag_name")                       // « v1.0.18 »
        val code = tag.substringAfterLast('.').toLongOrNull() ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        // APK 32 bits si l'appareil sait les exécuter (cas de la Formuler), sinon 64 bits.
        val wanted = if (Build.SUPPORTED_32_BIT_ABIS.isNotEmpty()) "iPlayTV.apk" else "iPlayTV-arm64.apk"
        var url: String? = null
        var size = 0L
        for (i in 0 until assets.length()) {
            val as_ = assets.getJSONObject(i)
            if (as_.optString("name") == wanted) { url = as_.optString("browser_download_url"); size = as_.optLong("size"); break }
        }
        if (url == null) for (i in 0 until assets.length()) {
            val as_ = assets.getJSONObject(i)
            if (as_.optString("name").endsWith(".apk")) { url = as_.optString("browser_download_url"); size = as_.optLong("size"); break }
        }
        val notes = o.optString("body").lines()
            .filter { !it.startsWith("Co-Authored-By") && !it.startsWith("Claude-Session") }
            .joinToString("\n").trim().take(600)
        return Release(code, tag.removePrefix("v"), url ?: return null, notes, size)
    }

    private fun propose(a: Activity, r: Release) {
        AlertDialog.Builder(a)
            .setTitle("Nouvelle version d'iPlayTV : ${r.name}")
            .setMessage(if (r.notes.isNotBlank()) r.notes else "Une mise à jour est disponible.")
            .setPositiveButton("Mettre à jour") { _, _ -> download(a, r) }
            .setNegativeButton("Plus tard", null)
            .show()
    }

    private fun download(a: Activity, r: Release) {
        // Vues créées ici même (une vue déjà rattachée à un parent ne peut pas être réutilisée).
        val text = TextView(a).apply {
            text = "Téléchargement de la version ${r.name}…"
            textSize = 16f
            setPadding(0, 0, 0, 24)
        }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(text)
            addView(bar)
        }
        val dialog = AlertDialog.Builder(a).setView(box).setCancelable(false).show()

        executor.execute {
            val dir = File(a.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val file = File(dir, "iPlayTV-${r.name}.apk")
            // Jusqu'à 3 essais : un téléchargement coupé donne un fichier incomplet, que la box refuse
            // ensuite avec « Application non installée ».
            var result: Result<Unit> = Result.failure(IllegalStateException())
            for (attempt in 1..3) {
            if (attempt > 1) main.post { text.text = "Téléchargement interrompu, nouvel essai ($attempt/3)…"; bar.progress = 0 }
            result = runCatching {
                val resp = SafeNet.get(r.apkUrl)
                try {
                    val total = resp.body?.contentLength() ?: -1L
                    (resp.body ?: throw java.io.IOException("réponse vide")).byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPct = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != lastPct) { lastPct = pct; main.post { bar.progress = pct } }
                                }
                            }
                        }
                    }
                } finally {
                    resp.close()
                }
                val expected = if (r.size > 0) r.size else 0L
                if (expected > 0 && file.length() != expected)
                    throw java.io.IOException("fichier incomplet (${file.length()} / $expected octets)")
                // L'APK doit être lisible et plus récent que la version installée.
                val info = a.packageManager.getPackageArchiveInfo(file.path, 0)
                    ?: throw java.io.IOException("fichier illisible")
                if (info.packageName != a.packageName) throw java.io.IOException("mauvais fichier")
            }
            if (result.isSuccess) break
            }
            val freeMb = a.cacheDir.usableSpace / 1_048_576
            main.post {
                dialog.dismiss()
                if (a.isFinishing) return@post
                if (result.isFailure) {
                    AlertDialog.Builder(a)
                        .setTitle("Mise à jour impossible")
                        .setMessage("Le téléchargement a échoué : ${result.exceptionOrNull()?.message ?: "erreur réseau"}.\n\n" +
                            "Espace libre sur la box : $freeMb Mo.\n\nRéessaie plus tard, ou installe la version manuellement avec Downloader : tinyurl.com/2b2keoxk")
                        .setPositiveButton("OK", null).show()
                } else {
                    if (freeMb < 80) Toast.makeText(a, "Attention : il reste seulement $freeMb Mo sur la box, l'installation peut échouer", Toast.LENGTH_LONG).show()
                    install(a, file)
                }
            }
        }
    }

    private fun install(a: Activity, apk: File) {
        // Android 8+ : il faut autoriser iPlayTV à installer des applications (une seule fois).
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            pendingApk = apk
            AlertDialog.Builder(a)
                .setTitle("Une autorisation est nécessaire")
                .setMessage("Pour installer ses mises à jour, iPlayTV doit être autorisée à installer des applications. " +
                    "Active l'option sur l'écran suivant, puis reviens avec la touche Retour.")
                .setPositiveButton("Continuer") { _, _ ->
                    runCatching {
                        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.packageName)))
                    }.onFailure {
                        Toast.makeText(a, "Autorise iPlayTV dans Paramètres > Sécurité > Sources inconnues", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Annuler", null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(a, a.packageName + ".updates", apk)
        a.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** À appeler au retour sur l'accueil : reprend l'installation après l'autorisation. */
    fun resumePendingInstall(a: Activity) {
        val apk = pendingApk ?: return
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) return
        pendingApk = null
        if (apk.exists()) install(a, apk)
    }
}
