package com.example.ads

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.R
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsLoadOptions
import com.unity3d.ads.UnityAdsShowOptions
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize
import java.lang.ref.WeakReference
import java.util.Collections

/**
 * Live Unity Ads manager for Blockverse: Neon Puzzle.
 *
 * Configuration (from `res/values/strings.xml`, live production mode with `testMode = false`):
 * - Game ID: `800501439` (`R.string.unity_game_id`)
 * - Banner Placement ID: `BP_Banner_Android` (`R.string.unity_banner_placement_id`)
 * - Interstitial Placement ID: `BP_Interstitial_Android` (`R.string.unity_interstitial_placement_id`)
 * - Rewarded Placement ID: `BP_Rewarded_Android` (`R.string.unity_rewarded_placement_id`)
 */
class UnityAdsManager(
  context: Context,
  private val callbacks: Listener,
) {
  companion object {
    private const val TAG = "UnityAdsManager"
    const val SLOT_PRIMARY = "primary"
    const val SLOT_BONUS = "bonus"

    private const val LOAD_TIMEOUT_MS = 10_000L
    private const val MAX_AUTO_RETRIES = 3
    private const val RETRY_BASE_DELAY_MS = 3_000L
    private const val INTERSTITIAL_COOLDOWN_MS = 45_000L

    const val MSG_AD_UNAVAILABLE = "Ad is not available right now. Please try again later."
    const val MSG_NO_INTERNET = "No internet connection. Please connect to the internet and try again."
  }

  interface Listener {
    fun onAdAvailabilityChanged(adSlot: String, isReady: Boolean)
    fun onAdLoading(adSlot: String, rewardType: String, requestId: String, isLoading: Boolean)
    fun onAdStarted(adSlot: String, rewardType: String, requestId: String)
    fun onRewardEarned(
      adSlot: String,
      rewardType: String,
      requestId: String,
      amount: Int,
      currencyType: String,
    )
    fun onAdClosed(adSlot: String, rewardType: String, requestId: String, rewardEarned: Boolean)
    fun onAdUnavailable(adSlot: String, rewardType: String, requestId: String, reason: String)
    fun onInterstitialStarted() {}
    fun onInterstitialClosed() {}
  }

  private data class PendingRewardedShow(
    val activityRef: WeakReference<Activity>,
    val adSlot: String,
    val rewardType: String,
    val requestId: String,
    val timeoutRunnable: Runnable,
  )

  private val appContext = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())

  val gameId: String = appContext.getString(R.string.unity_game_id)
  val bannerPlacementId: String = appContext.getString(R.string.unity_banner_placement_id)
  val interstitialPlacementId: String = appContext.getString(R.string.unity_interstitial_placement_id)
  val rewardedPlacementId: String = appContext.getString(R.string.unity_rewarded_placement_id)

  private var isInitializing = false
  private var isInitialized = false
  private var isShowingFullScreenAd = false
  private var isDestroyed = false

  private var isRewardedLoaded = false
  private var isRewardedLoading = false
  private var rewardedRetryAttempt = 0
  private var rewardedRetryRunnable: Runnable? = null
  private var pendingRewardedShow: PendingRewardedShow? = null

  private var isInterstitialLoaded = false
  private var isInterstitialLoading = false
  private var interstitialRetryAttempt = 0
  private var interstitialRetryRunnable: Runnable? = null
  private var lastFullScreenAdAtMs = 0L

  private var bannerView: BannerView? = null
  private var bannerLoadedCallback: ((BannerView) -> Unit)? = null
  private var bannerClearedCallback: (() -> Unit)? = null

  private val consumedRequestIds: MutableSet<String> =
    Collections.synchronizedSet(mutableSetOf())

  private fun isNetworkConnected(): Boolean {
    return try {
      val cm =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
          ?: return false
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      } else {
        @Suppress("DEPRECATION")
        cm.activeNetworkInfo?.isConnected == true
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to query network connectivity state", t)
      true
    }
  }

  fun initialize() {
    mainHandler.post {
      if (isDestroyed || isInitialized || isInitializing) return@post
      if (UnityAds.isInitialized) {
        isInitialized = true
        isInitializing = false
        loadAllSlots()
        loadInterstitialAd()
        bannerView?.load()
        return@post
      }

      isInitializing = true
      try {
        UnityAds.initialize(
          appContext,
          gameId,
          false,
          object : IUnityAdsInitializationListener {
            override fun onInitializationComplete() {
              mainHandler.post {
                if (isDestroyed) return@post
                isInitializing = false
                isInitialized = true
                Log.d(TAG, "Unity Ads initialized (gameId=$gameId, live mode)")
                loadAllSlots()
                loadInterstitialAd()
                bannerView?.load()
              }
            }

            override fun onInitializationFailed(
              error: UnityAds.UnityAdsInitializationError,
              message: String,
            ) {
              mainHandler.post {
                if (isDestroyed) return@post
                isInitializing = false
                isInitialized = false
                Log.e(TAG, "Unity Ads initialization failed: $error - $message")
                val reason = if (!isNetworkConnected()) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
                failPendingRewardedShow(reason)
              }
            }
          },
        )
      } catch (t: Throwable) {
        isInitializing = false
        isInitialized = false
        Log.e(TAG, "UnityAds.initialize threw an exception", t)
        failPendingRewardedShow(MSG_AD_UNAVAILABLE)
      }
    }
  }

  fun attachBanner(
    activity: Activity,
    onLoaded: (BannerView) -> Unit,
    onUnavailable: () -> Unit,
  ) {
    mainHandler.post {
      if (isDestroyed) return@post
      bannerLoadedCallback = onLoaded
      bannerClearedCallback = onUnavailable
      if (bannerView != null) return@post

      val view =
        BannerView(activity, bannerPlacementId, UnityBannerSize(320, 50)).apply {
          listener =
            object : BannerView.Listener() {
              override fun onBannerLoaded(bannerAdView: BannerView?) {
                if (isDestroyed || bannerAdView == null) return
                Log.d(TAG, "Unity banner loaded ($bannerPlacementId)")
                bannerLoadedCallback?.invoke(bannerAdView)
              }

              override fun onBannerFailedToLoad(
                bannerAdView: BannerView?,
                errorInfo: BannerErrorInfo?,
              ) {
                Log.w(
                  TAG,
                  "Unity banner failed to load ($bannerPlacementId): ${errorInfo?.errorCode} - ${errorInfo?.errorMessage}",
                )
                bannerClearedCallback?.invoke()
              }

              override fun onBannerClick(bannerAdView: BannerView?) {
                Log.d(TAG, "Unity banner clicked ($bannerPlacementId)")
              }
            }
        }
      bannerView = view
      if (isInitialized || UnityAds.isInitialized) {
        view.load()
      }
    }
  }

  fun onAppResumed() {
    mainHandler.post {
      if (isDestroyed) return@post
      rewardedRetryAttempt = 0
      interstitialRetryAttempt = 0
      if (!isInitialized && !isInitializing) {
        initialize()
      } else {
        loadAllSlots()
        loadInterstitialAd()
      }
    }
  }

  fun loadAllSlots() {
    loadRewardedAd(SLOT_PRIMARY)
  }

  fun isAdReady(adSlot: String = SLOT_PRIMARY): Boolean {
    return !isDestroyed && isRewardedLoaded && !isShowingFullScreenAd
  }

  fun loadRewardedAd(adSlot: String = SLOT_PRIMARY) {
    mainHandler.post {
      if (isDestroyed || isRewardedLoading || isRewardedLoaded) return@post

      if (!isInitialized && !UnityAds.isInitialized) {
        if (!isInitializing) initialize()
        return@post
      }

      if (!isNetworkConnected()) {
        Log.w(TAG, "Skipping rewarded ad load ($rewardedPlacementId): device is offline")
        cancelRewardedRetry()
        failPendingRewardedShow(MSG_NO_INTERNET)
        return@post
      }

      cancelRewardedRetry()
      isRewardedLoading = true

      try {
        UnityAds.load(
          rewardedPlacementId,
          UnityAdsLoadOptions(),
          object : IUnityAdsLoadListener {
            override fun onUnityAdsAdLoaded(placementId: String) {
              mainHandler.post {
                if (isDestroyed) return@post
                isRewardedLoading = false
                isRewardedLoaded = true
                rewardedRetryAttempt = 0
                cancelRewardedRetry()
                notifyRewardedAvailability(true)
                Log.d(TAG, "Unity rewarded ad loaded ($placementId)")

                val pending = pendingRewardedShow
                if (pending != null) {
                  pendingRewardedShow = null
                  mainHandler.removeCallbacks(pending.timeoutRunnable)
                  callbacks.onAdLoading(pending.adSlot, pending.rewardType, pending.requestId, false)
                  presentRewardedAd(
                    activity = pending.activityRef.get(),
                    adSlot = pending.adSlot,
                    rewardType = pending.rewardType,
                    requestId = pending.requestId,
                  )
                }
              }
            }

            override fun onUnityAdsFailedToLoad(
              placementId: String,
              error: UnityAds.UnityAdsLoadError,
              message: String,
            ) {
              mainHandler.post {
                if (isDestroyed) return@post
                isRewardedLoading = false
                isRewardedLoaded = false
                notifyRewardedAvailability(false)
                Log.w(TAG, "Unity rewarded ad failed to load ($placementId): $error - $message")

                val offline = !isNetworkConnected()
                val reason = if (offline) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
                failPendingRewardedShow(reason)

                if (!offline && isRetryableLoadError(error)) {
                  scheduleRewardedRetry()
                }
              }
            }
          },
        )
      } catch (t: Throwable) {
        isRewardedLoading = false
        isRewardedLoaded = false
        Log.e(TAG, "UnityAds.load threw exception for $rewardedPlacementId", t)
        failPendingRewardedShow(MSG_AD_UNAVAILABLE)
      }
    }
  }

  fun showRewardedAd(
    activity: Activity?,
    adSlot: String,
    rewardType: String,
    requestId: String,
  ) {
    mainHandler.post {
      if (isDestroyed) return@post
      val normalizedSlot = if (adSlot == SLOT_BONUS) SLOT_BONUS else SLOT_PRIMARY
      if (requestId.isBlank() || consumedRequestIds.contains(requestId)) {
        callbacks.onAdUnavailable(
          normalizedSlot,
          rewardType,
          requestId,
          "This reward request was already processed.",
        )
        return@post
      }

      if (activity == null || activity.isFinishing || activity.isDestroyed) {
        callbacks.onAdUnavailable(normalizedSlot, rewardType, requestId, MSG_AD_UNAVAILABLE)
        return@post
      }

      if (isShowingFullScreenAd || pendingRewardedShow != null) {
        callbacks.onAdUnavailable(
          normalizedSlot,
          rewardType,
          requestId,
          "An ad is already loading or playing.",
        )
        return@post
      }

      if (isRewardedLoaded) {
        presentRewardedAd(activity, normalizedSlot, rewardType, requestId)
        return@post
      }

      if (!isNetworkConnected()) {
        callbacks.onAdUnavailable(normalizedSlot, rewardType, requestId, MSG_NO_INTERNET)
        return@post
      }

      rewardedRetryAttempt = 0
      cancelRewardedRetry()
      callbacks.onAdLoading(normalizedSlot, rewardType, requestId, true)

      val timeoutRunnable = Runnable {
        val pending = pendingRewardedShow ?: return@Runnable
        if (pending.requestId == requestId) {
          pendingRewardedShow = null
          callbacks.onAdLoading(normalizedSlot, rewardType, requestId, false)
          val reason = if (!isNetworkConnected()) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
          callbacks.onAdUnavailable(normalizedSlot, rewardType, requestId, reason)
        }
      }
      pendingRewardedShow = PendingRewardedShow(
        activityRef = WeakReference(activity),
        adSlot = normalizedSlot,
        rewardType = rewardType,
        requestId = requestId,
        timeoutRunnable = timeoutRunnable,
      )
      mainHandler.postDelayed(timeoutRunnable, LOAD_TIMEOUT_MS)

      if (!isInitialized && !isInitializing && !UnityAds.isInitialized) {
        initialize()
      } else {
        loadRewardedAd(normalizedSlot)
      }
    }
  }

  fun loadInterstitialAd() {
    mainHandler.post {
      if (isDestroyed || isInterstitialLoading || isInterstitialLoaded) return@post
      if (!isInitialized && !UnityAds.isInitialized) return@post
      if (!isNetworkConnected()) return@post

      cancelInterstitialRetry()
      isInterstitialLoading = true

      try {
        UnityAds.load(
          interstitialPlacementId,
          UnityAdsLoadOptions(),
          object : IUnityAdsLoadListener {
            override fun onUnityAdsAdLoaded(placementId: String) {
              mainHandler.post {
                if (isDestroyed) return@post
                isInterstitialLoading = false
                isInterstitialLoaded = true
                interstitialRetryAttempt = 0
                cancelInterstitialRetry()
                Log.d(TAG, "Unity interstitial loaded ($placementId)")
              }
            }

            override fun onUnityAdsFailedToLoad(
              placementId: String,
              error: UnityAds.UnityAdsLoadError,
              message: String,
            ) {
              mainHandler.post {
                if (isDestroyed) return@post
                isInterstitialLoading = false
                isInterstitialLoaded = false
                Log.w(TAG, "Unity interstitial failed to load ($placementId): $error - $message")
                if (isNetworkConnected() && isRetryableLoadError(error)) {
                  scheduleInterstitialRetry()
                }
              }
            }
          },
        )
      } catch (t: Throwable) {
        isInterstitialLoading = false
        isInterstitialLoaded = false
        Log.e(TAG, "UnityAds.load threw exception for $interstitialPlacementId", t)
      }
    }
  }

  fun showInterstitialAd(activity: Activity?) {
    mainHandler.post {
      if (isDestroyed || isShowingFullScreenAd || pendingRewardedShow != null) return@post
      if (activity == null || activity.isFinishing || activity.isDestroyed) return@post
      val now = System.currentTimeMillis()
      if (now - lastFullScreenAdAtMs < INTERSTITIAL_COOLDOWN_MS) return@post

      if (!isInterstitialLoaded) {
        loadInterstitialAd()
        return@post
      }

      isInterstitialLoaded = false
      isShowingFullScreenAd = true

      try {
        UnityAds.show(
          activity,
          interstitialPlacementId,
          UnityAdsShowOptions(),
          object : IUnityAdsShowListener {
            override fun onUnityAdsShowFailure(
              placementId: String,
              error: UnityAds.UnityAdsShowError,
              message: String,
            ) {
              mainHandler.post {
                isShowingFullScreenAd = false
                Log.w(TAG, "Unity interstitial show failed ($placementId): $error - $message")
                callbacks.onInterstitialClosed()
                loadInterstitialAd()
              }
            }

            override fun onUnityAdsShowStart(placementId: String) {
              mainHandler.post {
                callbacks.onInterstitialStarted()
              }
            }

            override fun onUnityAdsShowClick(placementId: String) {}

            override fun onUnityAdsShowComplete(
              placementId: String,
              state: UnityAds.UnityAdsShowCompletionState,
            ) {
              mainHandler.post {
                isShowingFullScreenAd = false
                lastFullScreenAdAtMs = System.currentTimeMillis()
                callbacks.onInterstitialClosed()
                loadInterstitialAd()
              }
            }
          },
        )
      } catch (t: Throwable) {
        isShowingFullScreenAd = false
        Log.e(TAG, "UnityAds.show threw exception for $interstitialPlacementId", t)
        callbacks.onInterstitialClosed()
        loadInterstitialAd()
      }
    }
  }

  fun destroy() {
    mainHandler.post {
      isDestroyed = true
      cancelRewardedRetry()
      cancelInterstitialRetry()
      pendingRewardedShow?.let { mainHandler.removeCallbacks(it.timeoutRunnable) }
      pendingRewardedShow = null
      bannerLoadedCallback = null
      bannerClearedCallback = null
      bannerView?.destroy()
      bannerView = null
    }
  }

  private fun presentRewardedAd(
    activity: Activity?,
    adSlot: String,
    rewardType: String,
    requestId: String,
  ) {
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      callbacks.onAdUnavailable(adSlot, rewardType, requestId, MSG_AD_UNAVAILABLE)
      return
    }
    if (!isRewardedLoaded) {
      callbacks.onAdUnavailable(adSlot, rewardType, requestId, MSG_AD_UNAVAILABLE)
      return
    }

    isRewardedLoaded = false
    notifyRewardedAvailability(false)
    isShowingFullScreenAd = true

    try {
      UnityAds.show(
        activity,
        rewardedPlacementId,
        UnityAdsShowOptions(),
        object : IUnityAdsShowListener {
          override fun onUnityAdsShowStart(placementId: String) {
            mainHandler.post {
              callbacks.onAdStarted(adSlot, rewardType, requestId)
            }
          }

          override fun onUnityAdsShowClick(placementId: String) {}

          override fun onUnityAdsShowFailure(
            placementId: String,
            error: UnityAds.UnityAdsShowError,
            message: String,
          ) {
            mainHandler.post {
              isShowingFullScreenAd = false
              Log.w(TAG, "Unity rewarded ad failed to show ($placementId): $error - $message")
              val reason = if (!isNetworkConnected()) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
              callbacks.onAdUnavailable(adSlot, rewardType, requestId, reason)
              loadRewardedAd(adSlot)
            }
          }

          override fun onUnityAdsShowComplete(
            placementId: String,
            state: UnityAds.UnityAdsShowCompletionState,
          ) {
            mainHandler.post {
              isShowingFullScreenAd = false
              lastFullScreenAdAtMs = System.currentTimeMillis()
              val completed = state == UnityAds.UnityAdsShowCompletionState.COMPLETED
              var earned = false
              if (completed && consumedRequestIds.add(requestId)) {
                earned = true
                callbacks.onRewardEarned(
                  adSlot = adSlot,
                  rewardType = rewardType,
                  requestId = requestId,
                  amount = 1,
                  currencyType = "reward",
                )
              }
              callbacks.onAdClosed(adSlot, rewardType, requestId, earned)
              loadRewardedAd(adSlot)
            }
          }
        },
      )
    } catch (t: Throwable) {
      isShowingFullScreenAd = false
      Log.e(TAG, "UnityAds.show threw exception for $rewardedPlacementId", t)
      callbacks.onAdUnavailable(adSlot, rewardType, requestId, MSG_AD_UNAVAILABLE)
      loadRewardedAd(adSlot)
    }
  }

  private fun notifyRewardedAvailability(isReady: Boolean) {
    callbacks.onAdAvailabilityChanged(SLOT_PRIMARY, isReady)
    callbacks.onAdAvailabilityChanged(SLOT_BONUS, isReady)
  }

  private fun isRetryableLoadError(error: UnityAds.UnityAdsLoadError): Boolean {
    return error != UnityAds.UnityAdsLoadError.INVALID_ARGUMENT
  }

  private fun scheduleRewardedRetry() {
    if (isDestroyed || rewardedRetryAttempt >= MAX_AUTO_RETRIES) return
    cancelRewardedRetry()
    val delayMs = RETRY_BASE_DELAY_MS * (1L shl rewardedRetryAttempt)
    rewardedRetryAttempt += 1
    val runnable = Runnable {
      rewardedRetryRunnable = null
      if (!isDestroyed && !isRewardedLoaded && !isRewardedLoading) {
        loadRewardedAd(SLOT_PRIMARY)
      }
    }
    rewardedRetryRunnable = runnable
    mainHandler.postDelayed(runnable, delayMs)
  }

  private fun cancelRewardedRetry() {
    rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
    rewardedRetryRunnable = null
  }

  private fun scheduleInterstitialRetry() {
    if (isDestroyed || interstitialRetryAttempt >= MAX_AUTO_RETRIES) return
    cancelInterstitialRetry()
    val delayMs = RETRY_BASE_DELAY_MS * (1L shl interstitialRetryAttempt)
    interstitialRetryAttempt += 1
    val runnable = Runnable {
      interstitialRetryRunnable = null
      if (!isDestroyed && !isInterstitialLoaded && !isInterstitialLoading) {
        loadInterstitialAd()
      }
    }
    interstitialRetryRunnable = runnable
    mainHandler.postDelayed(runnable, delayMs)
  }

  private fun cancelInterstitialRetry() {
    interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
    interstitialRetryRunnable = null
  }

  private fun failPendingRewardedShow(reason: String) {
    val pending = pendingRewardedShow ?: return
    pendingRewardedShow = null
    mainHandler.removeCallbacks(pending.timeoutRunnable)
    callbacks.onAdLoading(pending.adSlot, pending.rewardType, pending.requestId, false)
    callbacks.onAdUnavailable(pending.adSlot, pending.rewardType, pending.requestId, reason)
  }
}
