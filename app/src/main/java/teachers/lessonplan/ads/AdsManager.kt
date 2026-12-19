package teachers.lessonplan.ads

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RatingBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import teachers.lessonplan.MainActivity
import teachers.lessonplan.R
import teachers.lessonplan.data.ConfigRepository
import java.lang.ref.WeakReference

/**
 * Central AdMob helper for Teacher's Lesson Plan.
 *
 *  - adaptive banner: bottom of the app, above the bottom menu
 *  - interstitial: after every N app interactions (default 15)
 *  - app open: every Nth launch of the app (default 15)
 *  - rewarded: on every Nth open of the same lesson plan (default 10,
 *    opt-in dialog, reward = 30 minutes without ads)
 *  - native: bottom/top of the buy / download section screens
 *
 * Every format can be allowed or blocked remotely from GitHub through the
 * top-level "ads" object in config/app_config.json:
 *
 *   "ads": {
 *     "enabled": true,        // master switch: false turns off ALL ads
 *     "banner": true,         // bottom banner (Home + in-app browser)
 *     "interstitial": true,   // full-screen ad after interactions
 *     "appOpen": true,        // full-screen ad on app launch
 *     "rewarded": true,       // reward video dialog on lesson-plan icons
 *     "native": true,         // native card in buy / download sections
 *     "interstitialEvery": 15,
 *     "appOpenEvery": 15,
 *     "rewardedEvery": 10
 *   }
 *
 * Missing keys default to allowed (true) / the default frequency, so an
 * older config keeps working. Changes are picked up after the config is
 * refreshed (next launch or Info -> Refresh Content).
 */
object AdsManager {

    const val APP_OPEN_ID = "ca-app-pub-1140937653257402/2357826717"
    const val BANNER_ID = "ca-app-pub-1140937653257402/7459595064"
    const val INTERSTITIAL_ID = "ca-app-pub-1140937653257402/8835674305"
    const val REWARDED_ID = "ca-app-pub-1140937653257402/1898846152"
    const val NATIVE_ID = "ca-app-pub-1140937653257402/3959333751"

    private const val PREFS = "ads_state"
    private const val AD_TAG = "TLP-Ads"
    private const val PREF_LAUNCHES = "launches"
    private const val PREF_INTERACTIONS = "interactions"
    private const val PREF_ADFREE_UNTIL = "ad_free_until"
    private const val PREF_REWARD_PREFIX = "reward_open_"

    private const val DEFAULT_INTERSTITIAL_EVERY = 15
    private const val DEFAULT_APP_OPEN_EVERY = 15
    private const val DEFAULT_REWARDED_EVERY = 10
    private const val AD_FREE_MS = 30 * 60 * 1000L

    private const val BANNER_MAX_RETRIES = 3
    private const val NATIVE_MAX_RETRIES = 2

    private var currentActivity: WeakReference<Activity>? = null
    private var appOpenAd: AppOpenAd? = null
    private var wantAppOpen = false
    private var showingAppOpen = false
    private var showingInterstitial = false
    private var interstitialAd: InterstitialAd? = null
    private var interstitialLoading = false
    private var interstitialDue = false
    private var rewardedAd: RewardedAd? = null
    private var rewardedLoading = false
    private var rewardedDueKey: String? = null
    private var nativeAdLoader: AdLoader? = null

    private var appRef: Application? = null
    private var lifecycleRegistered = false
    private var launchRecorded = false

    @Volatile
    private var sdkInitialized = false

    // ------------------------------------------------------------------
    // remote ads switches (config/app_config.json -> "ads")
    // ------------------------------------------------------------------

    private fun adsConfig(context: Context): JSONObject? =
        ConfigRepository.config(context.applicationContext).optJSONObject("ads")

    /** Master switch: false hides every ad format. Defaults to true. */
    fun areAdsEnabled(context: Context): Boolean =
        adsConfig(context)?.optBoolean("enabled", true) ?: true

    /**
     * True when the given format ("banner", "interstitial", "appOpen",
     * "rewarded", "native") is allowed by the remote config.
     */
    fun isFormatEnabled(context: Context, format: String): Boolean {
        val ads = adsConfig(context) ?: return true
        if (!ads.optBoolean("enabled", true)) return false
        return ads.optBoolean(format, true)
    }

