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
import teachers.lessonplan.MainActivity
import teachers.lessonplan.R
import java.lang.ref.WeakReference

/**
 * Central AdMob helper for Teacher's Lesson Plan.
 *
 *  - adaptive banner: bottom of the app, above the bottom menu
 *  - interstitial: after every 15 app interactions
 *  - app open: every 15th launch of the app
 *  - rewarded: on every 10th open of the same lesson plan (opt-in dialog,
 *    reward = 30 minutes without ads)
 *  - native: top/bottom of the buy / download section screens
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

    private const val INTERSTITIAL_EVERY = 15
    private const val APP_OPEN_EVERY = 15
    private const val REWARDED_EVERY = 10
    private const val AD_FREE_MS = 30 * 60 * 1000L

    private var currentActivity: WeakReference<Activity>? = null
    private var appOpenAd: AppOpenAd? = null
    private var wantAppOpen = false
    private var showingAppOpen = false
    private var showingInterstitial = false
    private var interstitialAd: InterstitialAd? = null
    private var interstitialLoading = false
    private var rewardedAd: RewardedAd? = null
    private var rewardedLoading = false
    private var nativeAdLoader: AdLoader? = null

    private var appRef: Application? = null
    private var lifecycleRegistered = false
    private var launchRecorded = false

    @Volatile
    private var sdkInitialized = false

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

    /** True while the user has an active rewarded "no ads" window. */
    fun isAdFree(context: Context): Boolean {
        val until = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(PREF_ADFREE_UNTIL, 0L)
        return until > System.currentTimeMillis()
    }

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
            wantAppOpen = launches % APP_OPEN_EVERY == 0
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

        if (allowAppOpen && wantAppOpen) {
            loadAppOpen(app)
        } else {
            wantAppOpen = false
        }
        loadInterstitial(app)
        loadRewarded(app)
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
        if (isAdFree(activity)) {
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
    // interstitial (after every 15th interaction)
    // ------------------------------------------------------------------

    fun onInteraction(activity: Activity) {
        if (!isOnline(activity) || isAdFree(activity)) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val count = prefs.getInt(PREF_INTERACTIONS, 0) + 1
        prefs.edit().putInt(PREF_INTERACTIONS, count).apply()
        if (count % INTERSTITIAL_EVERY != 0) return
        if (showingAppOpen || showingInterstitial) return

        val ad = interstitialAd
        if (ad == null) {
            loadInterstitial(activity.applicationContext)
            return
        }
        interstitialAd = null
        activity.window.decorView.postDelayed({
            if (activity.isFinishing || activity.isDestroyed || isAdFree(activity) ||
                !activity.hasWindowFocus()
            ) {
                // Another screen took focus (e.g. a lesson plan page opened).
                // Keep the loaded ad for the next interaction.
                if (interstitialAd == null) interstitialAd = ad
                return@postDelayed
            }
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
            }
        }, 350)
    }

    private fun loadInterstitial(context: Context) {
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
                        interstitialAd = ad
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        interstitialLoading = false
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

        if (count % REWARDED_EVERY != 0 || isAdFree(activity) || !isOnline(activity)) {
            open()
            return
        }
        val ad = rewardedAd
        if (ad == null) {
            loadRewarded(activity.applicationContext)
            open()
            return
        }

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
                        rewardedAd = ad
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        rewardedLoading = false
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
        Log.d(AD_TAG, "loadBanner: adFree=${isAdFree(activity)} online=${isOnline(activity)} children=${container.childCount} vis=${container.visibility}")
        if (isAdFree(activity) || !isOnline(activity)) {
            container.visibility = View.GONE
            return
        }
        container.post {
            if (activity.isFinishing || activity.isDestroyed) return@post
            if (isAdFree(activity)) {
                container.visibility = View.GONE
                return@post
            }
            // Idempotent: a banner may already be attached from a previous
            // resume; never add a second AdView.
            if (container.childCount > 0) {
                if (container.tag == true) container.visibility = View.VISIBLE
                return@post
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
            Log.d(AD_TAG, "loadBanner post: parentWidth=$parentWidth outer=$outerWidth avail=$availablePx tag=${container.tag}")
            if (availablePx <= 0) return@post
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
                        container.tag = true
                        container.visibility = View.VISIBLE
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        Log.w(AD_TAG, "banner failed: ${error.code} ${error.message}")
                        // Drop the failed view so the next screen/resume can
                        // request a fresh banner instead of staying empty.
                        container.tag = false
                        container.removeAllViews()
                        container.visibility = View.GONE
                    }
                }
            }
            container.removeAllViews()
            container.addView(adView)
            adView.loadAd(AdRequest.Builder().build())
        }
    }

    // ------------------------------------------------------------------
    // native ad (buy / download section screens)
    // ------------------------------------------------------------------

    fun loadNativeAd(context: Context, container: FrameLayout) {
        container.removeAllViews()
        container.visibility = View.GONE
        if (isAdFree(context) || !isOnline(context)) return

        val adView = LayoutInflater.from(context)
            .inflate(R.layout.native_ad, container, false) as NativeAdView
        container.addView(adView)

        val loader = AdLoader.Builder(context, NATIVE_ID)
            .forNativeAd { nativeAd ->
                nativeAdLoader = null
                if (container.childCount == 0) {
                    nativeAd.destroy()
                    return@forNativeAd
                }
                populate(adView, nativeAd)
                adView.tag = nativeAd
                container.visibility = View.VISIBLE
                adView.visibility = View.VISIBLE
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    nativeAdLoader = null
                    container.visibility = View.GONE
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
