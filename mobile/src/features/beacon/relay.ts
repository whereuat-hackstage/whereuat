import AsyncStorage from '@react-native-async-storage/async-storage';
import { PermissionsAndroid, Platform } from 'react-native';

import { apiRequest } from '@/api/client';
import { useAuthStore } from '@/features/auth/store';
import { useMyPosition } from '@/features/location/sender';
import { realtime } from '@/realtime/stomp-client';

import { beaconRadio, type BeaconHeard } from '../../../modules/whereuat-beacon';

/**
 * Offline relay (design §8.8, backend RelayService). Every phone advertises its beacon id over
 * Bluetooth. Phones that are online report the ids they hear, with their own position, to
 * `/app/sightings`; the server uses that position for users whose phones have gone offline.
 */
const DESTINATION = '/app/sightings';
const STORAGE_KEY = 'whereuat.beacon';
/** How often heard beacons are sent. */
const REPORT_INTERVAL_MS = 10_000;
/** Only beacons heard this recently are reported. */
const HEARD_WITHIN_MS = 15_000;
/** The server only replaces a relayed position every 15 s, so don't report one id more often. */
const REPORT_EACH_EVERY_MS = 20_000;
/** Don't vouch for someone's position with an old fix of our own. */
const MAX_FIX_AGE_MS = 60_000;
/** Server limit per message (SightingMessage.MAX_BEACONS). */
const MAX_BEACONS = 32;
const RETRY_ID_MS = 60_000;

type StoredBeacon = { userId: string | null; beaconId: string };

const heard = new Map<string, { rssi: number; at: number }>();
const reported = new Map<string, number>();
let running = false;
let currentId: string | null = null;
let reportTimer: ReturnType<typeof setInterval> | null = null;
let retryTimer: ReturnType<typeof setTimeout> | null = null;
let subscription: { remove(): void } | null = null;

async function readStored(): Promise<StoredBeacon | null> {
  try {
    const raw = await AsyncStorage.getItem(STORAGE_KEY);
    return raw ? (JSON.parse(raw) as StoredBeacon) : null;
  } catch {
    return null;
  }
}

/**
 * Our beacon id: from the server when online, else the copy kept from last time, so a phone
 * that starts without internet still advertises. Null if neither is available yet.
 */
async function loadBeaconId(): Promise<string | null> {
  const userId = useAuthStore.getState().user?.id ?? null;
  try {
    const { beaconId } = await apiRequest<{ beaconId: string }>('/me/beacon');
    const fresh: StoredBeacon = { userId, beaconId };
    await AsyncStorage.setItem(STORAGE_KEY, JSON.stringify(fresh)).catch(() => undefined);
    return beaconId;
  } catch {
    const stored = await readStored();
    if (!stored) return null;
    // Kept from another account (sign-out normally clears it): never advertise that one.
    const otherAccount = userId !== null && stored.userId !== null && stored.userId !== userId;
    return otherAccount ? null : stored.beaconId;
  }
}

/** Android 12+ asks for Bluetooth at runtime; iOS asks when the radio first starts. */
async function bluetoothAllowed(): Promise<boolean> {
  if (Platform.OS !== 'android' || Platform.Version < 31) {
    return true;
  }
  const result = await PermissionsAndroid.requestMultiple([
    PermissionsAndroid.PERMISSIONS.BLUETOOTH_SCAN,
    PermissionsAndroid.PERMISSIONS.BLUETOOTH_ADVERTISE,
    PermissionsAndroid.PERMISSIONS.BLUETOOTH_CONNECT,
  ]);
  return Object.values(result).every((value) => value === PermissionsAndroid.RESULTS.GRANTED);
}

function onHeard({ id, rssi }: BeaconHeard): void {
  const previous = heard.get(id);
  const now = Date.now();
  // Within one window keep the strongest signal: the closest moment is the best position.
  if (!previous || now - previous.at > HEARD_WITHIN_MS || rssi > previous.rssi) {
    heard.set(id, { rssi, at: now });
  }
}

/** Sends the beacons heard lately; skipped while offline (they're simply heard again later). */
function reportHeard(now = Date.now()): void {
  for (const [id, entry] of heard) {
    if (now - entry.at > HEARD_WITHIN_MS) heard.delete(id);
  }
  for (const [id, at] of reported) {
    if (now - at > REPORT_EACH_EVERY_MS) reported.delete(id);
  }
  const position = useMyPosition.getState().position;
  if (!position || now - position.ts > MAX_FIX_AGE_MS || !realtime.isConnected()) {
    return;
  }
  const beacons = [...heard.entries()]
    .filter(([id]) => !reported.has(id) && id !== currentId)
    .sort((a, b) => b[1].rssi - a[1].rssi)
    .slice(0, MAX_BEACONS)
    .map(([id, entry]) => ({ id, rssi: entry.rssi }));
  if (beacons.length === 0) {
    return;
  }
  const sent = realtime.publish(DESTINATION, {
    lat: position.lat,
    lng: position.lng,
    acc: position.acc ?? undefined,
    beacons,
  });
  if (sent) {
    beacons.forEach(({ id }) => reported.set(id, now));
  }
}

async function startRadio(): Promise<void> {
  const beaconId = await loadBeaconId();
  if (!running) return;
  if (!beaconId) {
    // Never been online with this account yet: try again later.
    retryTimer = setTimeout(() => void startRadio(), RETRY_ID_MS);
    return;
  }
  currentId = beaconId;
  beaconRadio.start(beaconId);
}

/**
 * Started with location sharing while signed in. The radio keeps running when the phone loses
 * internet: that is when advertising matters most.
 */
export const beaconRelay = {
  async start(): Promise<void> {
    if (running || !beaconRadio.available) return;
    running = true;
    if (!(await bluetoothAllowed())) {
      running = false;
      return;
    }
    if (!running) return; // Stopped while the permission prompt was open.
    subscription ??= beaconRadio.onBeacon(onHeard);
    reportTimer ??= setInterval(() => reportHeard(), REPORT_INTERVAL_MS);
    await startRadio();
  },

  stop(): void {
    running = false;
    beaconRadio.stop();
    subscription?.remove();
    subscription = null;
    if (reportTimer) clearInterval(reportTimer);
    reportTimer = null;
    if (retryTimer) clearTimeout(retryTimer);
    retryTimer = null;
    heard.clear();
    reported.clear();
    currentId = null;
  },
};

// Signing out (or deleting the account) forgets the id, so the next account on this phone
// never advertises it.
useAuthStore.subscribe((state, previous) => {
  if (state.status === 'signedOut' && previous.status !== 'signedOut') {
    void AsyncStorage.removeItem(STORAGE_KEY).catch(() => undefined);
  }
});
