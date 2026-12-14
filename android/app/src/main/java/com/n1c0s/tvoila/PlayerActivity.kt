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
                if (state == Player.STATE_ENDED && !live) { savePosition(); finish() }
            }
        })

        fun mediaItem(u: String, name: String, isHls: Boolean) = MediaItem.Builder().setUri(u)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build())
            .apply { if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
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
                    titleView.visibility = View.VISIBLE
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (::errBox.isInitialized && errBox.visibility == View.VISIBLE) return super.onKeyDown(keyCode, event)
        val p = active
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
