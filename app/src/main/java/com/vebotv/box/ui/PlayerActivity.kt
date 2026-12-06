package com.vebotv.box.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.vebotv.box.R
import com.vebotv.box.data.AppPrefs
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var playerWebView: WebView
    private lateinit var exoPlayerView: PlayerView
    private lateinit var topOverlayBar: LinearLayout
    private lateinit var tvOverlayTitle: TextView
    private lateinit var btnSwitchMode: TextView
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var tvLoadingHint: TextView

    private var exoPlayer: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var matchUrl: String = ""
    private var matchTitle: String = ""
    private val detectedStreams = mutableListOf<StreamCandidate>()
    private var currentStreamIndex = 0
    private var usingCleanWebVideoMode = false

    data class StreamCandidate(
        val url: String,
        val referer: String,
        val origin: String
    )

    private val hideOverlayRunnable = Runnable {
        topOverlayBar.visibility = View.GONE
    }

    private val fallbackToCleanVideoRunnable = Runnable {
        if (detectedStreams.isEmpty() && !isFinishing) {
            activateCleanWebVideoOnlyMode()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        setContentView(R.layout.activity_player)

        matchTitle = intent.getStringExtra(EXTRA_MATCH_TITLE) ?: "Trực tiếp bóng đá"
        matchUrl = intent.getStringExtra(EXTRA_MATCH_URL).orEmpty()

        playerWebView = findViewById(R.id.playerWebView)
        exoPlayerView = findViewById(R.id.exoPlayerView)
        topOverlayBar = findViewById(R.id.topOverlayBar)
        tvOverlayTitle = findViewById(R.id.tvOverlayTitle)
        btnSwitchMode = findViewById(R.id.btnSwitchMode)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        tvLoadingHint = findViewById(R.id.tvLoadingHint)

        tvOverlayTitle.text = matchTitle

        btnSwitchMode.setOnClickListener {
            cyclePlaybackMode()
        }

        setupSnifferAndCleanVideoWebView()
        if (matchUrl.isNotEmpty()) {
            playerWebView.loadUrl(matchUrl)
            mainHandler.postDelayed(fallbackToCleanVideoRunnable, 10500L)
        } else {
            finish()
        }

        scheduleHideOverlay()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupSnifferAndCleanVideoWebView() {
        playerWebView.setBackgroundColor(Color.BLACK)
        val s = playerWebView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        s.userAgentString = AppPrefs.DESKTOP_USER_AGENT
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = false

        playerWebView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean = false
        }

        playerWebView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString().orEmpty()
                if (isDirectVideoStreamUrl(reqUrl)) {
                    val headers = request?.requestHeaders.orEmpty()
                    val referer = headers["Referer"] ?: matchUrl
                    val origin = headers["Origin"] ?: extractOrigin(matchUrl)
                    mainHandler.post {
                        onStreamUrlDetected(StreamCandidate(reqUrl, referer, origin))
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                view?.evaluateJavascript(JS_CLEAN_CHAT_AND_AUTOPLAY, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(JS_CLEAN_CHAT_AND_AUTOPLAY, null)
                mainHandler.postDelayed({
                    view?.evaluateJavascript(JS_CLEAN_CHAT_AND_AUTOPLAY, null)
                }, 1800L)
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                handler?.proceed()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val target = request?.url?.toString().orEmpty()
                val baseHost = extractHost(matchUrl)
                val targetHost = extractHost(target)
                return baseHost.isNotEmpty() && targetHost.isNotEmpty() && !targetHost.contains(baseHost)
            }
        }
    }

    private fun isDirectVideoStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("doubleclick") || lower.contains("googlesyndication") || lower.contains("vast")) {
            return false
        }
        return lower.contains(".m3u8") || lower.contains(".flv") || lower.contains(".mpd")
    }

    private fun onStreamUrlDetected(candidate: StreamCandidate) {
        if (isFinishing) return
        val alreadyExists = detectedStreams.any { it.url == candidate.url }
        if (!alreadyExists) {
            detectedStreams.add(candidate)
        }
        if (exoPlayer == null && !usingCleanWebVideoMode) {
            mainHandler.removeCallbacks(fallbackToCleanVideoRunnable)
            currentStreamIndex = 0
            startExoPlayer(detectedStreams[0])
        }
    }

    private fun startExoPlayer(stream: StreamCandidate) {
        usingCleanWebVideoMode = false
        try {
            playerWebView.stopLoading()
            playerWebView.loadUrl("about:blank")
            playerWebView.visibility = View.GONE
        } catch (_: Exception) {
        }

        releaseExoPlayer()

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        val defaultHeaders = mutableMapOf(
            "User-Agent" to AppPrefs.DESKTOP_USER_AGENT,
            "Referer" to stream.referer
        )
        if (stream.origin.isNotEmpty()) {
            defaultHeaders["Origin"] = stream.origin
        }

        val dataSourceFactory = OkHttpDataSource.Factory(httpClient)
            .setUserAgent(AppPrefs.DESKTOP_USER_AGENT)
            .setDefaultRequestProperties(defaultHeaders)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()

        exoPlayer = player
        exoPlayerView.player = player
        exoPlayerView.visibility = View.VISIBLE
        loadingOverlay.visibility = View.VISIBLE
        tvLoadingHint.text = "Đang mở video trực tiếp toàn màn hình..."

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    loadingOverlay.visibility = View.GONE
                } else if (playbackState == Player.STATE_BUFFERING) {
                    loadingOverlay.visibility = View.VISIBLE
                    tvLoadingHint.text = "Đang đệm luồng trực tiếp..."
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (currentStreamIndex + 1 < detectedStreams.size) {
                    currentStreamIndex++
                    startExoPlayer(detectedStreams[currentStreamIndex])
                } else {
                    activateCleanWebVideoOnlyMode(reloadUrl = true)
                }
            }
        })

        player.setMediaItem(MediaItem.fromUri(stream.url))
        player.prepare()
        player.playWhenReady = true
        scheduleHideOverlay()
    }

    private fun activateCleanWebVideoOnlyMode(reloadUrl: Boolean = false) {
        usingCleanWebVideoMode = true
        releaseExoPlayer()
        exoPlayerView.visibility = View.GONE

        playerWebView.visibility = View.VISIBLE
        playerWebView.alpha = 1.0f
        if (reloadUrl) {
            playerWebView.loadUrl(matchUrl)
        }
        playerWebView.evaluateJavascript(JS_ISOLATE_VIDEO_FULLSCREEN, null)
        mainHandler.postDelayed({
            playerWebView.evaluateJavascript(JS_ISOLATE_VIDEO_FULLSCREEN, null)
            loadingOverlay.visibility = View.GONE
        }, 1500L)
        scheduleHideOverlay()
    }

    private fun cyclePlaybackMode() {
        if (!usingCleanWebVideoMode && detectedStreams.size > 1 && currentStreamIndex + 1 < detectedStreams.size) {
            currentStreamIndex++
            startExoPlayer(detectedStreams[currentStreamIndex])
        } else if (!usingCleanWebVideoMode) {
            activateCleanWebVideoOnlyMode(reloadUrl = true)
        } else if (detectedStreams.isNotEmpty()) {
            currentStreamIndex = 0
            startExoPlayer(detectedStreams[0])
        } else {
            playerWebView.evaluateJavascript(JS_ISOLATE_VIDEO_FULLSCREEN, null)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO -> {
                    showTopOverlay()
                }
                KeyEvent.KEYCODE_BACK -> {
                    finish()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showTopOverlay() {
        topOverlayBar.visibility = View.VISIBLE
        btnSwitchMode.requestFocus()
        scheduleHideOverlay()
    }

    private fun scheduleHideOverlay() {
        mainHandler.removeCallbacks(hideOverlayRunnable)
        mainHandler.postDelayed(hideOverlayRunnable, 4500L)
    }

    private fun extractOrigin(url: String): String {
        return try {
            val u = android.net.Uri.parse(url)
            "${u.scheme}://${u.host}"
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractHost(url: String): String {
        return try {
            android.net.Uri.parse(url).host.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun hideSystemBars() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun releaseExoPlayer() {
        exoPlayer?.let {
            it.stop()
            it.release()
        }
        exoPlayer = null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        releaseExoPlayer()
        try {
            playerWebView.stopLoading()
            playerWebView.loadUrl("about:blank")
            playerWebView.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MATCH_TITLE = "extra_match_title"
        const val EXTRA_MATCH_URL = "extra_match_url"

        // Tắt hoàn toàn khung chat bình luận chữ, banner và tự động bấm Play (ES5 chuẩn Android 7+)
        private val JS_CLEAN_CHAT_AND_AUTOPLAY = """
            (function() {
                try {
                    var styleId = '__vebo_clean_css';
                    if (!document.getElementById(styleId)) {
                        var st = document.createElement('style');
                        st.id = styleId;
                        st.innerHTML = '#chat, .chat, .chat-box, .box-chat, [class*="chat"], [id*="chat"], ' +
                            '.comment, .comments, [class*="comment"], .marquee, [class*="banner"], ' +
                            '.popup, .modal-ads, [class*="ads"], header, footer, nav, aside { ' +
                            'display: none !important; visibility: hidden !important; width: 0 !important; height: 0 !important; } ' +
                            'body { background: #000 !important; overflow: hidden !important; }';
                        document.head.appendChild(st);
                    }
                    var playBtns = document.querySelectorAll('.vjs-big-play-button, .jw-icon-playback, [class*="play-btn"], button[aria-label*="Play"]');
                    for (var i = 0; i < playBtns.length; i++) {
                        try { playBtns[i].click(); } catch(e){}
                    }
                    var vids = document.querySelectorAll('video');
                    for (var j = 0; j < vids.length; j++) {
                        try {
                            vids[j].muted = false;
                            var p = vids[j].play();
                            if (p && p['catch']) {
                                p['catch'](function() {});
                            }
                        } catch(e){}
                    }
                } catch(e) {}
            })();
        """.trimIndent()

        // Chế độ dự phòng: Chỉ phóng duy nhất khung trình chiếu video tràn 100% màn hình TV, ẩn toàn bộ bình luận chữ
        private val JS_ISOLATE_VIDEO_FULLSCREEN = """
            (function() {
                try {
                    var playerEl = document.querySelector('video') ||
                                   document.querySelector('iframe[src*="player"], iframe[src*="live"], iframe[src*="embed"], .player-wrapper iframe, #player iframe') ||
                                   document.querySelector('#player, .video-player, .player-container, [class*="player-box"]');
                    if (playerEl) {
                        var curr = playerEl;
                        while (curr && curr !== document.body && curr.parentElement) {
                            var children = curr.parentElement.children;
                            for (var i = 0; i < children.length; i++) {
                                var sib = children[i];
                                if (sib !== curr && sib.tagName !== 'STYLE' && sib.tagName !== 'SCRIPT') {
                                    sib.style.setProperty('display', 'none', 'important');
                                }
                            }
                            curr.style.setProperty('width', '100vw', 'important');
                            curr.style.setProperty('height', '100vh', 'important');
                            curr.style.setProperty('max-width', '100vw', 'important');
                            curr.style.setProperty('max-height', '100vh', 'important');
                            curr.style.setProperty('margin', '0', 'important');
                            curr.style.setProperty('padding', '0', 'important');
                            curr = curr.parentElement;
                        }
                        playerEl.style.setProperty('position', 'fixed', 'important');
                        playerEl.style.setProperty('top', '0', 'important');
                        playerEl.style.setProperty('left', '0', 'important');
                        playerEl.style.setProperty('width', '100vw', 'important');
                        playerEl.style.setProperty('height', '100vh', 'important');
                        playerEl.style.setProperty('z-index', '2147483647', 'important');
                        playerEl.style.setProperty('background', '#000', 'important');
                        if (playerEl.tagName === 'VIDEO') {
                            playerEl.muted = false;
                            try { playerEl.play(); } catch(e){}
                        }
                    }
                } catch(e) {}
            })();
        """.trimIndent()
    }
}
