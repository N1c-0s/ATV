package com.n1c0s.tvoila

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Diffuser vers une TV : la TV ouvre une page web servie par le téléphone sur le Wi-Fi
 * (navigateur de la TV, rien à installer). Même fonctionnement que castserver.go sur Windows.
 */
object CastHub {
    @Volatile var on = false; private set
    var code = ""; private set
    var port = 0; private set
    private var server: TvServer? = null
    private var seq = 0L
    private var play: JSONObject? = null
    private var ctlSeq = 0L
    private var ctl: JSONObject? = null
    @Volatile private var report: JSONObject? = null
    @Volatile private var lastSeen = 0L
    private val fails = HashMap<String, MutableList<Long>>()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("cast", Context.MODE_PRIVATE)

    @Synchronized fun start(ctx: Context, local: LocalServer) {
        if (on) return
        code = prefs(ctx).getString("code", null)?.takeIf { it.length == 6 } ?: newCodeValue(ctx)
        var err: IOException? = null
        for (p in 8765 until 8780) {   // port fixe si possible, pour garder l'adresse en favori sur la TV
            val srv = TvServer(ctx.applicationContext, local, p)
            try { srv.start(0, true); server = srv; port = p; err = null; break } catch (e: IOException) { err = e }
        }
        if (server == null) throw err ?: IOException("aucun port libre")
        on = true
        (ctx.applicationContext as App).refreshService()
    }

    @Synchronized fun stop(ctx: Context) {
        server?.stop(); server = null
        on = false; play = null; report = null
        (ctx.applicationContext as App).refreshService()
    }

    private fun newCodeValue(ctx: Context): String {
        val c = String.format("%06d", SecureRandom().nextInt(1_000_000))
        prefs(ctx).edit().putString("code", c).apply()
        return c
    }

    @Synchronized fun newCode(ctx: Context) { code = newCodeValue(ctx) }

    @Synchronized fun play(ctx: Context, p: JSONObject) {
        seq++; p.put("seq", seq); play = p; report = null
        (ctx.applicationContext as App).refreshService()
    }

    @Synchronized fun cmd(ctx: Context, p: JSONObject) {
        ctlSeq++; p.put("seq", ctlSeq); ctl = p
        if (p.optString("action") == "stop") play = null
        (ctx.applicationContext as App).refreshService()
    }

    fun hasVideo(): Boolean = play != null

    /** Une TV regarde quelque chose via le téléphone. */
    fun active(): Boolean = on && play != null && System.currentTimeMillis() - lastSeen < 60_000

    @Synchronized fun status(): JSONObject {
        val addrs = JSONArray()
        if (on) lanAddresses().forEach { addrs.put("$it:$port") }
        return JSONObject().put("on", on).put("code", code).put("addresses", addrs)
            .put("connected", on && System.currentTimeMillis() - lastSeen < 6000)
            .put("report", report ?: JSONObject.NULL).put("seq", seq)
    }

    @Synchronized fun state(): JSONObject {
        lastSeen = System.currentTimeMillis()
        return JSONObject().put("seq", seq).put("play", play ?: JSONObject.NULL)
            .put("ctlSeq", ctlSeq).put("ctl", ctl ?: JSONObject.NULL)
    }

    fun setReport(r: JSONObject) { report = r; lastSeen = System.currentTimeMillis() }

    /** Vérifie le code ; bloque une adresse après 8 erreurs en une minute. */
    @Synchronized fun auth(ip: String, k: String?): Int {
        val now = System.currentTimeMillis()
        val list = fails.getOrPut(ip) { mutableListOf() }
        list.removeAll { now - it > 60_000 }
        if (list.size >= 8) return 429
        if (!on || k != code) { list.add(now); return 403 }
        return 200
    }

    fun lanAddresses(): List<String> {
        val priv = mutableListOf<String>(); val other = mutableListOf<String>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) if (a is Inet4Address) {
                    if (a.isSiteLocalAddress) priv.add(a.hostAddress ?: continue) else other.add(a.hostAddress ?: continue)
                }
            }
        } catch (_: Exception) {}
        return priv.ifEmpty { other }
    }
}

/** Serveur ouvert sur le Wi-Fi : uniquement la page TV, ses fichiers et le relais des flux (avec le code). */
class TvServer(private val ctx: Context, private val local: LocalServer, port: Int) : NanoHTTPD("0.0.0.0", port) {
    override fun serve(s: IHTTPSession): Response {
        val p = s.uri
        if (p == "/" || p == "/tv") return local.asset("/tv.html")
        if (p == "/hls.min.js" || p == "/mpegts.js" || p == "/logo-mark.svg" || p.startsWith("/fonts/")) return local.asset(p)
        if (!p.startsWith("/tv/")) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "introuvable")
        val k = s.parameters["k"]?.firstOrNull()
        when (CastHub.auth(s.remoteIpAddress ?: "", k)) {
            429 -> return newFixedLengthResponse(Response.Status.lookup(429) ?: Response.Status.FORBIDDEN, "text/plain; charset=utf-8", "trop d'essais, attends une minute")
            403 -> return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain; charset=utf-8", "code incorrect")
        }
        return try {
            when (p) {
                "/tv/state" -> newFixedLengthResponse(Response.Status.OK, "application/json", CastHub.state().toString())
                "/tv/report" -> {
                    val len = s.headers["content-length"]?.toIntOrNull() ?: 0
                    val buf = ByteArray(minOf(len, 65536)); var read = 0
                    while (read < buf.size) { val r = s.inputStream.read(buf, read, buf.size - read); if (r < 0) break; read += r }
                    try { CastHub.setReport(JSONObject(String(buf, 0, read, Charsets.UTF_8))) } catch (_: Exception) {}
                    newFixedLengthResponse(Response.Status.OK, "text/plain", "")
                }
                "/tv/proxy" -> local.proxy(s, "/tv/proxy?k=$k&u=")
                "/tv/check" -> newFixedLengthResponse(Response.Status.OK, "application/json", Diag.run(ctx, s.parameters["u"]?.firstOrNull() ?: "").json().toString())
                "/tv/check/texts" -> newFixedLengthResponse(Response.Status.OK, "application/json", JSONObject().put("E07", Diag.of("E07").json()).toString())
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "non disponible sur Android")
            }
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain; charset=utf-8", e.message ?: "erreur")
        }
    }
}
