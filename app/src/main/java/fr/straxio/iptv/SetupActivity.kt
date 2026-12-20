package fr.straxio.iptv

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

class SetupActivity : Activity() {

    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        prefs = Prefs(this)

        val group = findViewById<RadioGroup>(R.id.typeGroup)
        val radioXtream = findViewById<RadioButton>(R.id.radioXtream)
        val radioM3u = findViewById<RadioButton>(R.id.radioM3u)
        val xtreamFields = findViewById<LinearLayout>(R.id.xtreamFields)
        val m3uFields = findViewById<LinearLayout>(R.id.m3uFields)
        val editServer = findViewById<EditText>(R.id.editServer)
        val editUser = findViewById<EditText>(R.id.editUser)
        val editPass = findViewById<EditText>(R.id.editPass)
        val editM3u = findViewById<EditText>(R.id.editM3u)
        val error = findViewById<TextView>(R.id.setupError)

        editServer.setText(prefs.server)
        editUser.setText(prefs.user)
        editPass.setText(prefs.pass)
        editM3u.setText(prefs.m3uUrl)

        fun showFields(xtream: Boolean) {
            xtreamFields.visibility = if (xtream) View.VISIBLE else View.GONE
            m3uFields.visibility = if (xtream) View.GONE else View.VISIBLE
        }

        group.setOnCheckedChangeListener { _, id -> showFields(id == R.id.radioXtream) }
        if (prefs.type == Prefs.TYPE_M3U) radioM3u.isChecked = true else radioXtream.isChecked = true
        showFields(!radioM3u.isChecked)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            error.text = ""
            if (radioXtream.isChecked) {
                if (editServer.text.isBlank() || editUser.text.isBlank()) {
                    error.text = "Renseigne le serveur et le nom d'utilisateur."
                    return@setOnClickListener
                }
                prefs.type = Prefs.TYPE_XTREAM
                prefs.server = Xtream.normalizeServer(editServer.text.toString())
                prefs.user = editUser.text.toString().trim()
                prefs.pass = editPass.text.toString().trim()
            } else {
                if (editM3u.text.isBlank()) {
                    error.text = "Renseigne l'URL de la liste M3U."
                    return@setOnClickListener
                }
                prefs.type = Prefs.TYPE_M3U
                prefs.m3uUrl = editM3u.text.toString().trim()
            }
            prefs.lastCategory = ""
            ChannelRepo.invalidate()
            setResult(RESULT_OK)
            finish()
        }

        findViewById<Button>(R.id.btnUpdate).setOnClickListener { Updater.checkNow(this) }
        findViewById<Button>(R.id.btnCategories).setOnClickListener {
            if (!ChannelRepo.loaded) error.text = "Les chaînes ne sont pas encore chargées."
            else startActivity(android.content.Intent(this, CategoriesActivity::class.java))
        }
        findViewById<Button>(R.id.btnPin).setOnClickListener { Categories.managePin(this) }
        findViewById<Button>(R.id.btnAccount).setOnClickListener { Account.show(this, prefs) }
        findViewById<Button>(R.id.btnSync).setOnClickListener { Sync.showSettings(this) }
        val trailerBtn = findViewById<Button>(R.id.btnTrailer)
        fun paintTrailer() { trailerBtn.text = "Bande-annonce en fond : " + if (TrailerBackground.enabled()) "oui" else "non" }
        paintTrailer()
        trailerBtn.setOnClickListener { TrailerBackground.setEnabled(!TrailerBackground.enabled()); paintTrailer() }
        radioXtream.requestFocus()
    }
}
