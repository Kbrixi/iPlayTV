package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.Toast

/**
 * Personnalisation des catégories (chaînes, films, séries) : masquer, renommer, réordonner,
 * et protéger par code parental. Tout est enregistré sur la box.
 */
object Categories {
    const val LIVE = "live"
    const val MOVIES = "movies"
    const val SERIES = "series"

    private val adult = Regex("""(?i)(adult|xxx|porn|\+ ?18|18 ?\+|\bsex)""")

    /** Code saisi pendant cette session : les catégories protégées restent ouvertes jusqu'à la fermeture. */
    @Volatile var unlocked = false

    private fun sp(ctx: Context) = ctx.getSharedPreferences("iptv", Context.MODE_PRIVATE)
    private fun prefsOf(p: Prefs) = sp(App.instance)

    // ---------- Lecture ----------

    fun hidden(kind: String): Set<String> = sp(App.instance).getStringSet("cat:$kind:hidden", emptySet()) ?: emptySet()

    fun locked(kind: String, all: Collection<String>): Set<String> {
        val s = sp(App.instance)
        // Première fois : les catégories adultes sont protégées d'office.
        if (!s.getBoolean("cat:$kind:autolocked", false) && all.isNotEmpty()) {
            val auto = all.filter { adult.containsMatchIn(it) }.toSet()
            s.edit().putStringSet("cat:$kind:locked", auto).putBoolean("cat:$kind:autolocked", true).apply()
        }
        return s.getStringSet("cat:$kind:locked", emptySet()) ?: emptySet()
    }

    fun label(kind: String, name: String): String =
        sp(App.instance).getString("cat:$kind:name:$name", null) ?: name

    fun ordered(kind: String, groups: List<String>): List<String> {
        val order = (sp(App.instance).getString("cat:$kind:order", "") ?: "").split('\n').filter { it.isNotBlank() }
        if (order.isEmpty()) return groups
        val set = groups.toSet()
        val known = order.filter { it in set }
        return known + groups.filter { it !in known.toSet() }
    }

    /** Catégories à afficher : ordre personnalisé, sans les masquées. */
    fun visible(kind: String, groups: List<String>): List<String> {
        val h = hidden(kind)
        return ordered(kind, groups).filter { it !in h }
    }

    fun isLocked(kind: String, name: String, all: Collection<String>) = locked(kind, all).contains(name)

    /** Un contenu de cette catégorie peut-il apparaître (accueil, recherche, « Toutes ») ? */
    fun allowed(kind: String, name: String, all: Collection<String>): Boolean =
        name !in hidden(kind) && (unlocked || name !in locked(kind, all))

    // Raccourcis pour les chaînes
    fun visibleGroups(prefs: Prefs, groups: List<String>) = visible(LIVE, groups)

    fun channelsIn(prefs: Prefs, group: String) = ChannelRepo.channels.filter { it.group == group }

    fun allowedChannels(): List<Channel> {
        val g = ChannelRepo.groups
        val h = hidden(LIVE)
        val l = if (unlocked) emptySet() else locked(LIVE, g)
        return if (h.isEmpty() && l.isEmpty()) ChannelRepo.channels
        else ChannelRepo.channels.filter { it.group !in h && it.group !in l }
    }

    fun allowedMovies(): List<Movie> {
        val h = hidden(MOVIES)
        val l = if (unlocked) emptySet() else locked(MOVIES, Vod.movieCategories)
        return if (h.isEmpty() && l.isEmpty()) Vod.movies else Vod.movies.filter { it.category !in h && it.category !in l }
    }

    fun allowedSeries(): List<Series> {
        val h = hidden(SERIES)
        val l = if (unlocked) emptySet() else locked(SERIES, Vod.seriesCategories)
        return if (h.isEmpty() && l.isEmpty()) Vod.series else Vod.series.filter { it.category !in h && it.category !in l }
    }

    // ---------- Modification ----------

    fun setHidden(kind: String, name: String, value: Boolean) {
        val s = sp(App.instance)
        val set = hidden(kind).toMutableSet().apply { if (value) add(name) else remove(name) }
        s.edit().putStringSet("cat:$kind:hidden", set).apply()
    }

