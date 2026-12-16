package com.n1c0s.tvoila

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Accès réseau partagé (équivalent du client HTTP de la version Windows). */
object Net {
    const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    @Volatile var userAgent: String = DEFAULT_UA

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    fun newCall(urlIn: String, range: String? = null): Call {
        val url = Stalker.realUrl(urlIn)   // portail MAC : lien de lecture demandé au portail
        val b = Request.Builder().url(url).header("User-Agent", userAgent)
        if (!range.isNullOrEmpty()) b.header("Range", range)
        return client.newCall(b.build())
    }

    fun get(url: String, range: String? = null): Response = newCall(url, range).execute()

    /** Messages d'erreur compréhensibles (mêmes textes que la version Windows). */
    fun friendly(e: Throwable): String = when (e) {
        is UnknownHostException -> "serveur introuvable (vérifie l'adresse)"
        is ConnectException -> "le serveur refuse la connexion (vérifie le port)"
        is SocketTimeoutException -> "le serveur ne répond pas (délai dépassé)"
        is SSLException -> "problème de certificat HTTPS, essaie avec http://"
        is IllegalArgumentException -> "adresse invalide"
        else -> "connexion impossible (" + (e.message ?: e.javaClass.simpleName) + ")"
    }

    fun friendlyStatus(code: Int): String = when {
        code == 401 || code == 403 -> "accès refusé par le serveur (code $code) : identifiants, abonnement expiré ou trop de connexions"
        code == 404 -> "adresse introuvable sur le serveur (code 404)"
        code == 512 || code == 513 || code == 884 -> "le fournisseur bloque cette connexion (code $code)"
        code >= 500 -> "le serveur du fournisseur a un problème (code $code)"
        else -> "le serveur a répondu avec le code $code"
    }

    // ------------------------------------------------------------ HLS

    private val uriAttr = Regex("URI=\"([^\"]+)\"")

    fun resolve(base: String, ref: String): String =
        base.toHttpUrlOrNull()?.resolve(ref.trim())?.toString() ?: ref.trim()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Réécrit une playlist HLS pour que tous les segments passent par le relais local. */
    fun rewriteM3U8(body: String, base: String, prefix: String = "/proxy?u="): String = buildString {
        for (raw in body.split("\n")) {
            val l = raw.trimEnd('\r')
            val t = l.trim()
            when {
                t.isEmpty() -> append(l)
                t.startsWith("#") -> append(uriAttr.replace(l) { m ->
                    "URI=\"" + prefix + enc(resolve(base, m.groupValues[1])) + "\""
                })
                else -> append(prefix).append(enc(resolve(base, t)))
            }
            append("\n")
        }
    }

    fun looksLikeM3U8(url: String, contentType: String?, peek: ByteArray): Boolean {
        val ct = (contentType ?: "").lowercase()
        return ct.contains("mpegurl") ||
            url.substringBefore('?').lowercase().endsWith(".m3u8") ||
            String(peek, Charsets.ISO_8859_1).startsWith("#EXTM3U")
    }

    /** Lit les premiers octets d'un flux sans les consommer. */
    fun peek(input: java.io.BufferedInputStream, n: Int = 7): ByteArray {
        input.mark(n + 1)
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(buf, read, n - read)
            if (r < 0) break
            read += r
        }
        input.reset()
        return buf.copyOf(read)
    }

    fun readAll(input: InputStream, limit: Int = 20 shl 20): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
        }
        return out.toString("UTF-8")
    }
}
