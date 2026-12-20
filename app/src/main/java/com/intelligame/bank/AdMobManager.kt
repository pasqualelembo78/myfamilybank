package com.intelligame.bank

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.OnUserEarnedRewardListener
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback

/**
 * Gestione Google AdMob per l'app User.
 *
 * ID di produzione (account AdMob): TEST_APP_ID nel manifest e le costanti
 * di unit ID qui sotto.
 *
 * Vincoli rispettati:
 * - il rewarded viene mostrato SOLO alla conferma di un'attività da parte
 *   della bambina (ActivitiesActivity.submitAfterReward); nessun annuncio
 *   viene attivato dalla navigazione o dal riscatto di un premio;
 * - l'interstitial non è più usato nella navigazione: la UI non mostra
 *   annunci a ogni tap;
 * - il banner è una posizione 'banner' configurabile dal backend (AdPlacement)
 *   e viene inflato in fondo a ogni pagina da AdMobBanner/BaseNavActivity.
 *
 * Ogni operazione AdMob viene tracciata in AppLog (tag ADS) per poter
 * diagnosticare dall'interno dell'app perché un annuncio non compare.
 */
object AdMobManager {

    private const val TAG = "ADS"
    const val TEST_APP_ID = "ca-app-pub-2572171530354182~9302575563"
    const val TEST_BANNER_UNIT = "ca-app-pub-2572171530354182/4554837884"
    const val TEST_REWARDED_UNIT = "ca-app-pub-2572171530354182/3364366528"
    const val TEST_INTERSTITIAL_UNIT = "ca-app-pub-2572171530354182/4171694505"

    @Volatile private var initialized = false

    /** Inizializzazione una sola volta dell'SDK Google Mobile Ads. */
    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            AppLog.i(TAG, "MobileAds.initialize() avviato (versione SDK=${MobileAds.getVersion()})")
            try {
                MobileAds.initialize(context.applicationContext) { status ->
                    val adapters = status.adapterStatusMap
                    AppLog.i(
                        TAG,
                        "MobileAds.initialize() completato: adapter=${adapters.size} " +
                            adapters.map { "${it.key}=${it.value.initializationState}" }.joinToString(", ")
                    )
                }
            } catch (e: Exception) {
                AppLog.e(TAG, "MobileAds.initialize() fallito: ${e.message}", e)
            }
        }
    }

    fun request(): AdRequest {
        val req = AdRequest.Builder().build()
        AppLog.i(TAG, "AdRequest creato")
        return req
    }

    fun showRewarded(context: Context, activity: Activity?, onReward: (() -> Unit)?, onUnavailable: (() -> Unit)?) {
        ensureInitialized(context)
        AppLog.i(TAG, "Rewarded load richiesto: unit=$TEST_REWARDED_UNIT")
        RewardedAd.load(context, TEST_REWARDED_UNIT, request(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                AppLog.i(TAG, "Rewarded caricato, visualizzazione richiesta")
                ad.setFullScreenContentCallback(object : FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() { AppLog.i(TAG, "Rewarded chiuso") }
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        AppLog.w(TAG, "Rewarded show fallito: code=${adError.code} msg=${adError.message}")
                        onUnavailable?.invoke()
                    }
                })
                val act = activity ?: run {
                    AppLog.w(TAG, "Rewarded non mostrato: activity null")
                    onUnavailable?.invoke()
                    return
                }
                ad.show(act, object : OnUserEarnedRewardListener {
                    override fun onUserEarnedReward(rewardItem: com.google.android.gms.ads.rewarded.RewardItem) {
                        AppLog.i(TAG, "Rewarded premio ottenuto -> azione confermata")
                        onReward?.invoke()
                    }
                })
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                AppLog.w(
                    TAG,
                    "Rewarded load FALLITO: code=${loadAdError.code} domain=${loadAdError.domain} " +
                        "msg=${loadAdError.message}"
                )
                onUnavailable?.invoke()
            }
        })
    }

    fun showInterstitial(context: Context, activity: Activity?, onDismiss: (() -> Unit)?) {
        ensureInitialized(context)
        AppLog.i(TAG, "Interstitial load richiesto: unit=$TEST_INTERSTITIAL_UNIT")
        InterstitialAd.load(context, TEST_INTERSTITIAL_UNIT, request(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) {
                AppLog.i(TAG, "Interstitial caricato, visualizzazione richiesta")
                ad.setFullScreenContentCallback(object : FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() { AppLog.i(TAG, "Interstitial chiuso"); onDismiss?.invoke() }
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        AppLog.w(TAG, "Interstitial show fallito: code=${adError.code} msg=${adError.message}")
                        onDismiss?.invoke()
                    }
                })
                val act = activity ?: run {
                    AppLog.w(TAG, "Interstitial non mostrato: activity null")
                    onDismiss?.invoke()
                    return
                }
                ad.show(act)
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                AppLog.w(
                    TAG,
                    "Interstitial load FALLITO: code=${loadAdError.code} domain=${loadAdError.domain} " +
                        "msg=${loadAdError.message}"
                )
                onDismiss?.invoke()
            }
        })
    }
}
