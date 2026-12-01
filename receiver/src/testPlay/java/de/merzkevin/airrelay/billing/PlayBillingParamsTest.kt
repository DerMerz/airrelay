/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
// BillingClient still declares the deprecated external-offer methods as abstract, so a subclass
// has to name and override them; only RecordingBillingClient below does.
@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package de.merzkevin.airrelay.billing

import android.app.Activity
import android.app.Application
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.AcknowledgePurchaseResponseListener
import com.android.billingclient.api.AlternativeBillingOnlyAvailabilityListener
import com.android.billingclient.api.AlternativeBillingOnlyInformationDialogListener
import com.android.billingclient.api.AlternativeBillingOnlyReportingDetailsListener
import com.android.billingclient.api.BillingChoiceInfoResponseListener
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingConfigResponseListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingProgramAvailabilityListener
import com.android.billingclient.api.BillingProgramInformationDialogListener
import com.android.billingclient.api.BillingProgramInformationDialogParams
import com.android.billingclient.api.BillingProgramReportingDetailsListener
import com.android.billingclient.api.BillingProgramReportingDetailsParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.ConsumeResponseListener
import com.android.billingclient.api.ExternalOfferAvailabilityListener
import com.android.billingclient.api.ExternalOfferInformationDialogListener
import com.android.billingclient.api.ExternalOfferReportingDetailsListener
import com.android.billingclient.api.GetBillingChoiceInfoParams
import com.android.billingclient.api.GetBillingConfigParams
import com.android.billingclient.api.InAppMessageParams
import com.android.billingclient.api.InAppMessageResponseListener
import com.android.billingclient.api.LaunchExternalLinkParams
import com.android.billingclient.api.LaunchExternalLinkResponseListener
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.PurchasesResponseListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryProductDetailsResult
import com.android.billingclient.api.QueryPurchasesParams
import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/**
 * What the adapter hands to Google's BillingClient. The subscription is a Play product of type
 * "subs" with the ID de.merzkevin.airrelay.pro; asked for as "inapp" (or under another ID), Play
 * answers with an empty list and nothing fails: the purchase screen says "product not available"
 * and a restore finds no subscription for a paying customer. A recording BillingClient keeps the
 * parameter objects, and their contents are read field by field, because the library hides its
 * getters behind obfuscated names. The expectations are written out here, not taken from the
 * library's constants or from Skus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayBillingParamsTest {

    private val app get() = RuntimeEnvironment.getApplication() as Application

    @Test
    fun theProductQueryAsksForTheSubscriptionByItsId() {
        val client = RecordingBillingClient()
        BillingLibrary(client).queryProductDetails("de.merzkevin.airrelay.pro") { _, _ -> }
        assertEquals(1, client.productQueries.size)
        assertEquals(setOf("de.merzkevin.airrelay.pro", "subs"), strings(client.productQueries.single()))
    }

    @Test
    fun theRestoreQueryAsksForSubscriptions() {
        val client = RecordingBillingClient()
        BillingLibrary(client).queryPurchases { _, _ -> }
        assertEquals(1, client.purchaseQueries.size)
        assertEquals(setOf("subs"), strings(client.purchaseQueries.single()))
    }

    /** The whole way from the app's requests to the library: purchase screen prices and restore. */
    @Test
    fun theProductionClientAsksPlayForTheSubscriptionByItsId() {
        val client = RecordingBillingClient()
        val store = PlayStoreClient { _, _ -> BillingLibrary(client) }
        store.start(app, Silent())
        store.requestProducts(Skus.TERMS.toSet())
        shadowOf(Looper.getMainLooper()).idle()
        store.requestReceipts(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, client.connections)
        assertEquals(1, client.productQueries.size)
        assertEquals(setOf("de.merzkevin.airrelay.pro", "subs"), strings(client.productQueries.single()))
        assertEquals(1, client.purchaseQueries.size)
        assertEquals(setOf("subs"), strings(client.purchaseQueries.single()))
    }

    /** The reader sees the product type and the ID at all: built with "inapp", it must say "inapp". */
    @Test
    fun theReaderTellsTheProductTypesApart() {
        fun product(id: String, type: String) = QueryProductDetailsParams.newBuilder().setProductList(
            listOf(QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build()),
        ).build()
        assertEquals(setOf("x", "inapp"), strings(product("x", BillingClient.ProductType.INAPP)))
        assertEquals(setOf("y", "subs"), strings(product("y", BillingClient.ProductType.SUBS)))
        assertEquals(setOf("inapp"), strings(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()))
        assertEquals(setOf("subs"), strings(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()))
    }

    private class Silent : StoreClient.Listener {
        override fun onUserData(ok: Boolean) = Unit
        override fun onProducts(ok: Boolean, prices: Map<String, String>, trials: Map<String, String>, unavailable: Set<String>) = Unit
        override fun onReceipts(ok: Boolean, page: List<ReceiptInfo>, hasMore: Boolean) = Unit
        override fun onPurchase(result: PurchaseResult, receipt: ReceiptInfo?) = Unit
    }

    private companion object {
        /** Every string a library parameter object holds, its lists and nested objects included. */
        fun strings(o: Any?, depth: Int = 0): Set<String> = when {
            o == null || depth > 4 -> emptySet()
            o is String -> setOf(o)
            o is Iterable<*> -> o.flatMap { strings(it, depth + 1) }.toSet()
            o is Array<*> -> o.flatMap { strings(it, depth + 1) }.toSet()
            o.javaClass.name.startsWith("com.android.billingclient.") -> generateSequence<Class<*>>(o.javaClass) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) }
                .flatMap { f -> f.setAccessible(true); strings(f.get(o), depth + 1).asSequence() }
                .toSet()
            else -> emptySet()
        }
    }
}

