import * as Location from 'expo-location';
import { useEffect } from 'react';
import { AppState } from 'react-native';

import { beaconRelay } from '@/features/beacon/relay';
import { realtime } from '@/realtime/stomp-client';

import { backgroundSupported, useLocationPermission } from './permissions';
import { locationSender, SEND_INTERVAL_MS } from './sender';
import { LOCATION_TASK } from './task';

let watch: Location.LocationSubscription | null = null;
let timer: ReturnType<typeof setInterval> | null = null;
let starting: Promise<void> | null = null;
/** Bumped on every mount of useLocationSharing; tells a late cleanup that a new session began. */
let session = 0;

async function stopBackgroundTask(): Promise<void> {
  try {
    if (await Location.hasStartedLocationUpdatesAsync(LOCATION_TASK)) {
      await Location.stopLocationUpdatesAsync(LOCATION_TASK);
    }
  } catch {
    // Not running (e.g. Expo Go): nothing to stop.
  }
}

function stopForegroundUpdates(): void {
  watch?.remove();
  watch = null;
  if (timer) clearInterval(timer);
  timer = null;
}

/** Makes the running services match the current permissions; also called after a revoke. */
async function startUpdates(): Promise<void> {
  const permission = useLocationPermission.getState();
  await permission.refresh();
  const { foreground, background } = useLocationPermission.getState();
  if (foreground !== 'granted') {
    // Never allowed, or revoked in Settings: nothing may keep running.
    stopForegroundUpdates();
    await stopBackgroundTask();
    locationSender.reset();
    beaconRelay.stop();
    return;
  }

  // Only users who share their location are findable over Bluetooth (design §8.8).
  void beaconRelay.start();
  timer ??= setInterval(() => void locationSender.flush(), SEND_INTERVAL_MS);

  if (backgroundSupported && background === 'granted') {
    // Android dev build: a foreground service keeps the GPS and the app alive in the background.
    watch?.remove();
    watch = null;
    if (!(await Location.hasStartedLocationUpdatesAsync(LOCATION_TASK))) {
      await Location.startLocationUpdatesAsync(LOCATION_TASK, {
        accuracy: Location.Accuracy.High,
        timeInterval: SEND_INTERVAL_MS,
        distanceInterval: 0,
        pausesUpdatesAutomatically: false,
        showsBackgroundLocationIndicator: true,
        foregroundService: {
          notificationTitle: 'WhereUAt is sharing your location',
          notificationBody: 'Your groups can see where you are. Log out to stop.',
          notificationColor: '#FF2D95',
        },
      });
    }
  } else {
    // Expo Go, or background not allowed (or no longer allowed): only while the app is open.
    await stopBackgroundTask();
    watch ??= await Location.watchPositionAsync(
      { accuracy: Location.Accuracy.High, timeInterval: SEND_INTERVAL_MS, distanceInterval: 0 },
      (location) => locationSender.update(location),
    );
  }
}

/** Starts and stops sending our location (issue #14). Safe to call repeatedly. */
export const locationSharing = {
  start(): Promise<void> {
    starting ??= startUpdates()
      .catch((error: unknown) => {
        if (__DEV__) console.warn('[location] could not start', error);
      })
      .finally(() => {
        starting = null;
      });
    return starting;
  },

  async stop(): Promise<void> {
    await starting;
    stopForegroundUpdates();
    await stopBackgroundTask();
    locationSender.reset();
    beaconRelay.stop();
  },
};

/**
 * While signed in: keeps the realtime connection open, our location flowing and, while location
 * is allowed, the Bluetooth beacon on (offline relay, design §8.8). Rechecks
 * when the app comes back to the foreground, e.g. after allowing location in Settings.
 * Mounted by the signed-in layout, so logging out (which unmounts it) stops everything.
 */
export function useLocationSharing(): void {
  useEffect(() => {
    session += 1;
    const mine = session;
    realtime.start();
    void locationSharing.start();
    const subscription = AppState.addEventListener('change', (state) => {
      if (state === 'active') {
        void locationSharing.start();
      }
    });
    return () => {
      subscription.remove();
      // Close this session's connection right away (stop() drops it synchronously), so the
      // next sign-in, maybe with another account, always opens its own with its own token.
      void realtime.stop();
      void locationSharing.stop().then(() => {
        if (session !== mine) {
          // Mounted again while we were stopping (fast re-login, or React's dev double
          // mount): bring location sharing back for the new session.
          void locationSharing.start();
        }
      });
    };
  }, []);
}
