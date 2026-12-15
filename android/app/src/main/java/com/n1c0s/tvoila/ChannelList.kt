package com.n1c0s.tvoila

import org.json.JSONArray

/** Chaînes transmises par l'interface, pour passer de l'une à l'autre dans le lecteur. */
object ChannelList {
    /** epg : adresse du programme Xtream de la chaîne (vide si aucun). */
    data class Ch(val url: String, val name: String, val hls: Boolean, val epg: String = "", val num: Int = 0)

    @Volatile var items: List<Ch> = emptyList()
    @Volatile var index: Int = 0

    fun set(json: String, i: Int) {
        items = try {
            val a = JSONArray(json)
            List(a.length()) { k -> a.getJSONObject(k).let { Ch(it.optString("url"), it.optString("name"), it.optBoolean("hls"), it.optString("epg"), k + 1) } }
        } catch (_: Exception) { emptyList() }
        index = i.coerceIn(0, maxOf(0, items.size - 1))
    }

    fun clear() { items = emptyList(); index = 0 }
}

/** Épisodes qui suivent celui qu'on lance (lecture automatique de l'épisode suivant, version TV). */
object EpisodeQueue {
    data class Ep(val url: String, val title: String, val hls: Boolean, val key: String, val series: String)

    @Volatile var items: List<Ep> = emptyList()

    fun set(json: String) {
        items = try {
            val a = JSONArray(json)
            List(a.length()) { k -> a.getJSONObject(k).let { Ep(it.optString("url"), it.optString("title"), it.optBoolean("hls"), it.optString("key"), it.optString("series")) } }
        } catch (_: Exception) { emptyList() }
    }

    fun clear() { items = emptyList() }
}
