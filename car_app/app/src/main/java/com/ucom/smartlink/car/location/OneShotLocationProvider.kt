package com.ucom.smartlink.car.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.ucom.smartlink.car.config.LastKnownGps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Location helper supporting:
 * 1. On-demand one-shot GPS/Fused/Network query (`CARDATA & 0x10`) with precise-fix priority.
 * 2. Optional drive-time tracking (`IG1 / Engine ON` only) to preserve the last accurate
 *    outdoor location right before entering an underground garage (0% parking battery draw).
 */
object OneShotLocationProvider {
    private const val LIVE_CACHE_AGE_MS = 90_000L
    private const val MAX_FALLBACK_AGE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val DRIVE_MIN_TIME_MS = 20_000L
    private const val DRIVE_MIN_DIST_M = 35f

    private val driveLock = Any()
    private var driveListener: LocationListener? = null

    data class GeoResult(
        val lat: Double,
        val lng: Double,
        val accuracyM: Float,
        val recordedAtMillis: Long,
        val isCachedFallback: Boolean,
        val providerLabel: String = "",
        val diagnostic: String = ""
    )

    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun toSample(location: Location): LocationFixPolicy.FixSample = LocationFixPolicy.FixSample(
        provider = location.provider ?: "unknown",
        accuracyM = if (location.hasAccuracy()) location.accuracy else 50f,
        timeMillis = location.time,
        hasAccuracy = location.hasAccuracy()
    )

    private fun isAcceptableAccuracy(location: Location): Boolean =
        LocationFixPolicy.isAcceptableAccuracy(toSample(location))

