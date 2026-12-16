package com.n1c0s.tvoila

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Petit serveur local (127.0.0.1) qui reproduit exactement l'API du moteur Windows (main.go) :
 * l'interface web partagée fonctionne donc sans aucune modification.
 */
class LocalServer(private val ctx: Context, private val recorder: Recorder) : NanoHTTPD("127.0.0.1", 0) {

    var onOpenFolder: (() -> Unit)? = null
    private val prefs = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    init {
        Net.userAgent = config().optString("userAgent").ifEmpty { Net.DEFAULT_UA }
    }

    val address get() = "http://127.0.0.1:$listeningPort/"

    // ---------------------------------------------------------- outils

    private class Code(private val code: Int) : Response.IStatus {
        override fun getRequestStatus() = code
        override fun getDescription() = "$code Statut"
    }

    private fun status(code: Int): Response.IStatus = Response.Status.lookup(code) ?: Code(code)

    private fun text(code: Int, msg: String, mime: String = "text/plain; charset=utf-8"): Response =
        newFixedLengthResponse(status(code), mime, msg)

    private fun json(o: Any): Response = text(200, o.toString(), "application/json")

    private fun body(s: IHTTPSession): String {
        val len = s.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0) return ""
        val buf = ByteArray(minOf(len, 1 shl 20))
        var read = 0
        while (read < buf.size) {
            val r = s.inputStream.read(buf, read, buf.size - read)
            if (r < 0) break
            read += r
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun bodyJson(s: IHTTPSession): JSONObject = try { JSONObject(body(s)) } catch (_: Exception) { JSONObject() }

    // Le JSON envoyé par l'interface utilise des clés « URL », « Name », « ID » (comme en Go, insensible à la casse).
    private fun JSONObject.anyCase(key: String): String {
        val k = keys().asSequence().firstOrNull { it.equals(key, ignoreCase = true) } ?: return ""
        return optString(k)
    }

    private fun config(): JSONObject = try {
        JSONObject(prefs.getString("json", null) ?: "{}")
    } catch (_: Exception) { JSONObject() }

    // ---------------------------------------------------------- routage

    override fun serve(s: IHTTPSession): Response {
        // Protection : seules les requêtes venant de notre propre fenêtre sont acceptées.
        val host = "127.0.0.1:$listeningPort"
        if (s.headers["host"] != host) return text(403, "interdit")
        val origin = s.headers["origin"]
        if (origin != null && origin != "http://$host") return text(403, "interdit")

        return try {
            if (s.uri.startsWith("/stalker/play/")) {   // portail MAC : lien demandé au portail puis flux relayé
                val real = try { Stalker.realUrl(s.uri + "?" + (s.queryParameterString ?: "")) } catch (e: Exception) { return text(502, e.message ?: Net.friendly(e)) }
                return proxy(s, "/proxy?u=", real)
            }
            when (val path = s.uri) {
                "/proxy" -> proxy(s)
                "/api/stalker" -> { val b = bodyJson(s)
                    try { text(200, Stalker.call(b.anyCase("portal"), b.anyCase("mac"), b.anyCase("q")), "application/json; charset=utf-8") }
                    catch (e: Stalker.PortalException) { text(502, e.message ?: "") } catch (e: Exception) { text(502, Net.friendly(e)) } }
                "/stalker/epg" -> { val p = s.parameters
                    try { json(Stalker.epg(p["p"]?.firstOrNull() ?: "", p["m"]?.firstOrNull() ?: "", p["ch"]?.firstOrNull() ?: "")) }
                    catch (e: Exception) { text(502, e.message ?: Net.friendly(e)) } }
                "/api/ping", "/api/info" -> json(JSONObject().put("platform", "android").put("author", "N1c-0s")
                    .put("version", try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" }))
                "/api/config" -> configApi(s)
                "/api/playlist" -> playlist(s)
                "/api/record/start" -> {
                    val p = bodyJson(s)
                    val url = p.anyCase("url")
                    if (url.isEmpty()) text(400, "flux manquant") else json(recorder.start(p.anyCase("name"), url).toJson())
                }
                "/api/record/stop" -> { recorder.stop(bodyJson(s).anyCase("id").toLongOrNull() ?: -1); text(200, "") }
                "/api/record/list" -> json(recorder.list())
                "/api/schedule" -> json(Scheduler.list(ctx))
                "/api/schedule/add" -> try { json(Scheduler.add(ctx, bodyJson(s))) } catch (e: IllegalArgumentException) { text(400, e.message ?: "programmation invalide") }
                "/api/schedule/del" -> { Scheduler.delete(ctx, bodyJson(s).anyCase("id").toLongOrNull() ?: -1); text(200, "") }
                "/api/resume" -> {
                    if (s.method == Method.POST) {
                        val p = bodyJson(s)
                        json(ResumeStore.put(ctx, p.anyCase("url"), p.anyCase("pos").toDoubleOrNull() ?: 0.0,
                            p.anyCase("dur").toDoubleOrNull() ?: 0.0, p.anyCase("name")))
                    } else json(ResumeStore.all(ctx))
                }
                "/api/openfolder" -> { onOpenFolder?.invoke(); text(200, "") }
                "/api/check" -> json(Diag.run(ctx, bodyJson(s).anyCase("url")).json())
                "/api/check/texts" -> json(Diag.allJson())
                "/api/cast/status" -> json(CastHub.status())
                "/api/cast/start" -> try { CastHub.start(ctx, this); json(CastHub.status()) } catch (e: Exception) { text(500, "impossible d'ouvrir le partage réseau : " + (e.message ?: "")) }
                "/api/cast/stop" -> { CastHub.stop(ctx); json(CastHub.status()) }
                "/api/cast/newcode" -> { CastHub.newCode(ctx); json(CastHub.status()) }
                "/api/cast/play" -> { CastHub.play(ctx, bodyJson(s)); json(CastHub.status()) }
                "/api/cast/cmd" -> { CastHub.cmd(ctx, bodyJson(s)); json(CastHub.status()) }
                "/api/setup/start" -> try { json(SetupHub.start(this)) } catch (e: Exception) { text(500, "impossible d'ouvrir l'accès Wi-Fi : " + (e.message ?: "")) }
                "/api/setup/poll" -> json(SetupHub.poll())
                "/api/setup/stop" -> { SetupHub.stop(); text(200, "") }
                else -> asset(if (path == "/") "/index.html" else path)
            }
        } catch (e: Exception) {
            text(500, e.message ?: "erreur")
        }
    }

    fun asset(path: String): Response {
        if (path.contains("..")) return text(404, "introuvable")
        return try {
            val input = ctx.assets.open("web$path")
            val mime = when (path.substringAfterLast('.')) {
                "html" -> "text/html; charset=utf-8"
                "js" -> "application/javascript; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "png" -> "image/png"
                "svg" -> "image/svg+xml"
                else -> "application/octet-stream"
            }
            newChunkedResponse(Response.Status.OK, mime, input)
        } catch (_: IOException) {
            text(404, "introuvable")
        }
    }

    private fun configApi(s: IHTTPSession): Response {
        if (s.method == Method.POST) {
            val c = try { JSONObject(body(s)) } catch (_: Exception) { return text(400, "configuration invalide") }
            if (c.optString("userAgent").isEmpty()) c.put("userAgent", Net.DEFAULT_UA)
            prefs.edit().putString("json", c.toString()).apply()
            Net.userAgent = c.optString("userAgent")
            return json(c)
        }
        val c = config()
        if (c.optString("userAgent").isEmpty()) c.put("userAgent", Net.DEFAULT_UA)
        if (!c.has("favs")) c.put("favs", org.json.JSONArray())
        return json(c)
    }

    private fun playlist(s: IHTTPSession): Response {
        val url = bodyJson(s).anyCase("url")
        if (url.isEmpty()) return text(400, "adresse manquante")
        val resp = try { Net.get(url) } catch (e: Exception) { return text(502, Net.friendly(e)) }
        if (resp.code >= 400) { resp.close(); return text(502, Net.friendlyStatus(resp.code)) }
        val body = resp.body ?: return text(502, "réponse vide")
        val r = newChunkedResponse(Response.Status.OK, "text/plain; charset=utf-8", body.byteStream())
        if (body.contentLength() > 0) r.addHeader("X-Total", body.contentLength().toString())
        r.setGzipEncoding(false)
        return r
    }

    fun proxy(s: IHTTPSession, prefix: String = "/proxy?u=", targetIn: String? = null): Response {
        val target = targetIn ?: s.parameters["u"]?.firstOrNull() ?: ""
        if (!target.startsWith("http://") && !target.startsWith("https://")) return text(400, "adresse invalide")
        val resp = try { Net.get(target, s.headers["range"]) } catch (e: Exception) { return text(502, Net.friendly(e)) }
        val body = resp.body ?: run { resp.close(); return text(502, "réponse vide") }
        val input = BufferedInputStream(body.byteStream(), 64 * 1024)
        val peek = Net.peek(input)
        if (Net.looksLikeM3U8(target, resp.header("Content-Type"), peek)) {
            val out = Net.rewriteM3U8(Net.readAll(input), resp.request.url.toString(), prefix)
            resp.close()
            val r = newFixedLengthResponse(status(resp.code), "application/vnd.apple.mpegurl", out)
            r.addHeader("Cache-Control", "no-cache")
            r.setGzipEncoding(false)
            return r
        }
        val mime = resp.header("Content-Type") ?: "application/octet-stream"
        val len = body.contentLength()
        val r: Response = if (len >= 0) newFixedLengthResponse(status(resp.code), mime, input, len)
                          else newChunkedResponse(status(resp.code), mime, input)
        resp.header("Content-Range")?.let { r.addHeader("Content-Range", it) }
        resp.header("Accept-Ranges")?.let { r.addHeader("Accept-Ranges", it) }
        r.setGzipEncoding(false)
        return r
    }

    @Suppress("unused")
    private fun empty(): InputStream = ByteArrayInputStream(ByteArray(0))
}
