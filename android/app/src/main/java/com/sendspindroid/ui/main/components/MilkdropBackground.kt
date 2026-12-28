package com.sendspindroid.ui.main.components

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.os.PowerManager
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sendspindroid.UserSettings
import com.sendspindroid.logging.AppLog
import com.sendspindroid.playback.PlaybackService
import org.json.JSONObject

private const val PAGE = "file:///android_asset/milkdrop/index.html"

/** How much of the theme's background covers the picture, so that text on it stays readable. */
private const val SCRIM_ALPHA = 0.55f

/**
 * A MilkDrop visualizer to go behind Now Playing, moving with the audio this
 * device plays.
 *
 * The presets are WebGL shaders, drawn by butterchurn in a WebView that loads
 * only the app's own files. Where that cannot run there is no picture, and
 * Now Playing looks as it does without it.
 *
 * @param preset the preset to show, or "" to go through them at random
 */
@Composable
fun MilkdropBackground(
    preset: String,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    val webView = remember { createWebView(context) { failed = true } }
    if (webView == null || failed) return

    DisposableEffect(Unit) {
        PlaybackService.playedAudio.keepSamples = true
        onDispose { PlaybackService.playedAudio.keepSamples = false }
    }
    // Nothing is drawn while the app is not in view
    LifecycleStartEffect(webView) {
        webView.onResume()
        onStopOrDispose { webView.onPause() }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
            update = { it.show(preset, isPlaying) },
            onRelease = { it.destroy() },
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = SCRIM_ALPHA))
        )
    }
}

/** Null on a device without a WebView, or while it is being updated. */
private fun createWebView(context: Context, onGone: () -> Unit): MilkdropWebView? = try {
    if (WebView.getCurrentWebViewPackage() == null) null else MilkdropWebView(context, onGone)
} catch (e: Exception) {
    AppLog.App.w("MilkDrop: no WebView to draw in", e)
    null
}

/** The preset to show, or null for no visualizer: turned off, or to save memory or battery. */
@Composable
internal fun rememberMilkdropPreset(): String? {
    val changes = remember { UserSettings.changes(UserSettings.KEY_MILKDROP) { UserSettings.milkdrop } }
    val presets = remember { UserSettings.changes(UserSettings.KEY_MILKDROP_PRESET) { UserSettings.milkdropPreset } }
    val enabled by changes.collectAsStateWithLifecycle(initialValue = UserSettings.milkdrop)
    val preset by presets.collectAsStateWithLifecycle(initialValue = UserSettings.milkdropPreset)
    val batterySaver = rememberBatterySaver()
    return if (enabled && !UserSettings.lowMemoryMode && !batterySaver) preset else null
}

/** Whether Android's Battery Saver is on, now and as it changes. */
@Composable
internal fun rememberBatterySaver(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var on by remember { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                on = power?.isPowerSaveMode == true
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // It can have changed before the receiver was there
        on = power?.isPowerSaveMode == true
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
internal class MilkdropWebView(context: Context, private val onGone: () -> Unit) : WebView(context) {

    private var loaded = false
    private var destroyed = false
    private var preset = ""
    private var playing = false

    init {
        // With the default, wrap_content, a WebView lays its page out 0 high
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        setBackgroundColor(AndroidColor.TRANSPARENT)
        isFocusable = false
        isFocusableInTouchMode = false
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        // A picture only
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        settings.allowContentAccess = false
        addJavascriptInterface(MilkdropSamples(), "Milkdrop")
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    AppLog.App.w("MilkDrop: ${message.message()}")
                } else {
                    AppLog.App.i("MilkDrop: ${message.message()}")
                }
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                apply()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            // Unhandled, this ends the app, and the music with it
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                AppLog.App.w("MilkDrop: the WebView's process is gone (crashed: ${detail.didCrash()})")
                onGone()
                return true
            }
        }
        loadUrl(PAGE)
    }

    fun show(preset: String, playing: Boolean) {
        if (preset == this.preset && playing == this.playing) return
        this.preset = preset
        this.playing = playing
        if (loaded) apply()
    }

    private fun apply() {
        evaluateJavascript("setPreset(${JSONObject.quote(preset)}); setPlaying($playing);", null)
    }

    // The lifecycle effect can end after the view was released
    override fun onPause() {
        if (!destroyed) super.onPause()
    }

    override fun destroy() {
        destroyed = true
        super.destroy()
    }

    // Behind the player: touches are for what is in front
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

/** What the page can call: once a frame, on the WebView's own thread. */
internal class MilkdropSamples {
    @JavascriptInterface
    fun samples(): String =
        PlaybackService.playedAudio.samplesHeard()?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""
}
