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
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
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
import java.lang.reflect.Modifier
import java.time.Duration
import java.util.IdentityHashMap

/**
 * The adapter around the real Google Play Billing Library, built with the real library on a
 * device without Play (Robolectric): the builder must accept our setup (purchase listener and
 * pending purchases, both of which it refuses to build without), every call made while not
 * connected must come back with a failure instead of hanging or throwing, and the app's own
 * client built the production way must report "store not reachable" within ten seconds, and a
 * purchase the library reports through the listener it was built with must reach the app.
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

    /**
     * The purchase listener the real BillingClient was built with is the only way a finished
     * purchase reaches the app: Play calls it when the purchase dialog closes, and for a pending
     * purchase that completes later. Built with any other listener, every test of the logic stays
     * green while a paying customer never gets Pro, the purchase is never acknowledged and Play
     * refunds it after three days. So the client is built the production way (no fake), the
     * listener is taken out of the BillingClient object it built, and a purchase is reported
     * through it, the way Play reports one.
     */
    @Test
    fun aPurchaseReportedThroughTheRealLibrarysListenerReachesTheApp() {
        val purchases = ArrayList<Pair<PurchaseResult, ReceiptInfo?>>()
        val listener = object : StoreClient.Listener {
            override fun onUserData(ok: Boolean) = Unit
            override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit
            override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) = Unit
            override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) { purchases += result to receipt }
        }
        val client = PlayStoreClient()
        client.start(app, listener)

        val held = listenersHeldByTheLibrary(client)
        assertEquals("purchase listeners held by the BillingClient: $held", 1, held.size)
        val bought = Purchase(
            """{"purchaseToken":"t1","productIds":["de.merzkevin.airrelay.pro"],"purchaseState":0,"acknowledged":false}""",
            "",
        )
        held.single().onPurchasesUpdated(BillingResult.newBuilder().setResponseCode(BillingResponseCode.OK).build(), mutableListOf(bought))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("the purchase Play reported never reached the app", 1, purchases.size)
        assertEquals(PurchaseResult.SUCCESSFUL, purchases.single().first)
        assertEquals("t1", purchases.single().second?.receiptId)
        assertEquals("de.merzkevin.airrelay.pro", purchases.single().second?.sku)
    }

    /**
     * The same after a setup timeout, with the real library: the first client's setup never
     * answers (startConnection swallowed, the rest is the real BillingLibrary), the app drops it
     * after ten seconds and builds a fresh one. Only the fresh BillingClient is left in the app,
     * and the listener it holds must still bring a purchase to the app.
     */
    @Test
    fun aPurchaseReportedThroughTheFreshRealClientAfterASetupTimeoutReachesTheApp() {
        val purchases = ArrayList<Pair<PurchaseResult, ReceiptInfo?>>()
        val userData = ArrayList<Boolean>()
        val listener = object : StoreClient.Listener {
            override fun onUserData(ok: Boolean) { userData += ok }
            override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit
            override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) = Unit
            override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) { purchases += result to receipt }
        }
        val built = ArrayList<PlayLibrary>()
        val client = PlayStoreClient { a: Application, updates: PurchasesUpdatedListener ->
            val real = BillingLibrary(a, updates)
            object : PlayLibrary by real {
                override fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit) = Unit
            }.also { built += it }
        }
        client.start(app, listener)
        val before = listenersHeldByTheLibrary(client)
        assertEquals(1, before.size)
        client.requestUserData()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000))
        assertEquals(listOf(false), userData)
        assertEquals("a fresh client after the timeout", 2, built.size)

        val held = listenersHeldByTheLibrary(client)
        assertEquals("purchase listeners held by the fresh BillingClient: $held", 1, held.size)
        val bought = Purchase(
            """{"purchaseToken":"t2","productIds":["de.merzkevin.airrelay.pro"],"purchaseState":0,"acknowledged":false}""",
            "",
        )
        held.single().onPurchasesUpdated(BillingResult.newBuilder().setResponseCode(BillingResponseCode.OK).build(), mutableListOf(bought))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("the purchase Play reported through the fresh client never reached the app", 1, purchases.size)
        assertEquals(PurchaseResult.SUCCESSFUL, purchases.single().first)
        assertEquals("t2", purchases.single().second?.receiptId)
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

    private companion object {
        /**
         * Every [PurchasesUpdatedListener] a field of a billing library object holds, reached
         * from [root] through the app's and the library's own objects. Found by identity, not by
         * field name: the library's names are obfuscated and change between releases. A library
         * that keeps the listener somewhere this walk does not reach makes the test fail, never pass.
         */
        fun listenersHeldByTheLibrary(root: Any): List<PurchasesUpdatedListener> {
            fun library(c: Class<*>) =
                c.name.startsWith("com.android.billingclient.") || c.name.startsWith("com.google.android.gms.internal.play_billing.")
            fun ours(c: Class<*>) = c.name.startsWith("de.merzkevin.")
            val seen = IdentityHashMap<Any, Unit>()
            val found = IdentityHashMap<PurchasesUpdatedListener, Unit>()
            fun walk(o: Any, depth: Int) {
                if (depth > 12 || seen.put(o, Unit) != null) return
                generateSequence<Class<*>>(o.javaClass) { it.superclass }
                    .takeWhile { library(it) || ours(it) }
                    .flatMap { it.declaredFields.asSequence() }
                    .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                    .forEach { f ->
                        f.isAccessible = true
                        val v = f.get(o) ?: return@forEach
                        if (library(o.javaClass) && v is PurchasesUpdatedListener) found[v] = Unit
                        if (library(v.javaClass) || ours(v.javaClass)) walk(v, depth + 1)
                    }
            }
            walk(root, 0)
            return found.keys.toList()
        }
    }
}
