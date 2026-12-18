package com.intelligame.bank

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mappa interattiva basata su Leaflet + OpenStreetMap (nessuna API key proprietaria).
 * I dati mostrati sono esclusivamente coordinate reali ricevute dal backend.
 */
class GpsMapView @SuppressLint("SetJavaScriptEnabled") constructor(context: Context) : WebView(context) {

    private var ready = false
    private var pending: (() -> Unit)? = null
    var onMarkerClick: ((String) -> Unit)? = null
    var onMapClick: ((Double, Double) -> Unit)? = null

    init {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadsImagesAutomatically = true
        setBackgroundColor(Color.parseColor(UiKit.BG_CARD))
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                ready = true
                pending?.invoke(); pending = null
            }
        }
        addJavascriptInterface(object {
            @JavascriptInterface
            fun markerClicked(id: String) { post { onMarkerClick?.invoke(id) } }

            @JavascriptInterface
            fun mapClicked(lat: String, lon: String) {
                val la = lat.toDoubleOrNull() ?: return
                val lo = lon.toDoubleOrNull() ?: return
                post { onMapClick?.invoke(la, lo) }
            }
        }, "AndroidMap")
        loadDataWithBaseURL("https://myfamilybank.local/", HTML, "text/html", "utf-8", null)
    }

    private fun run(js: () -> String) {
        val call = { evaluateJavascript(js(), null) }
        if (ready) call() else pending = call
    }

    fun setView(lat: Double, lon: Double, zoom: Int = 14) {
        run { "if(window.mfbMap){mfbMap.setView([$lat,$lon],$zoom);}" }
    }

    fun clear() { run { "if(window.mfbLayer){mfbLayer.clearLayers();}" } }

    /** points: JSONArray di {lat,lon,label,date}. zones: JSONArray di {lat,lon,radius_m,name}. */
    fun render(points: JSONArray, zones: JSONArray) {
        val p = points.toString().replace("\\u2028", " ")
        val z = zones.toString().replace("\\u2028", " ")
        run {
            """
            if(window.mfbLayer){
              mfbLayer.clearLayers();
              var pts=$p; var zones=$z;
              var coords=[];
              pts.forEach(function(p){
                var m=L.marker([Number(p.lat),Number(p.lon)]).addTo(mfbLayer);
                m.bindPopup('<b>'+(p.label||'')+'</b><br>'+(p.date||''));
                m.on('click',function(){AndroidMap.markerClicked(String(p.label||''));});
                coords.push([Number(p.lat),Number(p.lon)]);
              });
              if(coords.length>1){L.polyline(coords,{color:'#A78BFA',weight:3}).addTo(mfbLayer);}
              zones.forEach(function(z){
                L.circle([Number(z.lat),Number(z.lon)],{
                  radius:Number(z.radius_m||150),color:'#00FF88',weight:2,fillOpacity:0.12
                }).addTo(mfbLayer).bindPopup('<b>Zona: '+(z.name||'')+'</b><br>Raggio '+(z.radius_m||0)+' m');
              });
              if(coords.length){mfbMap.fitBounds(mfbLayer.getBounds().pad(0.15));}
            }
            """.trimIndent()
        }
    }

    private companion object {
        const val HTML = """<!doctype html><html><head><meta charset='utf-8'/>
<meta name='viewport' content='width=device-width,initial-scale=1'/>
<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/>
<style>html,body,#map{height:100%;width:100%;margin:0;background:#0D0620;}</style>
</head><body><div id='map'></div>
<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>
<script>
window.mfbMap=L.map('map',{zoomControl:true}).setView([41.9,12.5],6);
L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{
 attribution:'© OpenStreetMap',maxZoom:19}).addTo(mfbMap);
window.mfbLayer=L.layerGroup().addTo(mfbMap);
mfbMap.on('click',function(e){AndroidMap.mapClicked(String(e.latlng.lat),String(e.latlng.lng));});
</script></body></html>"""
    }
}
