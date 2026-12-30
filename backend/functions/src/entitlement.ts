import * as crypto from 'crypto';
import { EntitlementSnapshot, PlanStatus } from './types';

export function hashPurchaseToken(purchaseToken: string): string {
  return crypto.createHash('sha256').update(purchaseToken, 'utf8').digest('hex');
}

export function computeHasAccess(
  planStatus: PlanStatus,
  trialEndsAtMs: number | null,
  planExpiryAtMs: number | null,
  nowMs: number
): boolean {
  switch (planStatus) {
    case 'active':
    case 'grace':
      return planExpiryAtMs === null || planExpiryAtMs > nowMs;
    case 'trial':
      return trialEndsAtMs !== null && trialEndsAtMs > nowMs;
    case 'expired':
    case 'revoked':
    case 'refunded':
    default:
      return false;
  }
}

export function buildEntitlementSnapshot(params: {
  uid: string;
  planStatus: PlanStatus;
  trialClaimedAtMs: number | null;
  trialEndsAtMs: number | null;
  planExpiryAtMs: number | null;
  productId: string | null;
  lastOrderId: string | null;
  nowMs: number;
  hmacSecret?: string;
}): EntitlementSnapshot {
  const hasAccess = computeHasAccess(
    params.planStatus,
    params.trialEndsAtMs,
    params.planExpiryAtMs,
    params.nowMs
  );

  const snapshot: EntitlementSnapshot = {
    uid: params.uid,
    planStatus: params.planStatus,
    trialClaimedAtMs: params.trialClaimedAtMs,
    trialEndsAtMs: params.trialEndsAtMs,
    planExpiryAtMs: params.planExpiryAtMs,
    productId: params.productId,
    lastOrderId: params.lastOrderId,
    serverIssuedAtMs: params.nowMs,
    hasAccess,
  };

  if (params.hmacSecret && params.hmacSecret.length > 0) {
    const canonical = [
      snapshot.uid,
      snapshot.planStatus,
      snapshot.trialEndsAtMs ?? 0,
      snapshot.planExpiryAtMs ?? 0,
      snapshot.productId ?? '',
      snapshot.serverIssuedAtMs,
    ].join('|');
    snapshot.signature = crypto
      .createHmac('sha256', params.hmacSecret)
      .update(canonical, 'utf8')
      .digest('hex');
  }

  return snapshot;
}

export function shouldGrantTrial(existingTrialClaimedAtMs: number | null): boolean {
  return existingTrialClaimedAtMs === null;
}

export function toMillisOrNull(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'object' && value !== null && 'toMillis' in value) {
    const fn = (value as { toMillis: () => number }).toMillis;
    if (typeof fn === 'function') return fn.call(value);
  }
  return null;
}
