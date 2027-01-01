import { createHash } from "node:crypto";
import { initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { FieldValue, getFirestore } from "firebase-admin/firestore";
import { defineBoolean, defineString } from "firebase-functions/params";
import { setGlobalOptions } from "firebase-functions/v2";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { onMessagePublished } from "firebase-functions/v2/pubsub";
import { MAX_MATCHES_PER_USER, MAX_PAGE, parseBatch, parseCursor, shouldReplace } from "./matches";
import { accessOf, emptyUser, judgeSubscription, PlaySubscription, sessionAllowed, startCameraGame as decideStart, UserState, validSessionId } from "./access";

initializeApp();
// Next to the Firestore database (eur3); the app calls the same region.
setGlobalOptions({ region: "europe-west1", maxInstances: 10 });
const db = getFirestore();

const packageName = defineString("PLAY_PACKAGE", { default: "com.opendarts" });
const productId = defineString("PLAY_PRODUCT", { default: "camera_scoring" });
// Turn on (APPCHECK_ENFORCE=true in functions/.env) once Play builds send App Check tokens; refuses calls from apps Google cannot vouch for.
const enforceAppCheck = defineBoolean("APPCHECK_ENFORCE", { default: false });

const sha256 = (text: string) => createHash("sha256").update(text).digest("hex");
// googleapis is slow to load, so it is only loaded when a purchase is checked (keeps deployment and cold starts quick).
const publisher = async () => {
  const { google } = await import("googleapis");
  return google.androidpublisher({ version: "v3", auth: new google.auth.GoogleAuth({ scopes: ["https://www.googleapis.com/auth/androidpublisher"] }) });
};

function uidOf(request: { auth?: { uid: string } | undefined; app?: unknown }): string {
  if (enforceAppCheck.value() && !request.app) throw new HttpsError("failed-precondition", "app-check");
  if (!request.auth) throw new HttpsError("unauthenticated", "Sign in first.");
  return request.auth.uid;
}

const replaced = () => new HttpsError("failed-precondition", "session-replaced");

/** Refuses the request when the account has been signed in somewhere else since this sign-in. */
function assertSession(user: UserState, request: { data?: { sessionId?: unknown } }) {
  if (!sessionAllowed(user, request.data?.sessionId)) throw replaced();
}

async function readUser(uid: string): Promise<UserState> {
  const snap = await db.doc(`users/${uid}`).get();
  return { ...emptyUser(), ...(snap.data() as Partial<UserState> | undefined) };
}

const deviceRef = (deviceId: unknown) => {
  if (typeof deviceId !== "string" || deviceId.length < 8 || deviceId.length > 200) throw new HttpsError("invalid-argument", "Missing device id.");
  return db.doc(`devices/${sha256(deviceId)}`);
};

/** Called after every sign-in: this sign-in becomes the only one allowed, and any other device is signed out on its next request. */
export const claimSession = onCall(async (request) => {
  const uid = uidOf(request);
  const sessionId = request.data?.sessionId;
  if (!validSessionId(sessionId)) throw new HttpsError("invalid-argument", "Missing session id.");
  await db.doc(`users/${uid}`).set({ sessionId, sessionAt: FieldValue.serverTimestamp(), sessionDevice: sha256(String(request.data?.deviceId ?? "")) }, { merge: true });
  return { ok: true };
});

/** Where the player stands, without spending anything. */
export const getAccess = onCall(async (request) => {
  const uid = uidOf(request);
  const [user, device] = await Promise.all([readUser(uid), deviceRef(request.data?.deviceId).get()]);
  assertSession(user, request);
  return accessOf(user, (device.data()?.freeUsed as number | undefined) ?? 0, Date.now());
});

/** Record the first camera score and its retry id in the same transaction. */
export const startCameraGame = onCall(async (request) => {
  const uid = uidOf(request);
  const trialId = request.data?.trialId;
  if (trialId !== undefined && (typeof trialId !== "string" || !/^[0-9a-f-]{36}$/.test(trialId))) {
    throw new HttpsError("invalid-argument", "Invalid trial id.");
  }
  const userRef = db.doc(`users/${uid}`);
  const devRef = deviceRef(request.data?.deviceId);
  return db.runTransaction(async (tx) => {
    const [userSnap, devSnap] = await Promise.all([tx.get(userRef), tx.get(devRef)]);
    const user = { ...emptyUser(), ...(userSnap.data() as Partial<UserState> | undefined) };
    assertSession(user, request);
    const result = decideStart(user, (devSnap.data()?.freeUsed as number | undefined) ?? 0, Date.now(), trialId);
    if (result.user.freeUsed !== user.freeUsed) {
      tx.set(userRef, { freeUsed: result.user.freeUsed, trialIds: result.user.trialIds ?? [] }, { merge: true });
      tx.set(devRef, { freeUsed: result.deviceUsed }, { merge: true });
    }
    return { allowed: result.allowed, ...result.access };
  });
});

/** Looks the subscription up at Google, stores the result for [uid] and acknowledges the purchase. */
async function refresh(uid: string, token: string): Promise<{ ok: boolean; reason?: string; until: number }> {
  const api = await publisher();
  const { data } = await api.purchases.subscriptionsv2.get({ packageName: packageName.value(), token });
  const sub = data as PlaySubscription & { lineItems?: Array<{ productId?: string | null }> };
  const verdict = judgeSubscription(sub, productId.value(), sha256(uid), Date.now());
  const userRef = db.doc(`users/${uid}`);
  if (!verdict.ok) {
    // A restore can also return an old token or a purchase from another account.
    await db.runTransaction(async (tx) => {
      const current = await tx.get(userRef);
      if (current.get("purchaseToken") === sha256(token)) tx.update(userRef, { premiumUntil: 0 });
    });
    return { ok: false, reason: verdict.reason, until: 0 };
  }
  await userRef.set({ premiumUntil: verdict.until, purchaseToken: sha256(token), updatedAt: FieldValue.serverTimestamp() }, { merge: true });
  if ((data as { acknowledgementState?: string }).acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
    await api.purchases.subscriptions.acknowledge({ packageName: packageName.value(), subscriptionId: productId.value(), token, requestBody: {} });
  }
  return { ok: true, until: verdict.until };
}

/** The app hands over a purchase token right after buying (or when restoring purchases). */
export const verifyPurchase = onCall(async (request) => {
  const uid = uidOf(request);
  const token = request.data?.purchaseToken;
  if (typeof token !== "string" || token.length < 10 || token.length > 2000) throw new HttpsError("invalid-argument", "Missing purchase token.");
  assertSession(await readUser(uid), request);
  const owner = db.doc(`purchases/${sha256(token)}`);
  const known = await owner.get();
  if (known.exists && known.data()?.uid !== uid) throw new HttpsError("permission-denied", "This purchase belongs to another account.");
  const result = await refresh(uid, token);
  if (result.ok) await owner.set({ uid });
  return result;
});

/** Real-time developer notifications from Google Play (renewals, cancellations, refunds) keep the stored end date current. */
export const playNotification = onMessagePublished("play-rtdn", async (event) => {
  const message = event.data.message.json as { subscriptionNotification?: { purchaseToken?: string } } | undefined;
  const token = message?.subscriptionNotification?.purchaseToken;
  if (!token) return;
  const owner = await db.doc(`purchases/${sha256(token)}`).get();
  const uid = owner.data()?.uid as string | undefined;
  if (uid) await refresh(uid, token);
});

const matchesOf = (uid: string) => db.collection(`users/${uid}/matches`);

/** Stores finished games from the app. A game already stored is only replaced by a newer change to it. */
export const syncMatches = onCall(async (request) => {
  const uid = uidOf(request);
  assertSession(await readUser(uid), request);
  let batch;
  try { batch = parseBatch(request.data?.matches); } catch (e) { throw new HttpsError("invalid-argument", (e as Error).message); }
  const col = matchesOf(uid);
  if ((await col.count().get()).data().count >= MAX_MATCHES_PER_USER) throw new HttpsError("resource-exhausted", "too-many-games");
  const base = Date.now() * 1000;
  const accepted = await db.runTransaction(async (tx) => {
    const refs = batch.map((m) => col.doc(String(m.id)));
    const stored = await tx.getAll(...refs);
    const kept: number[] = [];
    batch.forEach((m, i) => {
      if (shouldReplace(stored[i].data() as { updated?: number } | undefined, m)) {
        tx.set(refs[i], { payload: m.payload, updated: m.updated, deleted: m.deleted, syncedAt: base + i });
      }
      kept.push(m.id);
    });
    return kept;
  });
  return { ok: true, accepted };
});

/** Hands back every game stored after [cursor], oldest change first, a page at a time. */
export const fetchMatches = onCall(async (request) => {
  const uid = uidOf(request);
  assertSession(await readUser(uid), request);
  const snap = await matchesOf(uid).where("syncedAt", ">", parseCursor(request.data?.cursor)).orderBy("syncedAt").limit(MAX_PAGE).get();
  const matches = snap.docs.map((d) => {
    const v = d.data();
    return { id: Number(d.id), payload: v.payload as string, updated: v.updated as number, deleted: v.deleted === true, syncedAt: v.syncedAt as number };
  });
  return { matches, cursor: matches.length ? matches[matches.length - 1].syncedAt : parseCursor(request.data?.cursor), more: snap.size === MAX_PAGE };
});
// Play policy: the app must let people delete their account. The per-device free-game counter is kept on purpose,
// so deleting and re-creating an account does not hand out new free games.
export const deleteAccount = onCall(async (request) => {
  const uid = uidOf(request);
  assertSession(await readUser(uid), request);
  await db.recursiveDelete(matchesOf(uid));
  const links = await db.collection("purchases").where("uid", "==", uid).get();
  await Promise.all(links.docs.map((d) => d.ref.delete()));
  await db.collection("users").doc(uid).delete();
  await getAuth().deleteUser(uid);
  return { ok: true };
});
