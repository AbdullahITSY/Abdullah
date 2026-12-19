package com.misterdownloadmanager.android.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs

private const val EMBED_HOST_JS = """
(function() {
  try {
    if (!document.getElementById('vdm-host-embed-style')) {
      var style = document.createElement('style');
      style.id = 'vdm-host-embed-style';
      style.textContent =
        'html,body{background:#040303!important;margin:0!important;padding:0!important;gap:0!important;' +
        'width:100%!important;height:100%!important;min-height:100%!important;overflow:hidden!important;' +
        'display:flex!important;align-items:center!important;justify-content:center!important;}' +
        '.test-bar{display:none!important;}' +
        '.player-frame{width:100%!important;height:100%!important;max-width:100%!important;' +
        'border-radius:0!important;padding:0!important;background:#040303!important;' +
        'display:flex!important;align-items:center!important;justify-content:center!important;}' +
        '#barCanvas{width:100%!important;height:100%!important;object-fit:contain!important;display:block!important;}';
      document.head.appendChild(style);
    }
    var stage = document.getElementById('stage') || document.body;
    if (stage && !stage.dataset.vdmNativeSeekBound && window.VdmSeekBridge) {
      stage.dataset.vdmNativeSeekBound = '1';
      var VW = 962, VH = 148, MIN_X = 70, MAX_X = 892;
      var dragging = false;
      function fracFromX(clientX) {
        var r = stage.getBoundingClientRect();
        var w = Math.max(1, r.width), h = Math.max(1, r.height);
        var aspect = VW / VH;
        var drawW = w, offsetX = 0;
        if (w / h > aspect) { drawW = h * aspect; offsetX = (w - drawW) * 0.5; }
        var minPx = r.left + offsetX + (MIN_X / VW) * drawW;
        var maxPx = r.left + offsetX + (MAX_X / VW) * drawW;
        return Math.max(0, Math.min(1, (clientX - minPx) / Math.max(1, maxPx - minPx)));
      }
      stage.addEventListener('pointerdown', function(e) {
        dragging = true;
        try { stage.setPointerCapture(e.pointerId); } catch (_) {}
        var f = fracFromX(e.clientX);
        window.VdmSeekBridge.onSeek(f, false);
        if (typeof window.setDownloadProgress === 'function') window.setDownloadProgress(f * 100, true);
      });
      stage.addEventListener('pointermove', function(e) {
        if (!dragging) return;
        var f = fracFromX(e.clientX);
        window.VdmSeekBridge.onSeek(f, false);
        if (typeof window.setDownloadProgress === 'function') window.setDownloadProgress(f * 100, true);
      });
      function finish(e) {
        if (!dragging) return;
        dragging = false;
        var f = fracFromX(e.clientX);
        window.VdmSeekBridge.onSeek(f, true);
      }
      stage.addEventListener('pointerup', finish);
      stage.addEventListener('pointercancel', finish);
    }
  } catch (_) {}
})();
"""

private class VdmSeekJsBridge(
    private val mainHandler: Handler,
    private val onSeekCallback: (ratio: Float, finished: Boolean) -> Unit,
) {
    @JavascriptInterface
    fun onSeek(ratio: Double, finished: Boolean) {
        val clamped = ratio.toFloat().coerceIn(0f, 1f)
        mainHandler.post {
            onSeekCallback(clamped, finished)
        }
    }
}

