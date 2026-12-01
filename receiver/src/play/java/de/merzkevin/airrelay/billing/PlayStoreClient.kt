/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import java.lang.ref.WeakReference

/** The few calls into [BillingClient] the adapter makes; a fake in tests. Answers may come on any thread. */
internal interface PlayLibrary {
    fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit)
    fun endConnection()
    fun queryProductDetails(productId: String, done: (BillingResult, List<ProductDetails>) -> Unit)
    fun queryPurchases(done: (BillingResult, List<Purchase>) -> Unit)
    fun launch(activity: Activity, details: ProductDetails, offerToken: String): BillingResult
    fun acknowledge(token: String, done: (BillingResult) -> Unit)
}

/** Google Play Billing Library. The only file that knows the library types; the logic is in [PlayBillingCore]. */
class PlayStoreClient internal constructor(
    private val newLibrary: (Application, PurchasesUpdatedListener) -> PlayLibrary,
) : StoreClient, PlayPort, PurchasesUpdatedListener {

    constructor() : this(::BillingLibrary)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    private lateinit var library: PlayLibrary
    private lateinit var core: PlayBillingCore
    private var details: ProductDetails? = null
    private var activity = WeakReference<Activity>(null)

    override fun start(context: Context, listener: StoreClient.Listener) {
        app = context.applicationContext as Application
        app.registerActivityLifecycleCallbacks(ActivityTracker())
        core = PlayBillingCore(this, listener, PlayTimer { delayMs, task ->
            val r = Runnable { task() }
            main.postDelayed(r, delayMs)
            val cancel: () -> Unit = { main.removeCallbacks(r) }
            cancel
        })
        library = newLibrary(app, this)
    }

    override fun requestUserData() = core.requestUserData()
    override fun requestProducts(skus: Set<String>) = core.requestProducts(skus)
    override fun requestReceipts(reset: Boolean) = core.requestReceipts()
    override fun purchase(sku: String) = core.purchase(sku)
    override fun notifyFulfillment(receiptId: String) = core.notifyFulfillment(receiptId)

    override fun connect(done: (PlayCode) -> Unit) {
        val lib = library
        try {
            lib.startConnection(
                setup = { result ->
                    Log.i(TAG, "setup: ${result.responseCode} ${result.debugMessage}")
                    main.post {
                        if (lib === library) {
                            done(code(result))
                        }
                    }
                },
                disconnected = {
                    main.post {
                        if (lib === library) {
                            core.onDisconnected()
                        }
                    }
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "startConnection failed", e)
            main.post { done(PlayCode.BILLING_UNAVAILABLE) }
        }
    }

    override fun abandonConnect() {
        Log.w(TAG, "setup timed out, starting over with a new client")
        try {
            library.endConnection()
        } catch (e: Exception) {
            Log.w(TAG, "endConnection failed", e)
        }
        library = newLibrary(app, this)
    }

    override fun queryProduct(productId: String, done: (PlayCode, List<PlayOffer>?) -> Unit) {
        library.queryProductDetails(productId) { result, list ->
            val found = list.firstOrNull { it.productId == productId }
            val offers = found?.let(PlayTranslate::offers)
            Log.i(TAG, "product: ${result.responseCode}, offers ${offers?.map { "${it.basePlanId}/${it.offerId}" }}")
            main.post {
                if (found != null) {
                    details = found
                }
                done(code(result), offers)
            }
        }
    }

    override fun queryPurchases(done: (PlayCode, List<PlayPurchase>) -> Unit) {
        library.queryPurchases { result, purchases ->
            val mapped = purchases.map(PlayTranslate::purchase)
            Log.i(TAG, "purchases: ${result.responseCode}, ${mapped.map { it.state }}")
            main.post { done(code(result), mapped) }
        }
    }

    override fun launch(offerToken: String): PlayCode {
        val d = details ?: return PlayCode.ITEM_UNAVAILABLE
        val a = activity.get() ?: return PlayCode.ERROR
        return code(library.launch(a, d, offerToken))
    }

    override fun acknowledge(token: String, done: (PlayCode) -> Unit) {
        library.acknowledge(token) { result ->
            Log.i(TAG, "acknowledge: ${result.responseCode}")
            main.post { done(code(result)) }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        val mapped = purchases.orEmpty().map(PlayTranslate::purchase)
        Log.i(TAG, "purchase answer: ${result.responseCode}, ${mapped.map { it.state }}")
        main.post { core.onPurchasesUpdated(code(result), mapped) }
    }

    private fun code(r: BillingResult): PlayCode = PlayTranslate.code(r.responseCode)

    private inner class ActivityTracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) {
            activity = WeakReference(a)
        }

        override fun onActivityPaused(a: Activity) {
            if (activity.get() === a) {
                activity = WeakReference(null)
            }
        }

        override fun onActivityCreated(a: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    }

    private companion object {
        const val TAG = "AirRelayPlay"
    }
}

/**
 * The real library. Internal only so PlayBillingLibraryTest can build it against Robolectric and
 * hand it a recording [BillingClient] that keeps the parameters of every query.
 */
internal class BillingLibrary(private val billing: BillingClient) : PlayLibrary {

    constructor(app: Application, updates: PurchasesUpdatedListener) : this(
        BillingClient.newBuilder(app)
            .setListener(updates)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().enablePrepaidPlans().build())
            .build(),
    )

    override fun startConnection(setup: (BillingResult) -> Unit, disconnected: () -> Unit) {
        billing.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) = setup(result)
            override fun onBillingServiceDisconnected() = disconnected()
        })
    }

    override fun endConnection() = billing.endConnection()

    override fun queryProductDetails(productId: String, done: (BillingResult, List<ProductDetails>) -> Unit) {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(productId)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        billing.queryProductDetailsAsync(params) { result, answer -> done(result, answer.productDetailsList) }
    }

    override fun queryPurchases(done: (BillingResult, List<Purchase>) -> Unit) {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        billing.queryPurchasesAsync(params) { result, purchases -> done(result, purchases) }
    }

    override fun launch(activity: Activity, details: ProductDetails, offerToken: String): BillingResult {
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).setOfferToken(offerToken).build()
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item)).build()
        return billing.launchBillingFlow(activity, params)
    }

    override fun acknowledge(token: String, done: (BillingResult) -> Unit) {
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()
        billing.acknowledgePurchase(params) { result -> done(result) }
    }
}

