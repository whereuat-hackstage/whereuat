import * as Battery from 'expo-battery';
import { type LocationObject } from 'expo-location';
import { create } from 'zustand';

import { realtime } from '@/realtime/stomp-client';

/** Where the backend receives our position (design §8.1, backend LocationController). */
const DESTINATION = '/app/location';

export const SEND_INTERVAL_MS = 5_000;
/** The server accepts one location per 4 s; leave some slack for timer drift. */
const MIN_GAP_MS = 4_500;
/** Don't present an old fix as the current position (the server stamps the time). */
const MAX_FIX_AGE_MS = 2 * 60_000;

let latest: LocationObject | null = null;
let lastSentAt = 0;
/** Bumped by reset(): a send that started before logout must not go out after it. */
let generation = 0;

export type MyPosition = { lat: number; lng: number; acc: number | null; ts: number };

/** Our own latest GPS fix, for the map's "you" dot (#13). Null until the first fix. */
export const useMyPosition = create<{ position: MyPosition | null }>()(() => ({ position: null }));

/** Battery 0–100, or undefined where the device can't tell (e.g. simulators report -1). */
async function batteryPercent(): Promise<number | undefined> {
  try {
    const level = await Battery.getBatteryLevelAsync();
    return level >= 0 ? Math.round(level * 100) : undefined;
  } catch {
    return undefined;
  }
}

/**
 * Sends the newest known position at most every 5 s. Fed by the GPS (`update`) and by a
 * 5 s timer (`flush`), so a phone standing still keeps reporting too.
 */
export const locationSender = {
  update(location: LocationObject): void {
    latest = location;
    useMyPosition.setState({
      position: {
        lat: location.coords.latitude,
        lng: location.coords.longitude,
        acc: location.coords.accuracy,
        ts: location.timestamp,
      },
    });
    void locationSender.flush();
  },

  async flush(): Promise<void> {
    const location = latest;
    const now = Date.now();
    if (!location || now - lastSentAt < MIN_GAP_MS || now - location.timestamp > MAX_FIX_AGE_MS) {
      return;
    }
    // Claim the slot before awaiting, so a GPS update and the timer can't both send.
    lastSentAt = now;
    const started = generation;
    const bat = await batteryPercent();
    if (started !== generation) {
      return; // Stopped (logout) while reading the battery.
    }
    const { latitude, longitude, accuracy } = location.coords;
    const sent = realtime.publish(DESTINATION, {
      lat: latitude,
      lng: longitude,
      acc: accuracy ?? undefined,
      bat,
    });
    if (!sent) {
      // Not connected: dropped, not queued. Try again with the newest fix next time.
      lastSentAt = 0;
    }
  },

  reset(): void {
    generation += 1;
    latest = null;
    lastSentAt = 0;
    useMyPosition.setState({ position: null });
  },
};
