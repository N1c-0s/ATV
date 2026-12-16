package com.n1c0s.tvoila

import android.util.Base64
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Portail MAC (« Stalker » / Ministra, le système des boîtiers MAG) : même fonctionnement que
 * la version Windows (stalker.go). TVoilà se présente comme un boîtier MAG avec l'adresse MAC.
 */
object Stalker {
    private const val UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    private data class Session(val api: String, val token: String)
    private data class Link(val url: String, val t: Long)

    private val sessions = ConcurrentHashMap<String, Session>()
    private val links = ConcurrentHashMap<String, Link>()

    class PortalException(msg: String) : Exception(msg)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun normMac(m: String): String {
        var x = m.trim().uppercase().replace("-", ":").replace(".", ":").replace(" ", "")
        if (x.length == 12 && !x.contains(':')) x = x.chunked(2).joinToString(":")
        return x
    }

    fun normPortal(p: String): String {
        val x = p.trim()
        return if (x.startsWith("http://") || x.startsWith("https://")) x else "http://$x"
    }

    private fun candidates(portal: String): List<String> {
        val u = try { java.net.URL(portal) } catch (_: Exception) { return emptyList() }
        val origin = u.protocol + "://" + u.authority
        var path = u.path.trimEnd('/')
        path = path.removeSuffix("/c").removeSuffix("/index.html")
        val out = LinkedHashSet<String>()
        if (u.path.endsWith(".php")) out.add(origin + u.path)
        if (path.isNotEmpty()) { out.add("$origin$path/server/load.php"); out.add("$origin$path/portal.php") }
        out.add("$origin/portal.php"); out.add("$origin/stalker_portal/server/load.php")
        out.add("$origin/server/load.php"); out.add("$origin/c/portal.php")
        return out.toList()
    }

    private fun hex(algo: String, s: String) =
        MessageDigest.getInstance(algo).digest(s.toByteArray()).joinToString("") { "%02X".format(it) }

