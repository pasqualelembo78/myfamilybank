package com.intelligame.bank

import android.content.Context
import android.view.View
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView

/**
 * Banner pubblicitario AdMob (posizione "banner", piccolo e non invasivo)
 * da inserire in fondo a ogni pagina dell'app.
 *
 * Usa l'unit ID di banner di produzione (AdMobManager.TEST_BANNER_UNIT).
 */
object AdMobBanner {

    fun createSmall(context: Context): View {
        val adView = AdView(context)
        adView.setAdUnitId(AdMobManager.TEST_BANNER_UNIT)
        // Altezza ~50 dp, adattiva all'orientamento
        adView.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, 50))
        adView.loadAd(AdRequest.Builder().build())
        return adView
    }
}
