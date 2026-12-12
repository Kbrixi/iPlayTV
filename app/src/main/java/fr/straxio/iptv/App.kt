package fr.straxio.iptv

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * En cas de plantage, garde l'erreur dans un fichier : l'accueil l'affiche
 * au lancement suivant pour qu'on puisse la corriger.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Sync.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                crashFile(this).writeText(sw.toString().take(6000))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        lateinit var instance: App
        fun crashFile(app: Application) = File(app.filesDir, "last_crash.txt")
    }
}
