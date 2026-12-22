package com.benzos.kovetft.core

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * TFT navigation mode: renders our own map (maps.benzos.uk) on a private 800x480
 * virtual display + Presentation and feeds that surface to the H.264 encoder.
 *
 * Unlike MediaProjection screen mirroring this does NOT depend on the phone display,
 * so the phone can be locked / screen off while navigation keeps running on the TFT.
 */
class KoveNavPresentation(
    private val appCtx: Context,
    private val outSurface: Surface,
    private val width: Int,
    private val height: Int,
    private val destLat: Double,
    private val destLon: Double,
    private val log: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var vd: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun start(): Boolean {
        return try {
            val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dm.createVirtualDisplay(
                "KoveTFT-nav",
                width, height, 160,
                outSurface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                null,
                null,
            )
            if (display == null) {
                log("createVirtualDisplay returned null")
                return false
            }
            vd = display
            val pres = Presentation(appCtx, display.display)
            presentation = pres
            val wv = WebView(pres.context)
            web = wv
            wv.setBackgroundColor(0xFF000000.toInt())
            wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                setGeolocationEnabled(true)
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    log("map page loaded: ${url ?: ""}")
                }
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    log("map load error $errorCode: ${description ?: ""}")
                }
            }
            wv.webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    callback?.invoke(origin, true, false)
                }
                override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                    val m = consoleMessage?.message() ?: return true
                    if (m.isNotBlank()) log("js: ${m.take(160)}")
                    return true
                }
            }
            pres.setContentView(wv)
            pres.setOnDismissListener { log("Presentation dismissed") }
            pres.show()
            val url = String.format(java.util.Locale.US, "https://maps.benzos.uk/?dest=%.6f,%.6f&app=1&cut=0&gpswait=8&minimal=1&lang=en&voice=0&couriers=0&notes=0&theme=dark&chart=binnacle", destLat, destLon)
            log("loading $url")
            wv.loadUrl(url)
            wv.onResume()
            wv.resumeTimers()
            true
        } catch (e: Exception) {
            log("start failed ${e.javaClass.simpleName}: ${e.message}")
            stop()
            false
        }
    }

    fun stop() {
        try { web?.loadUrl("about:blank") } catch (_: Exception) { }
        try { web?.stopLoading() } catch (_: Exception) { }
        try { web?.destroy() } catch (_: Exception) { }
        web = null
        try { presentation?.dismiss() } catch (_: Exception) { }
        presentation = null
        try { vd?.release() } catch (_: Exception) { }
        vd = null
    }
}
