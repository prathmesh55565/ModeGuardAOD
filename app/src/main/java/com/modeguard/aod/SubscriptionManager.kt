package com.modeguard.aod

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

class SubscriptionManager(
    private val context: Context,
    private val onStatusChanged: () -> Unit
) : PurchasesUpdatedListener {

    private var billingClient: BillingClient? = null
    private var yearlyProductDetails: ProductDetails? = null

    init {
        ModeGuardPrefs.ensureTrialInitialized(context)
    }

    fun isSubscribed(): Boolean = ModeGuardPrefs.isSubscribed(context)

    fun isTrialActive(): Boolean = ModeGuardPrefs.isTrialActive(context)

    fun remainingTrialDays(): Int = ModeGuardPrefs.remainingTrialDays(context)

    fun hasAccess(): Boolean = ModeGuardPrefs.hasAccess(context)

    fun getStatusLabel(): String = ModeGuardPrefs.getPlanStatusLabel(context)

    fun connectBilling() {
        val client = BillingClient.newBuilder(context)
            .setListener(this)
            .enablePendingPurchases()
            .build()
        billingClient = client

        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryActivePurchases()
                    queryYearlyProduct()
                }
            }

            override fun onBillingServiceDisconnected() {
                // Will reconnect on next launch
            }
        })
    }

    private fun queryActivePurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        billingClient?.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val active = purchases.any {
                    it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                        it.products.contains(PRODUCT_ID_YEARLY)
                }
                ModeGuardPrefs.setSubscribed(context, active)
                purchases.filter {
                    it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged
                }.forEach { acknowledgePurchase(it) }
                onStatusChanged()
            }
        }
    }

    private fun queryYearlyProduct() {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_ID_YEARLY)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient?.queryProductDetailsAsync(params) { result, detailsList ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                yearlyProductDetails = detailsList.firstOrNull()
            }
        }
    }

    fun launchSubscribeFlow(activity: Activity): Boolean {
        val client = billingClient ?: return false
        val details = yearlyProductDetails ?: return false
        val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: return false

        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()

        client.launchBillingFlow(activity, flowParams)
        return true
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            for (purchase in purchases) {
                if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    purchase.products.contains(PRODUCT_ID_YEARLY)
                ) {
                    ModeGuardPrefs.setSubscribed(context, true)
                    if (!purchase.isAcknowledged) {
                        acknowledgePurchase(purchase)
                    }
                    onStatusChanged()
                }
            }
        }
    }

    private fun acknowledgePurchase(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient?.acknowledgePurchase(params) { }
    }

    fun destroy() {
        billingClient?.endConnection()
        billingClient = null
    }

    companion object {
        const val PRODUCT_ID_YEARLY = "modeguard_yearly_20inr"
    }
}
