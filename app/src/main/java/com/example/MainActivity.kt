package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ads.AdMobRewardedManager
import com.example.ui.theme.MyApplicationTheme
import java.io.File
import org.json.JSONObject

class MainActivity : ComponentActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
    )

    setContent {
      MyApplicationTheme(darkTheme = true, dynamicColor = false) {
        Scaffold(
          modifier = Modifier.fillMaxSize().background(Color(0xFF06091E)),
          containerColor = Color(0xFF06091E),
          contentWindowInsets = WindowInsets.safeDrawing,
        ) { innerPadding ->
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color(0xFF06091E))
              .padding(innerPadding)
          ) {
            BlockverseGameView(
              activity = this@MainActivity,
              onExitRequested = { finish() },
            )
          }
        }
      }
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BlockverseGameView(
  activity: Activity,
  onExitRequested: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  val webView = remember {
    WebView(context).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      )
      setBackgroundColor(AndroidColor.parseColor("#06091E"))
      setLayerType(View.LAYER_TYPE_HARDWARE, null)
      overScrollMode = View.OVER_SCROLL_NEVER
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false
      isHapticFeedbackEnabled = true

      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = true
        useWideViewPort = true
        loadWithOverviewMode = true
        mediaPlaybackRequiresUserGesture = false
        cacheMode = WebSettings.LOAD_DEFAULT
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
      }
    }
  }

  val adManager = remember(webView) {
    AdMobRewardedManager(
      context = context,
      callbacks =
        object : AdMobRewardedManager.Listener {
          private fun emitJs(script: String) {
            webView.post { webView.evaluateJavascript(script, null) }
          }

          override fun onAdAvailabilityChanged(adSlot: String, isReady: Boolean) {
            val payload = JSONObject().put("adSlot", adSlot).put("isReady", isReady).toString()
            emitJs("window.onAdStateChanged && window.onAdStateChanged($payload);")
          }

          override fun onAdLoading(
            adSlot: String,
            rewardType: String,
            requestId: String,
            isLoading: Boolean,
          ) {
            val payload =
              JSONObject()
                .put("adSlot", adSlot)
                .put("rewardType", rewardType)
                .put("requestId", requestId)
                .put("isLoading", isLoading)
                .toString()
            emitJs("window.onAdLifecycle && window.onAdLifecycle('loading', $payload);")
          }

          override fun onAdStarted(adSlot: String, rewardType: String, requestId: String) {
            val payload =
              JSONObject()
                .put("adSlot", adSlot)
                .put("rewardType", rewardType)
                .put("requestId", requestId)
                .toString()
            emitJs("window.onAdLifecycle && window.onAdLifecycle('started', $payload);")
          }

          override fun onRewardEarned(
            adSlot: String,
            rewardType: String,
            requestId: String,
            amount: Int,
            currencyType: String,
          ) {
            val payload =
              JSONObject()
                .put("adSlot", adSlot)
                .put("rewardType", rewardType)
                .put("requestId", requestId)
                .put("amount", amount)
                .put("currencyType", currencyType)
                .toString()
            emitJs("window.onAdLifecycle && window.onAdLifecycle('rewarded', $payload);")
          }

          override fun onAdClosed(
            adSlot: String,
            rewardType: String,
            requestId: String,
            rewardEarned: Boolean,
          ) {
            val payload =
              JSONObject()
                .put("adSlot", adSlot)
                .put("rewardType", rewardType)
                .put("requestId", requestId)
                .put("earned", rewardEarned)
                .toString()
            emitJs("window.onAdLifecycle && window.onAdLifecycle('closed', $payload);")
          }

          override fun onAdUnavailable(
            adSlot: String,
            rewardType: String,
            requestId: String,
            reason: String,
          ) {
            val payload =
              JSONObject()
                .put("adSlot", adSlot)
                .put("rewardType", rewardType)
                .put("requestId", requestId)
                .put("reason", reason)
                .toString()
            emitJs("window.onAdLifecycle && window.onAdLifecycle('unavailable', $payload);")
          }
        },
    ).apply { initialize() }
  }

  remember(webView, adManager) {
    webView.webViewClient =
      object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          val primaryPayload =
            JSONObject()
              .put("adSlot", AdMobRewardedManager.SLOT_PRIMARY)
              .put("isReady", adManager.isAdReady(AdMobRewardedManager.SLOT_PRIMARY))
              .toString()
          val bonusPayload =
            JSONObject()
              .put("adSlot", AdMobRewardedManager.SLOT_BONUS)
              .put("isReady", adManager.isAdReady(AdMobRewardedManager.SLOT_BONUS))
              .toString()
          view?.evaluateJavascript(
            "window.onAdStateChanged && (window.onAdStateChanged($primaryPayload), window.onAdStateChanged($bonusPayload));",
            null,
          )
        }
      }
    webView.addJavascriptInterface(
      BlockverseBridge(
        context = context,
        activity = activity,
        adManager = adManager,
        onExit = onExitRequested,
      ),
      "AndroidBridge",
    )
    webView.loadUrl("file:///android_asset/blockverse.html")
    true
  }

  DisposableEffect(lifecycleOwner, webView, adManager) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> webView.onPause()
        Lifecycle.Event.ON_RESUME -> {
          webView.onResume()
          adManager.onAppResumed()
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      adManager.destroy()
      webView.stopLoading()
      webView.destroy()
    }
  }

  BackHandler(enabled = true) {
    webView.evaluateJavascript("window.handleAndroidBack && window.handleAndroidBack();", null)
  }

  AndroidView(
    factory = { webView },
    modifier = Modifier.fillMaxSize().testTag("blockverse_webview"),
  )
}

