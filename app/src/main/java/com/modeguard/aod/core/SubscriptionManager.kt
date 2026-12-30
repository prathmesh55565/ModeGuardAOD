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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SubscriptionManager(
    private val context: Context,
    private val onStatusChanged: () -> Unit
) : PurchasesUpdatedListener {

    private var billingClient: BillingClient? = null
    private var yearlyProductDetails: ProductDetails? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        if (AppPrefs.getEntitlementSnapshot(context) == null) {
            scope.launch {
                EntitlementRepository.claimTrial(context)
                onStatusChanged()
            }
        }
    }

    fun isSubscribed(): Boolean = AppPrefs.isSubscribed(context)
    fun isTrialActive(): Boolean = AppPrefs.isTrialActive(context)
    fun remainingTrialDays(): Int = AppPrefs.remainingTrialDays(context)
    fun hasAccess(): Boolean = AppPrefs.hasAccess(context)

    fun connectBilling() {
        if (RemoteConfigManager.isBillingKillSwitchEnabled(context)) {
            ObservabilityManager.breadcrumb(context, "billing", "Kill switch enabled; skipping billing connect")
            return
        }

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
                } else {
                    ObservabilityManager.breadcrumb(
                        context, "billing", "Setup failed: ${result.responseCode} ${result.debugMessage}"
                    )
                }
            }

            override fun onBillingServiceDisconnected() {
                ObservabilityManager.breadcrumb(context, "billing", "Service disconnected")
            }
        })
    }

    private fun queryActivePurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        billingClient?.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryPurchasesAsync
            val matching = purchases.filter {
                it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    it.products.contains(PRODUCT_ID_YEARLY)
            }
            if (matching.isEmpty()) {
                AppPrefs.setSubscribed(context, false)
                onStatusChanged()
                return@queryPurchasesAsync
            }

            matching.forEach { purchase ->
                verifyWithServerOrAcknowledge(purchase)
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
        if (RemoteConfigManager.isBillingKillSwitchEnabled(context)) return false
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
            purchases.filter {
                it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    it.products.contains(PRODUCT_ID_YEARLY)
            }.forEach { purchase ->
                verifyWithServerOrAcknowledge(purchase)
            }
        } else if (result.responseCode != BillingClient.BillingResponseCode.USER_CANCELED) {
            ObservabilityManager.breadcrumb(
                context, "billing", "onPurchasesUpdated: ${result.responseCode} ${result.debugMessage}"
            )
        }
    }

    private fun verifyWithServerOrAcknowledge(purchase: Purchase) {
        scope.launch {
            val verifyResult = EntitlementRepository.verifyPlaySubscription(
                context = context,
                purchaseToken = purchase.purchaseToken,
                productId = PRODUCT_ID_YEARLY
            )
            if (verifyResult.isSuccess) {
                val snap = verifyResult.getOrNull()
                AppPrefs.setSubscribed(
                    context,
                    snap != null && EntitlementRepository.evaluateLocal(context).hasAccess
                )
            } else {
                val err = verifyResult.exceptionOrNull()
                if (isExplicitServerRejection(err)) {
                    ObservabilityManager.breadcrumb(
                        context,
                        "billing",
                        "Server rejected purchase verification; refusing local ack"
                    )
                    AppPrefs.setSubscribed(context, false)
                } else {
                    // Only fall back to local acknowledgement when server endpoint is unreachable/unconfigured.
                    ObservabilityManager.breadcrumb(context, "billing", "Server verify deferred; keeping local ack safe")
                    if (!purchase.isAcknowledged) acknowledgePurchase(purchase)
                }
            }
            onStatusChanged()
        }
    }

    private fun isExplicitServerRejection(error: Throwable?): Boolean {
        val code = (error as? com.google.firebase.functions.FirebaseFunctionsException)?.code
            ?: return false
        return code == com.google.firebase.functions.FirebaseFunctionsException.Code.ALREADY_EXISTS ||
            code == com.google.firebase.functions.FirebaseFunctionsException.Code.PERMISSION_DENIED ||
            code == com.google.firebase.functions.FirebaseFunctionsException.Code.INVALID_ARGUMENT ||
            code == com.google.firebase.functions.FirebaseFunctionsException.Code.FAILED_PRECONDITION ||
            code == com.google.firebase.functions.FirebaseFunctionsException.Code.UNAUTHENTICATED
    }

    private fun acknowledgePurchase(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient?.acknowledgePurchase(params) { }
    }

    fun destroy() {
        scope.cancel()
        billingClient?.endConnection()
        billingClient = null
    }

    companion object {
        const val PRODUCT_ID_YEARLY = "modeguard_yearly_20inr"
    }
}
