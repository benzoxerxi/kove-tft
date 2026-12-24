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
    private var pageReady = false
    private var callState = "idle"
    private var callNumber = ""
    private var callName = ""
    @Volatile private var lastPushKey = ""
    @Volatile private var frameAckedKey = ""
    private var noHookRetries = 0

    /** JS -> Kotlin ack so the live log shows when the overlay actually ran and painted. */
    private val hostBridge = object {
        @android.webkit.JavascriptInterface
        fun overlay(state: String, note: String) {
            if (note == "frame") frameAckedKey = "$state|$callNumber|$callName"
            log("call overlay ack state=$state note=$note")
        }
    }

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
            try { wv.addJavascriptInterface(hostBridge, "KoveHost") } catch (_: Exception) { }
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
                    pageReady = true
                    injectCallOverlay()
                    pushCall()
                }
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    log("map load error $errorCode: ${description ?: ""}")
                }
            }
            wv.webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    val allowed = origin != null && origin.contains("maps.benzos.uk")
                    callback?.invoke(origin, allowed, false)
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
            val day = appCtx.getSharedPreferences("kove_tft", Context.MODE_PRIVATE).getBoolean("day_mode", false)
            val theme = if (day) "light" else "dark"
            val url = String.format(java.util.Locale.US, "https://maps.benzos.uk/?dest=%.6f,%.6f&app=1&cut=0&gpswait=8&minimal=1&lang=en&voice=0&couriers=0&notes=0&theme=$theme&chart=binnacle", destLat, destLon)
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

    private fun injectCallOverlay() {
        val w = web ?: return
        if (!pageReady) return
        w.evaluateJavascript(CALL_OVERLAY_JS, null)
    }

    /** Push incoming/active call state into the map page overlay. */
    fun showCall(state: String, number: String, name: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { showCall(state, number, name) }; return }
        callState = state
        callNumber = number
        callName = name
        val key = "$state|$number|$name"
        // Already delivered and confirmed painted (frame ack) — the re-assert tick can skip DOM work.
        if (key == lastPushKey && key == frameAckedKey) return
        pushCall()
    }

    private fun pushCall() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { pushCall() }; return }
        val w = web ?: return
        if (!pageReady) return
        val d = org.json.JSONObject()
            .put("state", callState)
            .put("number", callNumber)
            .put("name", callName)
        val key = "$callState|$callNumber|$callName"
        val t0 = System.currentTimeMillis()
        val script = "(function(){try{if(!window.__koveCall)return 'no-hook';return window.__koveCall($d)?'ok':'no-el';}catch(e){return 'err:'+e;}})();"
        try {
            w.evaluateJavascript(script) { result ->
                val r = result?.trim()?.trim('"') ?: ""
                log("call overlay push state=$callState → ${if (r.isEmpty()) "null" else r} (${System.currentTimeMillis() - t0}ms)")
                when {
                    r == "ok" -> { lastPushKey = key; noHookRetries = 0 }
                    r == "no-hook" || r == "no-el" -> {
                        if (noHookRetries < 3) {
                            noHookRetries++
                            injectCallOverlay()
                            main.postDelayed({ pushCall() }, 120L)
                        } else {
                            log("call overlay: hook/element missing after $noHookRetries retries")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            log("call overlay push failed: ${e.javaClass.simpleName}: ${e.message}")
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

    private companion object {
        private val CALL_OVERLAY_JS = """
(function(){
  if (window.__koveCall) return;
  var css = document.createElement('style');
  css.id = 'koveCallStyle';
  css.textContent = `
  #koveCallOverlay{position:fixed;inset:0;z-index:2147483647;display:none;align-items:center;justify-content:center;background:rgba(5,7,9,.82);font-family:system-ui,-apple-system,'Roboto',sans-serif;color:#F4F0E6;text-align:center}
  #koveCallOverlay .kc-card{width:84%;max-width:660px;background:#101214;border:1px solid #2E3339;border-radius:24px;box-shadow:0 24px 80px rgba(0,0,0,.65);padding:18px 26px 20px}
  #koveCallOverlay .kc-top{font-size:11px;letter-spacing:2.2px;color:#FF9E2C;font-weight:700}
  #koveCallOverlay .kc-name{font-size:30px;font-weight:700;line-height:1.15;margin-top:6px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  #koveCallOverlay .kc-sub{font-size:15px;color:#A9A69D;margin-top:4px;min-height:19px}
  #koveCallOverlay .kc-actions{display:flex;gap:12px;margin-top:16px}
  #koveCallOverlay .kc-btn{flex:1;height:56px;border-radius:16px;display:flex;align-items:center;justify-content:center;gap:10px;font-size:16px;font-weight:700;border:1px solid transparent}
  #koveCallOverlay .kc-answer{background:#FF9E2C;color:#1A1206}
  #koveCallOverlay .kc-decline{background:rgba(255,91,77,.14);color:#FF5B4D;border-color:rgba(255,91,77,.55)}
  #koveCallOverlay .kc-key{font-size:10px;letter-spacing:1.2px;padding:4px 7px;border-radius:6px;border:1px solid currentColor;opacity:.8}
  #koveCallOverlay .kc-single{flex:1;height:56px;border-radius:16px;display:none;align-items:center;justify-content:center;gap:10px;font-size:16px;font-weight:700;background:rgba(255,91,77,.14);color:#FF5B4D;border:1px solid rgba(255,91,77,.55)}
  `;
  document.head.appendChild(css);
  var el = document.createElement('div');
  el.id = 'koveCallOverlay';
  el.innerHTML = '<div class="kc-card"><div class="kc-top" id="kcTitle">INCOMING CALL</div><div class="kc-name" id="kcName">Caller</div><div class="kc-sub" id="kcSub"></div><div class="kc-actions" id="kcActions"><div class="kc-btn kc-answer"><span>ANSWER</span></div><div class="kc-btn kc-decline"><span>DECLINE</span></div></div><div class="kc-single" id="kcEnd"><span>END CALL</span></div></div>';
  (document.body || document.documentElement).appendChild(el);
  window.__koveCall = function(d){
    var o = document.getElementById('koveCallOverlay');
    if (!o) return false;
    if (!d || d.state === 'idle') { o.style.display = 'none'; }
    else {
    o.style.display = 'flex';
    var ringing = d.state === 'ringing';
    document.getElementById('kcTitle').textContent = ringing ? 'INCOMING CALL' : 'CALL IN PROGRESS';
    document.getElementById('kcName').textContent = (d.name && d.name.length) ? d.name : ((d.number && d.number.length) ? d.number : 'Unknown caller');
    document.getElementById('kcSub').textContent = (d.name && d.name.length && d.number && d.number.length) ? d.number : (ringing ? 'Phone call' : '');
    document.getElementById('kcActions').style.display = ringing ? 'flex' : 'none';
    document.getElementById('kcEnd').style.display = ringing ? 'none' : 'flex';
    }
    try { if (window.KoveHost) KoveHost.overlay((d && d.state) || 'idle', 'dom'); } catch(e){}
    requestAnimationFrame(function(){ requestAnimationFrame(function(){
      try { if (window.KoveHost) KoveHost.overlay((d && d.state) || 'idle', 'frame'); } catch(e){}
    }); });
    return true;
  };
})();
"""
    }

}
