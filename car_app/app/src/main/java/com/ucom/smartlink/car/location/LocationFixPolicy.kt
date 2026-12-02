package com.ucom.smartlink.car.location

/**
 * Pure JVM helper for selecting and prioritizing on-demand location fixes
 * across GPS, Fused, and Network providers without premature coarse locking.
 */
object LocationFixPolicy {
    const val HIGH_ACCURACY_GPS_M = 65f
    const val HIGH_ACCURACY_ANY_M = 35f
    const val GOOD_GPS_ACCURACY_M = 120f
    const val ACCEPTABLE_NON_GPS_M = 180f
    const val COARSE_GRACE_WAIT_MS = 3_200L
    const val DEFAULT_QUERY_TIMEOUT_MS = 8_500L

    data class FixSample(
        val provider: String,
        val accuracyM: Float,
        val timeMillis: Long,
        val hasAccuracy: Boolean = true
    )

    fun isGpsProvider(provider: String?): Boolean = provider == "gps"

    fun isAcceptableAccuracy(sample: FixSample): Boolean {
        if (!sample.hasAccuracy) return isGpsProvider(sample.provider)
        val limit = if (isGpsProvider(sample.provider)) GOOD_GPS_ACCURACY_M else ACCEPTABLE_NON_GPS_M
        return sample.accuracyM in 0.1f..limit
    }

    fun isImmediateHighAccuracy(sample: FixSample): Boolean {
        if (!sample.hasAccuracy) return isGpsProvider(sample.provider)
        if (sample.accuracyM <= 0f) return false
        return if (isGpsProvider(sample.provider)) {
            sample.accuracyM <= HIGH_ACCURACY_GPS_M
        } else {
            sample.accuracyM <= HIGH_ACCURACY_ANY_M
        }
    }

    fun shouldReplaceBest(current: FixSample?, incoming: FixSample): Boolean {
        if (current == null) return true
        val curAcceptable = isAcceptableAccuracy(current)
        val incAcceptable = isAcceptableAccuracy(incoming)
        if (incAcceptable != curAcceptable) return incAcceptable

        val curAcc = if (current.hasAccuracy && current.accuracyM > 0f) current.accuracyM else Float.MAX_VALUE
        val incAcc = if (incoming.hasAccuracy && incoming.accuracyM > 0f) incoming.accuracyM else Float.MAX_VALUE

        // Slightly favor native GPS when accuracy is within 15m of network/fused
        if (isGpsProvider(incoming.provider) && !isGpsProvider(current.provider)) {
            return incAcc <= curAcc + 15f
        }
        if (!isGpsProvider(incoming.provider) && isGpsProvider(current.provider)) {
            return incAcc + 15f < curAcc
        }
        return incAcc < curAcc
    }

    fun orderedSupportedProviders(
        enabledProviders: Set<String>,
        sdkInt: Int
    ): List<String> = buildList {
        if ("gps" in enabledProviders) add("gps")
        if (sdkInt >= 31 && "fused" in enabledProviders) add("fused")
        if ("network" in enabledProviders) add("network")
    }
}
