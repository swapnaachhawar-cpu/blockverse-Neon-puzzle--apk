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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ads.UnityAdsManager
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
  var isBannerLoaded by remember { mutableStateOf(false) }

  val bannerContainer = remember {
    FrameLayout(context).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      )
      setBackgroundColor(AndroidColor.parseColor("#06091E"))
    }
  }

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

  val adsManager = remember(webView) {
    UnityAdsManager(
      context = context,
      callbacks =
        object : UnityAdsManager.Listener {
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

          override fun onInterstitialStarted() {
            emitJs("window.onInterstitialLifecycle && window.onInterstitialLifecycle('started');")
          }

          override fun onInterstitialClosed() {
            emitJs("window.onInterstitialLifecycle && window.onInterstitialLifecycle('closed');")
          }
        },
    ).apply {
      initialize()
      attachBanner(
        activity = activity,
        onLoaded = { banner ->
          bannerContainer.removeAllViews()
          (banner.parent as? ViewGroup)?.removeView(banner)
          val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
          )
          bannerContainer.addView(banner, params)
          isBannerLoaded = true
        },
        onUnavailable = {
          if (bannerContainer.childCount == 0) {
            isBannerLoaded = false
          }
        },
      )
    }
  }

  remember(webView, adsManager) {
    webView.webViewClient =
      object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          val primaryPayload =
            JSONObject()
              .put("adSlot", UnityAdsManager.SLOT_PRIMARY)
              .put("isReady", adsManager.isAdReady(UnityAdsManager.SLOT_PRIMARY))
              .toString()
          val bonusPayload =
            JSONObject()
              .put("adSlot", UnityAdsManager.SLOT_BONUS)
              .put("isReady", adsManager.isAdReady(UnityAdsManager.SLOT_BONUS))
              .toString()
          view?.evaluateJavascript(
            "window.onAdStateChanged && (window.onAdStateChanged($primaryPayload), window.onAdStateChanged($bonusPayload));",
            null,
          )
        }

        override fun onRenderProcessGone(
          view: WebView?,
          detail: RenderProcessGoneDetail?,
        ): Boolean {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail?.didCrash() == true) {
            view?.loadUrl("file:///android_asset/blockverse.html")
            return true
          }
          return super.onRenderProcessGone(view, detail)
        }
      }
    webView.addJavascriptInterface(
      BlockverseBridge(
        context = context,
        activity = activity,
        adsManager = adsManager,
        onExit = onExitRequested,
      ),
      "AndroidBridge",
    )
    webView.loadUrl("file:///android_asset/blockverse.html")
    true
  }

  DisposableEffect(lifecycleOwner, webView, adsManager) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> webView.onPause()
        Lifecycle.Event.ON_RESUME -> {
          webView.onResume()
          adsManager.onAppResumed()
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      adsManager.destroy()
      bannerContainer.removeAllViews()
      webView.stopLoading()
      webView.destroy()
    }
  }

  BackHandler(enabled = true) {
    webView.evaluateJavascript("window.handleAndroidBack && window.handleAndroidBack();", null)
  }

  Column(modifier = Modifier.fillMaxSize()) {
    AndroidView(
      factory = { webView },
      modifier = Modifier.weight(1f).fillMaxWidth().testTag("blockverse_webview"),
    )

    if (isBannerLoaded) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(52.dp)
          .background(Color(0xFF06091E))
          .testTag("unity_banner_container"),
        contentAlignment = Alignment.Center,
      ) {
        AndroidView(
          factory = { bannerContainer },
          modifier = Modifier.fillMaxWidth().height(50.dp),
        )
      }
    }
  }
}

private class BlockverseBridge(
  private val context: Context,
  private val activity: Activity,
  private val adsManager: UnityAdsManager,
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
  fun isRewardedAdReady(): Boolean = adsManager.isAdReady(UnityAdsManager.SLOT_PRIMARY)

  @JavascriptInterface
  fun isRewardedAdReadyForSlot(adSlot: String): Boolean = adsManager.isAdReady(adSlot)

  @JavascriptInterface
  fun preloadRewardedAd() {
    adsManager.loadAllSlots()
  }

  @JavascriptInterface
  fun preloadRewardedAdSlot(adSlot: String) {
    adsManager.loadRewardedAd(adSlot)
  }

  @JavascriptInterface
  fun showRewardedAd(rewardType: String, requestId: String) {
    adsManager.showRewardedAd(activity, UnityAdsManager.SLOT_PRIMARY, rewardType, requestId)
  }

  @JavascriptInterface
  fun showRewardedAdSlot(adSlot: String, rewardType: String, requestId: String) {
    adsManager.showRewardedAd(activity, adSlot, rewardType, requestId)
  }

  @JavascriptInterface
  fun showInterstitialAd() {
    adsManager.showInterstitialAd(activity)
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
