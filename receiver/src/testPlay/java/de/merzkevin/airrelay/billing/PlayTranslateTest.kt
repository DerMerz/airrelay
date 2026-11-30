/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Feeds real Play Billing 9.1.0 objects, built from the JSON Play sends, through the translation
 * into the plain types the purchase logic decides on. A wrong state, flag or code here unlocks
 * a pending or suspended subscription, or reports a cancel as success, without any core test noticing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayTranslateTest {

    @Test
    fun aPendingPurchaseStaysPendingAndAnOpenOneStaysUnacknowledged() {
        val p = PlayTranslate.purchase(purchase("""{"purchaseToken":"t1","productIds":["$PRODUCT"],"purchaseState":4,"acknowledged":false}"""))
        assertEquals(PlayPurchase("t1", listOf(PRODUCT), PlayPurchaseState.PENDING, acknowledged = false, suspended = false), p)
    }

    @Test
    fun aBoughtPurchaseCarriesItsFlagsUnchanged() {
        val bought = PlayTranslate.purchase(purchase("""{"purchaseToken":"t2","productIds":["$PRODUCT"],"purchaseState":0,"acknowledged":true}"""))
        assertEquals(PlayPurchase("t2", listOf(PRODUCT), PlayPurchaseState.PURCHASED, acknowledged = true, suspended = false), bought)
        val suspended = PlayTranslate.purchase(
            purchase("""{"purchaseToken":"t3","productIds":["$PRODUCT"],"purchaseState":0,"acknowledged":true,"suspended":true}"""))
        assertEquals(PlayPurchase("t3", listOf(PRODUCT), PlayPurchaseState.PURCHASED, acknowledged = true, suspended = true), suspended)
    }

    @Test
    fun theOlderSingleProductFormIsReadToo() {
        val p = PlayTranslate.purchase(purchase("""{"purchaseToken":"t4","productId":"$PRODUCT","purchaseState":0,"acknowledged":false}"""))
        assertEquals(listOf(PRODUCT), p.products)
        assertEquals("t4", p.token)
        assertEquals(false, p.acknowledged)
    }

    @Test
    fun basePlansAndTrialOffersAreTranslatedPhaseByPhase() {
        val offers = PlayTranslate.offers(details("""
            {"productId":"$PRODUCT","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"yearly","offerIdToken":"tok-y","offerTags":[],"pricingPhases":[
                {"formattedPrice":"14,99 €","priceAmountMicros":14990000,"billingPeriod":"P1Y","priceCurrencyCode":"EUR","recurrenceMode":1}]},
              {"basePlanId":"yearly","offerId":"trial","offerIdToken":"tok-t","offerTags":[],"pricingPhases":[
                {"formattedPrice":"Kostenlos","priceAmountMicros":0,"billingPeriod":"P1W","priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"formattedPrice":"14,99 €","priceAmountMicros":14990000,"billingPeriod":"P1Y","priceCurrencyCode":"EUR","recurrenceMode":1}]}]}
        """))
        assertEquals(
            listOf(
                PlayOffer("yearly", null, "tok-y", listOf(PlayPhase("14,99 €", 14_990_000, "P1Y"))),
                PlayOffer("yearly", "trial", "tok-t", listOf(PlayPhase("Kostenlos", 0, "P1W"), PlayPhase("14,99 €", 14_990_000, "P1Y"))),
            ),
            offers,
        )
    }

    @Test
    fun aProductWithoutSubscriptionOffersYieldsNoOffer() {
        assertTrue(PlayTranslate.offers(details("""{"productId":"$PRODUCT","type":"subs"}""")).isNullOrEmpty())
    }

    @Test
    fun everyResponseCodeMapsToItsMeaningAndUnknownOnesToOther() {
        // the numbers Play documents, written out by hand so a mix-up in the table cannot hide behind the constants
        val expected = mapOf(
            0 to PlayCode.OK,
            1 to PlayCode.USER_CANCELED,
            2 to PlayCode.SERVICE_UNAVAILABLE,
            3 to PlayCode.BILLING_UNAVAILABLE,
            4 to PlayCode.ITEM_UNAVAILABLE,
            5 to PlayCode.DEVELOPER_ERROR,
            6 to PlayCode.ERROR,
            7 to PlayCode.ITEM_ALREADY_OWNED,
            8 to PlayCode.OTHER,
            12 to PlayCode.NETWORK_ERROR,
            -1 to PlayCode.SERVICE_DISCONNECTED,
            -2 to PlayCode.FEATURE_NOT_SUPPORTED,
            -3 to PlayCode.OTHER,
            99 to PlayCode.OTHER,
        )
        assertEquals(14, expected.size)
        for ((raw, code) in expected) {
            assertEquals("response code $raw", code, PlayTranslate.code(raw))
        }
        // every known code except OTHER is reachable, so none is silently lost
        assertEquals(PlayCode.entries.toSet(), expected.values.toSet())
    }

    private companion object {
        const val PRODUCT = "de.merzkevin.airrelay.pro"

        fun purchase(json: String) = Purchase(json, "")

        fun details(json: String): ProductDetails =
            ProductDetails::class.java.getDeclaredConstructor(String::class.java)
                .apply { isAccessible = true }
                .newInstance(json.trimIndent())
    }
}
