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
import kotlin.concurrent.thread

/**
 * The adapter between the library and [PlayBillingCore], driven through a fake library on the
 * real main looper: purchases without an activity or without product details must answer at
 * once without opening Play, a disconnect during a purchase must make the next call reconnect,
 * a setup that never answers must be dropped for a fresh client after ten seconds, a library
 * that throws must answer as a failure, and purchases answered on a library thread must reach
 * the logic on the main thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayStoreClientTest {

    /** [updates] is the purchase listener the client handed over when it built this library, the one Play would call. */
    private class FakeLibrary(val updates: PurchasesUpdatedListener) : PlayLibrary {
        val setups = ArrayList<(BillingResult) -> Unit>()
        val disconnects = ArrayList<() -> Unit>()
        var ended = false
        var products: List<ProductDetails> = listOf(details(PRODUCT_JSON))
        val launches = ArrayList<String>()
        val acked = ArrayList<String>()
        var failStart = false
        var failEnd = false
        var purchaseAnswer: Pair<BillingResult, List<Purchase>> = result(BillingResponseCode.OK) to emptyList()
        var answerOnThread = false
        var worker: Thread? = null

        override fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit) {
            if (failStart) throw IllegalStateException("library refused to connect")
            setups += setup
            disconnects += disconnected
        }

        override fun endConnection() {
            ended = true
            if (failEnd) throw IllegalStateException("library refused to end")
        }

        override fun queryProductDetails(productId: String, done: (BillingResult, List<ProductDetails>) -> Unit) =
            done(result(BillingResponseCode.OK), products)

        override fun queryPurchases(done: (BillingResult, List<Purchase>) -> Unit) {
            val (r, list) = purchaseAnswer
            if (answerOnThread) {
                worker = thread(name = "billing-library") { done(r, list) }
            } else {
                done(r, list)
            }
        }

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
        val receipts = ArrayList<Pair<Boolean, List<String>>>()
        val offMain = ArrayList<String>()

        private fun onMain(what: String) {
            if (Looper.myLooper() != Looper.getMainLooper()) offMain += what
        }

        override fun onUserData(ok: Boolean) {
            onMain("userData")
            userData += ok
        }

        override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit

        override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) {
            onMain("receipts")
            assertTrue("receipts come as one page", !hasMore)
            receipts += ok to page.map { it.receiptId }
        }

        override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) {
            onMain("purchase")
            purchases += result to receipt
        }
    }

    private val libraries = ArrayList<FakeLibrary>()
    private val answers = Answers()
    private val client = PlayStoreClient { _: Application, updates: PurchasesUpdatedListener -> FakeLibrary(updates).also { libraries += it } }

    private val lib: FakeLibrary
        get() = libraries.last()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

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
        idleFor(10_000)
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

    /**
     * After a setup timeout the fresh client is the only one Play still talks to, so the purchase
     * listener it was built with is the only way a purchase made after the timeout reaches the
     * app. Built with any other listener, the customer pays, never gets Pro, the purchase is never
     * acknowledged and Play refunds it after three days, while every other test stays green.
     * The purchase runs end to end through the fresh client and is reported through the listener
     * that client received, the way Play reports it.
     */
    @Test
    fun aPurchaseAfterASetupTimeoutIsReportedThroughTheFreshClientsListenerAndReachesTheApp() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        resumeActivity()
        client.requestUserData()
        val first = lib
        idleFor(10_000)
        assertEquals(listOf(false), answers.userData)
        assertEquals(2, libraries.size)
        val fresh = lib
        assertTrue(fresh !== first)

        client.purchase(Skus.YEARLY)
        fresh.setups.single()(result(BillingResponseCode.OK))
        idle()
        assertEquals(listOf("tok-y"), fresh.launches)
        assertTrue(first.launches.isEmpty())
        assertTrue(answers.purchases.isEmpty())

        fresh.updates.onPurchasesUpdated(result(BillingResponseCode.OK), mutableListOf(boughtPurchase("t2")))
        idle()
        assertEquals("the purchase Play reported through the fresh client never reached the app", 1, answers.purchases.size)
        assertEquals(PurchaseResult.SUCCESSFUL, answers.purchases.single().first)
        assertEquals("t2", answers.purchases.single().second?.receiptId)
        assertEquals(listOf("t2"), fresh.acked)
        assertTrue(first.acked.isEmpty())
        assertTrue(answers.offMain.toString(), answers.offMain.isEmpty())
    }

    /** Ten seconds by the clock, not by the constant: a longer wait would leave the screen on "checking". */
    @Test
    fun aSetupThatNeverAnswersFailsEveryWaitingRequestAfterTenSeconds() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        resumeActivity()
        client.requestUserData()
        client.requestReceipts(reset = true)
        client.purchase(Skus.YEARLY)
        idleFor(9_999)
        assertTrue(answers.userData.isEmpty())
        assertTrue(answers.receipts.isEmpty())
        assertTrue(answers.purchases.isEmpty())
        idleFor(1)
        assertEquals(listOf(false), answers.userData)
        assertEquals(listOf(false to emptyList<String>()), answers.receipts)
        assertEquals(listOf(PurchaseResult.UNKNOWN to null), answers.purchases)
        assertTrue(lib.launches.isEmpty())
        assertTrue(answers.offMain.isEmpty())
    }

    /** startConnection throwing (a broken or missing Play service) is a failed setup, answered at once. */
    @Test
    fun aLibraryThatThrowsOnConnectFailsAtOnceAndConnectsAgainLater() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        lib.failStart = true
        client.requestUserData()
        idle()
        assertEquals(listOf(false), answers.userData)
        lib.failStart = false
        client.requestUserData()
        lib.setups.single()(result(BillingResponseCode.OK))
        idle()
        assertEquals(listOf(false, true), answers.userData)
        assertEquals(1, libraries.size)
    }

    /** endConnection throwing on the timeout must not stop the fresh client from being made. */
    @Test
    fun anEndConnectionThatThrowsStillStartsAFreshClient() {
        client.start(RuntimeEnvironment.getApplication(), answers)
        lib.failEnd = true
        client.requestUserData()
        val first = lib
        idleFor(10_000)
        assertEquals(listOf(false), answers.userData)
        assertTrue(first.ended)
        assertEquals(2, libraries.size)
        client.requestUserData()
        lib.setups.single()(result(BillingResponseCode.OK))
        idle()
        assertEquals(listOf(false, true), answers.userData)
    }

    /** Play answers the purchase query on its own thread; the logic only ever runs on the main thread. */
    @Test
    fun purchasesAnsweredOnALibraryThreadArriveOnTheMainThreadAsReceipts() {
        startConnected()
        lib.purchaseAnswer = result(BillingResponseCode.OK) to listOf(boughtPurchase("t1"))
        lib.answerOnThread = true
        client.requestReceipts(reset = true)
        lib.worker!!.join(5_000)
        assertTrue("nothing may run before the main thread takes it", answers.receipts.isEmpty())
        idle()
        assertEquals(listOf(true to listOf("t1")), answers.receipts)
        assertTrue(answers.offMain.toString(), answers.offMain.isEmpty())
        assertEquals(listOf("t1"), lib.acked)
    }

    /** A failed query is "could not ask", never "nothing bought": Play's code must reach the logic. */
    @Test
    fun aFailedPurchaseQueryIsReportedAsFailedEvenWithPurchasesInTheAnswer() {
        startConnected()
        lib.purchaseAnswer = result(BillingResponseCode.SERVICE_UNAVAILABLE) to listOf(boughtPurchase("t1"))
        client.requestReceipts(reset = true)
        idle()
        assertEquals(listOf(false to emptyList<String>()), answers.receipts)
        assertTrue(lib.acked.isEmpty())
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
