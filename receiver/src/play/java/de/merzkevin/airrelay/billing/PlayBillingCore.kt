/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.billing

import de.merzkevin.airrelay.core.PurchaseResult
import de.merzkevin.airrelay.core.ReceiptInfo
import de.merzkevin.airrelay.core.Skus

/**
 * Play Console setup: one subscription product with the id of the Amazon parent SKU and two
 * base plans. A renamed id or base plan means nobody's subscription is recognised any more.
 */
object PlayProducts {
    const val PRODUCT_ID = Skus.PARENT
    const val BASE_PLAN_YEARLY = "yearly"
    const val BASE_PLAN_MONTHLY = "monthly"

    val BASE_PLAN_BY_TERM = mapOf(Skus.YEARLY to BASE_PLAN_YEARLY, Skus.MONTHLY to BASE_PLAN_MONTHLY)
}

enum class PlayCode {
    OK, USER_CANCELED, ITEM_ALREADY_OWNED, ITEM_UNAVAILABLE, NETWORK_ERROR, SERVICE_UNAVAILABLE,
    BILLING_UNAVAILABLE, SERVICE_DISCONNECTED, FEATURE_NOT_SUPPORTED, DEVELOPER_ERROR, ERROR, OTHER,
}

enum class PlayPurchaseState { PURCHASED, PENDING, UNSPECIFIED }

data class PlayPurchase(
    val token: String,
    val products: List<String>,
    val state: PlayPurchaseState,
    val acknowledged: Boolean,
    val suspended: Boolean = false,
)

data class PlayPhase(val formattedPrice: String, val priceMicros: Long, val billingPeriod: String)

data class PlayOffer(val basePlanId: String, val offerId: String?, val offerToken: String, val phases: List<PlayPhase>)

/** The calls into the Play Billing Library; [PlayStoreClient] is the only real implementation.
 *  Every answer arrives on the main thread. */
interface PlayPort {
    fun connect(done: (PlayCode) -> Unit)
    /** Offers this customer can get now; null if Play does not know the product. */
    fun queryProduct(productId: String, done: (PlayCode, List<PlayOffer>?) -> Unit)
    fun queryPurchases(done: (PlayCode, List<PlayPurchase>) -> Unit)
    fun launch(offerToken: String): PlayCode
    fun acknowledge(token: String, done: (PlayCode) -> Unit)
    /** The connect attempt timed out: drop it, the next [connect] starts from scratch. */
    fun abandonConnect()
}