    private fun enabledQueryProviders(lm: LocationManager): List<String> {
        val all = runCatching { lm.allProviders.toSet() }.getOrDefault(emptySet())
        val candidates = buildSet {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
        }.filter { p ->
            (all.isEmpty() || p in all) && runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)
        }.toSet()
        return LocationFixPolicy.orderedSupportedProviders(candidates, Build.VERSION.SDK_INT)
    }

    @SuppressLint("MissingPermission")
    fun startDriveTracking(
        context: Context,
        onValidFix: (GeoResult) -> Unit
    ) {
        if (!hasLocationPermission(context)) {
            stopDriveTracking(context)
            return
        }
        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        synchronized(driveLock) {
            if (driveListener != null) return
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (!isAcceptableAccuracy(location)) return
                    val ts = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
                    onValidFix(
                        GeoResult(
                            lat = location.latitude,
                            lng = location.longitude,
                            accuracyM = if (location.hasAccuracy()) location.accuracy else 50f,
                            recordedAtMillis = ts,
                            isCachedFallback = false,
                            providerLabel = location.provider ?: "gps"
                        )
                    )
                }

                @Deprecated("Deprecated in API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }

            var registered = false
            runCatching {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        DRIVE_MIN_TIME_MS,
                        DRIVE_MIN_DIST_M,
                        listener,
                        Looper.getMainLooper()
                    )
                    registered = true
                }
            }
            runCatching {
                if (lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) {
                    lm.requestLocationUpdates(
                        LocationManager.PASSIVE_PROVIDER,
                        DRIVE_MIN_TIME_MS,
                        DRIVE_MIN_DIST_M,
                        listener,
                        Looper.getMainLooper()
                    )
                    registered = true
                }
            }
            if (registered) {
                driveListener = listener
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDriveTracking(context: Context) {
        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        synchronized(driveLock) {
            val listener = driveListener ?: return
            driveListener = null
            runCatching { lm.removeUpdates(listener) }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchOnce(
        context: Context,
        savedFallback: LastKnownGps? = null,
        useFallback: Boolean = true,
        timeoutMs: Long = LocationFixPolicy.DEFAULT_QUERY_TIMEOUT_MS,
        onBeforeActiveQuery: (() -> Unit)? = null,
        onAfterActiveQuery: (() -> Unit)? = null,
        onValidFix: ((GeoResult) -> Unit)? = null
    ): GeoResult? = coroutineScope {
        val startedMs = System.currentTimeMillis()
        if (!hasLocationPermission(context)) {
            return@coroutineScope fallbackResult(
                savedFallback = savedFallback,
                lastBestOs = null,
                useFallback = useFallback,
                nowMillis = startedMs,
                reason = "위치권한 없음"
            )
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@coroutineScope fallbackResult(
                savedFallback = savedFallback,
                lastBestOs = null,
                useFallback = useFallback,
                nowMillis = startedMs,
                reason = "LocationManager 불가"
            )

        val providers = enabledQueryProviders(lm)
        val cachedBest = bestRecentLastKnown(lm, providers, startedMs)
        if (cachedBest != null && LocationFixPolicy.isImmediateHighAccuracy(toSample(cachedBest))) {
            val ageSec = ((startedMs - cachedBest.time).coerceAtLeast(0L)) / 1000L
            val acc = if (cachedBest.hasAccuracy()) cachedBest.accuracy else 50f
            val prov = cachedBest.provider ?: "cache"
            val live = GeoResult(
                lat = cachedBest.latitude,
                lng = cachedBest.longitude,
                accuracyM = acc,
                recordedAtMillis = cachedBest.time,
                isCachedFallback = false,
                providerLabel = prov,
                diagnostic = "최근캐시(${prov}, ${ageSec}s전, acc=${acc.toInt()}m)"
            )
            onValidFix?.invoke(live)
            return@coroutineScope live
        }

        if (providers.isEmpty()) {
            return@coroutineScope fallbackResult(
                savedFallback = savedFallback,
                lastBestOs = bestAnyLastKnown(lm),
                useFallback = useFallback,
                nowMillis = System.currentTimeMillis(),
                reason = "활성화된 위치 제공자 없음"
            )
        }

        val gpsEnabled = LocationManager.GPS_PROVIDER in providers
        val sampleLock = Any()
        val deferred = CompletableDeferred<Location?>()
        var bestLocation: Location? = null
        var bestSample: LocationFixPolicy.FixSample? = null
        var graceJob: Job? = null
        val events = mutableListOf<String>()

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val sample = toSample(location)
                var immediateWinner: Location? = null
                var startGrace = false

                synchronized(sampleLock) {
                    if (events.size < 8) {
                        val accTxt = if (location.hasAccuracy()) "${location.accuracy.toInt()}m" else "-"
                        events += "${sample.provider}:$accTxt"
                    }
                    if (LocationFixPolicy.shouldReplaceBest(bestSample, sample)) {
                        bestSample = sample
                        bestLocation = location
                    }
                    if (LocationFixPolicy.isImmediateHighAccuracy(sample) ||
                        (!gpsEnabled && LocationFixPolicy.isAcceptableAccuracy(sample))
                    ) {
                        immediateWinner = bestLocation
                    } else if (graceJob == null && LocationFixPolicy.isAcceptableAccuracy(sample)) {
                        startGrace = true
                        graceJob = launch {
                            delay(LocationFixPolicy.COARSE_GRACE_WAIT_MS)
                            val candidate = synchronized(sampleLock) { bestLocation }
                            deferred.complete(candidate)
                        }
                    }
                }

                if (immediateWinner != null) {
                    deferred.complete(immediateWinner)
                } else if (startGrace) {
                    // Grace timer launched; keep waiting briefly for tighter GPS lock.
                }
            }

            @Deprecated("Deprecated in API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }

        var fresh: Location? = null
        try {
            onBeforeActiveQuery?.invoke()
            var requestedAny = false
            providers.forEach { provider ->
                runCatching {
                    lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    requestedAny = true
                }.onFailure { err ->
                    synchronized(sampleLock) {
                        if (events.size < 8) events += "$provider:ERR(${err.javaClass.simpleName})"
                    }
                }
            }
            if (requestedAny) {
                val waited = withTimeoutOrNull(timeoutMs) { deferred.await() }
                fresh = waited ?: synchronized(sampleLock) { bestLocation }
            }
        } finally {
            graceJob?.cancel()
            runCatching { lm.removeUpdates(listener) }
            onAfterActiveQuery?.invoke()
        }

        val elapsedMs = System.currentTimeMillis() - startedMs
        val traceSummary = synchronized(sampleLock) {
            "providers=$providers, events=$events, ${elapsedMs}ms"
        }

        if (fresh != null) {
            val chosen = fresh!!
            val ts = chosen.time.takeIf { it > 0L } ?: System.currentTimeMillis()
            val acc = if (chosen.hasAccuracy()) chosen.accuracy else 50f
            val prov = chosen.provider ?: "unknown"
            val res = GeoResult(
                lat = chosen.latitude,
                lng = chosen.longitude,
                accuracyM = acc,
                recordedAtMillis = ts,
                isCachedFallback = false,
                providerLabel = prov,
                diagnostic = "실시간($prov, acc=${acc.toInt()}m, $traceSummary)"
            )
            if (isAcceptableAccuracy(chosen)) {
                onValidFix?.invoke(res)
            }
            return@coroutineScope res
        }

        return@coroutineScope fallbackResult(
            savedFallback = savedFallback,
            lastBestOs = cachedBest ?: bestAnyLastKnown(lm),
            useFallback = useFallback,
            nowMillis = System.currentTimeMillis(),
            reason = "응답없음($traceSummary)"
        )
    }

    private fun fallbackResult(
        savedFallback: LastKnownGps?,
        lastBestOs: Location?,
        useFallback: Boolean,
        nowMillis: Long,
        reason: String
    ): GeoResult? {
        if (!useFallback) return null

        val savedCandidate = savedFallback?.takeIf {
            it.isValid() && (nowMillis - it.recordedAtMillis) in 0L..MAX_FALLBACK_AGE_MS
        }?.let {
            GeoResult(
                lat = it.lat,
                lng = it.lng,
                accuracyM = it.accuracyM,
                recordedAtMillis = it.recordedAtMillis,
                isCachedFallback = true,
                providerLabel = "saved_drive",
                diagnostic = "$reason -> 주행직전저장(acc=${it.accuracyM.toInt()}m)"
            )
        }

        val osCandidate = lastBestOs?.takeIf {
            it.time > 0L && (nowMillis - it.time) in 0L..MAX_FALLBACK_AGE_MS
        }?.let {
            val acc = if (it.hasAccuracy()) it.accuracy else 200f
            val prov = it.provider ?: "os_last"
            GeoResult(
                lat = it.latitude,
                lng = it.longitude,
                accuracyM = acc,
                recordedAtMillis = it.time,
                isCachedFallback = true,
                providerLabel = "os_last_$prov",
                diagnostic = "$reason -> OS최근($prov, acc=${acc.toInt()}m)"
            )
        }

        return when {
            savedCandidate != null && osCandidate != null -> {
                if (savedCandidate.accuracyM <= osCandidate.accuracyM ||
                    (savedCandidate.recordedAtMillis >= osCandidate.recordedAtMillis - 120_000L &&
                        savedCandidate.accuracyM <= LocationFixPolicy.GOOD_GPS_ACCURACY_M)
                ) {
                    savedCandidate
                } else {
                    osCandidate
                }
            }
            savedCandidate != null -> savedCandidate
            else -> osCandidate
        }
    }

    @SuppressLint("MissingPermission")
    private fun bestRecentLastKnown(lm: LocationManager, providers: List<String>, nowMs: Long): Location? {
        var best: Location? = null
        var bestSample: LocationFixPolicy.FixSample? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (loc.time <= 0L || (nowMs - loc.time) !in 0L..LIVE_CACHE_AGE_MS) continue
            val sample = toSample(loc)
            if (LocationFixPolicy.shouldReplaceBest(bestSample, sample)) {
                bestSample = sample
                best = loc
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private fun bestAnyLastKnown(lm: LocationManager): Location? {
        val candidates = buildList {
            add(LocationManager.GPS_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
        }
        return candidates
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
    }
}
