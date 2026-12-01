/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import android.app.Activity
import android.app.Application
import android.os.Looper
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingResult
import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The adapter around the real Google Play Billing Library, built with the real library on a
 * device without Play (Robolectric): the builder must accept our setup (purchase listener and
 * pending purchases, both of which it refuses to build without), every call made while not
 * connected must come back with a failure instead of hanging or throwing, and the app's own
 * client built the production way must report "store not reachable" within ten seconds.
 * What Play answers on a real device is not checked here (see README, real-device checks).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayBillingLibraryTest {

    private val app get() = RuntimeEnvironment.getApplication() as Application

    /** Waits for an answer the library may give on its own threads; never longer than five seconds. */
    private fun <T> await(what: String, value: () -> T?): T {
        val until = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            value()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("no answer within five seconds: $what")
    }

    private fun library() = BillingLibrary(app) { _, _ -> }

    @Test
    fun theRealLibraryAcceptsOurSetup() {
        assertNotNull(library())
    }

    @Test
    fun queriesWithoutAConnectionFailInsteadOfHanging() {
        val lib = library()
        var purchases: BillingResult? = null
        lib.queryPurchases { r, list ->
            assertTrue(list.isEmpty())
            purchases = r
        }
        assertNotEquals(BillingResponseCode.OK, await("queryPurchases") { purchases }.responseCode)

        var products: BillingResult? = null
        lib.queryProductDetails("de.merzkevin.airrelay.pro") { r, list ->
            assertTrue(list.isEmpty())
            products = r
        }
        assertNotEquals(BillingResponseCode.OK, await("queryProductDetails") { products }.responseCode)

        var ack: BillingResult? = null
        lib.acknowledge("token") { r -> ack = r }
        assertNotEquals(BillingResponseCode.OK, await("acknowledge") { ack }.responseCode)
    }

    @Test
    fun startAndEndConnectionDoNotThrow() {
        val lib = library()
        lib.startConnection(setup = {}, disconnected = {})
        shadowOf(Looper.getMainLooper()).idle()
        lib.endConnection()
    }

    /** The production constructor end to end: whatever the library does without Play, the app hears "no" in time. */
    @Test
    fun theProductionClientReportsNotReachableWithinTenSeconds() {
        val userData = ArrayList<Boolean>()
        val purchases = ArrayList<PurchaseResult>()
        val listener = object : StoreClient.Listener {
            override fun onUserData(ok: Boolean) { userData += ok }
            override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit
            override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) = Unit
            override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) { purchases += result }
        }
        val shown = Robolectric.buildActivity(Activity::class.java).setup().get()
        val client = PlayStoreClient()
        client.start(app, listener)
        client.requestUserData()
        client.purchase(Skus.YEARLY)
        // the library's own threads get a moment in real time, the app's clock moves exactly ten seconds
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000))
        await("userData") { userData.takeIf { it.isNotEmpty() } }
        assertEquals(listOf(false), userData)
        assertEquals(1, purchases.size)
        assertNotEquals(PurchaseResult.SUCCESSFUL, purchases.single())
        assertNotNull(shown)
    }
}
