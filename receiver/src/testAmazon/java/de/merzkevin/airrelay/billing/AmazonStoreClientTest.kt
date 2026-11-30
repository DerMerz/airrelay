/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import android.os.Looper
import com.amazon.device.iap.internal.model.PurchaseResponseBuilder
import com.amazon.device.iap.internal.model.PurchaseUpdatesResponseBuilder
import com.amazon.device.iap.internal.model.ReceiptBuilder
import com.amazon.device.iap.internal.model.UserDataBuilder
import com.amazon.device.iap.model.ProductType
import com.amazon.device.iap.model.PurchaseResponse
import com.amazon.device.iap.model.PurchaseUpdatesResponse
import com.amazon.device.iap.model.RequestId
import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus
import de.merzkevin.airrelay.core.SubscriptionStatus
import de.merzkevin.airrelay.core.statusFromReceipts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Date

/** The Amazon flavour's purchase answers, built with the SDK's own builders, no Appstore involved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AmazonStoreClientTest {

    private class Answers : StoreClient.Listener {
        val receipts = ArrayList<Triple<Boolean, List<ReceiptInfo>, Boolean>>()
        val purchases = ArrayList<Pair<PurchaseResult, ReceiptInfo?>>()

        override fun onUserData(ok: Boolean) = Unit
        override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit

        override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) {
            receipts += Triple(ok, page, hasMore)
        }

        override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) {
            purchases += result to receipt
        }
    }

    private val answers = Answers()
    private val client = AmazonStoreClient()

    @Before
    fun start() {
        client.start(RuntimeEnvironment.getApplication(), answers)
    }

    @Test
    fun theAmazonFlavourUsesTheAmazonClient() {
        assertEquals("amazon", StoreClients.STORE)
        assertEquals(AmazonStoreClient::class.java, StoreClients.create().javaClass)
    }

    @Test
    fun successfulPurchaseCarriesTheReceipt() {
        client.onPurchaseResponse(purchase(PurchaseResponse.RequestStatus.SUCCESSFUL, receipt("r1", Skus.YEARLY)))
        idle()
        val (result, info) = answers.purchases.single()
        assertEquals(PurchaseResult.SUCCESSFUL, result)
        assertEquals(ReceiptInfo("r1", Skus.YEARLY, isSubscription = true, canceled = false, cancelDateMs = null), info)
    }

    @Test
    fun cancelFailureAndPendingMapAsBefore() {
        val want = mapOf(
            PurchaseResponse.RequestStatus.FAILED to PurchaseResult.FAILED,
            PurchaseResponse.RequestStatus.INVALID_SKU to PurchaseResult.INVALID_SKU,
            PurchaseResponse.RequestStatus.ALREADY_PURCHASED to PurchaseResult.ALREADY_PURCHASED,
            PurchaseResponse.RequestStatus.NOT_SUPPORTED to PurchaseResult.NOT_SUPPORTED,
            PurchaseResponse.RequestStatus.PENDING to PurchaseResult.PENDING,
        )
        for ((status, result) in want) {
            client.onPurchaseResponse(purchase(status, null))
            idle()
            assertEquals("$status", result, answers.purchases.last().first)
            assertNull(answers.purchases.last().second)
        }
    }

    @Test
    fun restoreReadsAllPagesAndCancelledReceiptsDoNotUnlock() {
        val cancelled = receipt("r2", Skus.MONTHLY, cancelDate = Date(1_000L))
        client.onPurchaseUpdatesResponse(updates(PurchaseUpdatesResponse.RequestStatus.SUCCESSFUL, listOf(cancelled), hasMore = true))
        client.onPurchaseUpdatesResponse(updates(PurchaseUpdatesResponse.RequestStatus.SUCCESSFUL, listOf(receipt("r3", Skus.YEARLY)), hasMore = false))
        idle()
        assertEquals(listOf(true, true), answers.receipts.map { it.first })
        assertEquals(listOf(true, false), answers.receipts.map { it.third })
        val all = answers.receipts.flatMap { it.second }
        assertEquals(SubscriptionStatus.ACTIVE, statusFromReceipts(all, 2_000L))
        assertEquals(SubscriptionStatus.EXPIRED, statusFromReceipts(all.take(1), 2_000L))
    }

    @Test
    fun aFailedRestoreIsReportedAsFailed() {
        client.onPurchaseUpdatesResponse(updates(PurchaseUpdatesResponse.RequestStatus.FAILED, listOf(receipt("r4", Skus.YEARLY)), hasMore = true))
        idle()
        assertEquals(Triple(false, emptyList<ReceiptInfo>(), false), answers.receipts.single())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun user() = UserDataBuilder().setUserId("user").setMarketplace("DE").build()

    private fun receipt(id: String, sku: String, cancelDate: Date? = null) = ReceiptBuilder()
        .setReceiptId(id).setSku(sku).setProductType(ProductType.SUBSCRIPTION)
        .setPurchaseDate(Date(0L)).setCancelDate(cancelDate).build()

    private fun purchase(status: PurchaseResponse.RequestStatus, receipt: com.amazon.device.iap.model.Receipt?) =
        PurchaseResponseBuilder().setRequestId(RequestId()).setRequestStatus(status).setUserData(user()).setReceipt(receipt).build()

    private fun updates(status: PurchaseUpdatesResponse.RequestStatus, receipts: List<com.amazon.device.iap.model.Receipt>, hasMore: Boolean) =
        PurchaseUpdatesResponseBuilder().setRequestId(RequestId()).setRequestStatus(status).setUserData(user())
            .setReceipts(receipts).setHasMore(hasMore).build()
}
