package com.intelligame.bank

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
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
 */
object AdMobManager {

    const val TEST_APP_ID = "ca-app-pub-2572171530354182~9302575563"
    const val TEST_BANNER_UNIT = "ca-app-pub-2572171530354182/4554837884"
    const val TEST_REWARDED_UNIT = "ca-app-pub-2572171530354182/3364366528"
    const val TEST_INTERSTITIAL_UNIT = "ca-app-pub-2572171530354182/4171694505"

    fun request(): AdRequest = AdRequest.Builder().build()

    fun showRewarded(context: Context, activity: Activity?, onReward: (() -> Unit)?, onUnavailable: (() -> Unit)?) {
        RewardedAd.load(context, TEST_REWARDED_UNIT, request(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                ad.setFullScreenContentCallback(object : FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() {}
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {}
                })
                val act = activity ?: return
                ad.show(act, object : OnUserEarnedRewardListener {
                    override fun onUserEarnedReward(rewardItem: com.google.android.gms.ads.rewarded.RewardItem) {
                        onReward?.invoke()
                    }
                })
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                onUnavailable?.invoke()
            }
        })
    }

    fun showInterstitial(context: Context, activity: Activity?, onDismiss: (() -> Unit)?) {
        InterstitialAd.load(context, TEST_INTERSTITIAL_UNIT, request(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) {
                ad.setFullScreenContentCallback(object : FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() { onDismiss?.invoke() }
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) { onDismiss?.invoke() }
                })
                ad.show(activity ?: return)
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                onDismiss?.invoke()
            }
        })
    }
}
