package com.drivetube.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var mainContent: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var miniPlayer: View
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlay: ImageButton

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var injectScript = ""
    private var docStartSupported = false
    private var visible = false

    private val handler = Handler(Looper.getMainLooper())
    private var autoplayTries = 0
    private var pendingSeek: Double? = null

    private val stateListener: (PlayerState) -> Unit = { s ->
        renderMiniPlayer(s)
        maybeStartService(s)
        maybeApplySeek(s)
    }

    private val autoplayRunnable = object : Runnable {
        override fun run() {
            val s = PlayerBridge.state
            if (s.playing && !s.isAd) return
            if (autoplayTries++ >= 20) return
            PlayerBridge.autoplay()
            handler.postDelayed(this, 1500)
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webview)
        urlBar = findViewById(R.id.url_bar)
        progress = findViewById(R.id.progress)
        mainContent = findViewById(R.id.main_content)
        fullscreenContainer = findViewById(R.id.fullscreen_container)
        miniPlayer = findViewById(R.id.mini_player)
        miniTitle = findViewById(R.id.mini_title)
        miniArtist = findViewById(R.id.mini_artist)
        miniPlay = findViewById(R.id.mini_play)

        injectScript = assets.open("inject.js").bufferedReader().use { it.readText() }
        setupWebView()
        setupUi()
        PlayerBridge.addListener(stateListener)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> hideCustomView()
                    webView.canGoBack() -> webView.goBack()
                    // Keep playing in the background instead of closing, like a music app.
                    else -> moveTaskToBack(true)
                }
            }
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (!handleIntent(intent)) {
            if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
                load(Prefs.homeUrl)
            }
        }

        if (Prefs.autoplayEnabled && !Settings.canDrawOverlays(this)) {
            Snackbar.make(mainContent, "Finish setting up car autoplay", Snackbar.LENGTH_LONG)
                .setAction("Set up") { startActivity(Intent(this, SettingsActivity::class.java)) }
                .show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        // Deliberately NOT calling webView.onPause(): playback continues in the background.
        visible = false
        val s = PlayerBridge.state
        if (s.playing && !PlaybackService.running) PlaybackService.start(this)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        PlayerBridge.removeListener(stateListener)
        if (PlayerBridge.webView === webView) {
            PlayerBridge.webView = null
            PlayerBridge.reset()
        }
        PlaybackService.stop(this)
        webView.destroy()
        super.onDestroy()
    }

    // ---------------- WebView ----------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        PlayerBridge.webView = webView
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Look like regular Chrome so sites serve their normal mobile pages.
            userAgentString = userAgentString
                .replace("; wv", "")
                .replace(Regex("Version/\\d+(\\.\\d+)* "), "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(JsInterface(), "DriveTubeAndroid")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, injectScript, setOf("*"))
            docStartSupported = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!Prefs.adblockEnabled || request.isForMainFrame) return null
                return if (AdBlocker.shouldBlock(request.url)) AdBlocker.emptyResponse() else null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                return when (uri.scheme) {
                    "http", "https" -> false
                    "intent" -> {
                        handleIntentScheme(uri.toString())
                        true
                    }
                    else -> true // Don't hand off to other apps (e.g. "Open in the YouTube app").
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                showUrl(url)
                if (!docStartSupported) view.evaluateJavascript(injectScript, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!docStartSupported) view.evaluateJavascript(injectScript, null)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                showUrl(url)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                showCustomView(view, callback)
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }
    }

    private fun handleIntentScheme(uri: String) {
        try {
            val i = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
            val fallback = i.getStringExtra("browser_fallback_url")
            val target = fallback ?: i.dataString
            if (target != null && (target.startsWith("http://") || target.startsWith("https://"))) load(target)
        } catch (_: Exception) {
        }
    }

    private fun showUrl(url: String?) {
        if (!urlBar.hasFocus() && url != null) urlBar.setText(url)
    }

    private fun load(url: String) {
        handler.removeCallbacks(autoplayRunnable)
        PlayerBridge.reset()
        webView.loadUrl(url)
    }

    // ---------------- Fullscreen video ----------------

    private fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        fullscreenContainer.addView(view, FrameLayout.LayoutParams(-1, -1))
        fullscreenContainer.visibility = View.VISIBLE
        mainContent.visibility = View.GONE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun hideCustomView() {
        val v = customView ?: return
        fullscreenContainer.removeView(v)
        fullscreenContainer.visibility = View.GONE
        mainContent.visibility = View.VISIBLE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, true)
    }

    // ---------------- UI ----------------

    private fun setupUi() {
        findViewById<ImageButton>(R.id.btn_home).setOnClickListener { load(Prefs.homeUrl) }
        findViewById<ImageButton>(R.id.btn_library).setOnClickListener {
            startActivity(Intent(this, LibraryActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btn_menu).setOnClickListener { showMenu(it) }

        urlBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigateFromBar()
                true
            } else {
                false
            }
        }

        findViewById<ImageButton>(R.id.mini_prev).setOnClickListener { PlayerBridge.previous() }
        findViewById<ImageButton>(R.id.mini_next).setOnClickListener { PlayerBridge.next() }
        miniPlay.setOnClickListener { PlayerBridge.toggle() }
    }

    private fun navigateFromBar() {
        val text = urlBar.text.toString().trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            !text.contains(' ') && text.contains('.') -> "https://$text"
            else -> "https://m.youtube.com/results?search_query=" + Uri.encode(text)
        }
        urlBar.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlBar.windowToken, 0)
        load(url)
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.main_menu, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_home -> load(Prefs.homeUrl)
                R.id.action_music -> load(Prefs.MUSIC_HOME)
                R.id.action_save -> saveCurrent()
                R.id.action_library -> startActivity(Intent(this, LibraryActivity::class.java))
                R.id.action_forward -> if (webView.canGoForward()) webView.goForward()
                R.id.action_reload -> webView.reload()
                R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                R.id.action_exit -> {
                    PlayerBridge.pause()
                    PlaybackService.stop(this)
                    finishAndRemoveTask()
                }
            }
            true
        }
        popup.show()
    }

    private fun saveCurrent() {
        val raw = webView.url ?: return
        val url = if (MediaUrls.isMedia(raw)) MediaUrls.canonical(raw) else raw
        val s = PlayerBridge.state
        val title = s.title.takeIf { it.isNotBlank() && !s.isAd } ?: webView.title ?: url
        Prefs.addToLibrary(SavedItem(title, url))
        Toast.makeText(this, "Saved to Library", Toast.LENGTH_SHORT).show()
    }

    private fun showsPlayer(s: PlayerState): Boolean =
        s.hasMedia && (MediaUrls.isMedia(s.url) || (s.playing && !MediaUrls.isYouTube(s.url)))

    private fun renderMiniPlayer(s: PlayerState) {
        if (!showsPlayer(s)) {
            miniPlayer.visibility = View.GONE
            return
        }
        miniPlayer.visibility = View.VISIBLE
        miniTitle.text = if (s.isAd) "Skipping ad…" else s.title.ifBlank { "Now playing" }
        miniArtist.text = s.artist.ifBlank { Uri.parse(s.url).host ?: "" }
        miniPlay.setImageResource(if (s.playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun maybeStartService(s: PlayerState) {
        if (s.playing && visible && !PlaybackService.running && showsPlayer(s)) PlaybackService.start(this)
    }

    private fun maybeApplySeek(s: PlayerState) {
        val target = pendingSeek ?: return
        if (s.playing && !s.isAd && s.duration > 0) {
            pendingSeek = null
            if (target < s.duration - 10) PlayerBridge.seekTo(target)
        }
    }

    // ---------------- Intents & car autoplay ----------------

    private fun handleIntent(intent: Intent?): Boolean {
        intent ?: return false
        if (intent.getBooleanExtra(CarAutoplay.EXTRA_CAR, false)) {
            intent.removeExtra(CarAutoplay.EXTRA_CAR)
            startCarAutoplay()
            return true
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let {
                load(it)
                return true
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { Regex("https?://\\S+").find(it)?.value }
                ?.let {
                    load(it)
                    return true
                }
        }
        return false
    }

    private fun startCarAutoplay() {
        val s = PlayerBridge.state
        if (s.hasMedia && MediaUrls.isMedia(webView.url)) {
            beginAutoplay()
            return
        }
        val pick = Prefs.carPick
        val url: String?
        val seek: Double?
        if (Prefs.autoplaySource == Prefs.SOURCE_FAVORITE && pick != null) {
            url = pick.url
            seek = null
        } else {
            url = Prefs.lastUrl
            seek = Prefs.lastPosition.toDouble()
        }
        if (url == null) {
            Toast.makeText(this, "Play something first, then it will resume in the car", Toast.LENGTH_LONG).show()
            load(Prefs.homeUrl)
            return
        }
        pendingSeek = seek?.takeIf { it > 5 }
        load(url)
        beginAutoplay()
    }

    private fun beginAutoplay() {
        autoplayTries = 0
        handler.removeCallbacks(autoplayRunnable)
        handler.postDelayed(autoplayRunnable, 1500)
    }
}
