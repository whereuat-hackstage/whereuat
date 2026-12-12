import { requireOptionalNativeModule } from 'expo';

type EventSubscription = { remove(): void };

/** `on`: ready. `unauthorized`: the user denied Bluetooth. `unsupported`: no Bluetooth LE (e.g. simulators). */
export type BeaconState = 'on' | 'off' | 'unauthorized' | 'unsupported' | 'unknown';

export type BeaconHeard = { id: string; rssi: number };

type NativeBeacon = {
  getState(): BeaconState;
  start(beaconId: string): void;
  stop(): void;
  addListener(event: 'onBeacon', listener: (event: BeaconHeard) => void): EventSubscription;
  addListener(
    event: 'onState',
    listener: (event: { state: BeaconState }) => void,
  ): EventSubscription;
};

/** Null in Expo Go and on web, where the native module isn't built in. */
const native = requireOptionalNativeModule<NativeBeacon>('WhereuatBeacon');

/**
 * Advertises our beacon id over Bluetooth LE and reports the ids of WhereUAt phones nearby
 * (design §8.8). Native code: ios/WhereuatBeaconModule.swift, android/.../WhereuatBeaconModule.kt.
 */
export const beaconRadio = {
  available: native !== null,

  getState(): BeaconState {
    return native?.getState() ?? 'unsupported';
  },

  start(beaconId: string): void {
    native?.start(beaconId);
  },

  stop(): void {
    native?.stop();
  },

  onBeacon(listener: (event: BeaconHeard) => void): EventSubscription | null {
    return native?.addListener('onBeacon', listener) ?? null;
  },

  onState(listener: (state: BeaconState) => void): EventSubscription | null {
    return native?.addListener('onState', ({ state }) => listener(state)) ?? null;
  },
};
