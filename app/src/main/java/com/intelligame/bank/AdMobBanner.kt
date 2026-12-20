package com.intelligame.bank

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError

/**
 * Banner pubblicitario AdMob (posizione "banner", piccolo e non invasivo)
 * da inserire in fondo a ogni pagina dell'app.
 *
 * Usa l'unit ID di banner di produzione (AdMobManager.TEST_BANNER_UNIT).
 * Ogni passaggio (creazione, dimensione, caricamento, esito, rendering)
 * viene scritto in AppLog con tag ADS-BANNER, così è possibile capire
 * dall'interno dell'app perché il banner non compare.
 */
object AdMobBanner {

    private const val TAG = "ADS-BANNER"

    fun createSmall(context: Context): View {
        val page = context.javaClass.simpleName
        AppLog.i(TAG, "createSmall() richiesto da $page")

        AdMobManager.ensureInitialized(context)

        val adView = try {
            AdView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                adUnitId = AdMobManager.bannerUnit(context)
                AppLog.i(TAG, "AdView creato, unit=$adUnitId")

                // getCurrentOrientationAnchoredAdaptiveBannerAdSize prende come
                // parametro la LARGHEZZA in dp, non l'altezza: passare 50 creava
                // un banner 50x50 dp praticamente invisibile.
                val metrics = context.resources.displayMetrics
                val widthDp = (metrics.widthPixels / metrics.density).toInt().coerceAtLeast(320)
                val adaptive = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp)
                val size = if (adaptive != null) {
                    AppLog.i(TAG, "AdSize adattiva: larghezza=${widthDp}dp -> ${adaptive.width}x${adaptive.height} dp (fullWidth=${adaptive.isFullWidth})")
                    adaptive
                } else {
                    AppLog.w(TAG, "AdSize adattiva NULL per larghezza=${widthDp}dp -> fallback AdSize.BANNER (320x50 dp)")
                    AdSize.BANNER
                }
                setAdSize(size)

                adListener = object : AdListener() {
                    override fun onAdLoaded() {
                        AppLog.i(TAG, "onAdLoaded: annuncio pronto su $page")
                        postRenderCheck(this@apply, page)
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        // code=3 -> NO_FILL: unit valida ma nessun annuncio disponibile
                        AppLog.w(
                            TAG,
                            "onAdFailedToLoad su $page: code=${error.code} domain=${error.domain} msg=${error.message}"
                        )
                        postRenderCheck(this@apply, page)
                    }

                    override fun onAdImpression() { AppLog.i(TAG, "onAdImpression su $page") }
                    override fun onAdClicked() { AppLog.i(TAG, "onAdClicked su $page") }
                    override fun onAdOpened() { AppLog.i(TAG, "onAdOpened su $page") }
                    override fun onAdClosed() { AppLog.i(TAG, "onAdClosed su $page") }
                }

                AppLog.i(TAG, "loadAd() avviato su $page")
                loadAd(AdRequest.Builder().build())
            }
        } catch (e: Exception) {
            AppLog.e(TAG, "Creazione banner fallita su $page: ${e.message}", e)
            // Ritorna una view vuota di 1px: la pagina resta utilizzabile
            return View(context).apply { layoutParams = LinearLayout.LayoutParams(1, 1) }
        }

        return adView
    }

    /** Verifica dopo 4 secondi che la view sia stata disegnata e con che altezza. */
    private fun postRenderCheck(adView: AdView, page: String) {
        adView.postDelayed({
            try {
                AppLog.i(
                    TAG,
                    "Render check $page: measured=${adView.measuredWidth}x${adView.measuredHeight} " +
                        "visible=${if (adView.isShown) "SI" else "NO"} " +
                        "childCount=${adView.childCount} adSize=${adView.adSize}"
                )
            } catch (e: Exception) {
                AppLog.w(TAG, "Render check fallito su $page: ${e.message}")
            }
        }, 4000L)
    }
}