private class BlockverseBridge(
  private val context: Context,
  private val activity: Activity,
  private val adManager: AdMobRewardedManager,
  private val onExit: () -> Unit,
) {
  private val vibrator: Vibrator? by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
      manager?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
  }

  @JavascriptInterface
  fun isRewardedAdReady(): Boolean = adManager.isAdReady(AdMobRewardedManager.SLOT_PRIMARY)

  @JavascriptInterface
  fun isRewardedAdReadyForSlot(adSlot: String): Boolean = adManager.isAdReady(adSlot)

  @JavascriptInterface
  fun preloadRewardedAd() {
    adManager.loadAllSlots()
  }

  @JavascriptInterface
  fun preloadRewardedAdSlot(adSlot: String) {
    adManager.loadRewardedAd(adSlot)
  }

  @JavascriptInterface
  fun showRewardedAd(rewardType: String, requestId: String) {
    adManager.showRewardedAd(activity, AdMobRewardedManager.SLOT_PRIMARY, rewardType, requestId)
  }

  @JavascriptInterface
  fun showRewardedAdSlot(adSlot: String, rewardType: String, requestId: String) {
    adManager.showRewardedAd(activity, adSlot, rewardType, requestId)
  }

  @JavascriptInterface
  fun vibrate(durationMs: Int) {
    val vib = vibrator ?: return
    if (!vib.hasVibrator()) return
    val clamped = durationMs.coerceIn(5, 250).toLong()
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vib.vibrate(VibrationEffect.createOneShot(clamped, VibrationEffect.DEFAULT_AMPLITUDE))
      } else {
        @Suppress("DEPRECATION")
        vib.vibrate(clamped)
      }
    } catch (_: Throwable) {
      // Ignore on devices without vibrator hardware
    }
  }

  @JavascriptInterface
  fun vibratePattern(patternCsv: String) {
    val vib = vibrator ?: return
    if (!vib.hasVibrator()) return
    try {
      val timings =
        patternCsv.split(",")
          .mapNotNull { it.trim().toLongOrNull()?.coerceIn(0L, 250L) }
          .toLongArray()
      if (timings.isEmpty()) return
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vib.vibrate(VibrationEffect.createWaveform(timings, -1))
      } else {
        @Suppress("DEPRECATION")
        vib.vibrate(timings, -1)
      }
    } catch (_: Throwable) {
      // Ignore on devices without vibrator hardware
    }
  }

  @JavascriptInterface
  fun shareScore(summaryText: String, base64Png: String) {
    try {
      val cleanBase64 = base64Png.substringAfter("base64,", base64Png)
      val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
      val cardsDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
      val imageFile = File(cardsDir, "blockverse_score.png")
      imageFile.writeBytes(bytes)

      val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        imageFile,
      )

      val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, summaryText)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(shareIntent, "Share Blockverse Score").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(chooser)
    } catch (_: Throwable) {
      val fallbackIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, summaryText)
      }
      val chooser = Intent.createChooser(fallbackIntent, "Share Blockverse Score").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(chooser)
    }
  }

  @JavascriptInterface
  fun exitApp() {
    (context as? Activity)?.runOnUiThread { onExit() } ?: onExit()
  }
}
