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
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus
import org.junit.Assert.assertEquals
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
 * The adapter between the library and [PlayBillingCore], driven through a fake library on the
 * real main looper: purchases without an activity or without product details must answer at
 * once without opening Play, a disconnect during a purchase must make the next call reconnect,
 * and a setup that never answers must be dropped for a fresh client.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayStoreClientTest {

    private class FakeLibrary : PlayLibrary {
        val setups = ArrayList<(BillingResult) -> Unit>()
        val disconnects = ArrayList<() -> Unit>()
        var ended = false
        var products: List<ProductDetails> = listOf(details(PRODUCT_JSON))
        val launches = ArrayList<String>()
        val acked = ArrayList<String>()

        override fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit) {
            setups += setup
            disconnects += disconnected
        }

        override fun endConnection() {
            ended = true
        }

        override fun queryProductDetails(productId: String, done: (BillingResult, List<ProductDetails>) -> Unit) =
            done(result(BillingResponseCode.OK), products)

        override fun queryPurchases(done: (BillingResult, List<Purchase>) -> Unit) = done(result(BillingResponseCode.OK), emptyList())

        override fun launch(activity: Activity, details: ProductDetails, offerToken: String): BillingResult {
            launches += offerToken
            return result(BillingResponseCode.OK)
        }

        override fun acknowledge(token: String, done: (BillingResult) -> Unit) {
            acked += token
            done(result(BillingResponseCode.OK))
        }
    }

    private class Answers : StoreClient.Listener {
        val userData = ArrayList<Boolean>()
        val purchases = ArrayList<Pair<PurchaseResult, ReceiptInfo?>>()

        override fun onUserData(ok: Boolean) {
            userData += ok
        }

        override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit

        override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) = Unit

        override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) {
            purchases += result to receipt
        }
    }

    private val libraries = ArrayList<FakeLibrary>()
    private val answers = Answers()
    private val client = PlayStoreClient { _: Application, _: PurchasesUpdatedListener -> FakeLibrary().also { libraries += it } }

    private val lib: FakeLibrary
        get() = libraries.last()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun startConnected() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        client.requestProducts(Skus.ALL)
        lib.setups.single()(result(BillingResponseCode.OK))
        idle()
    }

    // strong references: the client only keeps a WeakReference to the resumed activity
    private val shown = ArrayList<Activity>()

    private fun resumeActivity() {
        shown += Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @Test
    fun withAResumedActivityThePurchaseOpensPlay() {
        startConnected()
        resumeActivity()
        client.purchase(Skus.YEARLY)
        idle()
        assertEquals(listOf("tok-y"), lib.launches)
        assertTrue(answers.purchases.isEmpty())
    }

    @Test
    fun aPurchaseWithoutAnActivityFailsAtOnceWithoutOpeningPlay() {
        startConnected()
        client.purchase(Skus.YEARLY)
        idle()
        assertTrue(lib.launches.isEmpty())
        assertEquals(listOf(PurchaseResult.FAILED to null), answers.purchases)
    }

    @Test
    fun aLaunchWithoutProductDetailsIsUnavailableWithoutOpeningPlay() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        resumeActivity()
        assertEquals(PlayCode.ITEM_UNAVAILABLE, client.launch("tok-y"))
        lib.products = listOf(details(PRODUCT_JSON.replace(PRODUCT, "other.product")))
        client.requestProducts(Skus.ALL)
        lib.setups.single()(result(BillingResponseCode.OK))
        idle()
        assertEquals(PlayCode.ITEM_UNAVAILABLE, client.launch("tok-y"))
        assertTrue(lib.launches.isEmpty())
    }

    @Test
    fun aDisconnectDuringAPurchaseDeliversTheResultAndReconnectsToAcknowledge() {
        startConnected()
        resumeActivity()
        client.purchase(Skus.YEARLY)
        idle()
        lib.disconnects.single()()
        idle()
        client.onPurchasesUpdated(result(BillingResponseCode.OK), mutableListOf(boughtPurchase("t1")))
        idle()
        assertEquals(PurchaseResult.SUCCESSFUL, answers.purchases.single().first)
        assertEquals("t1", answers.purchases.single().second?.receiptId)
        assertEquals(2, lib.setups.size)
        assertTrue(lib.acked.isEmpty())
        lib.setups[1](result(BillingResponseCode.OK))
        idle()
        assertEquals(listOf("t1"), lib.acked)
    }

    @Test
    fun aSetupThatNeverAnswersIsDroppedForAFreshClient() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        client.requestUserData()
        val first = lib
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PlayBillingCore.CONNECT_TIMEOUT_MS))
        assertEquals(listOf(false), answers.userData)
        assertTrue(first.ended)
        assertEquals(2, libraries.size)
        first.setups.single()(result(BillingResponseCode.OK))
        first.disconnects.single()()
        idle()
        assertEquals(listOf(false), answers.userData)
        client.requestUserData()
        lib.setups.single()(result(BillingResponseCode.OK))
        idle()
        assertEquals(listOf(false, true), answers.userData)
    }

    private companion object {
        const val PRODUCT = "de.merzkevin.airrelay.pro"
        val PRODUCT_JSON = """
            {"productId":"$PRODUCT","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"yearly","offerIdToken":"tok-y","offerTags":[],"pricingPhases":[
                {"formattedPrice":"14,99 €","priceAmountMicros":14990000,"billingPeriod":"P1Y","priceCurrencyCode":"EUR","recurrenceMode":1}]}]}
        """.trimIndent()

        fun result(code: Int): BillingResult = BillingResult.newBuilder().setResponseCode(code).build()

        fun boughtPurchase(token: String) =
            Purchase("""{"purchaseToken":"$token","productIds":["$PRODUCT"],"purchaseState":0,"acknowledged":false}""", "")

        fun details(json: String): ProductDetails =
            ProductDetails::class.java.getDeclaredConstructor(String::class.java)
                .apply { isAccessible = true }
                .newInstance(json)
    }
}
