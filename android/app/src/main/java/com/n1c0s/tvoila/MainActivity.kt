package com.n1c0s.tvoila

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var lastBack = 0L

    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        fileCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val app = application as App
        app.server.onOpenFolder = {
            runOnUiThread {
                Toast.makeText(this, "Tes enregistrements sont dans Films › TVoila (application Fichiers ou Galerie)", Toast.LENGTH_LONG).show()
            }
        }

        root = FrameLayout(this)
        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#111418"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.setSupportZoom(false)
            isFocusable = true
            isFocusableInTouchMode = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) =
                    !request.url.toString().startsWith(app.server.address)
            }
            webChromeClient = Chrome()
            // Les vidéos s'ouvrent dans le lecteur natif d'Android.
            addJavascriptInterface(Bridge(), "AndroidPlayer")
        }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Android 15 affiche l'application « bord à bord » : on laisse la place aux barres système.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            if (fullView == null) v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            else v.setPadding(0, 0, 0, 0)
            insets
        }

        web.loadUrl(app.server.address + if (BuildConfig.IS_TV) "?tv=1" else if (BuildConfig.IS_QUEST) "?quest=1" else "")
        web.requestFocus()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullView != null) { fullCallback?.onCustomViewHidden(); exitFull(); return }
                web.evaluateJavascript("window.appBack ? appBack() : false") { r ->
                    if (r == "true") return@evaluateJavascript
                    // À l'accueil : deux appuis sur Retour pour quitter (évite de quitter par erreur)
                    val now = System.currentTimeMillis()
                    if (now - lastBack < 2500) finish()
                    else {
                        lastBack = now
                        Toast.makeText(this@MainActivity, "Appuie encore sur Retour pour quitter", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    /** Appelé par l'interface web : ouvre une vidéo dans le lecteur natif. */
    private inner class Bridge {
        /** Liste des chaînes pour zapper dans le lecteur natif. */
        @JavascriptInterface
        fun setChannels(json: String, index: Int) { ChannelList.set(json, index) }

        /** Épisodes suivants, pour enchaîner automatiquement (version TV). */
        @JavascriptInterface
        fun setQueue(json: String) { EpisodeQueue.set(json) }

        /** Bande-annonce : ouvre l'application YouTube (ou le navigateur). */
        @JavascriptInterface
        fun openYoutube(key: String) {
            val id = key.substringAfter("v=").substringAfterLast('/').substringBefore('&').substringBefore('?').trim()
            if (id.isEmpty()) return
            runOnUiThread {
                val app = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id"))
                val webIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))
                try { startActivity(app) } catch (_: Exception) {
                    try { startActivity(webIntent) } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, "Installe l'application YouTube pour voir la bande-annonce", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        @JavascriptInterface
        fun play(url: String, title: String, live: Boolean, hls: Boolean, startSec: Double, resumeKey: String) {
            if (!live) ChannelList.clear()
            runOnUiThread { PlayerActivity.start(this@MainActivity, url, title, live, hls, startSec, resumeKey) }
        }
    }

    /** Plein écran vidéo, sélection de fichier .m3u. */
    private inner class Chrome : WebChromeClient() {
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullView != null) { callback.onCustomViewHidden(); return }
            fullView = view
            fullCallback = callback
            root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            web.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }

        override fun onHideCustomView() = exitFull()

        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = cb
            return try { pickFile.launch("*/*"); true } catch (_: Exception) { fileCallback = null; false }
        }
    }

    private fun exitFull() {
        val v = fullView ?: return
        root.removeView(v)
        fullView = null
        fullCallback = null
        web.visibility = View.VISIBLE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        web.requestFocus()
    }

    /** Touche Menu de la télécommande : menu d'options (favori, lire, programme…) sur l'élément choisi. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_MENU && fullView == null) {
            if (event.action == android.view.KeyEvent.ACTION_UP) web.evaluateJavascript("window.openOptionsFocused && openOptionsFocused()", null)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        web.evaluateJavascript("window.appResumed && appResumed()", null)
    }

    override fun onDestroy() {
        (application as App).server.onOpenFolder = null
        web.destroy()
        super.onDestroy()
    }
}
