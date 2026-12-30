import { google } from 'googleapis';
import {
  PACKAGE_NAME,
  PlanStatus,
  RTDN_SUB_TYPE,
  RtdnDeveloperNotification,
  SubscriptionV2Info,
  SUPPORTED_PRODUCT_IDS,
} from './types';

function createPlayClient() {
  const auth = new google.auth.GoogleAuth({
    scopes: ['https://www.googleapis.com/auth/androidpublisher'],
  });
  return google.androidpublisher({ version: 'v3', auth });
}

/**
 * Fetches authoritative subscription state via Google Play Developer API subscriptionsv2.get.
 */
export async function fetchSubscriptionV2(
  purchaseToken: string,
  expectedPackageName: string = PACKAGE_NAME
): Promise<SubscriptionV2Info> {
  const client = createPlayClient();
  const res = await client.purchases.subscriptionsv2.get({
    packageName: expectedPackageName,
    token: purchaseToken,
  });

  const data = res.data;
  const lineItems = data.lineItems ?? [];
  const primary = lineItems[0];
  const expiryTimeMs = primary?.expiryTime ? Date.parse(primary.expiryTime) : null;

  return {
    packageName: expectedPackageName,
    subscriptionState: data.subscriptionState ?? 'SUBSCRIPTION_STATE_UNSPECIFIED',
    acknowledgementState: data.acknowledgementState ?? 'ACKNOWLEDGEMENT_STATE_UNSPECIFIED',
    productId: primary?.productId ?? '',
    expiryTimeMs: Number.isFinite(expiryTimeMs) ? expiryTimeMs : null,
    orderId: data.latestOrderId ?? null,
    regionCode: data.regionCode ?? null,
    rawLineItemCount: lineItems.length,
  };
}

/**
 * Acknowledges a subscription purchase if Play reports it unacknowledged.
 * Unacknowledged purchases auto-refund after 3 days.
 */
export async function acknowledgeSubscriptionIfNeeded(
  productId: string,
  purchaseToken: string,
  acknowledgementState: string,
  packageName: string = PACKAGE_NAME
): Promise<boolean> {
  if (acknowledgementState === 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED') {
    return false;
  }
  const client = createPlayClient();
  await client.purchases.subscriptions.acknowledge({
    packageName,
    subscriptionId: productId,
    token: purchaseToken,
    requestBody: {},
  });
  return true;
}

/**
 * Maps Google Play subscriptionState + RTDN notification context to ModeGuard PlanStatus.
 */
export function mapPlayStateToPlanStatus(
  subscriptionState: string,
  expiryTimeMs: number | null,
  nowMs: number,
  isVoidedPurchase: boolean = false,
  notificationTypeName?: string
): PlanStatus {
  if (isVoidedPurchase) {
    return 'refunded';
  }
  if (notificationTypeName === 'SUBSCRIPTION_REVOKED') {
    return 'revoked';
  }

  switch (subscriptionState) {
    case 'SUBSCRIPTION_STATE_ACTIVE':
      if (expiryTimeMs !== null && expiryTimeMs <= nowMs) return 'expired';
      return 'active';

    case 'SUBSCRIPTION_STATE_CANCELED':
      // Canceled subscriptions remain entitled until expiryTimeMs passes.
      if (expiryTimeMs !== null && expiryTimeMs > nowMs) return 'active';
      return 'expired';

    case 'SUBSCRIPTION_STATE_IN_GRACE_PERIOD':
      return 'grace';

    case 'SUBSCRIPTION_STATE_ON_HOLD':
    case 'SUBSCRIPTION_STATE_PAUSED':
    case 'SUBSCRIPTION_STATE_EXPIRED':
      return 'expired';

    default:
      if (notificationTypeName === 'SUBSCRIPTION_EXPIRED') return 'expired';
      if (notificationTypeName === 'SUBSCRIPTION_IN_GRACE_PERIOD') return 'grace';
      if (notificationTypeName === 'SUBSCRIPTION_ON_HOLD') return 'expired';
      if (
        (notificationTypeName === 'SUBSCRIPTION_RENEWED' ||
          notificationTypeName === 'SUBSCRIPTION_PURCHASED' ||
          notificationTypeName === 'SUBSCRIPTION_RECOVERED' ||
          notificationTypeName === 'SUBSCRIPTION_RESTARTED') &&
        expiryTimeMs !== null &&
        expiryTimeMs > nowMs
      ) {
        return 'active';
      }
      return 'expired';
  }
}

export function validateSubscriptionMeta(info: SubscriptionV2Info, requestedProductId?: string): void {
  if (info.packageName !== PACKAGE_NAME) {
    throw new Error(`Invalid packageName: ${info.packageName}`);
  }
  if (!SUPPORTED_PRODUCT_IDS.has(info.productId)) {
    throw new Error(`Unsupported productId: ${info.productId}`);
  }
  if (requestedProductId && info.productId !== requestedProductId) {
    throw new Error(`Product mismatch: expected ${requestedProductId}, got ${info.productId}`);
  }
}

export function decodeRtdnPayload(base64Data: string): RtdnDeveloperNotification {
  const json = Buffer.from(base64Data, 'base64').toString('utf8');
  const parsed = JSON.parse(json) as RtdnDeveloperNotification;
  return parsed;
}

export function resolveRtdnTypeName(notificationType?: number): string {
  if (notificationType === undefined) return 'UNKNOWN';
  return RTDN_SUB_TYPE[notificationType] ?? `TYPE_${notificationType}`;
}
