package com.n1c0s.tvoila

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
        recorder.onChange = { refreshService() }
        server = LocalServer(this, recorder)
        server.start(0, true) // pas de délai de lecture : les flux peuvent durer des heures
    }

    /** Garde l'application en vie (notification visible) pendant un enregistrement ou une diffusion vers la TV. */
    fun refreshService() {
        val recs = recorder.active()
        val casting = CastHub.on && CastHub.hasVideo()
        val i = Intent(this, RecordService::class.java).putExtra("active", recs).putExtra("cast", casting)
        try {
            if (recs > 0 || casting) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
            } else startService(i)
        } catch (_: Exception) {}
    }
}
