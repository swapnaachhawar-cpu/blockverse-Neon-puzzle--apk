package com.example.ads

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.BuildConfig
import com.example.R
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.initialization.AdapterStatus
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import java.lang.ref.WeakReference
import java.util.Collections

/**
 * Modular dual-slot Google AdMob Rewarded Ads manager.
 *
 * Slots:
 * - "primary": Uses `R.string.admob_rewarded_ad_unit_id` (ca-app-pub-9194825305851134/6254916457 in Release)
 *              for 100 Coins, Extra Life, Power-Ups, Special Skin, and Continue Game.
 * - "bonus": Uses `R.string.admob_bonus_rewarded_ad_unit_id` (ca-app-pub-9194825305851134/6254916457 in Release)
 *            for the Bonus Rewards section (200 Bonus Coins, Rare Power-Up, Daily Bonus, Revive).
 *
 * Debug builds (`BuildConfig.DEBUG`) automatically use Google's official sample App ID (via
 * `src/debug/res/values/strings.xml`) and official test Rewarded Ad Unit ID so development never
 * generates invalid traffic or App ID / unit mismatches.
 */
class AdMobRewardedManager(
  context: Context,
  private val callbacks: Listener,
) {
  companion object {
    private const val TAG = "AdMobRewardedManager"
    const val SLOT_PRIMARY = "primary"
    const val SLOT_BONUS = "bonus"
    private const val TEST_REWARDED_AD_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"
    private const val LOAD_TIMEOUT_MS = 10_000L
    private const val MAX_AUTO_RETRIES = 3
    private const val RETRY_BASE_DELAY_MS = 3_000L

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
  }

  private data class PendingShow(
    val activityRef: WeakReference<Activity>,
    val adSlot: String,
    val rewardType: String,
    val requestId: String,
    val timeoutRunnable: Runnable,
  )

  private data class AdSlotState(
    val slotKey: String,
    val adUnitId: String,
    var rewardedAd: RewardedAd? = null,
    var isLoading: Boolean = false,
    var retryAttempt: Int = 0,
    var retryRunnable: Runnable? = null,
    var pendingShow: PendingShow? = null,
  )

  private val appContext = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())

  private val slots: Map<String, AdSlotState> = mapOf(
    SLOT_PRIMARY to AdSlotState(
      slotKey = SLOT_PRIMARY,
      adUnitId = resolveUnitId(appContext.getString(R.string.admob_rewarded_ad_unit_id)),
    ),
    SLOT_BONUS to AdSlotState(
      slotKey = SLOT_BONUS,
      adUnitId = resolveUnitId(appContext.getString(R.string.admob_bonus_rewarded_ad_unit_id)),
    ),
  )

  private var isInitializing = false
  private var isInitialized = false
  private var initializationFailed = false
  private var isShowing = false
  private var isDestroyed = false

  private val consumedRequestIds: MutableSet<String> =
    Collections.synchronizedSet(mutableSetOf())

  private fun resolveUnitId(releaseUnitId: String): String {
    return if (BuildConfig.DEBUG) TEST_REWARDED_AD_UNIT_ID else releaseUnitId
  }

  private fun getSlot(adSlot: String): AdSlotState {
    return slots[adSlot] ?: slots.getValue(SLOT_PRIMARY)
  }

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

  private fun isInternetValidated(): Boolean {
    return try {
      val cm =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
          ?: return false
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
          capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
      } else {
        @Suppress("DEPRECATION")
        cm.activeNetworkInfo?.isConnected == true
      }
    } catch (_: Throwable) {
      isNetworkConnected()
    }
  }

  fun initialize() {
    mainHandler.post {
      if (isDestroyed || isInitialized || isInitializing) return@post
      isInitializing = true
      initializationFailed = false
      try {
        MobileAds.initialize(appContext) { status ->
          if (isDestroyed) return@initialize
          isInitializing = false
          val adapters = status.adapterStatusMap
          val anyReady = adapters.values.any { it.initializationState == AdapterStatus.State.READY }
          if (adapters.isNotEmpty() && !anyReady) {
            Log.w(TAG, "MobileAds initialized with no READY adapters: $adapters")
          } else {
            Log.d(TAG, "MobileAds initialized successfully (${adapters.size} adapter(s))")
          }
          isInitialized = true
          loadAllSlots()
        }
      } catch (t: Throwable) {
        isInitializing = false
        isInitialized = false
        initializationFailed = true
        Log.e(TAG, "MobileAds.initialize threw an exception", t)
        failAllPendingShows(MSG_AD_UNAVAILABLE)
      }
    }
  }

  fun onAppResumed() {
    mainHandler.post {
      if (isDestroyed) return@post
      slots.values.forEach { slot ->
        slot.retryAttempt = 0
      }
      if (!isInitialized && !isInitializing) {
        initialize()
      } else {
        loadAllSlots()
      }
    }
  }

  fun loadAllSlots() {
    loadRewardedAd(SLOT_PRIMARY)
    loadRewardedAd(SLOT_BONUS)
  }

  fun isAdReady(adSlot: String = SLOT_PRIMARY): Boolean {
    if (isDestroyed || isShowing) return false
    val slot = getSlot(adSlot)
    return slot.rewardedAd != null ||
      slots.values.any { it.adUnitId == slot.adUnitId && it.rewardedAd != null }
  }

  fun loadRewardedAd(adSlot: String = SLOT_PRIMARY) {
    mainHandler.post {
      if (isDestroyed) return@post
      val slot = getSlot(adSlot)
      if (slot.isLoading || slot.rewardedAd != null) return@post

      if (!isInitialized) {
        if (!isInitializing) {
          initialize()
        }
        return@post
      }

      if (!isNetworkConnected()) {
        Log.w(TAG, "Skipping rewarded ad load for slot=${slot.slotKey}: device is offline")
        cancelRetry(slot)
        failPendingShow(slot, MSG_NO_INTERNET)
        return@post
      }

      cancelRetry(slot)
      slot.isLoading = true
      val request = AdRequest.Builder().build()

      try {
        RewardedAd.load(
          appContext,
          slot.adUnitId,
          request,
          object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
              if (isDestroyed) return
              slot.isLoading = false
              slot.retryAttempt = 0
              slot.rewardedAd = ad
              cancelRetry(slot)
              callbacks.onAdAvailabilityChanged(slot.slotKey, true)
              Log.d(TAG, "Rewarded ad loaded for slot=${slot.slotKey}")

              val pending = slot.pendingShow
              if (pending != null) {
                slot.pendingShow = null
                mainHandler.removeCallbacks(pending.timeoutRunnable)
                callbacks.onAdLoading(slot.slotKey, pending.rewardType, pending.requestId, false)
                presentLoadedAd(slot, ad, pending.activityRef.get(), pending.rewardType, pending.requestId)
              }
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
              if (isDestroyed) return
              slot.isLoading = false
              slot.rewardedAd = null
              callbacks.onAdAvailabilityChanged(slot.slotKey, false)
              Log.w(
                TAG,
                "Rewarded ad failed to load [slot=${slot.slotKey}, unit=${slot.adUnitId}, " +
                  "code=${error.code}, domain=${error.domain}, message=${error.message}]",
              )

              val offlineFailure =
                !isNetworkConnected() ||
                  (error.code == AdRequest.ERROR_CODE_NETWORK_ERROR && !isInternetValidated())
              val userMessage = if (offlineFailure) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
              failPendingShow(slot, userMessage)

              if (!offlineFailure && isRetryableLoadError(error.code)) {
                scheduleBoundedRetry(slot)
              }
            }
          },
        )
      } catch (t: Throwable) {
        slot.isLoading = false
        slot.rewardedAd = null
        Log.e(TAG, "RewardedAd.load threw an exception for slot=${slot.slotKey}", t)
        failPendingShow(slot, MSG_AD_UNAVAILABLE)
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
      val slot = getSlot(adSlot)
      if (requestId.isBlank() || consumedRequestIds.contains(requestId)) {
        callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, "This reward request was already processed.")
        return@post
      }

      if (activity == null || activity.isFinishing || activity.isDestroyed) {
        callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, MSG_AD_UNAVAILABLE)
        return@post
      }

      if (isShowing || slot.pendingShow != null) {
        callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, "An ad is already loading or playing.")
        return@post
      }

      val ad = slot.rewardedAd ?: slots.values.firstOrNull {
        it.slotKey != slot.slotKey && it.adUnitId == slot.adUnitId && it.rewardedAd != null
      }?.let { siblingSlot ->
        val cached = siblingSlot.rewardedAd
        siblingSlot.rewardedAd = null
        callbacks.onAdAvailabilityChanged(siblingSlot.slotKey, false)
        loadRewardedAd(siblingSlot.slotKey)
        cached
      }
      if (ad != null) {
        presentLoadedAd(slot, ad, activity, rewardType, requestId)
        return@post
      }

      if (!isNetworkConnected()) {
        callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, MSG_NO_INTERNET)
        return@post
      }

      // Reset automatic retry cap for an explicit user tap and ensure SDK + slot load are active
      slot.retryAttempt = 0
      cancelRetry(slot)
      callbacks.onAdLoading(slot.slotKey, rewardType, requestId, true)

      val timeoutRunnable = Runnable {
        val pending = slot.pendingShow ?: return@Runnable
        if (pending.requestId == requestId) {
          slot.pendingShow = null
          callbacks.onAdLoading(slot.slotKey, rewardType, requestId, false)
          val reason = if (!isNetworkConnected()) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
          callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, reason)
        }
      }
      slot.pendingShow = PendingShow(
        activityRef = WeakReference(activity),
        adSlot = slot.slotKey,
        rewardType = rewardType,
        requestId = requestId,
        timeoutRunnable = timeoutRunnable,
      )
      mainHandler.postDelayed(timeoutRunnable, LOAD_TIMEOUT_MS)

      if (!isInitialized && !isInitializing) {
        initialize()
      } else {
        loadRewardedAd(slot.slotKey)
      }
    }
  }

  fun destroy() {
    mainHandler.post {
      isDestroyed = true
      slots.values.forEach { slot ->
        cancelRetry(slot)
        slot.pendingShow?.let { pending ->
          mainHandler.removeCallbacks(pending.timeoutRunnable)
        }
        slot.pendingShow = null
        slot.rewardedAd = null
        slot.isLoading = false
      }
    }
  }

  private fun isRetryableLoadError(errorCode: Int): Boolean {
    // Do not auto-retry configuration errors (INVALID_REQUEST = 1, APP_ID_MISMATCH = 8)
    return errorCode != AdRequest.ERROR_CODE_INVALID_REQUEST && errorCode != 8
  }

  private fun scheduleBoundedRetry(slot: AdSlotState) {
    if (isDestroyed || slot.retryAttempt >= MAX_AUTO_RETRIES) {
      Log.d(
        TAG,
        "Not scheduling retry for slot=${slot.slotKey} (attempt=${slot.retryAttempt}/$MAX_AUTO_RETRIES)",
      )
      return
    }
    cancelRetry(slot)
    val delayMs = RETRY_BASE_DELAY_MS * (1L shl slot.retryAttempt)
    slot.retryAttempt += 1
    val runnable = Runnable {
      slot.retryRunnable = null
      if (!isDestroyed && slot.rewardedAd == null && !slot.isLoading) {
        loadRewardedAd(slot.slotKey)
      }
    }
    slot.retryRunnable = runnable
    Log.d(
      TAG,
      "Scheduling bounded retry #${slot.retryAttempt}/$MAX_AUTO_RETRIES for slot=${slot.slotKey} in ${delayMs}ms",
    )
    mainHandler.postDelayed(runnable, delayMs)
  }

  private fun cancelRetry(slot: AdSlotState) {
    slot.retryRunnable?.let { mainHandler.removeCallbacks(it) }
    slot.retryRunnable = null
  }

  private fun failPendingShow(slot: AdSlotState, reason: String) {
    val pending = slot.pendingShow ?: return
    slot.pendingShow = null
    mainHandler.removeCallbacks(pending.timeoutRunnable)
    callbacks.onAdLoading(slot.slotKey, pending.rewardType, pending.requestId, false)
    callbacks.onAdUnavailable(slot.slotKey, pending.rewardType, pending.requestId, reason)
  }

  private fun failAllPendingShows(reason: String) {
    slots.values.forEach { failPendingShow(it, reason) }
  }

  private fun presentLoadedAd(
    slot: AdSlotState,
    ad: RewardedAd,
    activity: Activity?,
    rewardType: String,
    requestId: String,
  ) {
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, MSG_AD_UNAVAILABLE)
      return
    }
    var rewardEarnedThisAd = false
    isShowing = true

    ad.fullScreenContentCallback =
      object : FullScreenContentCallback() {
        override fun onAdShowedFullScreenContent() {
          callbacks.onAdStarted(slot.slotKey, rewardType, requestId)
        }

        override fun onAdDismissedFullScreenContent() {
          isShowing = false
          slot.rewardedAd = null
          callbacks.onAdAvailabilityChanged(slot.slotKey, false)
          callbacks.onAdClosed(slot.slotKey, rewardType, requestId, rewardEarnedThisAd)
          loadRewardedAd(slot.slotKey)
        }

        override fun onAdFailedToShowFullScreenContent(adError: AdError) {
          isShowing = false
          slot.rewardedAd = null
          callbacks.onAdAvailabilityChanged(slot.slotKey, false)
          Log.w(
            TAG,
            "Rewarded ad failed to show [slot=${slot.slotKey}, code=${adError.code}, message=${adError.message}]",
          )
          val reason = if (!isNetworkConnected()) MSG_NO_INTERNET else MSG_AD_UNAVAILABLE
          callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, reason)
          loadRewardedAd(slot.slotKey)
        }
      }

    try {
      ad.show(activity) { rewardItem ->
        if (!rewardEarnedThisAd && consumedRequestIds.add(requestId)) {
          rewardEarnedThisAd = true
          callbacks.onRewardEarned(
            adSlot = slot.slotKey,
            rewardType = rewardType,
            requestId = requestId,
            amount = rewardItem.amount,
            currencyType = rewardItem.type,
          )
        }
      }
    } catch (t: Throwable) {
      isShowing = false
      slot.rewardedAd = null
      callbacks.onAdAvailabilityChanged(slot.slotKey, false)
      Log.e(TAG, "Exception calling ad.show() for slot=${slot.slotKey}", t)
      callbacks.onAdUnavailable(slot.slotKey, rewardType, requestId, MSG_AD_UNAVAILABLE)
      loadRewardedAd(slot.slotKey)
    }
  }
}