    fun setLocked(kind: String, name: String, value: Boolean, all: Collection<String>) {
        val set = locked(kind, all).toMutableSet().apply { if (value) add(name) else remove(name) }
        sp(App.instance).edit().putStringSet("cat:$kind:locked", set).apply()
    }

    fun rename(kind: String, name: String, newName: String?) {
        val e = sp(App.instance).edit()
        if (newName.isNullOrBlank() || newName == name) e.remove("cat:$kind:name:$name") else e.putString("cat:$kind:name:$name", newName.trim())
        e.apply()
    }

    fun move(kind: String, groups: List<String>, name: String, delta: Int) {
        val list = ordered(kind, groups).toMutableList()
        val i = list.indexOf(name)
        val j = (i + delta).coerceIn(0, list.size - 1)
        if (i < 0 || i == j) return
        list.removeAt(i)
        list.add(j, name)
        sp(App.instance).edit().putString("cat:$kind:order", list.joinToString("\n")).apply()
    }

    fun reset(kind: String) {
        val s = sp(App.instance)
        val e = s.edit().remove("cat:$kind:hidden").remove("cat:$kind:order")
        s.all.keys.filter { it.startsWith("cat:$kind:name:") }.forEach { e.remove(it) }
        e.apply()
    }

    // ---------- Code parental ----------

    var pin: String?
        get() = sp(App.instance).getString("parentalPin", null)
        set(v) = sp(App.instance).edit().apply { if (v == null) remove("parentalPin") else putString("parentalPin", v) }.apply()

    private fun pinField(a: Activity) = EditText(a).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        filters = arrayOf(InputFilter.LengthFilter(4))
        hint = "4 chiffres"
        textSize = 22f
    }

    /**
     * Ouvre une catégorie protégée : demande le code (ou propose d'en créer un),
     * puis appelle [onOk]. Sans protection, appelle [onOk] tout de suite.
     */
    fun requireUnlock(a: Activity, onOk: () -> Unit) {
        if (unlocked) { onOk(); return }
        val code = pin
        if (code == null) {
            AlertDialog.Builder(a)
                .setTitle("Catégorie protégée")
                .setMessage("Aucun code parental n'est défini. Crée-en un dans Réglages > Code parental pour protéger cette catégorie.")
                .setPositiveButton("Ouvrir quand même") { _, _ -> unlocked = true; onOk() }
                .setNegativeButton("Annuler", null)
                .show()
            return
        }
        val field = pinField(a)
        AlertDialog.Builder(a)
            .setTitle("Code parental")
            .setView(field)
            .setPositiveButton("Valider") { _, _ ->
                if (field.text.toString() == code) { unlocked = true; onOk() }
                else Toast.makeText(a, "Code incorrect", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Annuler", null)
            .show()
        field.requestFocus()
    }

    /** Création, changement ou suppression du code (Réglages). */
    fun managePin(a: Activity) {
        val current = pin
        val askNew = {
            val f1 = pinField(a)
            AlertDialog.Builder(a)
                .setTitle("Nouveau code parental (4 chiffres)")
                .setView(f1)
                .setPositiveButton("Enregistrer") { _, _ ->
                    val v = f1.text.toString()
                    if (v.length == 4) { pin = v; unlocked = false; Toast.makeText(a, "Code parental enregistré", Toast.LENGTH_SHORT).show() }
                    else Toast.makeText(a, "Le code doit faire 4 chiffres", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Annuler", null)
                .show()
            f1.requestFocus()
        }
        if (current == null) { askNew(); return }
        val f = pinField(a)
        AlertDialog.Builder(a)
            .setTitle("Code actuel")
            .setView(f)
            .setPositiveButton("Changer le code") { _, _ ->
                if (f.text.toString() == current) askNew() else Toast.makeText(a, "Code incorrect", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Supprimer le code") { _, _ ->
                if (f.text.toString() == current) { pin = null; unlocked = true; Toast.makeText(a, "Code parental supprimé", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(a, "Code incorrect", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Annuler", null)
            .show()
        f.requestFocus()
    }
}