    private fun request(api: String, portal: String, mac: String, token: String, q: String): Pair<Int, String> {
        val url = api + "?" + q + if (q.contains("JsHttpRequest")) "" else "&JsHttpRequest=1-xml"
        val b = Request.Builder().url(url)
            .header("User-Agent", UA).header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Referer", portal).header("Accept", "*/*")
            .header("Cookie", "mac=" + enc(mac) + "; stb_lang=fr; timezone=" + enc("Europe/Paris"))
        if (token.isNotEmpty()) b.header("Authorization", "Bearer $token")
        Net.client.newCall(b.build()).execute().use { r -> return r.code to (r.body?.string() ?: "") }
    }

    private fun authFailed(code: Int, body: String) = code == 401 || code == 403 ||
        body.take(400).let { it.contains("Authorization failed") || it.contains("Access denied") }

    private fun connect(portal: String, mac: String): Session {
        var last: Exception = PortalException("portail introuvable : vérifie l'adresse du portail")
        for (api in candidates(portal)) {
            val (code, body) = try { request(api, portal, mac, "", "type=stb&action=handshake&token=&prehash=0") } catch (e: Exception) { last = e; continue }
            val token = try { JSONObject(body).optJSONObject("js")?.optString("token") ?: "" } catch (_: Exception) { "" }
            if (code != 200 || token.isEmpty()) continue
            val sn = hex("MD5", mac).take(13)
            val dev = hex("SHA-256", mac)
            val metrics = JSONObject().put("mac", mac).put("sn", sn).put("type", "STB").put("model", "MAG250").put("uid", dev).put("random", "").toString()
            val prof = "type=stb&action=get_profile&hd=1&ver=" + enc("ImageDescription: 0.2.18-r23-250; ImageDate: Wed Aug 29 10:49:53 EEST 2018; PORTAL version: 5.6.2; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c") +
                "&num_banks=2&sn=$sn&stb_type=MAG250&client_type=STB&image_version=218&video_out=hdmi&device_id=$dev&device_id2=$dev" +
                "&signature=" + hex("SHA-256", sn + mac) + "&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0&metrics=" + enc(metrics) +
                "&hw_version_2=" + hex("SHA-256", mac).take(40) + "&timestamp=" + (System.currentTimeMillis() / 1000) + "&api_signature=262&prehash="
            val (c2, b2) = request(api, portal, mac, token, prof)
            if (authFailed(c2, b2)) throw PortalException("le portail refuse cette adresse MAC (non autorisée ou abonnement expiré)")
            return Session(api, token)
        }
        throw last
    }

    private fun session(portal: String, mac: String, fresh: Boolean): Session {
        val key = "$portal|$mac"
        if (!fresh) sessions[key]?.let { return it }
        return connect(portal, mac).also { sessions[key] = it }
    }

    /** Appel au portail avec reconnexion automatique si le jeton a expiré. */
    fun call(portalIn: String, macIn: String, q: String): String {
        val portal = normPortal(portalIn); val mac = normMac(macIn)
        for (attempt in 0 until 2) {
            val s = session(portal, mac, attempt > 0)
            val (code, body) = request(s.api, portal, mac, s.token, q)
            if (authFailed(code, body)) continue
            if (code != 200) throw PortalException("le portail a répondu $code")
            return body
        }
        throw PortalException("le portail refuse cette adresse MAC (non autorisée ou abonnement expiré)")
    }

    /** Lien de lecture d'une chaîne (itv) ou d'une vidéo (vod). */
    fun link(portal: String, mac: String, typeIn: String, cmd: String, series: String): String {
        val key = "$portal|$mac|$typeIn|$cmd|$series"
        links[key]?.let { if (System.currentTimeMillis() - it.t < 45_000) return it.url }
        val type = if (typeIn == "vod") "vod" else "itv"
        val body = call(portal, mac, "type=$type&action=create_link&cmd=" + enc(cmd) + "&series=" + enc(series) + "&forced_storage=0&disable_ad=0&download=0")
        var l = try { JSONObject(body).optJSONObject("js")?.optString("cmd") ?: "" } catch (_: Exception) { "" }
        if (l.isEmpty()) l = cmd
        val i = l.indexOf("http")
        if (i < 0) throw PortalException("le portail n'a pas donné de lien de lecture")
        l = l.substring(i).trim()
        links[key] = Link(l, System.currentTimeMillis())
        return l
    }

    fun isStalker(u: String) = u.contains("/stalker/play/")

    private fun query(u: String): Map<String, String> {
        val q = u.substringAfter('?', "")
        return q.split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
    }

    /** Transforme une adresse /stalker/play/… (relative ou locale) en adresse réelle. */
    fun realUrl(u: String): String {
        if (!isStalker(u)) return u
        val q = query(u)
        return link(q["p"] ?: "", q["m"] ?: "", q["t"] ?: "itv", q["c"] ?: "", q["s"] ?: "")
    }

    /** Programme d'une chaîne au format Xtream (titres en base64), pour l'interface et le lecteur. */
    fun epg(portal: String, mac: String, ch: String): JSONObject {
        val body = call(portal, mac, "type=itv&action=get_short_epg&ch_id=" + enc(ch) + "&size=10")
        val js = try { JSONObject(body).opt("js") } catch (_: Exception) { null }
        val list: JSONArray = when (js) { is JSONArray -> js; is JSONObject -> js.optJSONArray("data") ?: JSONArray(); else -> JSONArray() }
        val out = JSONArray()
        fun b64(s: String) = Base64.encodeToString(s.toByteArray(), Base64.NO_WRAP)
        for (k in 0 until list.length()) {
            val e = list.optJSONObject(k) ?: continue
            out.put(JSONObject().put("title", b64(e.optString("name"))).put("description", b64(e.optString("descr")))
                .put("start_timestamp", e.optString("start_timestamp")).put("stop_timestamp", e.optString("stop_timestamp")))
        }
        return JSONObject().put("epg_listings", out)
    }
}
