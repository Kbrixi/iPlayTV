package fr.straxio.iptv

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast

/** Choix et gestion des profils (favoris, historique, « vus » et Ma liste séparés). */
object Profiles {
    /** Profil déjà choisi depuis le lancement de l'application. */
    @Volatile var chosen = false

    fun choose(a: Activity, onChanged: () -> Unit) {
        val prefs = Prefs(a)
        val list = prefs.profiles()
        val current = prefs.profileId
        val labels = list.map { (if (it.id == current) "●  " else "     ") + it.name } + listOf("＋  Ajouter un profil", "✎  Gérer les profils")
        AlertDialog.Builder(a)
            .setTitle("Qui regarde ?")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < list.size -> {
                        chosen = true
                        if (list[which].id != current) { prefs.profileId = list[which].id; onChanged() }
                    }
                    which == list.size -> ask(a, "Nom du nouveau profil", "") { name ->
                        val p = prefs.addProfile(name)
                        prefs.profileId = p.id
                        chosen = true
                        onChanged()
                    }
                    else -> manage(a, onChanged)
                }
            }
            .show()
    }

    private fun manage(a: Activity, onChanged: () -> Unit) {
        val prefs = Prefs(a)
        val list = prefs.profiles()
        AlertDialog.Builder(a)
            .setTitle("Gérer les profils")
            .setItems(list.map { it.name }.toTypedArray()) { _, which ->
                val p = list[which]
                val actions = if (p.id.isEmpty()) arrayOf("Renommer") else arrayOf("Renommer", "Supprimer")
                AlertDialog.Builder(a)
                    .setTitle(p.name)
                    .setItems(actions) { _, w ->
                        if (w == 0) ask(a, "Renommer « ${p.name} »", p.name) { prefs.renameProfile(p.id, it); onChanged() }
                        else AlertDialog.Builder(a)
                            .setMessage("Supprimer le profil « ${p.name} » avec ses favoris, son historique et sa liste ?")
                            .setPositiveButton("Supprimer") { _, _ -> prefs.deleteProfile(p.id); onChanged() }
                            .setNegativeButton("Annuler", null).show()
                    }.show()
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun ask(a: Activity, title: String, initial: String, onOk: (String) -> Unit) {
        val field = EditText(a).apply { setText(initial); setSingleLine(); setSelection(text.length) }
        AlertDialog.Builder(a)
            .setTitle(title)
            .setView(field)
            .setPositiveButton("OK") { _, _ ->
                val v = field.text.toString().trim()
                if (v.isEmpty()) Toast.makeText(a, "Le nom ne peut pas être vide", Toast.LENGTH_SHORT).show() else onOk(v)
            }
            .setNegativeButton("Annuler", null)
            .show()
        field.requestFocus()
    }
}
