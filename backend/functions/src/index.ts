import * as admin from 'firebase-admin';
import { onCall, HttpsError } from 'firebase-functions/v2/https';
import { onMessagePublished } from 'firebase-functions/v2/pubsub';
import * as logger from 'firebase-functions/logger';
import {
  acknowledgeSubscriptionIfNeeded,
  decodeRtdnPayload,
  fetchSubscriptionV2,
  mapPlayStateToPlanStatus,
  resolveRtdnTypeName,
  validateSubscriptionMeta,
} from './playBilling';
import {
  buildEntitlementSnapshot,
  hashPurchaseToken,
  shouldGrantTrial,
  toMillisOrNull,
} from './entitlement';
import {
  PACKAGE_NAME,
  PlanStatus,
  SUPPORTED_PRODUCT_IDS,
  TRIAL_DURATION_MS,
  VerifyPlayRequest,
} from './types';

admin.initializeApp();
const db = admin.firestore();

const REGION = process.env.FUNCTIONS_REGION || 'asia-south1';
const RTDN_TOPIC = process.env.PLAY_RTDN_TOPIC || 'play-billing-rtdn';

function requireAuthUid(auth?: { uid: string }): string {
  if (!auth || !auth.uid) {
    throw new HttpsError('unauthenticated', 'Authentication is required.');
  }
  return auth.uid;
}

/**
 * Idempotent 3-day server-side free trial claim.
 * Rejects any client-supplied timestamps; uses server clock strictly.
 */
