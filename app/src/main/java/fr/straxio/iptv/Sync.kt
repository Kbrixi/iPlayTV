package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Synchronisation entre appareils via le compte GitHub de l'utilisateur.
 *
 * - Connexion « device flow » : la box affiche un code à saisir sur github.com/login/device
 *   depuis un téléphone (aucun mot de passe à taper avec la télécommande).
 * - Les données personnelles (profils, favoris, Ma liste, épisodes vus, reprises, réglages des
 *   catégories) sont rangées dans un gist SECRET du compte. Les identifiants de l'abonnement IPTV
 *   ne sont jamais envoyés.
 * - Récupération au retour sur l'accueil, envoi quand l'application passe en arrière-plan.
 */
object Sync {
    /** Identifiant public de l'application OAuth GitHub « iPlayTV » (device flow activé). */
    const val CLIENT_ID = "Ov23liYy4tv33GMwjB2d"

    private const val GIST_DESC = "iPlayTV - synchronisation (ne pas supprimer)"
    private const val FILE = "iplaytv-sync.json"

    private val SYNCED = setOf(
        "favs", "lastChannel", "lastCategory", "audioLang", "subLang", "watched", "resumeList",
        "recents", "myList", "profiles", "mainProfileName", "parentalPin"
    )
    private val SET_KEYS = setOf("favs", "watched")

    fun isSynced(key: String) =
        key in SYNCED || key.startsWith("p:") || key.startsWith("pos:") || key.startsWith("dur:") || key.startsWith("cat:")

    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val json = "application/json; charset=utf-8".toMediaType()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun sp() = App.instance.getSharedPreferences("iptv", Context.MODE_PRIVATE)
    private fun meta() = App.instance.getSharedPreferences("sync", Context.MODE_PRIVATE)

    val available get() = CLIENT_ID.isNotEmpty()
    val connected get() = meta().getString("token", null) != null
    val login get() = meta().getString("login", null)

    @Volatile private var applying = false

