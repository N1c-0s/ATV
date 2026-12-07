package com.n1c0s.tvoila

import org.json.JSONArray

/** Chaînes transmises par l'interface, pour passer de l'une à l'autre dans le lecteur. */
object ChannelList {
    data class Ch(val url: String, val name: String, val hls: Boolean)

    @Volatile var items: List<Ch> = emptyList()
    @Volatile var index: Int = 0

    fun set(json: String, i: Int) {
        items = try {
            val a = JSONArray(json)
            List(a.length()) { k -> a.getJSONObject(k).let { Ch(it.optString("url"), it.optString("name"), it.optBoolean("hls")) } }
        } catch (_: Exception) { emptyList() }
        index = i.coerceIn(0, maxOf(0, items.size - 1))
    }

    fun clear() { items = emptyList(); index = 0 }
}
