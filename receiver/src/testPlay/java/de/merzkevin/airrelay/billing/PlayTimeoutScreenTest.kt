/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import de.merzkevin.airrelay.core.Access
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration

/**
 * The whole way from a Play service that never answers its setup to what the TV shows: online,
 * nothing cached, the screen says "checking" and, ten seconds later, "store not reachable" with
 * its retry button. Without the ten-second limit it would stay on "checking" until Subscriptions'
 * own fifteen-second limit, or forever when no receipt request is running.
 *
 * Subscriptions is a process-wide object and init only runs once. The extra instrumented package
 * gives this class a sandbox of its own (no other test class shares the configuration), so the
 * object is fresh here; the first assertion fails loudly if it was not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["de.merzkevin.airrelay.billing"])
class PlayTimeoutScreenTest {

    /** A Play service that takes the setup request and never answers it. */
    private class SilentLibrary : PlayLibrary {
        var setups = 0
        override fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit) {
            setups++
        }
        override fun endConnection() = Unit
        override fun queryProductDetails(productId: String, done: (BillingResult, List<ProductDetails>) -> Unit) =
            error("not connected")
        override fun queryPurchases(done: (BillingResult, List<Purchase>) -> Unit) = error("not connected")
        override fun launch(activity: Activity, details: ProductDetails, offerToken: String): BillingResult =
            error("not connected")
        override fun acknowledge(token: String, done: (BillingResult) -> Unit) = error("not connected")
    }

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun aSilentPlayServiceShowsStoreNotReachableAfterTenSeconds() {
        val app = RuntimeEnvironment.getApplication() as Application
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)

        val libraries = ArrayList<SilentLibrary>()
        Subscriptions.init(app, PlayStoreClient { _, _ -> SilentLibrary().also { libraries += it } })
        assertEquals("Subscriptions was already set up by another test in this sandbox", 1, libraries.size)
        assertEquals(Access.CHECKING, Subscriptions.access)

        Subscriptions.onResume()
        idleFor(9_999)
        assertEquals(1, libraries.single().setups)
        assertEquals(Access.CHECKING, Subscriptions.access)

        idleFor(1)
        assertEquals(Access.UNREACHABLE, Subscriptions.access)
        assertEquals("the silent client is replaced by a fresh one", 2, libraries.size)
    }
}
