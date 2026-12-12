import Constants, { ExecutionEnvironment } from 'expo-constants';
import * as Location from 'expo-location';
import { Linking } from 'react-native';
import { create } from 'zustand';

/**
 * Background location needs our own build (dev build); Expo Go can't do it. We only build
 * for Android (iOS would need a paid Apple account), so on the iPhone in Expo Go the app
 * shares its location only while it is open.
 */
export const backgroundSupported =
  Constants.executionEnvironment !== ExecutionEnvironment.StoreClient;

type Status = 'unknown' | 'undetermined' | 'granted' | 'denied';

type PermissionState = {
  foreground: Status;
  background: Status;
  /** False once the OS won't show its prompt again: only Settings can change it. */
  canAskAgain: boolean;
  /** The user tapped "Not now" this session: don't send them back to the prompt. */
  dismissed: boolean;
  refresh: () => Promise<void>;
  requestForeground: () => Promise<void>;
  requestBackground: () => Promise<void>;
  openSettings: () => Promise<void>;
  dismiss: () => void;
};

function toStatus(response: Location.PermissionResponse): Status {
  return response.granted
    ? 'granted'
    : response.status === 'undetermined'
      ? 'undetermined'
      : 'denied';
}

export const useLocationPermission = create<PermissionState>()((set, get) => ({
  foreground: 'unknown',
  background: 'unknown',
  canAskAgain: true,
  dismissed: false,

  async refresh() {
    const foreground = await Location.getForegroundPermissionsAsync();
    const background = backgroundSupported
      ? toStatus(await Location.getBackgroundPermissionsAsync())
      : 'denied';
    set({ foreground: toStatus(foreground), background, canAskAgain: foreground.canAskAgain });
  },

  async requestForeground() {
    await Location.requestForegroundPermissionsAsync();
    await get().refresh();
  },

  // Only after foreground was granted: Android 11+ and iOS require this order.
  async requestBackground() {
    if (backgroundSupported) {
      await Location.requestBackgroundPermissionsAsync();
    }
    await get().refresh();
  },

  async openSettings() {
    await Linking.openSettings();
  },

  dismiss() {
    set({ dismissed: true });
  },
}));

/** True while the app should show the location prompt screen. */
export function needsLocationPrompt(state: PermissionState): boolean {
  if (state.dismissed) return false;
  if (state.foreground === 'undetermined') return true;
  return (
    state.foreground === 'granted' && backgroundSupported && state.background === 'undetermined'
  );
}
