import test from 'node:test';
import assert from 'node:assert/strict';
import {
  buildEntitlementSnapshot,
  computeHasAccess,
  hashPurchaseToken,
  shouldGrantTrial,
} from '../lib/entitlement.js';
import {
  decodeRtdnPayload,
  mapPlayStateToPlanStatus,
  resolveRtdnTypeName,
  validateSubscriptionMeta,
} from '../lib/playBilling.js';

const NOW = 1_767_000_000_000;
const DAY = 24 * 60 * 60 * 1000;

test('shouldGrantTrial is strictly idempotent', () => {
  assert.equal(shouldGrantTrial(null), true);
  assert.equal(shouldGrantTrial(NOW - DAY), false);
});

test('computeHasAccess enforces trial, active, grace, expired, revoked, refunded', () => {
  assert.equal(computeHasAccess('trial', NOW + DAY, null, NOW), true);
  assert.equal(computeHasAccess('trial', NOW - 1000, null, NOW), false);
  assert.equal(computeHasAccess('active', null, NOW + 30 * DAY, NOW), true);
  assert.equal(computeHasAccess('active', null, NOW - 1000, NOW), false);
  assert.equal(computeHasAccess('grace', null, NOW + DAY, NOW), true);
  assert.equal(computeHasAccess('expired', NOW + DAY, NOW + DAY, NOW), false);
  assert.equal(computeHasAccess('revoked', NOW + DAY, NOW + DAY, NOW), false);
  assert.equal(computeHasAccess('refunded', NOW + DAY, NOW + DAY, NOW), false);
});

test('mapPlayStateToPlanStatus maps Play states and RTDN events accurately', () => {
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_ACTIVE', NOW + DAY, NOW), 'active');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_ACTIVE', NOW - 1, NOW), 'expired');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_CANCELED', NOW + DAY, NOW), 'active');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_CANCELED', NOW - 1, NOW), 'expired');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_IN_GRACE_PERIOD', NOW + DAY, NOW), 'grace');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_ON_HOLD', NOW + DAY, NOW), 'expired');
  assert.equal(mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_ACTIVE', NOW + DAY, NOW, true), 'refunded');
  assert.equal(
    mapPlayStateToPlanStatus('SUBSCRIPTION_STATE_ACTIVE', NOW + DAY, NOW, false, 'SUBSCRIPTION_REVOKED'),
    'revoked'
  );
});

test('validateSubscriptionMeta rejects wrong package or unsupported product', () => {
  assert.doesNotThrow(() =>
    validateSubscriptionMeta(
      {
        packageName: 'com.modeguard.aod',
        subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE',
        acknowledgementState: 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',
        productId: 'modeguard_yearly_20inr',
        expiryTimeMs: NOW + DAY,
        orderId: 'GPA.1234',
        regionCode: 'IN',
        rawLineItemCount: 1,
      },
      'modeguard_yearly_20inr'
    )
  );
  assert.throws(() =>
    validateSubscriptionMeta({
      packageName: 'com.fake.app',
      subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE',
      acknowledgementState: 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',
      productId: 'modeguard_yearly_20inr',
      expiryTimeMs: NOW + DAY,
      orderId: 'GPA.1234',
      regionCode: 'IN',
      rawLineItemCount: 1,
    })
  );
  assert.throws(() =>
    validateSubscriptionMeta({
      packageName: 'com.modeguard.aod',
      subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE',
      acknowledgementState: 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',
      productId: 'other_sku',
      expiryTimeMs: NOW + DAY,
      orderId: 'GPA.1234',
      regionCode: 'IN',
      rawLineItemCount: 1,
    })
  );
});

test('decodeRtdnPayload and resolveRtdnTypeName handle Play RTDN payloads', () => {
  const b64 = Buffer.from(
    JSON.stringify({
      packageName: 'com.modeguard.aod',
      subscriptionNotification: {
        notificationType: 2,
        purchaseToken: 'tok_abc',
        subscriptionId: 'modeguard_yearly_20inr',
      },
    })
  ).toString('base64');

  const decoded = decodeRtdnPayload(b64);
  assert.equal(decoded.packageName, 'com.modeguard.aod');
  assert.equal(resolveRtdnTypeName(decoded.subscriptionNotification?.notificationType), 'SUBSCRIPTION_RENEWED');
});

test('buildEntitlementSnapshot produces deterministic HMAC signature and hashes token', () => {
  const snap = buildEntitlementSnapshot({
    uid: 'user_123',
    planStatus: 'active',
    trialClaimedAtMs: NOW - 10 * DAY,
    trialEndsAtMs: NOW - 7 * DAY,
    planExpiryAtMs: NOW + 355 * DAY,
    productId: 'modeguard_yearly_20inr',
    lastOrderId: 'GPA.9999',
    nowMs: NOW,
    hmacSecret: 'test-secret',
  });
  assert.equal(snap.hasAccess, true);
  assert.equal(typeof snap.signature, 'string');
  assert.equal(snap.signature?.length, 64);
  assert.equal(hashPurchaseToken('token').length, 64);
});