export const claimTrial = onCall({ region: REGION }, async (request) => {
  const uid = requireAuthUid(request.auth);
  const nowMs = Date.now();
  const userRef = db.collection('users').doc(uid);

  const snapshot = await db.runTransaction(async (tx) => {
    const doc = await tx.get(userRef);
    const data = doc.exists ? doc.data() ?? {} : {};
    const existingClaimMs = toMillisOrNull(data.trialClaimedAt);

    if (!shouldGrantTrial(existingClaimMs)) {
      const existingPlan = (data.planStatus as PlanStatus) ?? 'expired';
      const existingTrialEndsMs = toMillisOrNull(data.trialEndsAt);
      const existingPlanExpiryMs = toMillisOrNull(data.planExpiryAt);
      const effectiveStatus: PlanStatus =
        (existingPlan === 'trial' && existingTrialEndsMs !== null && existingTrialEndsMs <= nowMs) ||
        ((existingPlan === 'active' || existingPlan === 'grace') &&
          existingPlanExpiryMs !== null &&
          existingPlanExpiryMs <= nowMs)
          ? 'expired'
          : existingPlan;

      if (effectiveStatus !== existingPlan) {
        tx.set(
          userRef,
          { planStatus: effectiveStatus, updatedAt: admin.firestore.FieldValue.serverTimestamp() },
          { merge: true }
        );
      }

      return buildEntitlementSnapshot({
        uid,
        planStatus: effectiveStatus,
        trialClaimedAtMs: existingClaimMs,
        trialEndsAtMs: existingTrialEndsMs,
        planExpiryAtMs: toMillisOrNull(data.planExpiryAt),
        productId: (data.productId as string) ?? null,
        lastOrderId: (data.lastOrderId as string) ?? null,
        nowMs,
        hmacSecret: process.env.ENTITLEMENT_HMAC_SECRET,
      });
    }

    const trialEndsMs = nowMs + TRIAL_DURATION_MS;
    const trialEndsTs = admin.firestore.Timestamp.fromMillis(trialEndsMs);

    tx.set(
      userRef,
      {
        trialClaimedAt: admin.firestore.FieldValue.serverTimestamp(),
        trialEndsAt: trialEndsTs,
        planStatus: 'trial' as PlanStatus,
        planExpiryAt: null,
        productId: null,
        lastOrderId: null,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    const auditRef = userRef.collection('billingAudit').doc();
    tx.set(auditRef, {
      source: 'claimTrial',
      eventType: 'TRIAL_CLAIMED',
      planStatus: 'trial',
      trialEndsAt: trialEndsTs,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
    });

    return buildEntitlementSnapshot({
      uid,
      planStatus: 'trial',
      trialClaimedAtMs: nowMs,
      trialEndsAtMs: trialEndsMs,
      planExpiryAtMs: null,
      productId: null,
      lastOrderId: null,
      nowMs,
      hmacSecret: process.env.ENTITLEMENT_HMAC_SECRET,
    });
  });

  return snapshot;
});

/**
 * Authoritative Google Play subscriptionsv2 verification endpoint.
 * Validates packageName, productId, subscriptionState, expiryTime, orderId, and regionCode.
 * Acknowledges purchase if unacknowledged and writes entitlement + reverse token index.
 */
export const verifyPlaySubscription = onCall({ region: REGION }, async (request) => {
  const uid = requireAuthUid(request.auth);
  const body = (request.data ?? {}) as Partial<VerifyPlayRequest>;

  const purchaseToken = typeof body.purchaseToken === 'string' ? body.purchaseToken.trim() : '';
  const productId = typeof body.productId === 'string' ? body.productId.trim() : '';
  const installationId =
    typeof body.installationId === 'string' ? body.installationId.trim() : null;

  if (!purchaseToken || purchaseToken.length < 16) {
    throw new HttpsError('invalid-argument', 'Valid purchaseToken is required.');
  }
  if (!SUPPORTED_PRODUCT_IDS.has(productId)) {
    throw new HttpsError('invalid-argument', `Unsupported productId: ${productId}`);
  }

  let info;
  try {
    info = await fetchSubscriptionV2(purchaseToken, PACKAGE_NAME);
    validateSubscriptionMeta(info, productId);
  } catch (err) {
    logger.error('Play subscription verification failed', { uid, productId, err });
    throw new HttpsError('permission-denied', 'Subscription verification failed with Google Play.');
  }

  const nowMs = Date.now();
  const planStatus = mapPlayStateToPlanStatus(info.subscriptionState, info.expiryTimeMs, nowMs);

  let acknowledgedNow = false;
  if (planStatus === 'active' || planStatus === 'grace') {
    try {
      acknowledgedNow = await acknowledgeSubscriptionIfNeeded(
        info.productId,
        purchaseToken,
        info.acknowledgementState,
        PACKAGE_NAME
      );
    } catch (err) {
      logger.warn('Subscription acknowledge attempt failed (will retry)', { uid, err });
    }
  }

  const tokenHash = hashPurchaseToken(purchaseToken);
  const userRef = db.collection('users').doc(uid);
  const indexRef = db.collection('purchaseTokenIndex').doc(tokenHash);

  const snapshot = await db.runTransaction(async (tx) => {
    const existingIndex = await tx.get(indexRef);
    if (existingIndex.exists) {
      const boundUid = existingIndex.data()?.uid as string | undefined;
      if (boundUid && boundUid !== uid) {
        throw new HttpsError(
          'already-exists',
          'This subscription token is already linked to another account.'
        );
      }
    }

    const userDoc = await tx.get(userRef);
    const existingData = userDoc.exists ? userDoc.data() ?? {} : {};
    const expiryTs =
      info.expiryTimeMs !== null ? admin.firestore.Timestamp.fromMillis(info.expiryTimeMs) : null;

    tx.set(
      indexRef,
      {
        uid,
        productId: info.productId,
        orderId: info.orderId,
        regionCode: info.regionCode,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    tx.set(
      userRef,
      {
        planStatus,
        planExpiryAt: expiryTs,
        productId: info.productId,
        lastOrderId: info.orderId,
        regionCode: info.regionCode,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    tx.set(userRef.collection('billingAudit').doc(), {
      source: 'verifyPlaySubscription',
      eventType: info.subscriptionState,
      planStatus,
      productId: info.productId,
      orderId: info.orderId,
      regionCode: info.regionCode,
      installationId,
      acknowledgedNow,
      tokenHash,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
    });

    return buildEntitlementSnapshot({
      uid,
      planStatus,
      trialClaimedAtMs: toMillisOrNull(existingData.trialClaimedAt),
      trialEndsAtMs: toMillisOrNull(existingData.trialEndsAt),
      planExpiryAtMs: info.expiryTimeMs,
      productId: info.productId,
      lastOrderId: info.orderId,
      nowMs,
      hmacSecret: process.env.ENTITLEMENT_HMAC_SECRET,
    });
  });

  return snapshot;
});

/**
 * Pub/Sub webhook for Google Play Real-Time Developer Notifications (RTDN).
 * Deduplicates by Pub/Sub messageId, fetches authoritative subscriptionsv2 state,
 * and updates user entitlement + append-only billingAudit.
 */
export const handlePlayRtdn = onMessagePublished(
  { topic: RTDN_TOPIC, region: REGION },
  async (event) => {
    const messageId = event.id;
    const rawData = event.data?.message?.data;
    if (!rawData) {
      logger.warn('RTDN message missing base64 data', { messageId });
      return;
    }

    const dedupRef = db.collection('rtdnEvents').doc(messageId);
    const alreadyProcessed = await db.runTransaction(async (tx) => {
      const snap = await tx.get(dedupRef);
      if (snap.exists) return true;
      tx.set(dedupRef, { receivedAt: admin.firestore.FieldValue.serverTimestamp() });
      return false;
    });

    if (alreadyProcessed) {
      logger.info('Duplicate RTDN ignored', { messageId });
      return;
    }

    let payload;
    try {
      payload = decodeRtdnPayload(rawData);
    } catch (err) {
      logger.error('Failed to decode RTDN payload', { messageId, err });
      return;
    }

    if (payload.testNotification) {
      logger.info('Received Google Play RTDN test notification', { messageId });
      return;
    }

    if (payload.packageName && payload.packageName !== PACKAGE_NAME) {
      logger.warn('RTDN ignored for unexpected package', {
        messageId,
        packageName: payload.packageName,
      });
      return;
    }

    const subNotif = payload.subscriptionNotification;
    const voidedNotif = payload.voidedPurchaseNotification;
    const purchaseToken = subNotif?.purchaseToken ?? voidedNotif?.purchaseToken;
    if (!purchaseToken) {
      logger.info('RTDN contains no purchaseToken', { messageId });
      return;
    }

    const tokenHash = hashPurchaseToken(purchaseToken);
    const indexSnap = await db.collection('purchaseTokenIndex').doc(tokenHash).get();
    if (!indexSnap.exists) {
      logger.warn('RTDN purchaseToken not indexed yet', { messageId, tokenHash });
      return;
    }

    const uid = indexSnap.data()?.uid as string;
    const isVoided = Boolean(voidedNotif);
    const eventTypeName = isVoided
      ? 'VOIDED_PURCHASE'
      : resolveRtdnTypeName(subNotif?.notificationType);

    let info;
    try {
      info = await fetchSubscriptionV2(purchaseToken, PACKAGE_NAME);
      validateSubscriptionMeta(info);
    } catch (err) {
      logger.error('Failed fetching subscriptionsv2 for RTDN', { messageId, uid, err });
      // Release dedup marker so Pub/Sub retry can reprocess transient API errors.
      await dedupRef.delete().catch(() => undefined);
      throw err;
    }

    const nowMs = Date.now();
    const planStatus = mapPlayStateToPlanStatus(
      info.subscriptionState,
      info.expiryTimeMs,
      nowMs,
      isVoided,
      eventTypeName
    );
    const expiryTs =
      info.expiryTimeMs !== null ? admin.firestore.Timestamp.fromMillis(info.expiryTimeMs) : null;

    const userRef = db.collection('users').doc(uid);
    const batch = db.batch();
    batch.set(
      userRef,
      {
        planStatus,
        planExpiryAt: expiryTs,
        productId: info.productId,
        lastOrderId: voidedNotif?.orderId ?? info.orderId,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
    batch.set(userRef.collection('billingAudit').doc(messageId), {
      source: 'rtdn',
      messageId,
      eventType: eventTypeName,
      subscriptionState: info.subscriptionState,
      planStatus,
      productId: info.productId,
      orderId: voidedNotif?.orderId ?? info.orderId,
      tokenHash,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
    });
    batch.set(
      dedupRef,
      {
        uid,
        eventType: eventTypeName,
        planStatus,
        processedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
    await batch.commit();
  }
);

/**
 * Play Store data-deletion compliance endpoint.
 * Purges user Firestore subcollections, token index mappings, root doc, and Firebase Auth user.
 */
export const deleteUserData = onCall({ region: REGION }, async (request) => {
  const uid = requireAuthUid(request.auth);
  const userRef = db.collection('users').doc(uid);

  const tokenLinks = await db.collection('purchaseTokenIndex').where('uid', '==', uid).get();
  if (!tokenLinks.empty) {
    const batch = db.batch();
    tokenLinks.docs.forEach((doc) => batch.delete(doc.ref));
    await batch.commit();
  }

  await db.recursiveDelete(userRef);

  try {
    await admin.auth().deleteUser(uid);
  } catch (err) {
    logger.warn('Auth user deletion skipped/failed', { uid, err });
  }

  return { deleted: true, uid };
});
