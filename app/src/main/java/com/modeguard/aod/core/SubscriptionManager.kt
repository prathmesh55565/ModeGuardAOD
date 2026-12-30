package com.modeguard.aod.core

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
import com.modeguard.aod.data.AppPrefs

class SubscriptionManager(
    private val context: Context,
    private val onStatusChanged: () -> Unit
) : PurchasesUpdatedListener {

    private var billingClient: BillingClient? = null
    private var yearlyProductDetails: ProductDetails? = null

    init {
        AppPrefs.ensureTrialInitialized(context)
    }

    fun isSubscribed(): Boolean = AppPrefs.isSubscribed(context)
    fun isTrialActive(): Boolean = AppPrefs.isTrialActive(context)
    fun remainingTrialDays(): Int = AppPrefs.remainingTrialDays(context)
    fun hasAccess(): Boolean = AppPrefs.hasAccess(context)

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

            override fun onBillingServiceDisconnected() = Unit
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
                AppPrefs.setSubscribed(context, active)
                purchases.filter {
                    it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged
                }.forEach { acknowledgePurchase(it) }
                onStatusChanged()
            }
        }
    }

    private fun queryYearlyProduct() {
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ID_YEARLY)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            )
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

        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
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
                    AppPrefs.setSubscribed(context, true)
                    if (!purchase.isAcknowledged) acknowledgePurchase(purchase)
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
