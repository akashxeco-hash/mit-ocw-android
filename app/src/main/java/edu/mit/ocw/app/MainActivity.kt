package edu.mit.ocw.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import edu.mit.ocw.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Fullscreen video state
    private var customVideoView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Pending download held while requesting runtime permissions (API <= 28)
    private var pendingDownload: PendingDownload? = null

    // Double-back exit timer
    private var lastBackPressMs: Long = 0L

    private data class PendingDownload(
        val url: String,
        val userAgent: String,
        val contentDisposition: String,
        val mimeType: String
    )

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                pendingDownload?.let {
                    enqueueDownload(it.url, it.userAgent, it.contentDisposition, it.mimeType)
                }
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.storage_permission_required),
                    Toast.LENGTH_LONG
                ).show()
            }
            pendingDownload = null
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // DownloadManager still completes even if notifications are denied
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Enforce deterministic edge-to-edge layout across Android versions (incl. API 35+)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configureSystemBarsAndInsets()
        requestNotificationPermissionIfNeeded()
        configureSwipeRefresh()
        configureWebView()
        configureOfflineRetry()
        configureBackNavigation()

        if (savedInstanceState != null) {
            binding.webView.restoreState(savedInstanceState)
        } else {
            val initialUrl = extractInitialUrl(intent)
            loadUrlWithConnectivityCheck(initialUrl)
        }
    }

    /**
     * Applies status bar, display cutout, navigation bar, and IME insets to mainContent
     * and offlineView so the WebView never overlaps system chrome in portrait or landscape.
     * fullscreenVideoContainer remains unpadded for true edge-to-edge lecture video playback.
     */
    private fun configureSystemBarsAndInsets() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )

            // Keep WebView and offline view cleanly inside safe bounds
            binding.mainContent.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            binding.offlineView.setPadding(insets.left, insets.top, insets.right, insets.bottom)

            windowInsets
        }

        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.toString()?.let { url ->
            if (isInternalOcwUrl(Uri.parse(url))) {
                loadUrlWithConnectivityCheck(url)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.webView.saveState(outState)
    }

    private fun extractInitialUrl(intent: Intent?): String {
        val data = intent?.data
        return if (data != null && isInternalOcwUrl(data)) {
            data.toString()
        } else {
            HOME_URL
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun configureSwipeRefresh() {
        // Apple Design System: single Action Blue accent (#0066CC) + Near-Black Ink (#1D1D1F)
        binding.swipeRefresh.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.apple_action_blue),
            ContextCompat.getColor(this, R.color.apple_ink)
        )
        binding.swipeRefresh.setOnRefreshListener {
            if (isNetworkAvailable()) {
                hideOfflineView()
                binding.webView.reload()
            } else {
                binding.swipeRefresh.isRefreshing = false
                showOfflineView()
            }
        }

        // Prevent pull-to-refresh from hijacking upward scrolling inside the page
        binding.webView.viewTreeObserver.addOnScrollChangedListener {
            binding.swipeRefresh.isEnabled = binding.webView.scrollY == 0 && customVideoView == null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        binding.webView.apply {
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true

                // Responsive viewport & pinch-to-zoom without intrusive on-screen buttons
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false

                // Smooth media & caching behavior
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = if (isNetworkAvailable()) {
                    WebSettings.LOAD_DEFAULT
                } else {
                    WebSettings.LOAD_CACHE_ELSE_NETWORK
                }

                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                allowFileAccess = false
                allowContentAccess = true
            }

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = OcWebViewClient()
            webChromeClient = OcWebChromeClient()

            // Direct DownloadManager handling for PDFs, lecture notes, and ZIP packages
            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                handleFileDownload(url, userAgent, contentDisposition, mimeType)
            }
        }
    }

    private fun configureOfflineRetry() {
        binding.retryButton.setOnClickListener {
            if (isNetworkAvailable()) {
                hideOfflineView()
                val current = binding.webView.url
                if (current.isNullOrBlank() || current == "about:blank") {
                    binding.webView.loadUrl(HOME_URL)
                } else {
                    binding.webView.reload()
                }
            } else {
                Toast.makeText(this, getString(R.string.offline_message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun configureBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    // 1. Exit fullscreen video if active
                    customVideoView != null -> {
                        exitFullscreenVideo()
                    }
                    // 2. Navigate WebView history
                    binding.webView.canGoBack() -> {
                        hideOfflineView()
                        binding.webView.goBack()
                    }
                    // 3. Double-tap back to exit
                    else -> {
                        val now = System.currentTimeMillis()
                        if (now - lastBackPressMs < EXIT_DOUBLE_BACK_WINDOW_MS) {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        } else {
                            lastBackPressMs = now
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.exit_confirm_message),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        })
    }

    private fun loadUrlWithConnectivityCheck(url: String) {
        if (isNetworkAvailable()) {
            hideOfflineView()
            binding.webView.loadUrl(url)
        } else {
            showOfflineView()
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun showOfflineView() {
        binding.offlineView.visibility = View.VISIBLE
        binding.mainContent.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        binding.swipeRefresh.isRefreshing = false
    }

    private fun hideOfflineView() {
        binding.offlineView.visibility = View.GONE
        binding.mainContent.visibility = View.VISIBLE
    }

    private fun isInternalOcwUrl(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        return host == OCW_HOST || host.endsWith(".$OCW_HOST")
    }

    private fun openExternalUrl(uri: Uri) {
        try {
            val black = ContextCompat.getColor(this, R.color.surface_black)
            val colorScheme = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(black)
                .build()

            val customTabsIntent = CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colorScheme)
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                .build()

            customTabsIntent.launchUrl(this, uri)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "No browser available to open link", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handleFileDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingDownload = PendingDownload(url, userAgent, contentDisposition, mimeType)
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        enqueueDownload(url, userAgent, contentDisposition, mimeType)
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let { cookies ->
                    addRequestHeader("Cookie", cookies)
                }
                setTitle(fileName)
                setDescription(getString(R.string.download_started, fileName))
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
            }

            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)

            Toast.makeText(
                this,
                getString(R.string.download_started, fileName),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.download_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun enterFullscreenVideo(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customVideoView != null) {
            callback.onCustomViewHidden()
            return
        }

        customVideoView = view
        customViewCallback = callback

        binding.mainContent.visibility = View.GONE
        binding.fullscreenVideoContainer.visibility = View.VISIBLE
        binding.fullscreenVideoContainer.addView(view)

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        hideSystemBars()
    }

    private fun exitFullscreenVideo() {
        val view = customVideoView ?: return

        binding.fullscreenVideoContainer.removeView(view)
        binding.fullscreenVideoContainer.visibility = View.GONE
        binding.mainContent.visibility = View.VISIBLE

        customViewCallback?.onCustomViewHidden()
        customVideoView = null
        customViewCallback = null

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        showSystemBars()
        // Re-apply system bar & cutout padding so overlap never returns after exiting video
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private inner class OcWebViewClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val uri = request?.url ?: return false
            val scheme = uri.scheme?.lowercase()

            if (scheme != "http" && scheme != "https") {
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: ActivityNotFoundException) {
                    true
                }
            }

            return if (isInternalOcwUrl(uri)) {
                false
            } else {
                openExternalUrl(uri)
                true
            }
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (isNetworkAvailable()) {
                hideOfflineView()
            }
            binding.progressBar.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            binding.progressBar.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                binding.swipeRefresh.isRefreshing = false
                binding.progressBar.visibility = View.GONE
                showOfflineView()
            }
        }
    }

    private inner class OcWebChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (newProgress < 100) {
                binding.progressBar.visibility = View.VISIBLE
                binding.progressBar.progress = newProgress
            } else {
                binding.progressBar.visibility = View.GONE
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view != null && callback != null) {
                enterFullscreenVideo(view, callback)
            }
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }
    }

    override fun onDestroy() {
        binding.webView.apply {
            stopLoading()
            webChromeClient = null
            destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val HOME_URL = "https://ocw.mit.edu/"
        private const val OCW_HOST = "ocw.mit.edu"
        private const val EXIT_DOUBLE_BACK_WINDOW_MS = 2000L
    }
}
