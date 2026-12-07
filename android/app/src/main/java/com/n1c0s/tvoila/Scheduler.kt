package com.n1c0s.tvoila

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Enregistrements programmés depuis le guide des programmes
 * (même format que programmation.json sur Windows). Android réveille
 * l'application à l'heure prévue grâce à AlarmManager.
 */
object Scheduler {
    private const val PREFS = "schedule"

    @Synchronized
    fun all(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("json", null) ?: "[]")
    } catch (_: Exception) { JSONArray() }

    @Synchronized
    private fun save(ctx: Context, a: JSONArray) {
        // On ne garde que les 200 dernières entrées.
        val out = JSONArray()
        for (i in maxOf(0, a.length() - 200) until a.length()) out.put(a.getJSONObject(i))
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("json", out.toString()).apply()
    }

    private fun find(a: JSONArray, id: Long): JSONObject? {
        for (i in 0 until a.length()) if (a.getJSONObject(i).optLong("id") == id) return a.getJSONObject(i)
        return null
    }

    /** Liste à jour : les programmations dépassées sans démarrage deviennent « manquées ». */
    @Synchronized
    fun list(ctx: Context): JSONArray {
        val a = all(ctx)
        val now = System.currentTimeMillis() / 1000
        val app = ctx.applicationContext as App
        var changed = false
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            val end = s.optLong("stop") + s.optLong("after") * 60
            when (s.optString("state")) {
                "planned" -> if (now >= end) { s.put("state", "missed"); changed = true }
                "recording" -> if (!app.recorder.isRunning(s.optLong("recId"))) { s.put("state", "done"); changed = true }
            }
        }
        if (changed) save(ctx, a)
        return a
    }

    @Synchronized
    fun add(ctx: Context, p: JSONObject): JSONObject {
        val s = JSONObject()
            .put("id", System.currentTimeMillis())
            .put("name", p.optString("name").ifEmpty { p.optString("Name") })
            .put("url", p.optString("url").ifEmpty { p.optString("URL") })
            .put("start", p.optLong("start")).put("stop", p.optLong("stop"))
            .put("before", p.optLong("before")).put("after", p.optLong("after"))
            .put("state", "planned").put("recId", 0)
        require(s.optString("url").isNotEmpty() && s.optLong("stop") > s.optLong("start")) { "programmation invalide" }
        val a = all(ctx); a.put(s); save(ctx, a)
        arm(ctx, s)
        s.put("exact", canExact(ctx))
        return s
    }

    @Synchronized
    fun delete(ctx: Context, id: Long) {
        val a = all(ctx)
        val out = JSONArray()
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            if (s.optLong("id") == id) {
                cancelAlarms(ctx, id)
                if (s.optString("state") == "recording") (ctx.applicationContext as App).recorder.stop(s.optLong("recId"))
            } else out.put(s)
        }
        save(ctx, out)
    }

    // ------------------------------------------------------------ alarmes

    fun canExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    private fun pending(ctx: Context, action: String, id: Long): PendingIntent =
        PendingIntent.getBroadcast(ctx, (id % Int.MAX_VALUE).toInt() * 2 + if (action == "START") 0 else 1,
            Intent(ctx, ScheduleReceiver::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun set(ctx: Context, atSec: Long, pi: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val t = atSec * 1000
        if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
    }

    fun arm(ctx: Context, s: JSONObject) {
        val id = s.optLong("id")
        if (s.optString("state") == "planned")
            set(ctx, s.optLong("start") - s.optLong("before") * 60, pending(ctx, "START", id))
        if (s.optString("state") == "planned" || s.optString("state") == "recording")
            set(ctx, s.optLong("stop") + s.optLong("after") * 60, pending(ctx, "STOP", id))
    }

    private fun cancelAlarms(ctx: Context, id: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, "START", id)); am.cancel(pending(ctx, "STOP", id))
    }

    /** Après un redémarrage du téléphone, les alarmes sont perdues : on les remet. */
    fun rearmAll(ctx: Context) {
        val a = list(ctx)
        for (i in 0 until a.length()) arm(ctx, a.getJSONObject(i))
    }

    @Synchronized
    fun onAlarm(ctx: Context, action: String, id: Long) {
        val a = all(ctx)
        val s = find(a, id) ?: return
        val app = ctx.applicationContext as App
        val now = System.currentTimeMillis() / 1000
        when (action) {
            "START" -> if (s.optString("state") == "planned") {
                if (now >= s.optLong("stop") + s.optLong("after") * 60) s.put("state", "missed")
                else {
                    val rec = app.recorder.start(s.optString("name"), s.optString("url"))
                    s.put("recId", rec.id).put("state", "recording")
                }
            }
            "STOP" -> if (s.optString("state") == "recording") {
                app.recorder.stop(s.optLong("recId"))
                s.put("state", "done")
            }
        }
        save(ctx, a)
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, "android.intent.action.MY_PACKAGE_REPLACED" -> Scheduler.rearmAll(ctx)
            "START", "STOP" -> try {
                Scheduler.onAlarm(ctx, intent.action!!, intent.getLongExtra("id", 0))
            } catch (_: Exception) {}
        }
    }
}