    // ---------- Suivi des modifications locales ----------

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || applying || !connected || !isSynced(key)) return@OnSharedPreferenceChangeListener
        val m = meta()
        val dirty = (m.getStringSet("dirty", emptySet()) ?: emptySet()) + key
        m.edit().putStringSet("dirty", dirty).apply()
    }

    private var started = 0

    /** À appeler dans App.onCreate. */
    fun init(app: App) {
        sp().registerOnSharedPreferenceChangeListener(listener)
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) {
                started--
                if (started <= 0) push()           // l'appli passe en arrière-plan
            }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    // ---------- API GitHub ----------

    private fun call(method: String, url: String, body: JSONObject? = null, auth: Boolean = true): JSONObject {
        val b = Request.Builder().url(url)
            .header("Accept", if (url.startsWith("https://github.com")) "application/json" else "application/vnd.github+json")
            .header("User-Agent", "iPlayTV")
        if (auth) meta().getString("token", null)?.let { b.header("Authorization", "Bearer $it") }
        val rb = body?.toString()?.toRequestBody(json)
        b.method(method, rb ?: if (method == "GET") null else "{}".toRequestBody(json))
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string() ?: ""
            if (r.code == 401) {
                meta().edit().remove("token").apply()
                throw IllegalStateException("connexion GitHub expirée, reconnecte-toi")
            }
            if (!r.isSuccessful) throw IllegalStateException("GitHub a répondu ${r.code}")
            return if (text.trimStart().startsWith("[")) JSONObject().put("list", JSONArray(text)) else JSONObject(text)
        }
    }

    private fun findGist(): String? {
        meta().getString("gist", null)?.let { return it }
        for (page in 1..5) {
            val list = call("GET", "https://api.github.com/gists?per_page=100&page=$page").getJSONArray("list")
            for (i in 0 until list.length()) {
                val g = list.getJSONObject(i)
                if (g.optJSONObject("files")?.has(FILE) == true) {
                    meta().edit().putString("gist", g.getString("id")).apply()
                    return g.getString("id")
                }
            }
            if (list.length() < 100) break
        }
        return null
    }

    private fun readRemote(): JSONObject? {
        val id = findGist() ?: return null
        val g = try { call("GET", "https://api.github.com/gists/$id") } catch (e: Exception) {
            meta().edit().remove("gist").apply(); throw e
        }
        val f = g.getJSONObject("files").optJSONObject(FILE) ?: return null
        val content = if (f.optBoolean("truncated")) {
            http.newCall(Request.Builder().url(f.getString("raw_url")).build()).execute().use { it.body?.string() ?: "" }
        } else f.optString("content")
        return runCatching { JSONObject(content) }.getOrNull()
    }

    private fun writeRemote(data: JSONObject) {
        val files = JSONObject().put(FILE, JSONObject().put("content", data.toString()))
        val id = findGist()
        if (id == null) {
            val g = call("POST", "https://api.github.com/gists",
                JSONObject().put("description", GIST_DESC).put("public", false).put("files", files))
            meta().edit().putString("gist", g.getString("id")).apply()
        } else {
            call("PATCH", "https://api.github.com/gists/$id", JSONObject().put("files", files))
        }
    }

    // ---------- Sérialisation des préférences ----------

    private fun snapshot(): JSONObject {
        val data = JSONObject()
        for ((k, v) in sp().all) {
            if (!isSynced(k) || v == null) continue
            data.put(k, when (v) {
                is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                else -> JSONObject().put("t", "s").put("v", v.toString())
            })
        }
        return JSONObject().put("version", 1).put("updated", System.currentTimeMillis()).put("data", data)
    }

    /**
     * Applique les données distantes. Les clés modifiées localement depuis le dernier envoi sont
     * gardées ; au premier couplage, les favoris et épisodes vus des deux côtés sont réunis.
     */
    private fun apply(remote: JSONObject, firstLink: Boolean) {
        val data = remote.optJSONObject("data") ?: return
        val dirty = meta().getStringSet("dirty", emptySet()) ?: emptySet()
        val local = sp().all
        val e = sp().edit()
        for (k in data.keys()) {
            if (!isSynced(k)) continue
            if (!firstLink && k in dirty) continue
            val o = data.getJSONObject(k)
            when (o.optString("t")) {
                "set" -> {
                    val arr = o.getJSONArray("v")
                    val set = HashSet<String>()
                    for (i in 0 until arr.length()) set.add(arr.getString(i))
                    if (firstLink && k in SET_KEYS) (local[k] as? Set<*>)?.forEach { set.add(it.toString()) }
                    e.putStringSet(k, set)
                }
                "b" -> e.putBoolean(k, o.getBoolean("v"))
                "i" -> e.putInt(k, o.getInt("v"))
                "l" -> e.putLong(k, o.getLong("v"))
                "f" -> e.putFloat(k, o.getDouble("v").toFloat())
                else -> {
                    var v = o.getString("v")
                    if (firstLink && k.endsWith("myList")) {
                        val mine = (local[k] as? String).orEmpty().split('\n')
                        v = (v.split('\n') + mine).filter { it.isNotBlank() }.distinct().joinToString("\n")
                    }
                    e.putString(k, v)
                }
            }
        }
        applying = true
        try { e.commit() } finally { applying = false }
    }

    // ---------- Opérations ----------

    /** Récupère les données du compte (au plus une fois par minute sauf [force]). */
    fun pull(force: Boolean = false, done: (changed: Boolean) -> Unit = {}) {
        if (!connected) return
        val m = meta()
        if (!force && System.currentTimeMillis() - m.getLong("pulledAt", 0) < 60_000) return
        m.edit().putLong("pulledAt", System.currentTimeMillis()).apply()
        executor.execute {
            val changed = runCatching {
                val remote = readRemote() ?: return@runCatching false
                val updated = remote.optLong("updated")
                if (updated <= m.getLong("appliedAt", 0)) return@runCatching false
                apply(remote, firstLink = false)
                m.edit().putLong("appliedAt", updated).apply()
                true
            }.getOrDefault(false)
            if (changed && !m.getStringSet("dirty", emptySet()).isNullOrEmpty()) pushNow()
            main.post { done(changed) }
        }
    }

    /** Envoie les modifications locales, s'il y en a. */
    fun push() {
        if (!connected || meta().getStringSet("dirty", emptySet()).isNullOrEmpty()) return
        executor.execute { runCatching { pushNow() } }
    }

    private fun pushNow() {
        val snap = snapshot()
        writeRemote(snap)
        meta().edit().putLong("appliedAt", snap.getLong("updated")).putStringSet("dirty", emptySet()).apply()
    }

    private fun firstSync() {
        val remote = readRemote()
        if (remote != null) apply(remote, firstLink = true)
        pushNow()
    }

    // ---------- Écrans ----------

    /** Bouton Réglages > Synchronisation. */
    fun showSettings(a: Activity, onChanged: () -> Unit = {}) {
        if (!available) {
            AlertDialog.Builder(a).setTitle("Synchronisation")
                .setMessage("La synchronisation n'est pas encore activée dans cette version.")
                .setPositiveButton("OK", null).show()
            return
        }
        if (!connected) { connect(a, onChanged); return }
        AlertDialog.Builder(a)
            .setTitle("Synchronisation")
            .setMessage("Connecté au compte GitHub ${login ?: ""}.\n\nProfils, favoris, Ma liste, épisodes vus, reprises de lecture et réglages des catégories sont partagés entre tes appareils. Les identifiants de ton abonnement IPTV restent sur chaque appareil.")
            .setPositiveButton("Synchroniser maintenant") { _, _ ->
                executor.execute {
                    val r = runCatching { pushNow() }
                    main.post {
                        Toast.makeText(a, r.exceptionOrNull()?.let { "Échec : ${it.message}" } ?: "Synchronisé", Toast.LENGTH_SHORT).show()
                    }
                }
                pull(force = true) { if (it) onChanged() }
            }
            .setNeutralButton("Déconnecter") { _, _ ->
                meta().edit().clear().apply()
                Toast.makeText(a, "Synchronisation désactivée sur cet appareil", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun connect(a: Activity, onChanged: () -> Unit) {
        executor.execute {
            val r = runCatching {
                call("POST", "https://github.com/login/device/code",
                    JSONObject().put("client_id", CLIENT_ID).put("scope", "gist"), auth = false)
            }
            main.post {
                val o = r.getOrNull()
                if (o == null || !o.has("device_code")) {
                    Toast.makeText(a, "Impossible de joindre GitHub", Toast.LENGTH_LONG).show(); return@post
                }
                showCode(a, o, onChanged)
            }
        }
    }

    private fun showCode(a: Activity, o: JSONObject, onChanged: () -> Unit) {
        val code = o.getString("user_code")
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 30, 60, 10)
            addView(TextView(a).apply {
                text = "Sur ton téléphone, ouvre :\ngithub.com/login/device\n\npuis saisis ce code :"
                textSize = 17f
            })
            addView(TextView(a).apply {
                text = code
                textSize = 40f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 24)
            })
            addView(TextView(a).apply { text = "En attente de validation…"; textSize = 14f })
        }
        var cancelled = false
        val dialog = AlertDialog.Builder(a).setTitle("Connexion à GitHub").setView(box)
            .setNegativeButton("Annuler") { _, _ -> cancelled = true }
            .setOnCancelListener { cancelled = true }
            .show()
        val interval = o.optLong("interval", 5).coerceAtLeast(5) * 1000
        val deadline = System.currentTimeMillis() + o.optLong("expires_in", 900) * 1000
        executor.execute {
            var wait = interval
            var result: String? = null
            while (!cancelled && System.currentTimeMillis() < deadline) {
                Thread.sleep(wait)
                val t = runCatching {
                    call("POST", "https://github.com/login/oauth/access_token", JSONObject()
                        .put("client_id", CLIENT_ID).put("device_code", o.getString("device_code"))
                        .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code"), auth = false)
                }.getOrNull() ?: continue
                if (t.has("access_token")) { result = t.getString("access_token"); break }
                when (t.optString("error")) {
                    "slow_down" -> wait += 5000
                    "authorization_pending" -> {}
                    else -> break
                }
            }
            val token = result
            val outcome = if (token == null) null else runCatching {
                meta().edit().putString("token", token).putStringSet("dirty", emptySet()).apply()
                meta().edit().putString("login", call("GET", "https://api.github.com/user").optString("login")).apply()
                firstSync()
            }
            main.post {
                runCatching { dialog.dismiss() }
                when {
                    cancelled -> {}
                    outcome == null -> Toast.makeText(a, "Connexion non validée", Toast.LENGTH_LONG).show()
                    outcome.isFailure -> Toast.makeText(a, "Échec de la synchronisation : ${outcome.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    else -> {
                        Toast.makeText(a, "Synchronisation activée", Toast.LENGTH_LONG).show()
                        onChanged()
                    }
                }
            }
        }
    }
}
