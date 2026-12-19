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
 * Durante lo sviluppo vengono usati gli ID di test pubblicati da Google
 * (TEST_APP_ID nel manifest). Per la produzione sostituire le costanti di
 * unit ID con quelli dell'account AdMob.
 *
 * Vincoli rispettati:
 * - il rewarded è associato solo a azioni reali (conferma obiettivo, riscatto ricetta);
 *   ogni pressione di pulsante non attiva un annuncio;
 * - l'interstitial compare solo in passaggi naturali (es. navigazione tra sezioni
 *   di Home), mai durante attività, pagamenti o operazioni delicate;
 * - il banner è una posizione 'banner' configurabile dal backend (AdPlacement);
 *   la UI User può mostrare un banner non invasivo tramite la stessa integrazione
 *   (vedi docs/DIGITAL_MONETIZATION.md).
 */
object AdMobManager {

    const val TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713"
    const val TEST_BANNER_UNIT = "ca-app-pub-3940256099942544/6300978111"
    const val TEST_REWARDED_UNIT = "ca-app-pub-3940256099942544/5575463023"
    const val TEST_INTERSTITIAL_UNIT = "ca-app-pub-3940256099942544/1033173712"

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
