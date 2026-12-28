package com.hebi.quickcut.monetization

import android.app.Activity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class StoreState(
    val access: Access = Access.Checking,
    val prices: Map<Plan, Rate> = emptyMap(),
    val busy: Boolean = false,
    val notice: String? = null,
)

/** One connection per host, with no persisted local premium flag. */
internal class PlaySubscriptions(
    private val activity: Activity,
    private val verification: TestVerification,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = BillingClient.newBuilder(activity.applicationContext)
        .enableAutoServiceReconnection()
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .setListener { result, purchases -> scope.launch { updated(result, purchases) } }
        .build()

    var state by mutableStateOf(StoreState())
        private set
    private val products = mutableMapOf<String, ProductDetails>()
    private var connecting = false
    private var generation = 0L
    private var lookup: Job? = null
    private var timeout: Job? = null
    private var renewal: Job? = null
    private var checkoutTimeout: Job? = null
    private var foreground = false

    fun resumed() {
        foreground = true
        // Play can return without delivering a callback. Re-query both inventories before
        // unlocking checkout, even after a rotation or a lost Play result.
        if (state.busy) {
            checkoutTimeout?.cancel()
            state = StoreState()
        }
        refresh()
    }

    fun paused() {
        foreground = false
        renewal?.cancel()
    }

    fun close() {
        generation++
        scope.cancel()
        client.endConnection()
    }

    fun refresh() {
        if (state.busy || connecting) return
        val stamp = begin()
        if (client.isReady) {
            query(stamp)
            return
        }
        connecting = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                scope.launch {
                    if (generation != stamp) return@launch
                    connecting = false
                    if (result.responseCode == BillingResponseCode.OK) query(stamp) else unknown()
                }
            }

            override fun onBillingServiceDisconnected() {
                scope.launch {
                    if (!state.busy && !client.isReady) unknown()
                }
            }
        })
    }

    private fun begin(): Long {
        val stamp = ++generation
        lookup?.cancel()
        renewal?.cancel()
        timeout?.cancel()
        connecting = false
        products.clear()
        state = StoreState()
        timeout = scope.launch {
            delay(30_000)
            if (generation == stamp) unknown()
        }
        return stamp
    }

    private fun unknown() {
        ++generation
        connecting = false
        products.clear()
        lookup?.cancel()
        timeout?.cancel()
        renewal?.cancel()
        checkoutTimeout?.cancel()
        state = StoreState(Access.Unknown)
    }

    // Never offer a new payment from a partial inventory. Each product type has
    // its own Play query, and the callback generation belongs to this account.
    private fun query(stamp: Long, updated: List<Purchase> = emptyList()) {
        val subs = QueryPurchasesParams.newBuilder().setProductType(ProductType.SUBS)
            .includeSuspendedSubscriptions(true).build()
        val items = QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build()
        client.queryPurchasesAsync(subs) { subResult, subscriptions ->
            scope.launch {
                if (stamp != generation) return@launch
                val subsOk = subResult.responseCode == BillingResponseCode.OK
                client.queryPurchasesAsync(items) { itemResult, purchases ->
                    scope.launch inventory@{
                        if (stamp != generation) return@inventory
                        val itemsOk = itemResult.responseCode == BillingResponseCode.OK
                        val latest = buildList {
                            if (subsOk) addAll(subscriptions)
                            if (itemsOk) addAll(purchases)
                            addAll(updated)
                        }.distinctBy { it.purchaseToken }
                        evaluate(stamp, latest, !subsOk || !itemsOk)
                    }
                }
            }
        }
    }

    private fun evaluate(stamp: Long, purchases: List<Purchase>, incomplete: Boolean) {
        var uncertain = incomplete
        val tokens = purchases.mapNotNull { purchase ->
            if (PRODUCT !in purchase.products && PERMANENT !in purchase.products) return@mapNotNull null
            if (purchase.products.size != 1 || purchase.isSuspended || purchase.purchaseState !in
                setOf(Purchase.PurchaseState.PURCHASED, Purchase.PurchaseState.PENDING)) {
                uncertain = true
                return@mapNotNull null
            }
            Evidence(purchase.products.single(), purchase.purchaseToken,
                purchase.purchaseState == Purchase.PurchaseState.PENDING)
        }
        lookup = scope.launch {
            val result = resolve(tokens, System.currentTimeMillis(), uncertain, verification::check)
            if (stamp != generation) return@launch
            timeout?.cancel()
            if (result is Access.Verified && result.expiresMs <= System.currentTimeMillis()) {
                state = StoreState(Access.Unknown)
                return@launch
            }
            state = StoreState(result)
            if (result == Access.Free) {
                queryCatalog(stamp, PRODUCT, ProductType.SUBS)
                queryCatalog(stamp, PERMANENT, ProductType.INAPP)
            }
            if (result is Access.Verified || result is Access.Lifetime || result == Access.Pending) {
                renewal = scope.launch {
                    val wait = when (result) {
                        is Access.Verified -> (result.expiresMs - System.currentTimeMillis()).coerceIn(1_000L, 300_000L)
                        is Access.Lifetime -> 300_000L
                        else -> 60_000L
                    }
                    delay(wait)
                    if (foreground && stamp == generation) refresh()
                }
            }
        }
    }

    private fun queryCatalog(stamp: Long, id: String, type: String) {
        val selection = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(id).setProductType(type).build()
        val request = QueryProductDetailsParams.newBuilder().setProductList(listOf(selection)).build()
        client.queryProductDetailsAsync(request) { result, response ->
            scope.launch {
                if (stamp != generation || state.access != Access.Free) return@launch
                val details = response.productDetailsList.singleOrNull {
                    it.productId == id && it.productType == type
                }
                if (result.responseCode != BillingResponseCode.OK || details == null) return@launch
                val offers = if (id == PERMANENT) {
                    details.oneTimePurchaseOfferDetailsList.orEmpty().mapNotNull { offer ->
                        if (offer.rentalDetails != null || offer.offerId != null ||
                            offer.purchaseOptionId != Plan.LIFETIME.id) return@mapNotNull null
                        Rate(Plan.LIFETIME.id, Plan.LIFETIME.period, offer.formattedPrice,
                            offer.priceAmountMicros, offer.priceCurrencyCode, offer.offerToken.orEmpty())
                    }
                } else details.subscriptionOfferDetails.orEmpty().mapNotNull { offer ->
                    val price = offer.pricingPhases.pricingPhaseList.singleOrNull() ?: return@mapNotNull null
                    if (price.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING) {
                        return@mapNotNull null
                    }
                    Rate(offer.basePlanId, price.billingPeriod, price.formattedPrice,
                        price.priceAmountMicros, price.priceCurrencyCode, offer.offerToken, offer.offerId != null)
                }
                products[id] = details
                state = state.copy(prices = state.prices + rates(offers))
            }
        }
    }

    fun buy(plan: Plan) {
        val details = products[if (plan == Plan.LIFETIME) PERMANENT else PRODUCT] ?: return
        if (!foreground || activity.isFinishing || activity.isDestroyed ||
            !state.access.canStart(plan, state.prices, state.busy)) return
        if (!BuildConfig.PLAY_CHECKOUT_ENABLED) {
            state = state.copy(notice = "검증 화면에서는 결제가 진행되지 않습니다.")
            return
        }
        if (!client.isReady) {
            unknown()
            return
        }
        val selected = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details).setOfferToken(state.prices.getValue(plan).token).build()
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(selected))
            .setObfuscatedAccountId(verification.account).build()
        state = state.copy(busy = true, notice = null)
        checkoutTimeout?.cancel()
        checkoutTimeout = scope.launch {
            delay(90_000)
            if (state.busy) unknown()
        }
        val result = client.launchBillingFlow(activity, flow)
        if (result.responseCode != BillingResponseCode.OK) updated(result, null)
    }

    private fun updated(result: BillingResult, purchases: List<Purchase>?) {
        checkoutTimeout?.cancel()
        val openedHere = state.busy
        state = state.copy(busy = false)
        when (result.responseCode) {
            BillingResponseCode.OK -> {
                if (client.isReady) query(begin(), purchases.orEmpty()) else refresh()
            }
            BillingResponseCode.ITEM_ALREADY_OWNED -> refresh()
            BillingResponseCode.USER_CANCELED -> if (openedHere) {
                state = state.copy(notice = "결제를 취소했습니다.")
            }
            else -> unknown()
        }
    }
}
