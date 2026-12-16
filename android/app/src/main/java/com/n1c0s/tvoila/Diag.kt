package com.n1c0s.tvoila

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** Diagnostic d'un flux qui ne démarre pas : codes E01 à E07 (mêmes textes que diag.go sur Windows). */
object Diag {
    data class Result(val code: String, val msg: String, val hint: String) {
        fun json(): JSONObject = JSONObject().put("code", code).put("msg", msg).put("hint", hint)
    }

    private val texts = mapOf(
        "E01" to ("Pas de connexion Internet" to "Vérifie le Wi-Fi ou la box, puis réessaie."),
        "E02" to ("Serveur du fournisseur introuvable" to "L'adresse du serveur est peut-être incorrecte, ou le fournisseur est hors service."),
        "E03" to ("Serveur du fournisseur injoignable" to "Le serveur ne répond pas ou refuse la connexion. Réessaie dans quelques minutes."),
        "E04" to ("Accès refusé par le fournisseur" to "Abonnement expiré, ou trop d'appareils connectés en même temps : ferme la lecture sur les autres appareils."),
        "E05" to ("Flux introuvable" to "Cette chaîne ou ce film n'existe plus chez le fournisseur. Actualise la playlist."),
        "E06" to ("Panne chez le fournisseur" to "Le serveur du fournisseur a un problème. Réessaie plus tard."),
        "E07" to ("Le flux ne démarre pas" to "Le serveur répond mais la vidéo ne vient pas : connexion trop lente, ou format non pris en charge."),
    )

    fun of(code: String): Result = texts[code]?.let { Result(code, it.first, it.second) } ?: Result(code, code, "")

    fun allJson(): JSONObject = JSONObject().also { o -> texts.keys.forEach { o.put(it, of(it).json()) } }

    private fun networkUp(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun internetUp(): Boolean = listOf("1.1.1.1" to 443, "8.8.8.8" to 53).any { (h, p) ->
        try { Socket().use { it.connect(InetSocketAddress(h, p), 3000) }; true } catch (_: Exception) { false }
    }

    /** À appeler hors du fil principal (accès réseau). */
    fun run(ctx: Context, urlIn: String): Result {
        val url = if (Stalker.isStalker(urlIn)) {
            try { Stalker.realUrl(urlIn) } catch (_: Exception) { return if (!networkUp(ctx)) of("E01") else of("E04") }
        } else urlIn
        if (!url.startsWith("http://") && !url.startsWith("https://")) return of("E05")
        if (!networkUp(ctx)) return of("E01")
        val client = Net.client.newBuilder().callTimeout(7, TimeUnit.SECONDS).build()
        return try {
            val req = okhttp3.Request.Builder().url(url).header("User-Agent", Net.userAgent).header("Range", "bytes=0-2047").build()
            client.newCall(req).execute().use { r ->
                when (val c = r.code) {
                    401, 403, 405, 458, 512, 513, 884 -> of("E04")
                    404, 410 -> of("E05")
                    else -> when {
                        c >= 500 -> of("E06")
                        c >= 400 -> of("E04")
                        else -> Result("OK", "Le serveur répond", "Chargement lent…")
                    }
                }
            }
        } catch (e: UnknownHostException) {
            if (!internetUp()) of("E01") else of("E02")
        } catch (e: IllegalArgumentException) {
            of("E05")
        } catch (e: Exception) {
            if (!internetUp()) of("E01") else of("E03")
        }
    }
}
