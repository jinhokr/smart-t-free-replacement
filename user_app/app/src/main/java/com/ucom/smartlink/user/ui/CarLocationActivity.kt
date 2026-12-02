package com.ucom.smartlink.user.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ucom.smartlink.user.UserApplication
import com.ucom.smartlink.user.databinding.ActivityCarLocationBinding
import com.ucom.smartlink.user.protocol.CarGpsPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume

class CarLocationActivity : AppCompatActivity() {
    private lateinit var binding: ActivityCarLocationBinding
    private var currentPoint: CarGpsPoint? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCarLocationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBackLocation.setOnClickListener { finish() }
        binding.btnRefreshLocation.setOnClickListener { fetchCarLocation() }
        binding.btnOpenExternalMap.setOnClickListener { openExternalMapChooser() }

        with(binding.webViewMap) {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }

        // If a cached coordinate exists, render it immediately while querying live GPS.
        val session = (application as UserApplication).sessionManager
        session.carLocation.value?.takeIf { it.isValid() }?.let { cached ->
            renderPoint(cached, isCached = true)
        }
        fetchCarLocation()
    }

    override fun onDestroy() {
        runCatching {
            binding.webViewMap.stopLoading()
            binding.webViewMap.destroy()
        }
        super.onDestroy()
    }

    private fun fetchCarLocation() {
        val session = (application as UserApplication).sessionManager
        binding.progressLocation.visibility = View.VISIBLE
        binding.tvLocationAddress.text = "차량폰 실시간 위치 조회 중..."

        session.requestCarLocation { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.progressLocation.visibility = View.GONE
                result.onSuccess { pt ->
                    renderPoint(pt, isCached = false)
                }.onFailure { err ->
                    val msg = err.message ?: "차량 위치를 가져오지 못했습니다."
                    binding.tvLocationAddress.text = msg
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderPoint(pt: CarGpsPoint, isCached: Boolean) {
        currentPoint = pt
        binding.btnOpenExternalMap.isEnabled = true
        binding.tvLocationCoords.text = when {
            isCached -> String.format(
                Locale.US,
                "이전 조회 기록 · 위도 %.6f · 경도 %.6f",
                pt.lat,
                pt.lng
            )
            pt.isCachedFallback -> {
                val ageText = formatAgeLabel(pt.recordedAtMillis)
                String.format(
                    Locale.US,
                    "직전 야외 GPS (%s · 지하 등 미수신)\n위도 %.6f · 경도 %.6f",
                    ageText,
                    pt.lat,
                    pt.lng
                )
            }
            else -> String.format(
                Locale.US,
                "실시간 위치 · 위도 %.6f · 경도 %.6f",
                pt.lat,
                pt.lng
            )
        }
        val markerLabel = if (pt.isCachedFallback) "직전 야외 기록" else "내 차 위치"
        loadLeafletMap(pt.lat, pt.lng, markerLabel)
        lifecycleScope.launch {
            val addr = reverseGeocodeKorean(pt.lat, pt.lng)
            binding.tvLocationAddress.text = addr ?: "차량 위치 확인 완료"
        }
    }

    private fun formatAgeLabel(tsMs: Long): String {
        if (tsMs <= 0L) return "직전 기록"
        val diffMin = ((System.currentTimeMillis() - tsMs) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 1L -> "방금 전"
            diffMin < 60L -> "${diffMin}분 전"
            diffMin < 24L * 60L -> "${diffMin / 60L}시간 전"
            else -> java.text.SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(java.util.Date(tsMs))
        }
    }

    private fun loadLeafletMap(lat: Double, lng: Double, markerLabel: String) {
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
              <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
              <style>
                html, body, #map { margin: 0; padding: 0; width: 100%; height: 100%; background: #eef2f6; }
                .fallback { display: flex; align-items: center; justify-content: center; height: 100%; font-family: sans-serif; color: #374151; font-size: 14px; text-align: center; padding: 16px; }
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
              <script>
                (function() {
                  if (typeof L === 'undefined') {
                    document.getElementById('map').innerHTML = '<div class="fallback">지도를 불러오지 못했습니다.<br/>아래 버튼으로 지도 앱에서 확인하세요.</div>';
                    return;
                  }
                  var map = L.map('map').setView([$lat, $lng], 17);
                  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
                    maxZoom: 19,
                    attribution: '&copy; OpenStreetMap'
                  }).addTo(map);
                  var marker = L.marker([$lat, $lng]).addTo(map);
                  marker.bindPopup('<b>$markerLabel</b>').openPopup();
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
        binding.webViewMap.loadDataWithBaseURL("https://unpkg.com/", html, "text/html", "UTF-8", null)
    }

    private suspend fun reverseGeocodeKorean(lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        runCatching {
            val geocoder = Geocoder(this@CarLocationActivity, Locale.KOREA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(lat, lng, 1) { list ->
                        cont.resume(list.firstOrNull()?.getAddressLine(0))
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()?.getAddressLine(0)
            }
        }.getOrNull()
    }

    private fun openExternalMapChooser() {
        val pt = currentPoint ?: return
        val geoUri = Uri.parse(
            String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(내차 위치)", pt.lat, pt.lng, pt.lat, pt.lng)
        )
        val geoIntent = Intent(Intent.ACTION_VIEW, geoUri)
        if (geoIntent.resolveActivity(packageManager) != null) {
            runCatching {
                startActivity(Intent.createChooser(geoIntent, "지도 앱 선택"))
                return
            }
        }
        val webUri = Uri.parse(
            String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", pt.lat, pt.lng)
        )
        startActivity(Intent(Intent.ACTION_VIEW, webUri))
    }
}
