package cz.jonas.bakaplus

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor
import androidx.core.net.toUri

class MainActivity : AppCompatActivity() {

    private lateinit var webViewContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var splashOverlay: View
    private lateinit var splashSpinner: SplashSpinnerSurfaceView
    private var isWebViewInitialized = false
    private var isActivityResumed = false
    private var isPageLoaded = false
    private var isSplashDismissed = false
    private var hasNavigatedPastRoot = false
    private var isOfflineErrorShown = false
    private var loadingOfflineFallback = false
    private var triedCacheFallback = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var splashFallbackRunnable: Runnable? = null
    private var pendingDeepLinkUrl: String? = null

    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var networkCallback: ConnectivityManager.NetworkCallback

    private val appUrl = "https://baka.hyperlandia.cz"

    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        filePathCallback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        )
        filePathCallback = null
    }

    private val importBackupLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri ->
                try {
                    val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    if (content != null) {
                        val encodedContent = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                        webView.post {
                            webView.evaluateJavascript("if(window.onBackupLoaded) window.onBackupLoaded('$encodedContent');", null)
                        }
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "Chyba při čtení souboru", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.setBackgroundColor(Color.BLACK)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    this.display
                } else {
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay
                }
                val supportedModes = display?.supportedModes
                val currentMode = display?.mode
                if (supportedModes != null && currentMode != null) {
                    val bestMode = supportedModes
                        .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
                        .maxByOrNull { it.refreshRate }
                    if (bestMode != null && bestMode.modeId != currentMode.modeId) {
                        val params = window.attributes
                        params.preferredDisplayModeId = bestMode.modeId
                        window.attributes = params
                    }
                }
            } catch (_: Exception) {}
        }

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        setContentView(R.layout.activity_main)

        webViewContainer = findViewById(R.id.webViewContainer)
        splashOverlay = findViewById(R.id.splashOverlay)
        splashSpinner = findViewById(R.id.splashSpinner)
        val rootLayout: View = findViewById(R.id.main)

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
            insets
        }

        extractDeepLinkUrl(intent)?.let { deepLink ->
            pendingDeepLinkUrl = deepLink
            intent?.data = null
        }

        BakaPlusApp.runWhenWebViewReady(mainHandler) {
            if (!isFinishing && !isDestroyed) {
                splashOverlay.post {
                    if (!isFinishing && !isDestroyed) {
                        initWebView()
                    }
                }
            }
        }

        val safetyFallback = Runnable { dismissSplashOverlay() }
        splashFallbackRunnable = safetyFallback
        mainHandler.postDelayed(safetyFallback, 4000)

        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isWebViewInitialized && webView.canGoBack() && !isOfflineErrorShown) {
                    webView.goBack()
                } else if (isWebViewInitialized) {
                    webView.evaluateJavascript("if (window.onAndroidBackPressed) window.onAndroidBackPressed();", null)
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, callback)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                createNotificationChannel()
                LessonAlarmScheduler.scheduleFromPrefs(this)
            }
        }, 1200)
    }

    private fun getInitialUrl(): String {
        val prefs = getSharedPreferences("BakaPlusPrefs", Context.MODE_PRIVATE)
        return if (prefs.getBoolean("isLoggedIn", false)) "$appUrl/dashboard" else appUrl
    }

    private fun initWebView() {
        if (isWebViewInitialized || isFinishing || isDestroyed) return
        webView = WebView(this)
        isWebViewInitialized = true
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        webView.setBackgroundColor(Color.BLACK)
        webView.alpha = 0f
        webViewContainer.addView(webView)

        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus(View.FOCUS_DOWN)
        webView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (!v.hasFocus()) {
                    v.requestFocus()
                }
            }
            false
        }

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.setNeedInitialFocus(false)
        webView.addJavascriptInterface(WebAppInterface(this), "AndroidApp")
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.textZoom = 100
        settings.setSupportMultipleWindows(false)
        settings.javaScriptCanOpenWindowsAutomatically = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            settings.offscreenPreRaster = false
        }

        val defaultUserAgent = settings.userAgentString
        val appVersion = packageManager.getPackageInfo(packageName, 0).versionName
        settings.userAgentString = "$defaultUserAgent BakaPlus/$appVersion"

        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        settings.cacheMode = if (isNetworkAvailable()) {
            WebSettings.LOAD_DEFAULT
        } else {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        }

        setupNetworkCallback()

        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            try {
                if (url.startsWith("blob:")) {
                    val jsCode = """
                        var xhr = new XMLHttpRequest();
                        xhr.open('GET', '$url', true);
                        xhr.responseType = 'blob';
                        xhr.onload = function(e) {
                            if (this.status == 200) {
                                var blob = this.response;
                                var reader = new FileReader();
                                reader.readAsDataUrl(blob);
                                reader.onloadend = function() {
                                    var base64data = reader.result;
                                    Android.processBase64Data(base64data, '$contentDisposition', '$mimetype');
                                }
                            }
                        };
                        xhr.send();
                    """.trimIndent()
                    webView.evaluateJavascript(jsCode, null)
                } else if (url.startsWith("data:")) {

                } else {
                    val request = DownloadManager.Request(url.toUri())
                    request.setMimeType(mimetype)
                    val cookies = android.webkit.CookieManager.getInstance().getCookie(url)
                    request.addRequestHeader("cookie", cookies)
                    request.addRequestHeader("User-Agent", userAgent)
                    request.setDescription("Stahování rozvrhu")
                    request.setTitle(URLUtil.guessFileName(url, contentDisposition, mimetype))
                    request.allowScanningByMediaScanner()
                    request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, contentDisposition, mimetype))

                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)
                    Toast.makeText(applicationContext, "Stahování začalo", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(applicationContext, "Chyba při stahování", Toast.LENGTH_LONG).show()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (loadingOfflineFallback) {
                    loadingOfflineFallback = false
                } else {
                    isOfflineErrorShown = false
                }
                val parsedPath = url?.toUri()?.path?.trimEnd('/') ?: ""
                if (parsedPath.isNotEmpty() && parsedPath != "/") {
                    hasNavigatedPastRoot = true
                    splashFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (url != "about:blank" && !isOfflineErrorShown && !isSplashDismissed) {
                    val parsedPath = url?.toUri()?.path?.trimEnd('/') ?: ""
                    if (parsedPath.isNotEmpty() && parsedPath != "/") {
                        splashFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                        val fallback = Runnable { dismissSplashOverlay() }
                        splashFallbackRunnable = fallback
                        mainHandler.postDelayed(fallback, 180L)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != "about:blank" && !isOfflineErrorShown) {
                    isPageLoaded = true
                    triedCacheFallback = false
                    if (!isSplashDismissed) {
                        val parsedPath = url?.toUri()?.path?.trimEnd('/') ?: ""
                        val isRootRoute = parsedPath.isEmpty() || parsedPath == "/"
                        val delayMs = if (isRootRoute && !hasNavigatedPastRoot) 650L else 250L
                        splashFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                        val fallback = Runnable { dismissSplashOverlay() }
                        splashFallbackRunnable = fallback
                        mainHandler.postDelayed(fallback, delayMs)
                    }
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)

                if (request?.isForMainFrame == true) {
                    if (!triedCacheFallback && webView.settings.cacheMode != WebSettings.LOAD_CACHE_ELSE_NETWORK) {
                        triedCacheFallback = true
                        webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                        webView.loadUrl(request.url?.toString() ?: getInitialUrl())
                        return
                    }
                    isOfflineErrorShown = true
                    loadingOfflineFallback = true
                    isSplashDismissed = true
                    splashFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                    splashFallbackRunnable = null
                    splashOverlay.animate().cancel()
                    stopSplashSpinner()
                    splashSpinner.visibility = View.GONE
                    if (isWebViewInitialized) webView.alpha = 1f
                    splashOverlay.alpha = 0f
                    splashOverlay.visibility = View.GONE
                    val retryUrl = getInitialUrl()
                    val offlineHtml = """
                        <!doctype html>
                        <html lang="cs">
                            <head>
                                <meta charset="utf-8" />
                                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover" />
                                <style>
                                    * { box-sizing: border-box; margin: 0; padding: 0; -webkit-tap-highlight-color: transparent; }
                                    html, body {
                                        width: 100%;
                                        height: 100%;
                                        background: #000000;
                                        color: #ffffff;
                                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                                    }
                                    body {
                                        display: flex;
                                        align-items: center;
                                        justify-content: center;
                                        padding: 24px;
                                    }
                                    .card {
                                        width: 100%;
                                        max-width: 300px;
                                        display: flex;
                                        flex-direction: column;
                                        align-items: center;
                                        text-align: center;
                                    }
                                    .icon {
                                        width: 56px;
                                        height: 56px;
                                        border-radius: 18px;
                                        background: rgba(239, 68, 68, 0.12);
                                        border: 1px solid rgba(239, 68, 68, 0.25);
                                        display: flex;
                                        align-items: center;
                                        justify-content: center;
                                        color: #ef4444;
                                    }
                                    h2 {
                                        margin-top: 18px;
                                        font-size: 18px;
                                        font-weight: 800;
                                        letter-spacing: -0.02em;
                                    }
                                    p {
                                        margin-top: 8px;
                                        font-size: 13px;
                                        line-height: 1.45;
                                        color: rgba(255, 255, 255, 0.55);
                                    }
                                    button {
                                        margin-top: 22px;
                                        width: 100%;
                                        max-width: 220px;
                                        height: 44px;
                                        border-radius: 12px;
                                        border: none;
                                        background: #4f46e5;
                                        color: #ffffff;
                                        font-size: 14px;
                                        font-weight: 700;
                                    }
                                    button:active { transform: scale(0.97); opacity: 0.9; }
                                </style>
                            </head>
                            <body>
                                <div class="card">
                                    <div class="icon">
                                        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M10.6 10.6a5.5 5.5 0 0 1 7.7 0M14.1 14.1a.5.5 0 0 1 .7 0M7 7a10.5 10.5 0 0 1 14.8 0M3 3l18 18"/></svg>
                                    </div>
                                    <h2>Bez připojení k internetu</h2>
                                    <p>Aplikace zatím nemá uloženou offline kopii. Jakmile budeš online, načte se automaticky.</p>
                                    <button onclick="window.location.replace('$retryUrl')">Zkusit znovu</button>
                                </div>
                            </body>
                        </html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(appUrl, offlineHtml, "text/html", "UTF-8", null)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false
                if (scheme == "about" || scheme == "data" || scheme == "blob") {
                    return false
                }
                val appHost = appUrl.toUri().host
                if ((scheme == "http" || scheme == "https") && uri.host.equals(appHost, ignoreCase = true)) {
                    return false
                }
                return try {
                    val openIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    view?.context?.startActivity(openIntent)
                    true
                } catch (_: Exception) {
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        val initialTargetUrl = pendingDeepLinkUrl?.also { pendingDeepLinkUrl = null } ?: getInitialUrl()
        webView.loadUrl(initialTargetUrl)
        if (isActivityResumed) {
            webView.onResume()
            webView.resumeTimers()
        }
    }

    private fun stopSplashSpinner() {
        if (::splashSpinner.isInitialized) {
            splashSpinner.stopImmediately()
        }
    }

    private fun dismissSplashOverlay() {
        if (isSplashDismissed) return
        isSplashDismissed = true
        splashFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        splashFallbackRunnable = null

        var faded = false
        val startFade = {
            if (!faded && !isFinishing && !isDestroyed) {
                faded = true
                if (isWebViewInitialized) {
                    webView.alpha = 1f
                }
                val runOverlayFade = {
                    if (!isFinishing && !isDestroyed) {
                        splashSpinner.visibility = View.GONE
                        splashOverlay.animate().cancel()
                        splashOverlay.animate()
                            .alpha(0f)
                            .setDuration(180)
                            .withLayer()
                            .withEndAction {
                                splashOverlay.visibility = View.GONE
                            }
                            .start()
                        mainHandler.postDelayed({
                            if (!isFinishing && !isDestroyed) {
                                checkNotificationPermission()
                                injectFirebaseToken()
                                handleIntent(intent)
                            }
                        }, 220)
                    }
                }
                if (::splashSpinner.isInitialized) {
                    splashSpinner.fadeOutAndStop(100L) {
                        runOverlayFade()
                    }
                } else {
                    runOverlayFade()
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && isWebViewInitialized) {
            val commitFallback = Runnable { startFade() }
            mainHandler.postDelayed(commitFallback, 150)
            webView.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    mainHandler.removeCallbacks(commitFallback)
                    startFade()
                }
            })
        } else {
            startFade()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (!isWebViewInitialized) return
        webView.onResume()
        webView.resumeTimers()
        webView.requestFocus(View.FOCUS_DOWN)
        if (isNetworkAvailable()) {
            webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
            if (isOfflineErrorShown) {
                isOfflineErrorShown = false
                val initialTargetUrl = pendingDeepLinkUrl?.also { pendingDeepLinkUrl = null } ?: getInitialUrl()
                webView.loadUrl(initialTargetUrl)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        if (isWebViewInitialized) {
            webView.onPause()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isWebViewInitialized) {
            webView.requestFocus(View.FOCUS_DOWN)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        val deepLink = extractDeepLinkUrl(intent)
        if (deepLink != null) {
            intent.data = null
            if (isWebViewInitialized) {
                isOfflineErrorShown = false
                webView.loadUrl(deepLink)
            } else {
                pendingDeepLinkUrl = deepLink
            }
            return
        }

        if (isPageLoaded && isWebViewInitialized) {
            handleIntent(intent)
        }
    }

    private fun extractDeepLinkUrl(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val appHost = appUrl.toUri().host ?: return null
        if (!uri.host.equals(appHost, ignoreCase = true)) return null
        val path = uri.path ?: return null
        if (!path.startsWith("/verify-email") && !path.startsWith("/reset-password")) return null
        return uri.buildUpon().scheme("https").build().toString()
    }

    private fun setupNetworkCallback() {
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    if (!isWebViewInitialized) return@runOnUiThread
                    webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
                    if (isOfflineErrorShown) {
                        isOfflineErrorShown = false
                        val initialTargetUrl = pendingDeepLinkUrl?.also { pendingDeepLinkUrl = null } ?: getInitialUrl()
                        webView.loadUrl(initialTargetUrl)
                    } else if (isPageLoaded) {
                        webView.evaluateJavascript("if(window.silentRefresh) window.silentRefresh();", null)
                    }
                }
            }

            override fun onLost(network: Network) {
                runOnUiThread {
                    if (isWebViewInitialized) {
                        webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    }
                }
            }
        }
        connectivityManager.registerDefaultNetworkCallback(networkCallback)
    }

    private fun isNetworkAvailable(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val actNw = connectivityManager.getNetworkCapabilities(network) ?: return false
        return actNw.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopSplashSpinner()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        super.onDestroy()
        if (::connectivityManager.isInitialized && ::networkCallback.isInitialized) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {}
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (!isWebViewInitialized) return
        val targetTab = intent?.getStringExtra("targetTab")
        val targetSubject = intent?.getStringExtra("targetSubject") ?: ""
        val targetAccountId = intent?.getStringExtra("accountId") ?: ""

        if (targetTab != null) {
            val jsCode = """
                (function() {
                    var attempts = 0;
                    function checkAndOpen() {
                        if (window.openTabFromNotification) {
                            window.openTabFromNotification('$targetTab', '$targetSubject', '$targetAccountId');
                        } else if (attempts < 50) {
                            attempts++;
                            setTimeout(checkAndOpen, 100);
                        }
                    }
                    checkAndOpen();
                })();
            """.trimIndent()

            webView.post {
                webView.evaluateJavascript(jsCode, null)
            }

            intent.removeExtra("targetTab")
            intent.removeExtra("targetSubject")
            intent.removeExtra("accountId")
        }
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    inner class WebAppInterface(private val context: Context) {

        private fun resolveVibrator(): Vibrator? {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
            } catch (_: Exception) {
                null
            }
        }

        @android.webkit.JavascriptInterface
        fun hasNativeVibrator(): Boolean = true

        @android.webkit.JavascriptInterface
        fun performHaptic(type: String) {
            runOnUiThread {
                val vibrator = resolveVibrator() ?: return@runOnUiThread
                if (!vibrator.hasVibrator()) return@runOnUiThread

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val supportsAmp = vibrator.hasAmplitudeControl()
                        val effect = when (type) {
                            "success", "confirm" -> VibrationEffect.createWaveform(
                                longArrayOf(0, 16, 45, 24),
                                if (supportsAmp) intArrayOf(0, 140, 0, 210) else intArrayOf(0, -1, 0, -1),
                                -1
                            )
                            "error", "reject" -> VibrationEffect.createWaveform(
                                longArrayOf(0, 26, 40, 26),
                                if (supportsAmp) intArrayOf(0, 220, 0, 220) else intArrayOf(0, -1, 0, -1),
                                -1
                            )
                            "heavy" -> VibrationEffect.createOneShot(
                                35,
                                if (supportsAmp) 230 else VibrationEffect.DEFAULT_AMPLITUDE
                            )
                            "medium" -> VibrationEffect.createOneShot(
                                22,
                                if (supportsAmp) 170 else VibrationEffect.DEFAULT_AMPLITUDE
                            )
                            else -> VibrationEffect.createOneShot(
                                10,
                                if (supportsAmp) 90 else VibrationEffect.DEFAULT_AMPLITUDE
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val attrs = VibrationAttributes.Builder()
                                .setUsage(VibrationAttributes.USAGE_TOUCH)
                                .build()
                            vibrator.vibrate(effect, attrs)
                        } else {
                            @Suppress("DEPRECATION")
                            val audioAttrs = AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                            @Suppress("DEPRECATION")
                            vibrator.vibrate(effect, audioAttrs)
                        }
                    } else {
                        val ms = when (type) {
                            "success", "confirm" -> 28L
                            "error", "reject" -> 42L
                            "heavy" -> 35L
                            "medium" -> 22L
                            else -> 10L
                        }
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(ms)
                    }
                } catch (_: Exception) {
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun closeApp() {
            runOnUiThread {
                finish()
            }
        }

        @android.webkit.JavascriptInterface
        fun importBackup() {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            importBackupLauncher.launch(intent)
        }

        @android.webkit.JavascriptInterface
        fun openUrl(url: String) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                context.startActivity(intent)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        @android.webkit.JavascriptInterface
        fun downloadFile(filename: String, mimeType: String, base64Data: String) {
            try {
                val cleanBase64 = if (base64Data.contains(",")) base64Data.substringAfter(",") else base64Data
                val decodedBytes = android.util.Base64.decode(cleanBase64, android.util.Base64.DEFAULT)

                val isImage = mimeType.startsWith("image/")
                val directoryName = if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val contentValues = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, filename)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "$directoryName/Student+")
                    }
                    val uriCollection = if (isImage) {
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    } else {
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    }

                    val uri = resolver.insert(uriCollection, contentValues)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { outputStream ->
                            outputStream.write(decodedBytes)
                        }
                    }
                } else {
                    val dir = java.io.File(Environment.getExternalStoragePublicDirectory(directoryName), "Student+")
                    if (!dir.exists()) dir.mkdirs()
                    java.io.File(dir, filename).writeBytes(decodedBytes)
                }

                runOnUiThread {
                    val folderName = if (isImage) "Galerie" else "Stažených"
                    Toast.makeText(context, "Uloženo do $folderName (Student+)", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    Toast.makeText(context, "Chyba při ukládání souboru", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun onAppReady() {
            runOnUiThread {
                isPageLoaded = true
                dismissSplashOverlay()
            }
        }

        @android.webkit.JavascriptInterface
        fun setLoggedIn(loggedIn: Boolean) {
            try {
                getSharedPreferences("BakaPlusPrefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("isLoggedIn", loggedIn)
                    .apply()
            } catch (_: Exception) {}
        }

        @android.webkit.JavascriptInterface
        fun getDeviceId(): String {
            return Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
                ?: "web_fallback"
        }

        @android.webkit.JavascriptInterface
        fun syncSettings(jsonStr: String) {
            try {
                val json = JSONObject(jsonStr)
                val prefs = getSharedPreferences("BakaPlusPrefs", Context.MODE_PRIVATE)
                prefs.edit().apply {
                    putBoolean("notifEnabled", json.optBoolean("notifEnabled", true))
                    putBoolean("notifMarks", json.optBoolean("notifMarks", true))
                    putBoolean("notifTasks", json.optBoolean("notifTasks", true))
                    putBoolean("notifMessages", json.optBoolean("notifMessages", true))
                    putBoolean("notifNextLesson", json.optBoolean("notifNextLesson", false))
                    putInt("notifNextLessonMinutes", json.optInt("notifNextLessonMinutes", 10).coerceIn(1, 60))
                    putString("activeUserId", json.optString("activeUserId", ""))
                    putString("activeAccountId", json.optString("activeAccountId", ""))
                    putString("accountNotifPrefs", json.optString("accountNotifPrefs", "{}"))
                    putString("disabledAccountNotifs", json.optString("disabledAccountNotifs", "[]"))
                    putString("disabledAccountSync", json.optString("disabledAccountSync", "[]"))
                    putFloat(
                        "notifWeightThreshold",
                        json.optDouble("notifWeightThreshold", 1.0).toFloat()
                    )
                    putBoolean("notifQuietHours", json.optBoolean("notifQuietHours", false))
                    apply()
                }
                LessonAlarmScheduler.scheduleFromPrefs(this@MainActivity)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        @android.webkit.JavascriptInterface
        fun showNotification(title: String, messageBody: String, channel: String?) {
            try {
                val channelId = channel ?: "baka_timetable"
                val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("targetTab", "dashboard")
                }
                val pendingIntent = PendingIntent.getActivity(
                    this@MainActivity,
                    System.currentTimeMillis().toInt(),
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val notificationBuilder = androidx.core.app.NotificationCompat.Builder(this@MainActivity, channelId)
                    .setSmallIcon(R.drawable.ic_stat_name)
                    .setContentTitle(title)
                    .setContentText(messageBody)
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)

                val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.notify(System.currentTimeMillis().toInt(), notificationBuilder.build())
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        @android.webkit.JavascriptInterface
        fun updateTimetableWidget(jsonStr: String) {
            try {
                val prefs = getSharedPreferences(TimetableWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putString(TimetableWidgetProvider.KEY_TIMETABLE_DATA, jsonStr).apply()
                runOnUiThread {
                    TimetableWidgetProvider.updateAllWidgets(this@MainActivity)
                }
                LessonAlarmScheduler.scheduleAlarms(this@MainActivity, jsonStr)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        @android.webkit.JavascriptInterface
        fun isBiometricAvailable(): Boolean {
            val biometricManager = BiometricManager.from(context)
            return biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        }

        @android.webkit.JavascriptInterface
        fun startAppUpdate(apkUrl: String) {
            runOnUiThread {
                try {
                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val fileName = "studentplus_update.apk"

                    val existingFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fileName)
                    if (existingFile.exists()) {
                        existingFile.delete()
                    }

                    val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
                        setMimeType("application/vnd.android.package-archive")
                        setTitle("Aktualizace Student+")
                        setDescription("Stahování nové verze...")
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    }

                    val downloadId = dm.enqueue(request)

                    val handler = Handler(Looper.getMainLooper())
                    val runnable = object : Runnable {
                        override fun run() {
                            val cursor = dm.query(DownloadManager.Query().setFilterById(downloadId))
                            if (cursor.moveToFirst()) {
                                val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                                val status = cursor.getInt(statusIndex)

                                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                    webView.evaluateJavascript("if(window.onUpdateProgress) window.onUpdateProgress(100, 'Příprava k instalaci...');", null)
                                    installApk(downloadId)
                                    cursor.close()
                                    return
                                } else if (status == DownloadManager.STATUS_FAILED) {
                                    webView.evaluateJavascript("if(window.onUpdateError) window.onUpdateError('Stahování selhalo');", null)
                                    cursor.close()
                                    return
                                }

                                val bytesDownloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                                val bytesTotalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)

                                val downloaded = cursor.getInt(bytesDownloadedIndex)
                                val total = cursor.getInt(bytesTotalIndex)

                                if (total > 0) {
                                    val progress = (downloaded * 100L) / total
                                    webView.evaluateJavascript("if(window.onUpdateProgress) window.onUpdateProgress($progress, 'Stahování...');", null)
                                }
                            }
                            cursor.close()
                            handler.postDelayed(this, 500)
                        }
                    }
                    handler.post(runnable)

                } catch (e: Exception) {
                    webView.evaluateJavascript("if(window.onUpdateError) window.onUpdateError('Nelze spustit stahování');", null)
                }
            }
        }

        private fun installApk(downloadId: Long) {
            try {
                val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val apkUri = dm.getUriForDownloadedFile(downloadId)

                if (apkUri != null) {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
                    }
                    context.startActivity(intent)
                } else {
                    webView.evaluateJavascript("if(window.onUpdateError) window.onUpdateError('Instalační soubor nenalezen');", null)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                webView.evaluateJavascript("if(window.onUpdateError) window.onUpdateError('Nelze spustit instalační balíček. Máte povoleny neznámé zdroje?');", null)
            }
        }

        @android.webkit.JavascriptInterface
        fun authenticate() {
            runOnUiThread {
                val executor: Executor = ContextCompat.getMainExecutor(this@MainActivity)
                val biometricPrompt = BiometricPrompt(
                    this@MainActivity, executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            super.onAuthenticationSucceeded(result)
                            webView.evaluateJavascript(
                                "if(window.unlockAppSuccess) window.unlockAppSuccess();",
                                null
                            )
                        }

                        override fun onAuthenticationError(
                            errorCode: Int,
                            errString: CharSequence
                        ) {
                            super.onAuthenticationError(errorCode, errString)
                            webView.evaluateJavascript(
                                "if(window.unlockAppError) window.unlockAppError('${errString}');",
                                null
                            )
                        }
                    })

                val promptInfo = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Potvrzení identity")
                    .setSubtitle("Pro přístup ověřte svou identitu")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()

                biometricPrompt.authenticate(promptInfo)
            }
        }
    }

    private fun injectFirebaseToken() {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                val token = task.result

                val jsCode = """
                    (function() {
                        var attempts = 0;
                        function checkAndRegister() {
                            if (window.registerFcmToken) {
                                window.registerFcmToken('$token');
                            } else if (attempts < 50) {
                                attempts++;
                                setTimeout(checkAndRegister, 100);
                            }
                        }
                        checkAndRegister();
                    })();
                """.trimIndent()

                if (isWebViewInitialized) {
                    webView.post {
                        if (isWebViewInitialized) {
                            webView.evaluateJavascript(jsCode, null)
                        }
                    }
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager: NotificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            notificationManager.deleteNotificationChannel("baka_notifications")

            val channelGrades = NotificationChannel(
                "baka_grades",
                "Známky",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifikace na nové známky"
            }

            val channelHomeworks = NotificationChannel(
                "baka_homeworks",
                "Domácí úkoly",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Upozornění na nové domácí úkoly"
            }

            val channelTimetable = NotificationChannel(
                "baka_timetable",
                "Suplování a rozvrh",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Změny v rozvrhu a suplování"
            }
            val channelKomens = NotificationChannel(
                "baka_messages",
                "Komens",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Zprávy v Komens"
            }

            notificationManager.createNotificationChannels(
                listOf(channelGrades, channelHomeworks, channelTimetable, channelKomens)
            )
        }
    }
}