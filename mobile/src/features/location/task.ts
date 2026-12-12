import * as Location from 'expo-location';
import * as TaskManager from 'expo-task-manager';

import { tokenStore } from '@/api/token-store';
import { realtime } from '@/realtime/stomp-client';

import { locationSender } from './sender';

export const LOCATION_TASK = 'whereuat-background-location';

/**
 * Receives GPS fixes while the app is in the background (Android dev build).
 *
 * Must be defined when the JS bundle loads, not inside a component: Android can start the
 * app in the background just to deliver locations, without opening any screen. That's why
 * the root layout imports this file.
 */
TaskManager.defineTask<{ locations?: Location.LocationObject[] }>(
  LOCATION_TASK,
  async ({ data, error }) => {
    const newest = data?.locations?.at(-1);
    if (error || !newest) {
      return;
    }
    // Signed out in the meantime (e.g. the session expired while in the background): stop the
    // GPS and its notification instead of collecting locations nobody may send.
    if ((await tokenStore.getRefreshToken()) === null) {
      await Location.stopLocationUpdatesAsync(LOCATION_TASK).catch(() => undefined);
      return;
    }
    // If Android restarted the app just for this task, nothing has connected yet.
    realtime.start();
    locationSender.update(newest);
  },
);