    private fun every(context: Context, key: String, default: Int): Int {
        val ads = adsConfig(context) ?: return default
        return ads.optInt(key, default).coerceIn(1, 1000)
    }

    // ------------------------------------------------------------------
    // lifecycle / helpers
    // ------------------------------------------------------------------

    /** True when a network with internet capability is currently active. */
    fun isOnline(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    /** Milliseconds left in the rewarded "no ads" window (0 when none). */
    private fun adFreeRemaining(context: Context): Long {
        val until = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(PREF_ADFREE_UNTIL, 0L)
        return (until - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    /** True while the user has an active rewarded "no ads" window. */
    fun isAdFree(context: Context): Boolean = adFreeRemaining(context) > 0L

    /**
     * Safe to call more than once. Called after the first frame is drawn so
     * AdMob initialisation never blocks process startup.
     */
    fun initialize(app: Application) {
        appRef = app
        registerLifecycle(app)

        if (!launchRecorded) {
            launchRecorded = true
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val launches = prefs.getInt(PREF_LAUNCHES, 0) + 1
            prefs.edit().putInt(PREF_LAUNCHES, launches).apply()
            val every = every(app, "appOpenEvery", DEFAULT_APP_OPEN_EVERY)
            wantAppOpen = launches % every == 0 && isFormatEnabled(app, "appOpen")
            Log.d(AD_TAG, "launch #$launches appOpenEvery=$every wantAppOpen=$wantAppOpen")
        }

        initSdkIfPossible(app, allowAppOpen = true)
    }

    private fun registerLifecycle(app: Application) {
        if (lifecycleRegistered) return
        lifecycleRegistered = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                this@AdsManager.onActivityResumed(activity)
            }

            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                if (activity === currentActivity?.get()) currentActivity = null
            }
        })
    }

    private fun initSdkIfPossible(app: Application, allowAppOpen: Boolean) {
        if (sdkInitialized || !isOnline(app)) return
        sdkInitialized = true

        try {
            MobileAds.initialize(app)
        } catch (_: Exception) {
            // Advertising must never break the app.
        }

        // Master switch off: keep the SDK initialised (so turning ads back on
        // can work without restarting) but never request anything.
        if (!areAdsEnabled(app)) {
            wantAppOpen = false
            appOpenAd = null
            interstitialAd = null
            rewardedAd = null
            return
        }

        if (allowAppOpen && wantAppOpen) {
            loadAppOpen(app)
        } else {
            wantAppOpen = false
        }
        loadInterstitial(app)
        loadRewarded(app)
    }

    /**
     * Re-applies the remote "ads" switches after config/app_config.json has
     * been refreshed. Called by MainActivity when content is rebuilt and when
     * Info -> Refresh Content finishes.
     */
    fun onConfigChanged(activity: Activity) {
        if (!areAdsEnabled(activity)) {
            wantAppOpen = false
            appOpenAd = null
            interstitialAd = null
            rewardedAd = null
            interstitialDue = false
            rewardedDueKey = null
            Log.d(AD_TAG, "remote config: ALL ADS DISABLED")
            return
        }
        if (!isFormatEnabled(activity, "appOpen")) {
            wantAppOpen = false
            appOpenAd = null
        }
        if (!isFormatEnabled(activity, "interstitial")) {
            interstitialAd = null
            interstitialDue = false
        } else {
            loadInterstitial(activity.applicationContext)
        }
        if (!isFormatEnabled(activity, "rewarded")) {
            rewardedAd = null
            rewardedDueKey = null
        } else {
            loadRewarded(activity.applicationContext)
        }
        Log.d(
            AD_TAG,
            "remote config: banner=${isFormatEnabled(activity, "banner")} " +
                "interstitial=${isFormatEnabled(activity, "interstitial")} " +
                "appOpen=${isFormatEnabled(activity, "appOpen")} " +
                "rewarded=${isFormatEnabled(activity, "rewarded")} " +
                "native=${isFormatEnabled(activity, "native")}"
        )
    }

    /**
     * Tracks the visible activity. Call from [MainActivity.onResume] as well,
     * because [initialize] may run after the first resume.
     */
    fun onActivityResumed(activity: Activity) {
        currentActivity = WeakReference(activity)
        val app = appRef
        if (app != null && !sdkInitialized) {
            // Late initialisation (offline at launch) must not surprise the
            // user with an app-open ad mid-session.
            initSdkIfPossible(app, allowAppOpen = false)
        } else if (sdkInitialized) {
            if (interstitialAd == null) loadInterstitial(activity.applicationContext)
            if (rewardedAd == null) loadRewarded(activity.applicationContext)
        }
        if (activity is MainActivity) maybeShowAppOpen()
    }

    // ------------------------------------------------------------------
    // app open (every 15th launch)
    // ------------------------------------------------------------------

    private fun loadAppOpen(context: Context) {
        if (!isFormatEnabled(context, "appOpen")) return
        if (!isOnline(context)) return
        try {
            AppOpenAd.load(
                context,
                APP_OPEN_ID,
                AdRequest.Builder().build(),
                AppOpenAd.APP_OPEN_AD_ORIENTATION_PORTRAIT,
                object : AppOpenAd.AppOpenAdLoadCallback() {
                    override fun onAdLoaded(ad: AppOpenAd) {
                        if (isAdFree(context) || !wantAppOpen) {
                            appOpenAd = null
                            wantAppOpen = false
                            return
                        }
                        appOpenAd = ad
                        maybeShowAppOpen()
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        appOpenAd = null
                    }
                }
            )
        } catch (_: Exception) {
            appOpenAd = null
        }
    }

    private fun maybeShowAppOpen() {
        if (!wantAppOpen || showingAppOpen || showingInterstitial) return
        val ad = appOpenAd ?: return
        val activity = currentActivity?.get() ?: return
        if (activity !is MainActivity || activity.isFinishing || activity.isDestroyed) return
        if (isAdFree(activity) || !isFormatEnabled(activity, "appOpen")) {
            wantAppOpen = false
            appOpenAd = null
            return
        }

        wantAppOpen = false
        appOpenAd = null
        showingAppOpen = true
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                showingAppOpen = false
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                showingAppOpen = false
            }
        }
        try {
            ad.show(activity)
        } catch (_: Exception) {
            showingAppOpen = false
        }
    }

    // ------------------------------------------------------------------
    // interstitial (after every Nth interaction, default 15)
    // ------------------------------------------------------------------

    fun onInteraction(activity: Activity) {
        if (!isFormatEnabled(activity, "interstitial") || !isOnline(activity) || isAdFree(activity)) {
            interstitialDue = false
            return
        }
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val count = prefs.getInt(PREF_INTERACTIONS, 0) + 1
        prefs.edit().putInt(PREF_INTERACTIONS, count).apply()
        val every = every(activity, "interstitialEvery", DEFAULT_INTERSTITIAL_EVERY)
        if (count % every == 0) {
            interstitialDue = true
            Log.d(AD_TAG, "interaction #$count -> interstitial due (every $every)")
        }
        // If the Nth interaction opened another screen (browser, in-app
        // page) the ad could not be shown then; it stays due and is shown on
        // the next interaction instead of waiting another full cycle.
        if (!interstitialDue) return
        if (showingAppOpen || showingInterstitial) return

        val ad = interstitialAd
        if (ad == null) {
            loadInterstitial(activity.applicationContext)
            return
        }
        interstitialAd = null
        activity.window.decorView.postDelayed({
            if (activity.isFinishing || activity.isDestroyed || isAdFree(activity) ||
                !isFormatEnabled(activity, "interstitial") || !activity.hasWindowFocus()
            ) {
                // Another screen took focus (e.g. a lesson plan page opened).
                // Keep the loaded ad and the "due" flag for the next interaction.
                if (interstitialAd == null) interstitialAd = ad
                return@postDelayed
            }
            interstitialDue = false
            showingInterstitial = true
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    showingInterstitial = false
                    loadInterstitial(activity.applicationContext)
                }

                override fun onAdFailedToShowFullScreenContent(error: AdError) {
                    showingInterstitial = false
                    loadInterstitial(activity.applicationContext)
                }
            }
            try {
                ad.show(activity)
            } catch (_: Exception) {
                showingInterstitial = false
                if (interstitialAd == null) interstitialAd = ad
                interstitialDue = true
            }
        }, 350)
    }

    private fun loadInterstitial(context: Context) {
        if (!isFormatEnabled(context, "interstitial")) return
        if (!isOnline(context) || interstitialLoading || interstitialAd != null) return
        interstitialLoading = true
        try {
            InterstitialAd.load(
                context,
                INTERSTITIAL_ID,
                AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        interstitialLoading = false
                        if (!isFormatEnabled(context, "interstitial") || !areAdsEnabled(context)) {
                            interstitialAd = null
                        } else {
                            interstitialAd = ad
                        }
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        interstitialLoading = false
                        Log.w(AD_TAG, "interstitial failed: ${error.code} ${error.message}")
                    }
                }
            )
        } catch (_: Exception) {
            interstitialLoading = false
        }
    }

    // ------------------------------------------------------------------
    // rewarded (every 10th open of the same lesson plan icon)
    // ------------------------------------------------------------------

    /**
     * Call when one of the five lesson plan icons is tapped. Every 10th tap
     * of the same icon offers an optional rewarded video; whether the user
     * watches or skips, [open] is invoked exactly once to open the lesson plan.
     */
    fun onLessonPlanOpen(activity: Activity, rewardKey: String, open: () -> Unit) {
        if (rewardKey.isBlank()) {
            open()
            return
        }
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = PREF_REWARD_PREFIX + rewardKey
        val count = prefs.getInt(key, 0) + 1
        prefs.edit().putInt(key, count).apply()

        val every = every(activity, "rewardedEvery", DEFAULT_REWARDED_EVERY)
        if (count % every == 0) {
            // Remember that an offer is due so a not-yet-loaded ad is offered
            // on the next tap instead of being skipped until the next cycle.
            rewardedDueKey = rewardKey
            Log.d(AD_TAG, "rewarded due for $rewardKey (open #$count, every $every)")
        }
        if (rewardedDueKey != rewardKey || isAdFree(activity) || !isOnline(activity) ||
            !isFormatEnabled(activity, "rewarded")
        ) {
            open()
            return
        }
        val ad = rewardedAd
        if (ad == null) {
            loadRewarded(activity.applicationContext)
            open()
            return
        }
        rewardedDueKey = null

        var finished = false
        val proceed: () -> Unit = {
            if (!finished) {
                finished = true
                open()
            }
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.reward_title)
            .setMessage(R.string.reward_message)
            .setPositiveButton(R.string.reward_watch) { _, _ ->
                showRewarded(activity, ad, proceed)
            }
            .setNegativeButton(R.string.reward_no_thanks) { _, _ -> proceed() }
            .setOnCancelListener { proceed() }
            .show()
    }

    private fun showRewarded(activity: Activity, ad: RewardedAd, proceed: () -> Unit) {
        rewardedAd = null
        var done = false
        fun finish() {
            if (!done) {
                done = true
                proceed()
            }
        }
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                finish()
                loadRewarded(activity.applicationContext)
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                finish()
                loadRewarded(activity.applicationContext)
            }
        }
        try {
            ad.show(activity) { _ ->
                val until = System.currentTimeMillis() + AD_FREE_MS
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(PREF_ADFREE_UNTIL, until).apply()
                Toast.makeText(activity, R.string.reward_earned, Toast.LENGTH_LONG).show()
                (activity as? MainActivity)?.onAdFreeChanged()
            }
        } catch (_: Exception) {
            finish()
            loadRewarded(activity.applicationContext)
        }
    }

    private fun loadRewarded(context: Context) {
        if (!isFormatEnabled(context, "rewarded")) return
        if (!isOnline(context) || rewardedLoading || rewardedAd != null) return
        rewardedLoading = true
        try {
            RewardedAd.load(
                context,
                REWARDED_ID,
                AdRequest.Builder().build(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        rewardedLoading = false
                        rewardedAd = if (isFormatEnabled(context, "rewarded")) ad else null
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        rewardedLoading = false
                        Log.w(AD_TAG, "rewarded failed: ${error.code} ${error.message}")
                    }
                }
            )
        } catch (_: Exception) {
            rewardedLoading = false
        }
    }

    // ------------------------------------------------------------------
    // adaptive banner
    // ------------------------------------------------------------------

    fun loadBanner(activity: Activity, container: FrameLayout) {
        Log.d(
            AD_TAG,
            "loadBanner: enabled=${isFormatEnabled(activity, "banner")} adFree=${isAdFree(activity)} " +
                "online=${isOnline(activity)} children=${container.childCount} vis=${container.visibility}"
        )
        if (!isFormatEnabled(activity, "banner")) {
            container.tag = false
            container.removeAllViews()
            container.visibility = View.GONE
            Log.d(AD_TAG, "banner hidden: disabled by remote config")
            return
        }
        if (isAdFree(activity)) {
            container.tag = false
            container.removeAllViews()
            container.visibility = View.GONE
            scheduleBannerAfterAdFree(activity, container)
            return
        }
        if (!isOnline(activity)) {
            container.visibility = View.GONE
            return
        }
        container.post {
            loadBannerInternal(activity, container, attempt = 0)
        }
    }

    /** Re-checks the banner when the rewarded no-ads window ends. */
    private fun scheduleBannerAfterAdFree(activity: Activity, container: FrameLayout) {
        val remaining = adFreeRemaining(activity)
        container.postDelayed({
            if (!activity.isFinishing && !activity.isDestroyed) {
                loadBanner(activity, container)
            }
        }, remaining + 300L)
    }

    private fun loadBannerInternal(activity: Activity, container: FrameLayout, attempt: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!isFormatEnabled(activity, "banner")) {
            container.tag = false
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        if (isAdFree(activity)) {
            container.tag = false
            container.removeAllViews()
            container.visibility = View.GONE
            scheduleBannerAfterAdFree(activity, container)
            return
        }
        if (!isOnline(activity)) {
            container.visibility = View.GONE
            return
        }
        // Idempotent: a banner may already be attached (loaded or still
        // loading) from a previous call; never add a second AdView.
        if (container.childCount > 0) {
            if (container.tag == true) container.visibility = View.VISIBLE
            return
        }

        val density = activity.resources.displayMetrics.density
        // The container starts GONE, so its own measured width is 0.
        // Take the available width from its parent instead.
        val parent = container.parent as? View
        val parentWidth = parent?.width ?: 0
        val outerWidth = if (parentWidth > 0) {
            parentWidth - (parent?.paddingLeft ?: 0) - (parent?.paddingRight ?: 0)
        } else {
            activity.resources.displayMetrics.widthPixels
        }
        val availablePx = outerWidth - container.paddingStart - container.paddingEnd
        Log.d(AD_TAG, "loadBanner post: parentWidth=$parentWidth outer=$outerWidth avail=$availablePx attempt=$attempt")
        if (availablePx <= 0) return
        val widthDp = (availablePx / density).toInt()
        val adSize =
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)

        val adView = AdView(activity).apply {
            layoutParams = if (adSize.height > 0) {
                FrameLayout.LayoutParams(
                    (adSize.width * density).toInt(),
                    (adSize.height * density).toInt(),
                    Gravity.CENTER_HORIZONTAL
                )
            } else {
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            }
            setAdSize(adSize)
            adUnitId = BANNER_ID
            adListener = object : AdListener() {
                override fun onAdLoaded() {
                    Log.d(AD_TAG, "banner loaded: ${adSize.width}x${adSize.height}dp childSize=${width}x${height}")
                    if (!isFormatEnabled(activity, "banner") || isAdFree(activity)) {
                        container.tag = false
                        container.removeAllViews()
                        container.visibility = View.GONE
                        return
                    }
                    container.tag = true
                    container.visibility = View.VISIBLE
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    Log.w(AD_TAG, "banner failed: ${error.code} ${error.message} (attempt ${attempt + 1})")
                    // Drop the failed view so a resume/next call can request a
                    // fresh banner instead of staying empty.
                    container.tag = false
                    container.removeAllViews()
                    container.visibility = View.GONE
                    // Automatic retry with backoff while this screen is open
                    // (covers a slow / flaky network at launch).
                    if (attempt < BANNER_MAX_RETRIES) {
                        container.postDelayed({
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                loadBannerInternal(activity, container, attempt + 1)
                            }
                        }, 4000L * (attempt + 1))
                    }
                }
            }
        }
        container.tag = null
        container.removeAllViews()
        container.addView(adView)
        adView.loadAd(AdRequest.Builder().build())
    }

    // ------------------------------------------------------------------
    // native ad (buy / download section screens)
    // ------------------------------------------------------------------

    fun loadNativeAd(context: Context, container: FrameLayout) {
        loadNativeAdInternal(context, container, attempt = 0)
    }

    private fun loadNativeAdInternal(context: Context, container: FrameLayout, attempt: Int) {
        container.removeAllViews()
        container.visibility = View.GONE
        if (!isFormatEnabled(context, "native")) {
            Log.d(AD_TAG, "native ad hidden: disabled by remote config")
            return
        }
        if (isAdFree(context) || !isOnline(context)) return

        val adView = LayoutInflater.from(context)
            .inflate(R.layout.native_ad, container, false) as NativeAdView
        container.addView(adView)

        val loader = AdLoader.Builder(context, NATIVE_ID)
            .forNativeAd { nativeAd ->
                nativeAdLoader = null
                if (container.indexOfChild(adView) < 0 ||
                    !isFormatEnabled(context, "native") || isAdFree(context)
                ) {
                    nativeAd.destroy()
                    return@forNativeAd
                }
                populate(adView, nativeAd)
                adView.tag = nativeAd
                container.visibility = View.VISIBLE
                adView.visibility = View.VISIBLE
                Log.d(AD_TAG, "native ad loaded")
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    nativeAdLoader = null
                    container.visibility = View.GONE
                    Log.w(AD_TAG, "native failed: ${error.code} ${error.message} (attempt ${attempt + 1})")
                    if (attempt < NATIVE_MAX_RETRIES) {
                        container.postDelayed({
                            if (container.isAttachedToWindow && container.childCount > 0) {
                                loadNativeAdInternal(context, container, attempt + 1)
                            }
                        }, 4000L * (attempt + 1))
                    }
                }
            })
            .build()
        nativeAdLoader = loader
        try {
            loader.loadAd(AdRequest.Builder().build())
        } catch (_: Exception) {
            nativeAdLoader = null
            container.removeAllViews()
            container.visibility = View.GONE
            if (attempt < NATIVE_MAX_RETRIES) {
                container.postDelayed({
                    if (container.isAttachedToWindow && container.childCount > 0) {
                        loadNativeAdInternal(context, container, attempt + 1)
                    }
                }, 4000L * (attempt + 1))
            }
        }
    }

    /** Releases a native ad when its screen goes away. */
    fun destroyNativeAd(container: FrameLayout?) {
        if (container == null) return
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is NativeAdView) {
                (child.tag as? NativeAd)?.destroy()
            }
        }
        container.removeAllViews()
        container.visibility = View.GONE
    }

    private fun populate(adView: NativeAdView, ad: NativeAd) {
        val headline = adView.findViewById<TextView>(R.id.adHeadline)
        val body = adView.findViewById<TextView>(R.id.adBody)
        val icon = adView.findViewById<ImageView>(R.id.adIcon)
        val cta = adView.findViewById<Button>(R.id.adCta)
        val media = adView.findViewById<com.google.android.gms.ads.nativead.MediaView>(R.id.adMedia)
        val stars = adView.findViewById<RatingBar>(R.id.adStars)

        adView.headlineView = headline
        adView.bodyView = body
        adView.iconView = icon
        adView.callToActionView = cta
        adView.mediaView = media
        adView.starRatingView = stars

        headline.text = ad.headline
        body.text = ad.body
        body.visibility = if (ad.body.isNullOrBlank()) View.GONE else View.VISIBLE
        cta.text = ad.callToAction ?: "Learn more"
        cta.visibility = if (ad.callToAction.isNullOrBlank()) View.GONE else View.VISIBLE

        val drawable = ad.icon?.drawable
        if (drawable != null) {
            icon.setImageDrawable(drawable)
            icon.visibility = View.VISIBLE
        } else {
            icon.visibility = View.GONE
        }

        val mediaContent = ad.mediaContent
        if (mediaContent != null) {
            media.mediaContent = mediaContent
            media.visibility = View.VISIBLE
        } else {
            media.visibility = View.GONE
        }

        val rating = ad.starRating
        if (rating != null) {
            stars.rating = rating.toFloat()
            stars.visibility = View.VISIBLE
        } else {
            stars.visibility = View.GONE
        }

        adView.setNativeAd(ad)
    }
}