/** The library types turned into the plain ones [PlayBillingCore] works with. Pure, so tests can feed it real library objects. */
internal object PlayTranslate {
    fun purchase(p: Purchase) = PlayPurchase(
        token = p.purchaseToken,
        products = p.products,
        state = when (p.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> PlayPurchaseState.PURCHASED
            Purchase.PurchaseState.PENDING -> PlayPurchaseState.PENDING
            else -> PlayPurchaseState.UNSPECIFIED
        },
        acknowledged = p.isAcknowledged,
        suspended = p.isSuspended,
    )

    fun offers(d: ProductDetails): List<PlayOffer>? = d.subscriptionOfferDetails?.map { o ->
        PlayOffer(o.basePlanId, o.offerId, o.offerToken, o.pricingPhases.pricingPhaseList.map { p ->
            PlayPhase(p.formattedPrice, p.priceAmountMicros, p.billingPeriod)
        })
    }

    fun code(responseCode: Int): PlayCode = when (responseCode) {
        BillingResponseCode.OK -> PlayCode.OK
        BillingResponseCode.USER_CANCELED -> PlayCode.USER_CANCELED
        BillingResponseCode.ITEM_ALREADY_OWNED -> PlayCode.ITEM_ALREADY_OWNED
        BillingResponseCode.ITEM_UNAVAILABLE -> PlayCode.ITEM_UNAVAILABLE
        BillingResponseCode.NETWORK_ERROR -> PlayCode.NETWORK_ERROR
        BillingResponseCode.SERVICE_UNAVAILABLE -> PlayCode.SERVICE_UNAVAILABLE
        BillingResponseCode.BILLING_UNAVAILABLE -> PlayCode.BILLING_UNAVAILABLE
        BillingResponseCode.SERVICE_DISCONNECTED -> PlayCode.SERVICE_DISCONNECTED
        BillingResponseCode.FEATURE_NOT_SUPPORTED -> PlayCode.FEATURE_NOT_SUPPORTED
        BillingResponseCode.DEVELOPER_ERROR -> PlayCode.DEVELOPER_ERROR
        BillingResponseCode.ERROR -> PlayCode.ERROR
        else -> PlayCode.OTHER
    }
}