/** Keeps the parameters of the queries the adapter makes; connects at once; everything else is never called. */
internal class RecordingBillingClient : BillingClient() {
    val productQueries = ArrayList<QueryProductDetailsParams>()
    val purchaseQueries = ArrayList<QueryPurchasesParams>()
    var connections = 0

    private fun ok() = BillingResult.newBuilder().setResponseCode(BillingResponseCode.OK).build()

    override fun startConnection(listener: BillingClientStateListener) {
        connections++
        listener.onBillingSetupFinished(ok())
    }

    override fun queryProductDetailsAsync(params: QueryProductDetailsParams, listener: ProductDetailsResponseListener) {
        productQueries += params
        listener.onProductDetailsResponse(ok(), QueryProductDetailsResult.create(emptyList(), emptyList()))
    }

    override fun queryPurchasesAsync(params: QueryPurchasesParams, listener: PurchasesResponseListener) {
        purchaseQueries += params
        listener.onQueryPurchasesResponse(ok(), emptyList())
    }

    override fun endConnection() = Unit
    override fun isReady(): Boolean = true
    override fun getConnectionState(): Int = BillingClient.ConnectionState.CONNECTED

    private fun never(): Nothing = throw AssertionError("not used by the adapter")
    override fun isFeatureSupported(feature: String): BillingResult = never()
    override fun launchBillingFlow(activity: Activity, params: BillingFlowParams): BillingResult = never()
    override fun showAlternativeBillingOnlyInformationDialog(activity: Activity, listener: AlternativeBillingOnlyInformationDialogListener): BillingResult = never()
    override fun showExternalOfferInformationDialog(activity: Activity, listener: ExternalOfferInformationDialogListener): BillingResult = never()
    override fun showInAppMessages(activity: Activity, params: InAppMessageParams, listener: InAppMessageResponseListener): BillingResult = never()
    override fun acknowledgePurchase(params: AcknowledgePurchaseParams, listener: AcknowledgePurchaseResponseListener) { never() }
    override fun consumeAsync(params: ConsumeParams, listener: ConsumeResponseListener) { never() }
    override fun createAlternativeBillingOnlyReportingDetailsAsync(listener: AlternativeBillingOnlyReportingDetailsListener) { never() }
    override fun createBillingProgramReportingDetailsAsync(params: BillingProgramReportingDetailsParams, listener: BillingProgramReportingDetailsListener) { never() }
    override fun createExternalOfferReportingDetailsAsync(listener: ExternalOfferReportingDetailsListener) { never() }
    override fun getBillingChoiceInfoAsync(params: GetBillingChoiceInfoParams, listener: BillingChoiceInfoResponseListener) { never() }
    override fun getBillingConfigAsync(params: GetBillingConfigParams, listener: BillingConfigResponseListener) { never() }
    override fun isAlternativeBillingOnlyAvailableAsync(listener: AlternativeBillingOnlyAvailabilityListener) { never() }
    override fun isBillingProgramAvailableAsync(program: Int, listener: BillingProgramAvailabilityListener) { never() }
    override fun isExternalOfferAvailableAsync(listener: ExternalOfferAvailabilityListener) { never() }
    override fun launchExternalLink(activity: Activity, params: LaunchExternalLinkParams, listener: LaunchExternalLinkResponseListener) { never() }
    override fun showBillingProgramInformationDialog(activity: Activity, params: BillingProgramInformationDialogParams, listener: BillingProgramInformationDialogListener) { never() }
}
