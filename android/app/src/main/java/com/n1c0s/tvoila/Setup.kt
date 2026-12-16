package com.n1c0s.tvoila

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom

/**
 * Ajouter son abonnement avec le téléphone : la TV affiche un QR code qui ouvre
 * une page servie sur le Wi-Fi (adresse secrète, valable 10 minutes). Le téléphone
 * y envoie les identifiants ; l'interface de la TV les récupère et charge la playlist.
 */
object SetupHub {
    private var server: SetupServer? = null
    var token = ""; private set
    var port = 0; private set
    @Volatile private var account: JSONObject? = null
    @Volatile var opened = false
    private var until = 0L

    private fun newToken(): String {
        val abc = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..12).map { abc[r.nextInt(abc.length)] }.joinToString("")
    }

    @Synchronized fun start(local: LocalServer): JSONObject {
        if (server == null || System.currentTimeMillis() > until) {
            stop()
            token = newToken()
            var err: IOException? = null
            for (p in 8780 until 8800) {
                val srv = SetupServer(local, p)
                try { srv.start(0, true); server = srv; port = p; err = null; break } catch (e: IOException) { err = e }
            }
            if (server == null) throw err ?: IOException("aucun port libre")
        }
        until = System.currentTimeMillis() + 10 * 60_000
        account = null; opened = false
        return status()
    }

    @Synchronized fun stop() {
        server?.stop(); server = null
        account = null; opened = false
    }

    @Synchronized fun status(): JSONObject {
        val urls = JSONArray()
        if (server != null) CastHub.lanAddresses().forEach { urls.put("http://$it:$port/s/$token") }
        return JSONObject().put("on", server != null).put("urls", urls).put("opened", opened)
    }

    /** Renvoie (une seule fois) l'abonnement envoyé par le téléphone. */
    @Synchronized fun poll(): JSONObject {
        if (server != null && System.currentTimeMillis() > until) stop()
        val a = account
        val o = status().put("account", a ?: JSONObject.NULL)
        if (a != null) stop()
        return o
    }

    @Synchronized fun receive(a: JSONObject) { account = a }
}

/** Serveur Wi-Fi de l'ajout par QR code : seulement la page du formulaire, ses fichiers et l'envoi. */
class SetupServer(private val local: LocalServer, port: Int) : NanoHTTPD("0.0.0.0", port) {
    override fun serve(s: IHTTPSession): Response {
        val p = s.uri
        if (p == "/logo-mark.svg" || p.startsWith("/fonts/")) return local.asset(p)
        val base = "/s/" + SetupHub.token
        if (SetupHub.token.isEmpty() || !(p == base || p == "$base/" || p == "$base/send"))
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Ce lien a expiré : affiche un nouveau QR code sur la TV.")
        if (p.endsWith("/send") && s.method == Method.POST) {
            val len = s.headers["content-length"]?.toIntOrNull() ?: 0
            val buf = ByteArray(minOf(maxOf(len, 0), 16384)); var read = 0
            while (read < buf.size) { val r = s.inputStream.read(buf, read, buf.size - read); if (r < 0) break; read += r }
            val o = try { JSONObject(String(buf, 0, read, Charsets.UTF_8)) } catch (_: Exception) { null }
                ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain; charset=utf-8", "formulaire illisible")
            val mode = when (o.optString("mode")) { "m3u" -> "m3u"; "mac" -> "mac"; else -> "xt" }
            val a = JSONObject().put("mode", mode)
                .put("name", o.optString("name").take(60))
                .put("srv", o.optString("srv").take(300)).put("user", o.optString("user").take(200))
                .put("pass", o.optString("pass").take(200)).put("m3u", o.optString("m3u").take(2000))
                .put("portal", o.optString("portal").take(300)).put("mac", o.optString("mac").take(40))
            if (mode == "xt" && (a.optString("srv").isBlank() || a.optString("user").isBlank()) || mode == "m3u" && a.optString("m3u").isBlank() ||
                mode == "mac" && (a.optString("portal").isBlank() || a.optString("mac").isBlank()))
                return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain; charset=utf-8", "informations incomplètes")
            SetupHub.receive(a)
            return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "ok")
        }
        SetupHub.opened = true
        return local.asset("/setup.html")
    }
}