/** Runs [task] once after [delayMs] on the main thread; the returned function cancels it. */
fun interface PlayTimer {
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

/**
 * Play answers mapped onto the receipts and purchase results of the Amazon flavour, so
 * [Subscriptions] decides the same way for both. Pure Kotlin, main thread only.
 * A pending or suspended purchase is no receipt and never unlocks. Every purchased one is
 * acknowledged when seen (Google refunds it after three days otherwise), again at each
 * start until it holds.
 */
class PlayBillingCore(
    private val port: PlayPort,
    private val listener: StoreClient.Listener,
    private val timer: PlayTimer,
    private val connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
) {

    private var connected = false
    private var connecting = false
    private var attempt = 0
    private val waiting = ArrayList<Pair<() -> Unit, () -> Unit>>()

    private val baseTokens = HashMap<String, String>()
    private val trialTokens = HashMap<String, String>()
    private val acknowledged = HashSet<String>()
    private val acknowledging = HashSet<String>()

    fun onDisconnected() {
        connected = false
    }

    fun requestUserData() = whenConnected({ listener.onUserData(false) }) { listener.onUserData(true) }

    fun requestProducts(skus: Set<String>) = whenConnected({ productsFailed() }) {
        port.queryProduct(PlayProducts.PRODUCT_ID) { code, offers -> onProduct(code, offers, skus) }
    }

    fun requestReceipts() = whenConnected({ listener.onReceipts(false, emptyList(), false) }) {
        port.queryPurchases { code, purchases ->
            if (code != PlayCode.OK) {
                noteFailure(code)
                listener.onReceipts(false, emptyList(), false)
            } else {
                purchases.forEach(::acknowledgeIfNeeded)
                listener.onReceipts(true, purchases.mapNotNull(::receipt), false)
            }
        }
    }

    fun purchase(termSku: String) = whenConnected({ listener.onPurchase(PurchaseResult.UNKNOWN, null) }) {
        if (offerToken(termSku) != null) {
            launch(termSku)
        } else {
            port.queryProduct(PlayProducts.PRODUCT_ID) { code, offers -> onProductForPurchase(code, offers, termSku) }
        }
    }

    fun notifyFulfillment(token: String) {
        if (token in acknowledged || token in acknowledging) {
            return
        }
        acknowledging += token
        whenConnected({ acknowledging -= token }) {
            port.acknowledge(token) { code ->
                acknowledging -= token
                if (code == PlayCode.OK) {
                    acknowledged += token
                } else {
                    noteFailure(code)
                }
            }
        }
    }

    /** Play's PurchasesUpdatedListener: end of a purchase dialog, or a pending purchase that completed later. */
    fun onPurchasesUpdated(code: PlayCode, purchases: List<PlayPurchase>) {
        if (code != PlayCode.OK) {
            noteFailure(code)
            listener.onPurchase(purchaseResult(code), null)
            return
        }
        purchases.forEach(::acknowledgeIfNeeded)
        val done = purchases.firstNotNullOfOrNull(::receipt)
        when {
            done != null -> listener.onPurchase(PurchaseResult.SUCCESSFUL, done)
            purchases.any { it.state == PlayPurchaseState.PENDING } -> listener.onPurchase(PurchaseResult.PENDING, null)
            else -> listener.onPurchase(PurchaseResult.SUCCESSFUL, null)
        }
    }

    private fun launch(termSku: String) {
        val code = port.launch(offerToken(termSku)!!)
        if (code != PlayCode.OK) {
            noteFailure(code)
            listener.onPurchase(purchaseResult(code), null)
        }
    }

    private fun onProductForPurchase(code: PlayCode, offers: List<PlayOffer>?, termSku: String) {
        if (code == PlayCode.OK) {
            remember(offers.orEmpty())
        }
        when {
            code != PlayCode.OK && code != PlayCode.ITEM_UNAVAILABLE -> {
                noteFailure(code)
                listener.onPurchase(purchaseResult(code), null)
            }
            offerToken(termSku) == null -> listener.onPurchase(PurchaseResult.INVALID_SKU, null)
            else -> launch(termSku)
        }
    }

    private fun offerToken(termSku: String): String? = trialTokens[termSku] ?: baseTokens[termSku]

    private fun onProduct(code: PlayCode, offers: List<PlayOffer>?, skus: Set<String>) {
        if (code != PlayCode.OK && code != PlayCode.ITEM_UNAVAILABLE) {
            noteFailure(code)
            productsFailed()
            return
        }
        val prices = remember(offers.orEmpty())
        val trials = HashMap<String, String>()
        for ((term, bp) in PlayProducts.BASE_PLAN_BY_TERM) {
            val trial = trialOffer(offers.orEmpty(), bp)
            if (trial != null) {
                trials[term] = trial.phases.first().billingPeriod
            }
        }
        val unavailable = skus.filter { it in Skus.TERMS && it !in prices }.toSet()
        listener.onProducts(true, prices, trials, unavailable)
    }

    private fun remember(offers: List<PlayOffer>): Map<String, String> {
        baseTokens.clear()
        trialTokens.clear()
        val prices = HashMap<String, String>()
        for ((term, bp) in PlayProducts.BASE_PLAN_BY_TERM) {
            val base = offers.firstOrNull { it.basePlanId == bp && it.offerId == null && it.phases.isNotEmpty() } ?: continue
            baseTokens[term] = base.offerToken
            prices[term] = base.phases.last().formattedPrice
            val trial = trialOffer(offers, bp)
            if (trial != null) {
                trialTokens[term] = trial.offerToken
            }
        }
        return prices
    }

    /** Play lists only the offers this customer is eligible for, like Amazon's trial period. */
    private fun trialOffer(offers: List<PlayOffer>, basePlanId: String): PlayOffer? = offers.firstOrNull {
        it.basePlanId == basePlanId && it.offerId != null && it.phases.size > 1 && it.phases.first().priceMicros == 0L
    }

    private fun productsFailed() = listener.onProducts(false, emptyMap(), emptyMap(), emptySet())

    private fun acknowledgeIfNeeded(p: PlayPurchase) {
        if (p.state != PlayPurchaseState.PURCHASED) {
            return
        }
        if (p.acknowledged) {
            acknowledged += p.token
            return
        }
        notifyFulfillment(p.token)
    }

    private fun receipt(p: PlayPurchase): ReceiptInfo? {
        if (p.state != PlayPurchaseState.PURCHASED || p.suspended) {
            return null
        }
        val sku = p.products.firstOrNull { it in Skus.ALL } ?: return null
        return ReceiptInfo(receiptId = p.token, sku = sku, isSubscription = true, canceled = false, cancelDateMs = null)
    }

    private fun noteFailure(code: PlayCode) {
        if (code == PlayCode.SERVICE_DISCONNECTED) {
            connected = false
        }
    }

    private fun whenConnected(onFail: () -> Unit, block: () -> Unit) {
        if (connected) {
            block()
            return
        }
        waiting += onFail to block
        if (connecting) {
            return
        }
        connecting = true
        val id = ++attempt
        val cancelTimeout = timer.schedule(connectTimeoutMs) {
            if (id == attempt && connecting) {
                port.abandonConnect()
                finishConnect(PlayCode.SERVICE_UNAVAILABLE)
            }
        }
        port.connect { code ->
            if (id == attempt && connecting) {
                cancelTimeout()
                finishConnect(code)
            }
        }
    }

    private fun finishConnect(code: PlayCode) {
        connecting = false
        connected = code == PlayCode.OK
        val run = ArrayList(waiting)
        waiting.clear()
        for ((fail, ok) in run) {
            if (connected) {
                ok()
            } else {
                fail()
            }
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L

        fun purchaseResult(code: PlayCode): PurchaseResult = when (code) {
            PlayCode.OK -> PurchaseResult.SUCCESSFUL
            PlayCode.USER_CANCELED, PlayCode.DEVELOPER_ERROR, PlayCode.ERROR, PlayCode.OTHER -> PurchaseResult.FAILED
            PlayCode.ITEM_ALREADY_OWNED -> PurchaseResult.ALREADY_PURCHASED
            PlayCode.ITEM_UNAVAILABLE -> PurchaseResult.INVALID_SKU
            PlayCode.FEATURE_NOT_SUPPORTED -> PurchaseResult.NOT_SUPPORTED
            PlayCode.NETWORK_ERROR, PlayCode.SERVICE_UNAVAILABLE, PlayCode.BILLING_UNAVAILABLE,
            PlayCode.SERVICE_DISCONNECTED -> PurchaseResult.UNKNOWN
        }
    }
}
