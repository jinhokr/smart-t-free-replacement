package com.ucom.smartlink.car.location

import com.ucom.smartlink.car.location.LocationFixPolicy.FixSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFixPolicyTest {

    @Test
    fun orderedSupportedProvidersIncludesFusedOnAndroid12PlusOnly() {
        val all = setOf("network", "fused", "gps")
        assertEquals(
            listOf("gps", "network"),
            LocationFixPolicy.orderedSupportedProviders(all, sdkInt = 30)
        )
        assertEquals(
            listOf("gps", "fused", "network"),
            LocationFixPolicy.orderedSupportedProviders(all, sdkInt = 31)
        )
        assertEquals(
            listOf("gps", "fused", "network"),
            LocationFixPolicy.orderedSupportedProviders(all, sdkInt = 35)
        )
    }

    @Test
    fun coarseNetworkFixWaitsWhileTightGpsWinsImmediately() {
        val networkCoarse = FixSample(provider = "network", accuracyM = 105f, timeMillis = 1_000L)
        val cellVeryCoarse = FixSample(provider = "network", accuracyM = 600f, timeMillis = 1_200L)
        val gpsTight = FixSample(provider = "gps", accuracyM = 22f, timeMillis = 2_000L)

        assertTrue(LocationFixPolicy.isAcceptableAccuracy(networkCoarse))
        assertFalse(LocationFixPolicy.isImmediateHighAccuracy(networkCoarse))
        assertFalse(LocationFixPolicy.isAcceptableAccuracy(cellVeryCoarse))
        assertTrue(LocationFixPolicy.isImmediateHighAccuracy(gpsTight))

        assertTrue(LocationFixPolicy.shouldReplaceBest(null, cellVeryCoarse))
        assertTrue(LocationFixPolicy.shouldReplaceBest(cellVeryCoarse, networkCoarse))
        assertFalse(LocationFixPolicy.shouldReplaceBest(networkCoarse, cellVeryCoarse))
        assertTrue(LocationFixPolicy.shouldReplaceBest(networkCoarse, gpsTight))
    }

    @Test
    fun nativeGpsPreferredWhenAccuracyIsCloseToNetwork() {
        val fused = FixSample(provider = "fused", accuracyM = 30f, timeMillis = 1_000L)
        val gpsClose = FixSample(provider = "gps", accuracyM = 40f, timeMillis = 1_100L)
        val gpsFarWorse = FixSample(provider = "gps", accuracyM = 110f, timeMillis = 1_200L)

        assertTrue(LocationFixPolicy.shouldReplaceBest(fused, gpsClose))
        assertFalse(LocationFixPolicy.shouldReplaceBest(fused, gpsFarWorse))
    }
}
