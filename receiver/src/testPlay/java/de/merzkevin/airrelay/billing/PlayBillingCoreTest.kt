/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus
import de.merzkevin.airrelay.core.SubscriptionStatus
import de.merzkevin.airrelay.core.messageForPurchase
import de.merzkevin.airrelay.core.OfferMessage
import de.merzkevin.airrelay.core.statusFromReceipts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayBillingCoreTest {

    private class FakePort : PlayPort {
        var connectCode = PlayCode.OK
        var productCode = PlayCode.OK
        var offers: List<PlayOffer>? = listOf(
            offer("yearly", null, "tok-y", phase("14,99 €", 14_990_000, "P1Y")),
            offer("monthly", null, "tok-m", phase("1,99 €", 1_990_000, "P1M")),
        )
        var purchasesCode = PlayCode.OK
        var purchases = emptyList<PlayPurchase>()
        var launchCode = PlayCode.OK
        var ackCode = PlayCode.OK
        val connects = ArrayList<(PlayCode) -> Unit>()
        var autoConnect = true
        val launched = ArrayList<String>()
        val acked = ArrayList<String>()
        var holdAcks = false
        val heldAcks = ArrayList<(PlayCode) -> Unit>()
        var productQueries = 0

        override fun connect(done: (PlayCode) -> Unit) {
            if (autoConnect) {
                done(connectCode)
            } else {
                connects += done
            }
        }

        override fun queryProduct(productId: String, done: (PlayCode, List<PlayOffer>?) -> Unit) {
            productQueries++
            assertEquals(PlayProducts.PRODUCT_ID, productId)
            done(productCode, if (productCode == PlayCode.OK) offers else null)
        }

        override fun queryPurchases(done: (PlayCode, List<PlayPurchase>) -> Unit) = done(purchasesCode, purchases)

        override fun launch(offerToken: String): PlayCode {
            launched += offerToken
            return launchCode
        }

        override fun acknowledge(token: String, done: (PlayCode) -> Unit) {
            acked += token
            if (holdAcks) heldAcks += done else done(ackCode)
        }

        var abandoned = 0

        override fun abandonConnect() {
            abandoned++
        }
    }

    /** Fake clock: tasks run only when the test advances time. */
    private class FakeTimer : PlayTimer {
        var now = 0L
        private val tasks = ArrayList<Pair<Long, () -> Unit>>()

        val pending: Int
            get() = tasks.size

        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val entry = (now + delayMs) to task
            tasks += entry
            return { tasks.remove(entry) }
        }

        fun advance(ms: Long) {
            now += ms
            val due = tasks.filter { it.first <= now }
            tasks.removeAll(due)
            due.forEach { it.second() }
        }
    }

    private class Answers : StoreClient.Listener {
        val userData = ArrayList<Boolean>()
        val products = ArrayList<Pair<Boolean, Map<String, String>>>()
        val trials = ArrayList<Map<String, String>>()
        val unavailable = ArrayList<Set<String>>()
        val receipts = ArrayList<Pair<Boolean, List<ReceiptInfo>>>()
        val purchases = ArrayList<Pair<PurchaseResult, ReceiptInfo?>>()

        override fun onUserData(ok: Boolean) {
            userData += ok
        }

        override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) {
            products += ok to prices
            this.trials += trials
            this.unavailable += unavailable
        }

        override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) {
            assertTrue("Play has no pages", !hasMore)
            receipts += ok to page
        }

        override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) {
            purchases += result to receipt
        }
    }

    private val port = FakePort()
    private val answers = Answers()
    private val timer = FakeTimer()
    private val core = PlayBillingCore(port, answers, timer, TIMEOUT)

    @Test
    fun productIdIsTheAmazonParentSkuAndBasePlansCoverBothTerms() {
        assertEquals("de.merzkevin.airrelay.pro", PlayProducts.PRODUCT_ID)
        assertEquals(Skus.TERMS.toSet(), PlayProducts.BASE_PLAN_BY_TERM.keys)
        assertEquals("yearly", PlayProducts.BASE_PLAN_BY_TERM[Skus.YEARLY])
        assertEquals("monthly", PlayProducts.BASE_PLAN_BY_TERM[Skus.MONTHLY])
    }

    @Test
    fun pricesPerTermFromTheBasePlans() {
        core.requestProducts(Skus.ALL)
        assertEquals(listOf(true to mapOf(Skus.YEARLY to "14,99 €", Skus.MONTHLY to "1,99 €")), answers.products)
        assertEquals(listOf(emptyMap<String, String>()), answers.trials)
        assertEquals(listOf(emptySet<String>()), answers.unavailable)
    }

    @Test
    fun trialIsShownAndBoughtOnlyWhilePlayOffersIt() {
        port.offers = port.offers!! + offer("yearly", "trial", "tok-y-trial", phase("Free", 0, "P7D"), phase("14,99 €", 14_990_000, "P1Y"))
        core.requestProducts(Skus.ALL)
        assertEquals(mapOf(Skus.YEARLY to "P7D"), answers.trials.single())
        assertEquals(mapOf(Skus.YEARLY to "14,99 €", Skus.MONTHLY to "1,99 €"), answers.products.single().second)
        core.purchase(Skus.YEARLY)
        core.purchase(Skus.MONTHLY)
        assertEquals(listOf("tok-y-trial", "tok-m"), port.launched)
    }

    @Test
    fun aPaidIntroductoryOfferIsNoFreeTrial() {
        port.offers = port.offers!! + offer("yearly", "intro", "tok-y-intro", phase("9,99 €", 9_990_000, "P1Y"), phase("14,99 €", 14_990_000, "P1Y"))
        core.requestProducts(Skus.ALL)
        assertEquals(emptyMap<String, String>(), answers.trials.single())
        core.purchase(Skus.YEARLY)
        assertEquals(listOf("tok-y"), port.launched)
    }

    @Test
    fun aMissingBasePlanIsReportedUnavailable() {
        port.offers = port.offers!!.filter { it.basePlanId == "yearly" }
        core.requestProducts(Skus.ALL)
        assertEquals(setOf(Skus.MONTHLY), answers.unavailable.single())
    }

    @Test
    fun anUnknownProductLeavesBothTermsUnavailable() {
        port.productCode = PlayCode.ITEM_UNAVAILABLE
        core.requestProducts(Skus.ALL)
        assertEquals(true to emptyMap<String, String>(), answers.products.single())
        assertEquals(Skus.TERMS.toSet(), answers.unavailable.single())
    }

    @Test
    fun purchaseSucceedsUnlocksAndIsAcknowledged() {
        core.requestProducts(Skus.ALL)
        core.purchase(Skus.YEARLY)
        assertEquals(listOf("tok-y"), port.launched)
        assertTrue("the dialog answers later, not at launch", answers.purchases.isEmpty())
        core.onPurchasesUpdated(PlayCode.OK, listOf(purchase("p1", PlayPurchaseState.PURCHASED, acknowledged = false)))
        val (result, receipt) = answers.purchases.single()
        assertEquals(PurchaseResult.SUCCESSFUL, result)
        assertEquals(ReceiptInfo("p1", Skus.PARENT, isSubscription = true, canceled = false, cancelDateMs = null), receipt)
        assertEquals(listOf("p1"), port.acked)
        assertEquals(SubscriptionStatus.ACTIVE, statusFromReceipts(listOf(receipt!!), 0L))
    }

    @Test
    fun purchaseWithoutLoadedProductsLoadsThemFirst() {
        core.purchase(Skus.MONTHLY)
        assertEquals(1, port.productQueries)
        assertEquals(listOf("tok-m"), port.launched)
    }

    @Test
    fun cancelledPurchaseShowsCancelledAndUnlocksNothing() {
        core.purchase(Skus.YEARLY)
        core.onPurchasesUpdated(PlayCode.USER_CANCELED, emptyList())
        assertEquals(listOf(PurchaseResult.FAILED to null), answers.purchases)
        assertEquals(OfferMessage.PURCHASE_CANCELLED, messageForPurchase(answers.purchases.single().first))
        assertTrue(port.acked.isEmpty())
    }

    @Test
    fun failuresMapToTheAmazonResults() {
        val want = mapOf(
            PlayCode.ITEM_ALREADY_OWNED to PurchaseResult.ALREADY_PURCHASED,
            PlayCode.ITEM_UNAVAILABLE to PurchaseResult.INVALID_SKU,
            PlayCode.NETWORK_ERROR to PurchaseResult.UNKNOWN,
            PlayCode.SERVICE_UNAVAILABLE to PurchaseResult.UNKNOWN,
            PlayCode.BILLING_UNAVAILABLE to PurchaseResult.UNKNOWN,
            PlayCode.SERVICE_DISCONNECTED to PurchaseResult.UNKNOWN,
            PlayCode.FEATURE_NOT_SUPPORTED to PurchaseResult.NOT_SUPPORTED,
            PlayCode.DEVELOPER_ERROR to PurchaseResult.FAILED,
            PlayCode.ERROR to PurchaseResult.FAILED,
            PlayCode.OTHER to PurchaseResult.FAILED,
        )
        for ((code, result) in want) {
            core.onPurchasesUpdated(code, emptyList())
            assertEquals("$code", result, answers.purchases.last().first)
            assertNull(answers.purchases.last().second)
        }
        assertEquals(want.size, answers.purchases.size)
    }

    @Test
    fun aLaunchThatFailsAnswersAtOnce() {
        port.launchCode = PlayCode.BILLING_UNAVAILABLE
        core.purchase(Skus.YEARLY)
        assertEquals(listOf(PurchaseResult.UNKNOWN to null), answers.purchases)
    }

    @Test
    fun pendingPurchaseIsReportedAndNeverUnlocksOrAcknowledges() {
        core.purchase(Skus.YEARLY)
        core.onPurchasesUpdated(PlayCode.OK, listOf(purchase("p2", PlayPurchaseState.PENDING, acknowledged = false)))
        assertEquals(listOf(PurchaseResult.PENDING to null), answers.purchases)
        assertEquals(OfferMessage.PURCHASE_PENDING, messageForPurchase(PurchaseResult.PENDING))
        assertTrue(port.acked.isEmpty())
        port.purchases = listOf(purchase("p2", PlayPurchaseState.PENDING, acknowledged = false))
        core.requestReceipts()
        assertEquals(true to emptyList<ReceiptInfo>(), answers.receipts.single())
        assertTrue(port.acked.isEmpty())
    }

    @Test
    fun pendingThatCompletesLaterUnlocks() {
        core.onPurchasesUpdated(PlayCode.OK, listOf(purchase("p3", PlayPurchaseState.PENDING, acknowledged = false)))
        core.onPurchasesUpdated(PlayCode.OK, listOf(purchase("p3", PlayPurchaseState.PURCHASED, acknowledged = false)))
        assertEquals(PurchaseResult.SUCCESSFUL, answers.purchases.last().first)
        assertEquals("p3", answers.purchases.last().second!!.receiptId)
        assertEquals(listOf("p3"), port.acked)
    }

    @Test
    fun restoreAtStartFindsTheRunningSubscriptionAndAcknowledgesOnlyWhatIsOpen() {
        port.purchases = listOf(
            purchase("old", PlayPurchaseState.PURCHASED, acknowledged = true),
            purchase("new", PlayPurchaseState.PURCHASED, acknowledged = false),
        )
        core.requestReceipts()
        val (ok, page) = answers.receipts.single()
        assertTrue(ok)
        assertEquals(listOf("old", "new"), page.map { it.receiptId })
        assertEquals(listOf("new"), port.acked)
        core.notifyFulfillment("old")
        core.notifyFulfillment("new")
        assertEquals("acknowledged once only", listOf("new"), port.acked)
    }

    @Test
    fun restoreWithNothingBoughtIsAnEmptyList() {
        core.requestReceipts()
        assertEquals(true to emptyList<ReceiptInfo>(), answers.receipts.single())
        assertEquals(SubscriptionStatus.EXPIRED, statusFromReceipts(answers.receipts.single().second, 0L))
    }

    @Test
    fun suspendedOrForeignPurchasesAreNoReceipt() {
        port.purchases = listOf(
            purchase("s", PlayPurchaseState.PURCHASED, acknowledged = true, suspended = true),
            PlayPurchase("x", listOf("some.other.product"), PlayPurchaseState.PURCHASED, acknowledged = true),
        )
        core.requestReceipts()
        assertEquals(true to emptyList<ReceiptInfo>(), answers.receipts.single())
    }

    @Test
    fun aFailedAcknowledgementIsRetriedAtTheNextStart() {
        port.ackCode = PlayCode.NETWORK_ERROR
        port.purchases = listOf(purchase("p4", PlayPurchaseState.PURCHASED, acknowledged = false))
        core.requestReceipts()
        port.ackCode = PlayCode.OK
        core.requestReceipts()
        assertEquals(listOf("p4", "p4"), port.acked)
        core.requestReceipts()
        assertEquals(listOf("p4", "p4"), port.acked)
    }

    @Test
    fun anAcknowledgementInFlightIsNotSentTwice() {
        port.holdAcks = true
        port.purchases = listOf(purchase("p6", PlayPurchaseState.PURCHASED, acknowledged = false))
        core.requestReceipts()
        core.onPurchasesUpdated(PlayCode.OK, port.purchases)
        core.requestReceipts()
        assertEquals(listOf("p6"), port.acked)
        port.heldAcks.removeAt(0)(PlayCode.OK)
        core.requestReceipts()
        assertEquals(listOf("p6"), port.acked)
    }

    @Test
    fun anAcknowledgementThatFailsInFlightIsSentAgainLater() {
        port.holdAcks = true
        port.purchases = listOf(purchase("p7", PlayPurchaseState.PURCHASED, acknowledged = false))
        core.requestReceipts()
        core.requestReceipts()
        assertEquals(listOf("p7"), port.acked)
        port.heldAcks.removeAt(0)(PlayCode.NETWORK_ERROR)
        core.requestReceipts()
        assertEquals(listOf("p7", "p7"), port.acked)
    }

    @Test
    fun offlineEveryRequestFailsSoTheCachedStatusDecides() {
        port.connectCode = PlayCode.BILLING_UNAVAILABLE
        core.requestUserData()
        core.requestProducts(Skus.ALL)
        core.requestReceipts()
        core.purchase(Skus.YEARLY)
        assertEquals(listOf(false), answers.userData)
        assertEquals(listOf(false to emptyMap<String, String>()), answers.products)
        assertEquals(listOf(false to emptyList<ReceiptInfo>()), answers.receipts)
        assertEquals(listOf(PurchaseResult.UNKNOWN to null), answers.purchases)
        assertTrue(port.launched.isEmpty())
    }

    @Test
    fun aFailedQueryIsReportedAsFailedNotAsNothingBought() {
        port.purchasesCode = PlayCode.SERVICE_UNAVAILABLE
        port.purchases = listOf(purchase("p5", PlayPurchaseState.PURCHASED, acknowledged = true))
        core.requestReceipts()
        assertEquals(listOf(false to emptyList<ReceiptInfo>()), answers.receipts)
    }

    @Test
    fun requestsWaitForOneConnectionAndReconnectAfterADisconnect() {
        port.autoConnect = false
        core.requestUserData()
        core.requestReceipts()
        assertEquals(1, port.connects.size)
        port.connects.removeAt(0)(PlayCode.OK)
        assertEquals(listOf(true), answers.userData)
        assertEquals(1, answers.receipts.size)
        core.onDisconnected()
        core.requestUserData()
        assertEquals(1, port.connects.size)
    }

    /**
     * The app waits ten seconds for Play's setup answer, no more: after that the screen says the
     * store cannot be reached instead of "checking" for as long as the service stays silent.
     * Written as a number on purpose, so a changed constant cannot carry its test along.
     */
    @Test
    fun theAppWaitsTenSecondsForPlay() {
        assertEquals(10_000L, PlayBillingCore.CONNECT_TIMEOUT_MS)
    }

    @Test
    fun aConnectionThatNeverAnswersFailsEveryWaitingRequestAtTheTimeout() {
        port.autoConnect = false
        core.requestUserData()
        core.purchase(Skus.YEARLY)
        timer.advance(TIMEOUT - 1)
        assertTrue(answers.userData.isEmpty())
        assertTrue(answers.purchases.isEmpty())
        timer.advance(1)
        assertEquals(listOf(false), answers.userData)
        assertEquals(listOf(PurchaseResult.UNKNOWN to null), answers.purchases)
        assertEquals(1, port.abandoned)
    }

    @Test
    fun afterATimeoutTheNextRequestConnectsAgain() {
        port.autoConnect = false
        core.requestUserData()
        timer.advance(TIMEOUT)
        core.requestUserData()
        assertEquals(2, port.connects.size)
        port.connects[1](PlayCode.OK)
        assertEquals(listOf(false, true), answers.userData)
    }

    @Test
    fun aLateSetupAnswerAfterTheTimeoutRunsNothingTwice() {
        port.autoConnect = false
        core.purchase(Skus.YEARLY)
        timer.advance(TIMEOUT)
        port.connects[0](PlayCode.OK)
        assertEquals(listOf(PurchaseResult.UNKNOWN to null), answers.purchases)
        assertEquals(0, port.productQueries)
        assertTrue(port.launched.isEmpty())
    }

    @Test
    fun aLateSetupAnswerDoesNotFinishTheNextAttempt() {
        port.autoConnect = false
        core.requestUserData()
        timer.advance(TIMEOUT)
        core.requestUserData()
        port.connects[0](PlayCode.OK)
        assertEquals(listOf(false), answers.userData)
        port.connects[1](PlayCode.OK)
        assertEquals(listOf(false, true), answers.userData)
    }

    @Test
    fun anAnswerInTimeCancelsTheTimeout() {
        port.autoConnect = false
        core.requestUserData()
        port.connects[0](PlayCode.OK)
        assertEquals(0, timer.pending)
        timer.advance(TIMEOUT)
        assertEquals(listOf(true), answers.userData)
        assertEquals(0, port.abandoned)
    }

    private companion object {
        const val TIMEOUT = 10_000L

        fun phase(price: String, micros: Long, period: String) = PlayPhase(price, micros, period)

        fun offer(basePlan: String, offerId: String?, token: String, vararg phases: PlayPhase) =
            PlayOffer(basePlan, offerId, token, phases.toList())

        fun purchase(token: String, state: PlayPurchaseState, acknowledged: Boolean, suspended: Boolean = false) =
            PlayPurchase(token, listOf(PlayProducts.PRODUCT_ID), state, acknowledged, suspended)
    }
}
