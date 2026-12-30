export type PlanStatus =
  | 'trial'
  | 'active'
  | 'grace'
  | 'expired'
  | 'revoked'
  | 'refunded';

export const PACKAGE_NAME = 'com.modeguard.aod';
export const SUPPORTED_PRODUCT_IDS = new Set<string>(['modeguard_yearly_20inr']);
export const TRIAL_DURATION_MS = 3 * 24 * 60 * 60 * 1000;

export interface EntitlementSnapshot {
  uid: string;
  planStatus: PlanStatus;
  trialClaimedAtMs: number | null;
  trialEndsAtMs: number | null;
  planExpiryAtMs: number | null;
  productId: string | null;
  lastOrderId: string | null;
  serverIssuedAtMs: number;
  hasAccess: boolean;
  /** Optional HMAC-SHA256 hex digest when ENTITLEMENT_HMAC_SECRET is configured. */
  signature?: string;
}

export interface VerifyPlayRequest {
  purchaseToken: string;
  productId: string;
  installationId?: string;
}

export interface SubscriptionV2Info {
  packageName: string;
  subscriptionState: string;
  acknowledgementState: string;
  productId: string;
  expiryTimeMs: number | null;
  orderId: string | null;
  regionCode: string | null;
  rawLineItemCount: number;
}

export interface RtdnDeveloperNotification {
  version?: string;
  packageName?: string;
  eventTimeMillis?: string;
  subscriptionNotification?: {
    version?: string;
    notificationType?: number;
    purchaseToken?: string;
    subscriptionId?: string;
  };
  voidedPurchaseNotification?: {
    purchaseToken?: string;
    orderId?: string;
    productType?: number;
    refundType?: number;
  };
  testNotification?: {
    version?: string;
  };
}

/**
 * Official Google Play RTDN SubscriptionNotification types.
 * https://developer.android.com/google/play/billing/rtdn-reference#sub
 */
export const RTDN_SUB_TYPE: Record<number, string> = {
  1: 'SUBSCRIPTION_RECOVERED',
  2: 'SUBSCRIPTION_RENEWED',
  3: 'SUBSCRIPTION_CANCELED',
  4: 'SUBSCRIPTION_PURCHASED',
  5: 'SUBSCRIPTION_ON_HOLD',
  6: 'SUBSCRIPTION_IN_GRACE_PERIOD',
  7: 'SUBSCRIPTION_RESTARTED',
  8: 'SUBSCRIPTION_PRICE_CHANGE_CONFIRMED',
  9: 'SUBSCRIPTION_DEFERRED',
  10: 'SUBSCRIPTION_PAUSED',
  11: 'SUBSCRIPTION_PAUSE_SCHEDULE_CHANGED',
  12: 'SUBSCRIPTION_REVOKED',
  13: 'SUBSCRIPTION_EXPIRED',
};