/**
 * Renders the 100% unmodified `assets/vdm_progress_bar/VDM.html` inside a lightweight,
 * hardware-accelerated WebView. Demo buttons and readouts are hidden exclusively via external
 * host CSS injection after page load — `VDM.html` itself is never altered.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun VdmAnimatedProgressBar(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onSeekRatio: ((ratio: Float, finished: Boolean) -> Unit)? = null,
) {
    val clampedPct = progressPercent.coerceIn(0f, 100f)
    val latestPct by rememberUpdatedState(clampedPct)
    val latestActive by rememberUpdatedState(isActive)
    val latestOnSeek by rememberUpdatedState(onSeekRatio)
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var pageReady by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastPushedPct by remember { mutableStateOf(-1f) }
    var lastPushedActive by remember { mutableStateOf(!isActive) }

    fun pushState(wv: WebView, pct: Float, active: Boolean, force: Boolean = false) {
        if (!force && abs(pct - lastPushedPct) < 0.08f && active == lastPushedActive) return
        lastPushedPct = pct
        lastPushedActive = active
        val safePct = "%.2f".format(java.util.Locale.US, pct.coerceIn(0f, 100f))
        wv.evaluateJavascript("if(window.setDownloadProgress){window.setDownloadProgress($safePct,$active);}", null)
    }

    DisposableEffect(lifecycleOwner, webViewRef) {
        val wv = webViewRef
        val observer = LifecycleEventObserver { _, event ->
            if (wv != null) {
                when (event) {
                    Lifecycle.Event.ON_RESUME -> wv.onResume()
                    Lifecycle.Event.ON_PAUSE -> wv.onPause()
                    else -> Unit
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.removeJavascriptInterface("VdmSeekBridge")
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    LaunchedEffect(pageReady, clampedPct, isActive) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (pageReady) {
            pushState(wv, clampedPct, isActive, force = false)
        }
    }

    AndroidView(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF040303)),
        factory = { ctx ->
            WebView(ctx).apply {
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                setBackgroundColor(AndroidColor.parseColor("#040303"))
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                isFocusable = interactive
                isFocusableInTouchMode = interactive
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = true
                    allowContentAccess = false
                    domStorageEnabled = false
                    databaseEnabled = false
                    builtInZoomControls = false
                    displayZoomControls = false
                    setSupportZoom(false)
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                if (interactive) {
                    addJavascriptInterface(
                        VdmSeekJsBridge(mainHandler) { ratio, finished ->
                            latestOnSeek?.invoke(ratio, finished)
                        },
                        "VdmSeekBridge",
                    )
                    setOnTouchListener { v, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        false
                    }
                } else {
                    setOnTouchListener { _, _ -> false }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (view == null) return
                        view.evaluateJavascript(EMBED_HOST_JS) {
                            pageReady = true
                            pushState(view, latestPct, latestActive, force = true)
                        }
                    }
                }
                loadUrl(VdmProgressPalette.ASSET_URL)
                webViewRef = this
            }
        },
        update = { wv ->
            if (webViewRef !== wv) webViewRef = wv
            if (pageReady) {
                pushState(wv, clampedPct, isActive, force = false)
            }
        },
    )
}

/**
 * Lightweight static progress bar synced to the exact 20-color palette from `VDM.html`.
 * Used on idle, paused, queued, failed, and completed download rows so long lists stay smooth
 * with zero unnecessary WebView instances.
 */
@Composable
fun VdmStaticProgressBar(
    progressPercent: Float,
    modifier: Modifier = Modifier,
) {
    val pct = progressPercent.coerceIn(0f, 100f)
    val accentArgb = VdmProgressPalette.blendedColorArgb(pct)
    val accentColor = Color(accentArgb)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp),
    ) {
        val trackHeight = 6.dp.toPx().coerceAtMost(size.height * 0.5f)
        val thumbR = (size.height * 0.42f).coerceAtLeast(trackHeight * 0.85f)
        val cy = size.height / 2f
        val barTop = cy - trackHeight / 2f
        val pad = thumbR
        val minX = pad
        val maxX = (size.width - pad).coerceAtLeast(minX + 1f)
        val thumbX = minX + (pct / 100f) * (maxX - minX)

        // Inactive grey segment (#7B7B7E matching VDM.html)
        val gap = 4.dp.toPx()
        val inactiveStart = (thumbX + thumbR * 0.65f + gap).coerceAtMost(size.width)
        val inactiveW = (size.width - inactiveStart).coerceAtLeast(0f)
        if (inactiveW > 2f) {
            drawRoundRect(
                color = Color(0xFF7B7B7E).copy(alpha = 0.72f),
                topLeft = Offset(inactiveStart, barTop),
                size = Size(inactiveW, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
            )
        }

        // Active colored segment
        if (thumbX > 0f) {
            drawRoundRect(
                color = accentColor,
                topLeft = Offset(0f, barTop),
                size = Size(thumbX.coerceAtMost(size.width), trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
            )
        }

        // Soft glowing sphere matching VDM.html aesthetic
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.55f),
                    accentColor.copy(alpha = 0.14f),
                    Color.Transparent,
                ),
                center = Offset(thumbX, cy),
                radius = thumbR * 1.45f,
            ),
            radius = thumbR * 1.45f,
            center = Offset(thumbX, cy),
        )
        drawCircle(
            color = accentColor,
            radius = thumbR * 0.72f,
            center = Offset(thumbX, cy),
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.7f),
            radius = thumbR * 0.24f,
            center = Offset(thumbX - thumbR * 0.2f, cy - thumbR * 0.22f),
        )
    }
}
