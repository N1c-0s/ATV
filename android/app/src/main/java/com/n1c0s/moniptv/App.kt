package com.n1c0s.moniptv

import android.app.Application
import android.content.Intent
import android.os.Build

/** Le serveur local vit aussi longtemps que l'application (survit aux rotations d'écran). */
class App : Application() {
    lateinit var recorder: Recorder
    lateinit var server: LocalServer

    override fun onCreate() {
        super.onCreate()
        recorder = Recorder(this)
        recorder.onChange = { active ->
            // Garde l'application en vie pendant les enregistrements (notification visible).
            val i = Intent(this, RecordService::class.java).putExtra("active", active)
            try {
                if (active > 0) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
                } else startService(i)
            } catch (_: Exception) {}
        }
        server = LocalServer(this, recorder)
        server.start(0, true) // pas de délai de lecture : les flux peuvent durer des heures
    }
}
