package com.n1c0s.tvoila

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ArrayAdapter
import android.widget.ProgressBar
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import androidx.activity.OnBackPressedCallback
import org.json.JSONObject
import android.graphics.drawable.GradientDrawable
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import android.view.ContextThemeWrapper

/**
 * Lecteur vidéo natif d'Android (Media3 / ExoPlayer).
 * Lit HLS, TS, MP4, MKV ; choix de la piste audio et des sous-titres via le bouton ⚙ du lecteur ;
 * son Dolby (AC3, E-AC3, DTS) décodé par FFmpeg quand le téléphone ne le gère pas ;
 * envoi sur Chromecast (bouton en haut à droite).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        fun start(ctx: Context, url: String, title: String, live: Boolean, hls: Boolean, startSec: Double, resumeKey: String) {
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("url", url).putExtra("title", title)
                .putExtra("live", live).putExtra("hls", hls)
                .putExtra("start", startSec).putExtra("key", resumeKey))
        }
    }

    private var player: ExoPlayer? = null
    private var castPlayer: CastPlayer? = null
    private data class Src(val url: String, val name: String, val hls: Boolean)
    private var sources: List<Src> = emptyList()
    /** Lecteur actif : celui du téléphone, ou le Chromecast. */
    private val active: Player? get() = if (::view.isInitialized) view.player else player
    private lateinit var view: PlayerView
    private lateinit var titleView: TextView
    private var retried = false
    private lateinit var errBox: LinearLayout
    private lateinit var errTitle: TextView
    private lateinit var errText: TextView
    private var watchToken = 0
    private var live = false
    private var key = ""
    private var title = ""
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tv = BuildConfig.IS_TV
    // bandeau info du direct (version TV)
    private lateinit var infoPanel: LinearLayout
    private lateinit var chList: ListView
    private lateinit var infoName: TextView
    private lateinit var infoNow: TextView
    private lateinit var infoTime: TextView
    private lateinit var infoBar: ProgressBar
    private lateinit var infoDesc: TextView
    private lateinit var infoNext: TextView
    private var infoIndex = -1
    private data class Prog(val title: String, val desc: String, val start: Long, val stop: Long)
    private val epgCache = HashMap<String, Pair<Long, List<Prog>>>()
    private val hideInfoRun = Runnable { hideInfo() }
    // épisode suivant (version TV)
    private lateinit var nextBox: LinearLayout
    private lateinit var nextTitle: TextView
    private lateinit var nextCount: TextView
    private var countdown = 0
    private val tick = object : Runnable {
        override fun run() {
            if (!::nextBox.isInitialized || nextBox.visibility != View.VISIBLE) return
            countdown--
            if (countdown <= 0) playNext() else { nextCount.text = "Lecture dans $countdown s"; handler.postDelayed(this, 1000) }
        }
    }
    private val saver = object : Runnable {
        override fun run() { savePosition(); handler.postDelayed(this, 10_000) }
    }

    /** Mémorise la position (films et épisodes uniquement). */
    private fun savePosition() {
        val p = active ?: return
        if (live || key.isEmpty()) return
        val dur = if (p.duration == C.TIME_UNSET) 0.0 else p.duration / 1000.0
        val pos = if (p.playbackState == Player.STATE_ENDED) dur else p.currentPosition / 1000.0
        if (pos > 5) ResumeStore.put(this, key, pos, dur, title)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        title = intent.getStringExtra("title") ?: ""
        live = intent.getBooleanExtra("live", false)
        key = intent.getStringExtra("key") ?: url
        val start = intent.getDoubleExtra("start", 0.0)
        val hls = intent.getBooleanExtra("hls", false)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)

        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON) // FFmpeg si besoin
            .setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        player = p

        view = PlayerView(this).apply {
            this.player = p
            keepScreenOn = true
            setShowSubtitleButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowFastForwardButton(!live)
            setShowRewindButton(!live)
            controllerShowTimeoutMs = 3500
            setBackgroundColor(Color.BLACK)
        }
        titleView = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            setPadding(48, 36, 48, 12)
        }
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            titleView.visibility = v
        })

        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(titleView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(buildErrorBox(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Flux en direct coupé : on relance une fois.
                if (live && !retried) {
                    retried = true
                    p.prepare(); p.play()
                    return
                }
                diagnoseNow(explain(error))
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) { watchToken++; hideError(); titleView.text = currentTitle() }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) retried = false
                if (state == Player.STATE_ENDED && !live) {
                    savePosition()
                    if (tv && EpisodeQueue.items.isNotEmpty()) showNext() else finish()
                }
            }
        })

        val chans = ChannelList.items
        if (live && chans.size > 1 && chans.getOrNull(ChannelList.index)?.url == url) {
            // Chaînes en direct : toute la liste est chargée, pour zapper (boutons ⏮ ⏭ ou télécommande).
            sources = chans.map { Src(it.url, it.name, it.hls) }
            p.setMediaItems(chans.map { mediaItem(it.url, it.name, it.hls) }, ChannelList.index, 0)
            view.setShowNextButton(true); view.setShowPreviousButton(true)
            p.addListener(object : Player.Listener {
                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    ChannelList.index = p.currentMediaItemIndex
                    titleView.text = item?.mediaMetadata?.title ?: ""
                    if (tv) showInfo(false) else titleView.visibility = View.VISIBLE
                    retried = false
                    hideError(); startWatch()
                }
            })
        } else {
            sources = listOf(Src(url, title, hls))
            val item = mediaItem(url, title, hls)
            if (start > 0 && !live) p.setMediaItem(item, (start * 1000).toLong()) else p.setMediaItem(item)
        }
        p.prepare()
        if (!live) handler.postDelayed(saver, 10_000)
        startWatch()
        p.playWhenReady = true
        setupCast(root)
        if (tv) {
            root.addView(buildInfoPanel(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            root.addView(buildNextBox(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
                .apply { setMargins(0, 0, dp(40), dp(40)) })
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    ::infoPanel.isInitialized && infoPanel.visibility == View.VISIBLE -> hideInfo()
                    else -> finish()
                }
            }
        })
    }

    private fun mediaItem(u: String, name: String, isHls: Boolean) = MediaItem.Builder().setUri(u)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build())
        .apply { if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()

    // ------------------------------------------------------------ bandeau info du direct (TV)

    private fun label(sp: Float, color: String, bold: Boolean = false, lines: Int = 1) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(Color.parseColor(color))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        maxLines = lines; ellipsize = TextUtils.TruncateAt.END
    }

    private fun buildInfoPanel(): LinearLayout {
        chList = ListView(this).apply {
            divider = null; selector = ColorDrawable(Color.parseColor("#F3F5FA")); setDrawSelectorOnTop(false)
            isVerticalScrollBarEnabled = false
            setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { showChannelInfo(pos); bumpInfo() }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            })
            setOnItemClickListener { _, _, pos, _ -> zapTo(pos) }
        }
        infoName = label(15f, "#8D96AA", true)
        infoNow = label(26f, "#FFFFFF", true)
        infoTime = label(15f, "#C9CFDB")
        infoBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = ColorStateList.valueOf(Color.parseColor("#FF5C6C"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        }
        infoDesc = label(15f, "#AEB6C6", lines = 2)
        infoNext = label(15f, "#8D96AA")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            setPadding(dp(28), 0, 0, 0)
            addView(infoName); addView(infoNow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(infoTime, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            addView(infoBar, LinearLayout.LayoutParams(dp(260), dp(4)).apply { topMargin = dp(8) })
            addView(infoDesc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(infoNext, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            setPadding(dp(40), dp(80), dp(40), dp(32))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#000B0E14"), Color.parseColor("#E60B0E14"), Color.parseColor("#F50B0E14")))
            addView(chList, LinearLayout.LayoutParams(dp(300), dp(250)))
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            visibility = View.GONE
        }
        return infoPanel
    }

    private fun currentIndex(): Int {
        val p = active
        return if (p != null && p.mediaItemCount > 1) p.currentMediaItemIndex else ChannelList.index
    }

    /** OK sur une chaîne : programme + liste des chaînes ; en zappant : programme seul. */
    private fun showInfo(withList: Boolean) {
        if (!tv || !live || !::infoPanel.isInitialized) return
        val chans = ChannelList.items
        val idx = currentIndex()
        val list = withList && chans.size > 1
        chList.visibility = if (list) View.VISIBLE else View.GONE
        if (list) {
            if (chList.adapter == null || chList.adapter.count != chans.size) {
                chList.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, chans.map { "${it.num}   ${it.name}" }) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val v = super.getView(position, convertView, parent) as TextView
                        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); v.maxLines = 1; v.ellipsize = TextUtils.TruncateAt.END
                        v.setPadding(dp(16), dp(10), dp(16), dp(10))
                        val sel = parent is ListView && (parent.selectedItemPosition == position) && parent.hasFocus()
                        v.setTextColor(Color.parseColor(if (sel) "#0B0E14" else if (position == currentIndex()) "#4F9DFF" else "#E3E7EF"))
                        return v
                    }
                }
            }
            chList.setSelection(idx)
            chList.requestFocus()
        }
        view.hideController()
        titleView.visibility = View.GONE
        infoPanel.visibility = View.VISIBLE
        showChannelInfo(idx)
        bumpInfo(if (list) 10_000 else 4_500)
    }

    private fun bumpInfo(ms: Long = 10_000) {
        handler.removeCallbacks(hideInfoRun)
        handler.postDelayed(hideInfoRun, if (::chList.isInitialized && chList.visibility == View.VISIBLE) maxOf(ms, 10_000) else ms)
    }

    private fun hideInfo() {
        if (!::infoPanel.isInitialized) return
        handler.removeCallbacks(hideInfoRun)
        infoPanel.visibility = View.GONE
        view.requestFocus()
    }

    private fun zapTo(pos: Int) {
        val p = active ?: return
        if (pos in 0 until p.mediaItemCount && pos != p.currentMediaItemIndex) {
            p.seekTo(pos, 0); hideError(); p.prepare(); p.play()
        }
        chList.visibility = View.GONE
        view.requestFocus()
        showChannelInfo(pos)
        bumpInfo(4_500)
    }

    private fun hm(t: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(java.util.Date(t * 1000))

    private fun showChannelInfo(i: Int) {
        infoIndex = i
        if (::chList.isInitialized) (chList.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
        val ch = ChannelList.items.getOrNull(i)
        infoName.text = if (ch != null) "${ch.num}  ·  ${ch.name}".uppercase(java.util.Locale.FRANCE) else title.uppercase(java.util.Locale.FRANCE)
        if (ch == null || ch.epg.isEmpty()) { fillInfo(null, false); return }
        val c = epgCache[ch.epg]
        if (c != null && System.currentTimeMillis() - c.first < 10 * 60_000) { fillInfo(c.second, true); return }
        infoNow.text = ch.name; infoTime.text = "Chargement du programme…"; infoBar.visibility = View.INVISIBLE; infoDesc.text = ""; infoNext.text = ""
        val url = ch.epg
        Thread {
            val list = try {
                Net.get(url).use { r -> parseEpg(r.body?.string() ?: "") }
            } catch (_: Exception) { emptyList() }
            runOnUiThread {
                epgCache[url] = System.currentTimeMillis() to list
                if (infoIndex == i && !isFinishing) fillInfo(list, true)
            }
        }.start()
    }

    private fun parseEpg(body: String): List<Prog> {
        val a = try { JSONObject(body).optJSONArray("epg_listings") } catch (_: Exception) { null } ?: return emptyList()
        fun b64(s: String) = try { String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), Charsets.UTF_8) } catch (_: Exception) { s }
        return List(a.length()) { k -> a.getJSONObject(k) }.map {
            Prog(b64(it.optString("title")), b64(it.optString("description")),
                it.optString("start_timestamp").toLongOrNull() ?: 0L, it.optString("stop_timestamp").toLongOrNull() ?: 0L)
        }.filter { it.stop > 0 }.sortedBy { it.start }
    }

    private fun fillInfo(list: List<Prog>?, hasEpg: Boolean) {
        val now = System.currentTimeMillis() / 1000
        val cur = list?.firstOrNull { it.start <= now && it.stop > now }
        val nxt = list?.firstOrNull { it.start >= (cur?.stop ?: now) }
        val ch = ChannelList.items.getOrNull(infoIndex)
        infoNow.text = cur?.title ?: (ch?.name ?: title)
        infoTime.text = when {
            cur != null -> "● En direct  ·  ${hm(cur.start)} – ${hm(cur.stop)}"
            hasEpg -> "● En direct  ·  pas d'informations sur le programme"
            else -> "● En direct"
        }
        infoBar.visibility = if (cur != null) View.VISIBLE else View.INVISIBLE
        if (cur != null) infoBar.progress = ((now - cur.start) * 1000 / maxOf(1, cur.stop - cur.start)).toInt()
        infoDesc.text = cur?.desc ?: ""
        infoNext.text = if (nxt != null) "Ensuite : ${nxt.title}  ·  ${hm(nxt.start)}" else ""
    }

    // ------------------------------------------------------------ épisode suivant (TV)

    private fun buildNextBox(): LinearLayout {
        nextTitle = label(22f, "#FFFFFF", true, 2)
        nextCount = label(16f, "#C9CFDB")
        fun btn(text: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
            this.text = text; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(if (primary) Color.parseColor("#06121F") else Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.parseColor(if (primary) "#4F9DFF" else "#2C3647")) }
            setPadding(dp(24), dp(8), dp(24), dp(8))
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, f -> v.scaleX = if (f) 1.07f else 1f; v.scaleY = v.scaleX; v.alpha = if (f) 1f else 0.8f }
        }
        val now = btn("▶  Regarder maintenant", true) { playNext() }
        val back = btn("Retour", false) { finish() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(now); addView(back, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(14) })
        }
        nextBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(22), dp(28), dp(22))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.parseColor("#EE111418")); setStroke(dp(1), Color.parseColor("#2C3647")) }
            addView(label(14f, "#8D96AA", true).apply { text = "ÉPISODE SUIVANT" })
            addView(nextTitle, LinearLayout.LayoutParams(dp(420), -2).apply { topMargin = dp(6) })
            addView(nextCount, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4); bottomMargin = dp(16) })
            addView(row)
            visibility = View.GONE
        }
        return nextBox
    }

    private fun showNext() {
        val e = EpisodeQueue.items.firstOrNull() ?: return finish()
        view.hideController()
        nextTitle.text = e.title
        countdown = 10
        nextCount.text = "Lecture dans $countdown s"
        nextBox.visibility = View.VISIBLE
        (nextBox.getChildAt(3) as LinearLayout).getChildAt(0).requestFocus()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
    }

    private fun playNext() {
        handler.removeCallbacks(tick)
        val e = EpisodeQueue.items.firstOrNull() ?: return finish()
        EpisodeQueue.items = EpisodeQueue.items.drop(1)
        nextBox.visibility = View.GONE
        key = e.key.ifEmpty { e.url }
        title = e.title
        if (e.series.isNotEmpty()) ResumeStore.put(this, e.series, 1.0, 0.0, e.title)
        val r = ResumeStore.all(this).optJSONObject(key)
        val startMs = if (r != null && !r.optBoolean("done") && r.optDouble("pos", 0.0) > 30) ((r.optDouble("pos") - 3) * 1000).toLong() else 0L
        sources = listOf(Src(e.url, e.title, e.hls))
        val p = active ?: return finish()
        val item = if (p === castPlayer) castItem(sources[0]) else mediaItem(e.url, e.title, e.hls)
        p.setMediaItem(item, startMs)
        p.prepare(); p.play()
        titleView.text = title; titleView.visibility = View.VISIBLE
        retried = false
        hideError(); startWatch()
        view.requestFocus()
    }

    // ------------------------------------------------------------ diagnostic (codes E01 à E07)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildErrorBox(): LinearLayout {
        errTitle = TextView(this).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); gravity = Gravity.CENTER }
        errText = TextView(this).apply { setTextColor(Color.parseColor("#C9D2DE")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(18)) }
        fun btn(label: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(if (primary) Color.parseColor("#06121F") else Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(if (primary) "#4F9DFF" else "#2C3647")) }
            setPadding(dp(26), dp(10), dp(26), dp(10))
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, f -> v.scaleX = if (f) 1.08f else 1f; v.scaleY = v.scaleX; v.alpha = if (f) 1f else 0.85f }
        }
        val retry = btn("Réessayer", true) { retry() }
        val back = btn("Retour", false) { finish() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(retry); addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(16) })
        }
        errBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(36), dp(28), dp(36), dp(28))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.parseColor("#E6111418")); setStroke(dp(1), Color.parseColor("#2C3647")) }
            addView(errTitle); addView(errText); addView(row)
            visibility = View.GONE
        }
        return errBox
    }

    private fun currentTitle(): String = active?.currentMediaItem?.mediaMetadata?.title?.toString() ?: title

    private fun showError(code: String, msg: String, hint: String, detail: String?) {
        errTitle.text = "$code · $msg"
        errText.text = hint + (if (!detail.isNullOrEmpty()) "\n($detail)" else "")
        errBox.visibility = View.VISIBLE
        view.hideController()
        errBox.getChildAt(2)?.let { (it as LinearLayout).getChildAt(0).requestFocus() }
    }

    private fun hideError() { if (::errBox.isInitialized) errBox.visibility = View.GONE }

    private fun retry() {
        hideError()
        val p = active ?: return
        p.prepare(); p.play()
        startWatch()
    }

    /** Si la vidéo n'a pas démarré au bout de 5 s : diagnostic, puis code d'erreur (E07 seulement à 15 s si le serveur répond). */
    private fun startWatch() {
        val token = ++watchToken
        handler.postDelayed({
            if (token != watchToken || active?.isPlaying == true || view.player === castPlayer) return@postDelayed
            diagnose(token, null, softFirst = true)
        }, 5_000)
    }

    private fun diagnoseNow(detail: String) { diagnose(++watchToken, detail, softFirst = false) }

    private fun diagnose(token: Int, detail: String?, softFirst: Boolean) {
        val url = active?.currentMediaItem?.localConfiguration?.uri?.toString() ?: sources.firstOrNull()?.url ?: return
        titleView.visibility = View.VISIBLE
        titleView.text = currentTitle() + "\nVérification de la connexion…"
        Thread {
            val r = Diag.run(applicationContext, url)
            runOnUiThread {
                if (token != watchToken || isFinishing) return@runOnUiThread
                when {
                    r.code != "OK" -> showError(r.code, r.msg, r.hint, detail)
                    softFirst -> {   // le serveur répond : on laisse encore 10 s avant d'afficher E07
                        titleView.text = currentTitle() + "\nChargement lent…"
                        handler.postDelayed({
                            if (token == watchToken && active?.isPlaying != true) Diag.of("E07").let { showError(it.code, it.msg, it.hint, detail) }
                        }, 10_000)
                    }
                    else -> Diag.of("E07").let { showError(it.code, it.msg, it.hint, detail) }
                }
            }
        }.start()
    }

    // ------------------------------------------------------------ Chromecast

    /** Le Chromecast lit le flux lui-même : il faut un format qu'il comprend. */
    private fun castItem(src: Src): MediaItem {
        var u = src.url
        val low = u.substringBefore('?').lowercase()
        val mime = when {
            src.hls || low.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            // Xtream : la version HLS d'une chaîne en direct s'obtient en remplaçant .ts par .m3u8
            low.endsWith(".ts") && u.contains("/live/") -> { u = u.substringBeforeLast(".ts") + ".m3u8"; MimeTypes.APPLICATION_M3U8 }
            low.endsWith(".mp4") || low.endsWith(".m4v") -> MimeTypes.VIDEO_MP4
            low.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
            low.endsWith(".mkv") -> MimeTypes.VIDEO_MATROSKA
            else -> MimeTypes.VIDEO_MP2T
        }
        return MediaItem.Builder().setUri(u).setMimeType(mime)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(src.name).build()).build()
    }

    private fun setupCast(root: FrameLayout) {
        val ctx = try { CastContext.getSharedInstance(this) } catch (_: Throwable) { null } ?: return  // pas de Google Play Services
        val btn = MediaRouteButton(ContextThemeWrapper(this, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar))
        try { CastButtonFactory.setUpMediaRouteButton(applicationContext, btn) } catch (_: Throwable) { return }
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp.setMargins(0, 24, 24, 0)
        root.addView(btn, lp)
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            titleView.visibility = v; btn.visibility = v
        })
        val cp = CastPlayer(ctx)
        castPlayer = cp
        cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = switchTo(cp)
            override fun onCastSessionUnavailable() { player?.let { switchTo(it) } }
        })
        if (cp.isCastSessionAvailable) switchTo(cp)
    }

    private fun switchTo(target: Player) {
        val from = view.player ?: return
        if (from === target) return
        val idx = from.currentMediaItemIndex.coerceIn(0, maxOf(0, sources.size - 1))
        val pos = if (live) 0L else from.currentPosition
        val toCast = target === castPlayer
        val items = sources.map { if (toCast) castItem(it) else MediaItem.Builder().setUri(it.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(it.name).build())
            .apply { if (it.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build() }
        target.setMediaItems(items, idx, pos)
        target.playWhenReady = true
        target.prepare()
        from.stop()   // libère la connexion (beaucoup d'abonnements n'en autorisent qu'une)
        view.player = target
        titleView.visibility = View.VISIBLE
        titleView.text = if (toCast) "$title\n📺 Lecture sur le Chromecast" else title
    }

    private fun explain(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "le serveur refuse le flux (abonnement, ou trop de connexions)"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "connexion au serveur impossible"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "format du fichier non reconnu"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "format vidéo non pris en charge par cet appareil"
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "flux en retard, relance la chaîne"
        else -> e.errorCodeName
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::infoPanel.isInitialized && infoPanel.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN) bumpInfo(4_500)
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (::errBox.isInitialized && errBox.visibility == View.VISIBLE) return super.onKeyDown(keyCode, event)
        if (::nextBox.isInitialized && nextBox.visibility == View.VISIBLE) return super.onKeyDown(keyCode, event)
        val p = active
        // Version TV : OK sur une chaîne → bandeau avec le programme et la liste des chaînes.
        if (tv && live && !view.isControllerFullyVisible && infoPanel.visibility != View.VISIBLE &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_INFO || keyCode == KeyEvent.KEYCODE_GUIDE)) {
            showInfo(true); return true
        }
        // Zapping : touches chaîne +/- toujours, flèches haut/bas quand les contrôles sont cachés.
        if (p != null && live && p.mediaItemCount > 1) {
            val hidden = !view.isControllerFullyVisible
            when {
                keyCode == KeyEvent.KEYCODE_CHANNEL_UP || (hidden && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) -> { zap(1); return true }
                keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || (hidden && keyCode == KeyEvent.KEYCODE_DPAD_UP) -> { zap(-1); return true }
            }
        }
        // Télécommande : OK ou flèches affichent les contrôles.
        if (!view.isControllerFullyVisible && keyCode in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            view.showController(); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun zap(d: Int) {
        val p = active ?: return
        val n = p.mediaItemCount
        p.seekTo((p.currentMediaItemIndex + d + n) % n, 0)
        hideError()
        p.prepare(); p.play()
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        if (view.player !== castPlayer) player?.pause()   // le Chromecast continue quand on quitte l'écran
    }

    override fun onDestroy() {
        watchToken++
        handler.removeCallbacksAndMessages(null)
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        player?.release()
        player = null
        super.onDestroy()
    }
}
