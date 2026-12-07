package com.n1c0s.tvoila

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Enregistrements de flux (équivalent de la partie « enregistrements » de main.go). */
class Recorder(private val ctx: Context) {

    class Rec(val id: Long, val name: String, val path: String, val started: String) {
        val bytes = AtomicLong(0)
        @Volatile var running = true
        @Volatile var error = ""
        @Volatile var cancelled = false
        val call = AtomicReference<Call?>(null)

        fun toJson() = JSONObject()
            .put("id", id).put("name", name).put("path", path)
            .put("bytes", bytes.get()).put("running", running)
            .put("error", error).put("started", started)
    }

    private val recs = mutableListOf<Rec>()
    private var seq = 0L
    var onChange: ((active: Int) -> Unit)? = null

    @Synchronized fun list(): JSONArray = JSONArray().also { a -> recs.forEach { a.put(it.toJson()) } }
    @Synchronized fun active(): Int = recs.count { it.running }
    @Synchronized fun isRunning(id: Long): Boolean = recs.any { it.id == id && it.running }

    @Synchronized fun stop(id: Long) {
        recs.find { it.id == id }?.let { it.cancelled = true; it.call.get()?.cancel() }
    }

    private fun safeName(s: String): String {
        var n = s.replace(Regex("[^\\p{L}\\p{N} ._-]+"), " ").trim()
        if (n.length > 60) n = n.substring(0, 60)
        return n.ifEmpty { "flux" }
    }

    fun start(name: String, src: String): Rec {
        val low = src.substringBefore('?').lowercase()
        val ext = listOf(".mp4", ".mkv", ".avi", ".mov", ".webm").firstOrNull { low.endsWith(it) } ?: ".ts"
        val file = safeName(name) + " " + SimpleDateFormat("yyyy-MM-dd HH'h'mm'm'ss", Locale.FRANCE).format(Date()) + ext
        val (out, uri, shown) = openOutput(file, ext)
        val rec: Rec
        synchronized(this) {
            rec = Rec(++seq, name, shown, SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date()))
            recs.add(0, rec)
        }
        onChange?.invoke(active())
        thread(name = "rec-${rec.id}") {
            try {
                out.use { record(rec, src, it) }
            } catch (e: Throwable) {
                if (!rec.cancelled) rec.error = if (e is java.io.IOException) Net.friendly(e) else (e.message ?: "erreur")
            } finally {
                finishOutput(uri)
                rec.running = false
                onChange?.invoke(active())
            }
        }
        return rec
    }

    // ---------------------------------------------------------- fichiers

    private fun openOutput(name: String, ext: String): Triple<OutputStream, Uri?, String> {
        val mime = when (ext) { ".mp4" -> "video/mp4"; ".mkv" -> "video/x-matroska"; ".webm" -> "video/webm"; else -> "video/mp2t" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TVoila")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
                ?: throw IllegalStateException("impossible de créer le fichier")
            val os = ctx.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("impossible d'écrire le fichier")
            return Triple(os, uri, "Films/TVoila/$name")
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "TVoila")
        dir.mkdirs()
        val f = File(dir, name)
        return Triple(FileOutputStream(f), null, f.absolutePath)
    }

    private fun finishOutput(uri: Uri?) {
        if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (_: Throwable) {}
        }
    }

    // ---------------------------------------------------------- téléchargement

    private fun copy(rec: Rec, input: java.io.InputStream, out: OutputStream) {
        val buf = ByteArray(64 * 1024)
        while (!rec.cancelled) {
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            rec.bytes.addAndGet(r.toLong())
        }
    }

    private fun record(rec: Rec, src: String, out: OutputStream) {
        val call = Net.newCall(src)
        rec.call.set(call)
        call.execute().use { resp ->
            if (resp.code >= 400) throw IllegalStateException(Net.friendlyStatus(resp.code))
            val input = BufferedInputStream(resp.body!!.byteStream(), 64 * 1024)
            val peek = Net.peek(input)
            if (!Net.looksLikeM3U8(src, resp.header("Content-Type"), peek)) {
                copy(rec, input, out) // flux direct (TS, MP4…)
                return
            }
            val body = Net.readAll(input)
            recordHLS(rec, body, resp.request.url.toString(), out)
        }
    }

    /** Télécharge les segments HLS dans l'ordre et les met bout à bout. */
    private fun recordHLS(rec: Rec, first: String, firstBase: String, out: OutputStream) {
        var body = first
        var base = firstBase
        if (body.contains("#EXT-X-STREAM-INF")) { // playlist maître : meilleure qualité
            val lines = body.split("\n")
            var best = ""; var bestBw = -1L
            lines.forEachIndexed { i, l ->
                if (l.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                    val next = lines.drop(i + 1).map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                    if (next != null && bw > bestBw) { best = Net.resolve(base, next); bestBw = bw }
                }
            }
            if (best.isEmpty()) throw IllegalStateException("playlist HLS sans flux")
            base = best; body = ""
        }
        val seen = LinkedHashSet<String>()
        while (!rec.cancelled) {
            if (body.isEmpty()) {
                val c = Net.newCall(base); rec.call.set(c)
                c.execute().use { r -> body = r.body?.string() ?: ""; base = r.request.url.toString() }
            }
            if (body.contains("#EXT-X-KEY") && !body.contains("METHOD=NONE"))
                throw IllegalStateException("ce flux est chiffré, il ne peut pas être enregistré")
            val target = Regex("#EXT-X-TARGETDURATION:(\\d+)").find(body)?.groupValues?.get(1)?.toDoubleOrNull() ?: 6.0
            Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(body)?.let { m ->
                val u = Net.resolve(base, m.groupValues[1])
                if (seen.add(u)) segment(rec, u, out)
            }
            for (l in body.split("\n")) {
                val t = l.trim()
                if (t.isEmpty() || t.startsWith("#")) continue
                val u = Net.resolve(base, t)
                if (!seen.add(u)) continue
                if (seen.size > 2000) seen.remove(seen.first())
                try { segment(rec, u, out) } catch (e: java.io.IOException) { if (rec.cancelled) return }
                if (rec.cancelled) return
            }
            if (body.contains("#EXT-X-ENDLIST")) return // vidéo à la demande terminée
            body = ""
            val until = System.currentTimeMillis() + (target * 500).toLong()
            while (!rec.cancelled && System.currentTimeMillis() < until) Thread.sleep(200)
        }
    }

    private fun segment(rec: Rec, url: String, out: OutputStream) {
        val c = Net.newCall(url); rec.call.set(c)
        c.execute().use { r ->
            if (r.code >= 400) throw java.io.IOException("segment : code ${r.code}")
            copy(rec, r.body!!.byteStream(), out)
        }
    }
}
