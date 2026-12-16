package com.nepsepulse.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import android.print.PrintAttributes
import android.print.PrintManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var rootLayout: LinearLayout
    private lateinit var adContainer: FrameLayout

    // ---- banner state ----
    private var banner: AdView? = null
    private var bannerRequested = false
    private var bannerAttempts = 0
    private val retryHandler = Handler(Looper.getMainLooper())

    // ---- interstitial state ----
    private var interstitial: InterstitialAd? = null
    private var interstitialLoading = false
    private var interstitialShowing = false
    private var lastInterstitialShownAt = 0L
    private var navRequestsSinceLastAd = 0
    private val interstitialLock = Any()

    // ---- app-open state ----
    private var appOpenAd: AppOpenAd? = null
    private var appOpenLoadedAt = 0L
    private var appOpenLoading = false
    private var appOpenShowing = false
    private var lastAppOpenShownAt = 0L
    private var backgroundedAt = 0L

    // UMP must complete before the Mobile Ads SDK is initialized.
    private var adsInitializationStarted = false

    // A deep link can launch a cold process before the WebView has loaded the
    // Kotlin app, so it is queued until onPageFinished.
    private var pendingDeepLink: String? = null
    private var pendingReportBytes: ByteArray? = null
    private var pendingReportName: String = "nepse-pulse-report"

    // Load the compiled Kotlin/JS app packaged into android_asset/www by CI.
    private val homeUrl = "https://anishacharya95.github.io/Nepse-pulse/"

    /** Native side of the sign-in hand-off. */
    private inner class NativeAppBridge {
        @JavascriptInterface
        fun openBrowser(url: String) {
            if (url.isBlank()) return
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun requestNewsNotificationPermission(): String {
            if (Build.VERSION.SDK_INT < 33) return "granted"
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                return "granted"
            }
            runOnUiThread {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7301)
            }
            return "requested"
        }

        @JavascriptInterface
        fun saveBase64File(filename: String, mimeType: String, base64: String) {
            if (filename.isBlank() || base64.isBlank()) return
            runOnUiThread { saveReportFile(filename, mimeType.ifBlank { "application/octet-stream" }, base64) }
        }

        @JavascriptInterface
        fun printReportPdf() {
            runOnUiThread { printReportPdfNative() }
        }

        @JavascriptInterface
        fun isNative(): Boolean = true
    }

    /** JS-facing entry point for interstitial requests at major transitions. */
    private inner class NativeAdsBridge {
        @JavascriptInterface
        fun requestInterstitial() {
            runOnUiThread { tryShowInterstitial() }
        }

        @JavascriptInterface
        fun isInterstitialReady(): Boolean = interstitial != null
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7301) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            val state = if (granted) "enabled" else "denied"
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "try { localStorage.setItem('np.news-notifications', '$state'); window.dispatchEvent(new Event('np-news-notification-permission')); } catch (e) {}",
                    null
                )
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_PRIVACY_OPTIONS, 0, "Privacy choices")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_PRIVACY_OPTIONS) {
            showPrivacyOptions()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showPrivacyOptions() {
        UserMessagingPlatform.showPrivacyOptionsForm(this) { formError ->
            if (formError != null) {
                Log.w(TAG, "Privacy options form error: " + formError.message)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.addJavascriptInterface(NativeAppBridge(), "NP_NATIVE_APP")
        webView.addJavascriptInterface(NativeAdsBridge(), "NP_NATIVE_ADS")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val uri = request.url
                if (uri.host != "anishacharya95.github.io" || !uri.path.orEmpty().startsWith("/Nepse-pulse")) {
                    return super.shouldInterceptRequest(view, request)
                }
                val asset = when (uri.path.orEmpty().removePrefix("/Nepse-pulse").ifEmpty { "/" }) {
                    "/", "/index.html" -> "www/index.html"
                    "/kotlin-web.js" -> "www/kotlin-web.js"
                    "/styles.css" -> "www/styles.css"
                    "/auth-config.js" -> "www/auth-config.js"
                    "/nepse-pulse-exact-icon.png" -> "www/nepse-pulse-exact-icon.png"
                    "/privacy-policy.html" -> "www/privacy-policy.html"
                    "/delete-account.html" -> "www/delete-account.html"
                    else -> return null
                }
                val mime = when {
                    asset.endsWith(".js") -> "application/javascript"
                    asset.endsWith(".css") -> "text/css"
                    asset.endsWith(".png") -> "image/png"
                    else -> "text/html"
                }
                return try {
                    WebResourceResponse(mime, "UTF-8", assets.open(asset))
                } catch (_: Exception) {
                    null
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                val host = uri.host ?: ""

                if (uri.scheme == "https" &&
                    (host == "anishacharya95.github.io" ||
                     host == "tradingview.com" || host.endsWith(".tradingview.com"))) {
                    return false
                }

                if (uri.scheme == "https" || uri.scheme == "http") {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    return true
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                installNativeInterstitialNavigationHook()
                val queued = pendingDeepLink
                if (queued != null) {
                    pendingDeepLink = null
                    deliverDeepLink(queued)
                }
            }
        }

        webView.webChromeClient = WebChromeClient()

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF070D16.toInt())
        }
        adContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(0xFF0D1726.toInt())
            visibility = View.GONE
        }
        rootLayout.addView(
            webView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        rootLayout.addView(adContainer)
        setContentView(rootLayout)

        applySystemBarInsets()

        if (savedInstanceState == null) {
            webView.loadUrl(homeUrl)
        } else {
            webView.restoreState(savedInstanceState)
        }
        handleIntent(intent)

        initializeAds()
    }

    // Connect genuine in-app navigation actions to the native interstitial
    // controller. The JS bridge is installed after each page load and guarded
    // against duplicate listeners when the WebView reloads.
    private fun installNativeInterstitialNavigationHook() {
        val script = """
            (function () {
              if (window.__npNativeInterstitialHookInstalled) return;
              window.__npNativeInterstitialHookInstalled = true;
              document.addEventListener('click', function (event) {
                var target = event.target && event.target.closest
                  ? event.target.closest('.nav button, .feature-item, [data-ad-navigation]')
                  : null;
                if (!target || !window.NP_NATIVE_ADS ||
                    typeof window.NP_NATIVE_ADS.requestInterstitial !== 'function') return;
                window.NP_NATIVE_ADS.requestInterstitial();
              }, true);
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    // ---------------------------------------------------------------- advertising

    private fun initializeAds() {
        // Always refresh UMP consent information before initializing Mobile Ads.
        requestConsentThenLoad()
    }

    private fun requestConsentThenLoad() {
        val consentInformation = UserMessagingPlatform.getConsentInformation(this)
        val parameters = ConsentRequestParameters.Builder().build()

        consentInformation.requestConsentInfoUpdate(
            this,
            parameters,
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) { formError ->
                    if (formError != null) {
                        Log.w(TAG, "Consent form error: " + formError.message)
                    }
                    initializeMobileAdsIfAllowed(consentInformation.canRequestAds())
                }
            },
            { requestError ->
                Log.w(TAG, "Consent update failed: " + requestError.message)
                // UMP permits ads after an update failure only when a prior
                // consent state already allows ad requests.
                initializeMobileAdsIfAllowed(consentInformation.canRequestAds())
            }
        )
    }

    private fun initializeMobileAdsIfAllowed(canRequestAds: Boolean) {
        if (!canRequestAds) {
            Log.i(TAG, "Ads not requested: consent unavailable")
            return
        }
        if (adsInitializationStarted || isFinishing || isDestroyed) return
        adsInitializationStarted = true
        MobileAds.initialize(this) {
            runOnUiThread {
                showBanner()
                loadInterstitial()
                loadAppOpen()
            }
        }
    }

    // ---- banner ----

    private fun showBanner() {
        if (bannerRequested || isFinishing) return
        bannerRequested = true

        val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val adSize = AdSize.getLargeAnchoredAdaptiveBannerAdSize(this, widthDp)

        val adView = AdView(this)
        adView.adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID
        adView.setAdSize(adSize)
        adView.adListener = object : AdListener() {
            override fun onAdLoaded() {
                bannerAttempts = 0
                adContainer.visibility = View.VISIBLE
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                Log.w(TAG, "Banner failed to load (" + error.code + "): " + error.message)
                adContainer.visibility = View.GONE
                scheduleBannerRetry()
            }
        }

        banner?.destroy()
        adContainer.removeAllViews()
        adContainer.addView(adView)
        banner = adView
        adView.loadAd(AdRequest.Builder().build())
    }

    private fun scheduleBannerRetry() {
        if (bannerAttempts >= MAX_BANNER_ATTEMPTS) return
        bannerAttempts++
        retryHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                banner?.loadAd(AdRequest.Builder().build())
            }
        }, RETRY_DELAY_MS)
    }

    // ---- interstitial ----

    private fun loadInterstitial() {
        if (interstitialLoading || isFinishing) return
        interstitialLoading = true
        InterstitialAd.load(
            this,
            BuildConfig.ADMOB_INTERSTITIAL_UNIT_ID,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    interstitialLoading = false
                    interstitial = ad
                    ad.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
                        override fun onAdDismissedFullScreenContent() {
                            interstitial = null
                            interstitialShowing = false
                            loadInterstitial()
                        }

                        override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                            Log.w(TAG, "Interstitial failed to show: " + error.message)
                            interstitial = null
                            interstitialShowing = false
                            loadInterstitial()
                        }
                    }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    interstitialLoading = false
                    Log.w(TAG, "Interstitial failed to load (" + error.code + "): " + error.message)
                    retryHandler.postDelayed({ if (!isFinishing && !isDestroyed) loadInterstitial() }, RETRY_DELAY_MS)
                }
            }
        )
    }

    private fun tryShowInterstitial() {
        if (isFinishing || isDestroyed) return
        navRequestsSinceLastAd++
        if (navRequestsSinceLastAd < NAV_ACTIONS_BETWEEN_ADS) return

        val now = System.currentTimeMillis()
        if (now - lastInterstitialShownAt < INTERSTITIAL_COOLDOWN_MS) return
        val ad = interstitial ?: return
        if (interstitialShowing || appOpenShowing) return

        interstitialShowing = true
        navRequestsSinceLastAd = 0
        try {
            ad.show(this)
            lastInterstitialShownAt = now
        } catch (t: Throwable) {
            Log.w(TAG, "Interstitial show threw: " + t.message)
            interstitialShowing = false
            interstitial = null
            loadInterstitial()
        }
    }

    // ---- app open ----

    private fun loadAppOpen() {
        if (appOpenLoading || isFinishing) return
        appOpenLoading = true
        AppOpenAd.load(
            this,
            BuildConfig.ADMOB_APP_OPEN_UNIT_ID,
            AdRequest.Builder().build(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    appOpenLoading = false
                    appOpenAd = ad
                    appOpenLoadedAt = System.currentTimeMillis()
                    ad.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
                        override fun onAdShowedFullScreenContent() {
                            Log.i(TAG, "App-open ad displayed.")
                        }

                        override fun onAdDismissedFullScreenContent() {
                            appOpenAd = null
                            appOpenLoadedAt = 0L
                            appOpenShowing = false
                            lastAppOpenShownAt = System.currentTimeMillis()
                            loadAppOpen()
                        }

                        override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                            Log.w(TAG, "App open failed to show: " + error.message)
                            appOpenAd = null
                            appOpenLoadedAt = 0L
                            appOpenShowing = false
                            loadAppOpen()
                        }
                    }
                    tryShowAppOpen()
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    appOpenLoading = false
                    Log.w(TAG, "App open failed to load (" + error.code + "): " + error.message)
                    retryHandler.postDelayed({ if (!isFinishing && !isDestroyed) loadAppOpen() }, RETRY_DELAY_MS)
                }
            }
        )
    }

    private fun tryShowAppOpen() {
        if (isFinishing || isDestroyed) return
        if (appOpenShowing || interstitialShowing) return
        val now = System.currentTimeMillis()
        // Google recommends not interrupting the first cold start. Keep the
        // loaded ad ready and show it only when the user returns after a real
        // background session.
        if (backgroundedAt == 0L) return
        if (now - backgroundedAt < APP_OPEN_MIN_BACKGROUND_MS) return
        if (lastAppOpenShownAt != 0L && (now - lastAppOpenShownAt) < APP_OPEN_FREQUENCY_CAP_MS) return
        val ad = appOpenAd ?: return
        // Google app-open ads expire after four hours. Never display a stale ad.
        if (appOpenLoadedAt == 0L || now - appOpenLoadedAt >= MAX_APP_OPEN_AGE_MS) {
            appOpenAd = null
            appOpenLoadedAt = 0L
            loadAppOpen()
            return
        }

        appOpenShowing = true
        try {
            ad.show(this)
        } catch (t: Throwable) {
            Log.w(TAG, "App open show threw: " + t.message)
            appOpenShowing = false
            appOpenAd = null
            appOpenLoadedAt = 0L
            loadAppOpen()
        }
    }


    // ---- daily market report exports ----

    private fun saveReportFile(filename: String, mimeType: String, encoded: String) {
        val bytes = try {
            Base64.decode(encoded, Base64.DEFAULT)
        } catch (error: IllegalArgumentException) {
            Toast.makeText(this, "Could not decode the report image.", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NEPSE Pulse")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = try {
                contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to create report download", error)
                null
            }
            if (uri == null) {
                Toast.makeText(this, "Could not create the report file.", Toast.LENGTH_LONG).show()
                return
            }
            try {
                contentResolver.openOutputStream(uri)?.use { output -> output.write(bytes) }
                    ?: throw IllegalStateException("Could not open the report file")
                val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                contentResolver.update(uri, ready, null, null)
                Toast.makeText(this, "Saved to Downloads/NEPSE Pulse: " + filename, Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                contentResolver.delete(uri, null, null)
                Log.e(TAG, "Unable to write report download", error)
                Toast.makeText(this, "Report download failed: " + (error.message ?: "storage error"), Toast.LENGTH_LONG).show()
            }
        } else {
            pendingReportBytes = bytes
            pendingReportName = filename
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
                putExtra(Intent.EXTRA_TITLE, filename)
            }
            try {
                startActivityForResult(intent, REPORT_SAVE_REQUEST)
            } catch (error: Exception) {
                pendingReportBytes = null
                Toast.makeText(this, "No file manager is available to save the report.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun printReportPdfNative() {
        try {
            val manager = getSystemService(PRINT_SERVICE) as? PrintManager
                ?: throw IllegalStateException("Android print service is unavailable")
            val adapter = webView.createPrintDocumentAdapter("NEPSE Pulse Daily Market Report")
            val attributes = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(PrintAttributes.Resolution("nepse_pulse", "NEPSE Pulse", 300, 300))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .build()
            manager.print("NEPSE Pulse Daily Market Report", adapter, attributes)
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start report PDF export", error)
            Toast.makeText(this, "PDF export could not start: " + (error.message ?: "print service unavailable"), Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REPORT_SAVE_REQUEST) return
        val bytes = pendingReportBytes
        val filename = pendingReportName
        pendingReportBytes = null
        if (resultCode != RESULT_OK || data?.data == null || bytes == null) return
        try {
            contentResolver.openOutputStream(data.data!!)?.use { output -> output.write(bytes) }
                ?: throw IllegalStateException("Could not open the selected destination")
            Toast.makeText(this, "Saved " + filename, Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to save report file", error)
            Toast.makeText(this, "Report download failed: " + (error.message ?: "storage error"), Toast.LENGTH_LONG).show()
        }
    }

    // ---- insets ----

    private fun applySystemBarInsets() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return

        rootLayout.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        rootLayout.requestApplyInsets()
    }

    private fun jsString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "")
        return "'" + escaped + "'"
    }

    private fun deliverDeepLink(rawUrl: String) {
        if (rawUrl.isBlank()) return
        if (webView.url == null) {
            pendingDeepLink = rawUrl
            return
        }
        val script = "(function(){var u=" + jsString(rawUrl) +
            ";if(window.NP_onNativeDeepLink){window.NP_onNativeDeepLink(u);}return true;})()"
        webView.evaluateJavascript(script, null)
    }

    private fun handleIntent(source: Intent?) {
        val uri = source?.data ?: return
        if (uri.scheme == "com.nepsepulse.app" && uri.host == "login-callback") {
            deliverDeepLink(uri.toString())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        banner?.resume()
        tryShowAppOpen()
    }

    override fun onPause() {
        backgroundedAt = System.currentTimeMillis()
        banner?.pause()
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        retryHandler.removeCallbacksAndMessages(null)
        banner?.destroy()
        banner = null
        adContainer.removeAllViews()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "NEPSE Pulse"
        const val REPORT_SAVE_REQUEST = 7412
        const val MENU_PRIVACY_OPTIONS = 7413
        const val MAX_BANNER_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 60_000L

        // Interstitial: show at most once per 3 major navigation transitions,
        // and never more often than once per 90 seconds.
        const val NAV_ACTIONS_BETWEEN_ADS = 3
        const val INTERSTITIAL_COOLDOWN_MS = 90_000L

        // App-open ads are shown on real foreground returns, not on tiny
        // activity transitions. Keep a short cooldown so repeat launches work
        // during testing without flooding users.
        const val APP_OPEN_MIN_BACKGROUND_MS = 10_000L
        const val APP_OPEN_FREQUENCY_CAP_MS = 60_000L
        const val MAX_APP_OPEN_AGE_MS = 4L * 60L * 60L * 1000L
    }
}
