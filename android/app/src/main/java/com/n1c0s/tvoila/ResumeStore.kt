package com.n1c0s.tvoila

import android.content.Context
import org.json.JSONObject

/** Reprise de lecture : position de chaque film / épisode (même format que reprise.json sur Windows). */
object ResumeStore {
    private const val KEY = "json"

    @Synchronized
    fun all(ctx: Context): JSONObject = try {
        JSONObject(ctx.getSharedPreferences("resume", Context.MODE_PRIVATE).getString(KEY, null) ?: "{}")
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    fun put(ctx: Context, url: String, pos: Double, dur: Double, name: String): JSONObject {
        val o = all(ctx)
        if (pos < 0) o.remove(url)
        else o.put(url, JSONObject()
            .put("pos", pos).put("dur", dur).put("t", System.currentTimeMillis() / 1000)
            .put("name", name).put("done", dur > 0 && pos >= dur * 0.93))
        // On garde les 1000 lectures les plus récentes.
        if (o.length() > 1000) {
            val keys = o.keys().asSequence().toList().sortedBy { o.optJSONObject(it)?.optLong("t") ?: 0 }
            keys.take(o.length() - 1000).forEach { o.remove(it) }
        }
        ctx.getSharedPreferences("resume", Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
        return o
    }
}
