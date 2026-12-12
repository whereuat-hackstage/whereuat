import * as Linking from 'expo-linking';
import * as Location from 'expo-location';
import { router } from 'expo-router';
import * as SMS from 'expo-sms';
import { Alert } from 'react-native';

import { useAuthStore } from '@/features/auth/store';
import { useMyPosition } from '@/features/location/sender';
import { type Contact, useGroups } from '@/groups/store';

import {
  locationMessage,
  locationParams,
  requestMessage,
  requestParams,
  type SmsLocation,
} from './contract';
import { useSmsPins } from './store';

/** Our live position is good enough to text if it's this recent. */
const FRESH_FIX_MS = 2 * 60_000;
/** Without data the GPS can take a while to find satellites; past this, use the last known fix. */
const GPS_TIMEOUT_MS = 15_000;

/** Our number: from the profile, or from the cached group members when the profile hasn't loaded (offline). */
export function myPhone(): string | null {
  const { account, contacts } = useGroups.getState();
  return useAuthStore.getState().user?.phone ?? (account ? contacts[account]?.phone : null) ?? null;
}

async function currentPosition(): Promise<Omit<SmsLocation, 'from'> | null> {
  const mine = useMyPosition.getState().position;
  if (mine && Date.now() - mine.ts < FRESH_FIX_MS) {
    return { lat: mine.lat, lng: mine.lng, acc: mine.acc, t: mine.ts / 1000 };
  }
  const permission = await Location.getForegroundPermissionsAsync();
  if (!permission.granted && !(await Location.requestForegroundPermissionsAsync()).granted) {
    return null;
  }
  let timer: ReturnType<typeof setTimeout> | undefined;
  const fix = await Promise.race([
    Location.getCurrentPositionAsync({ accuracy: Location.Accuracy.High }).catch(() => null),
    new Promise<null>((resolve) => (timer = setTimeout(() => resolve(null), GPS_TIMEOUT_MS))),
  ]).finally(() => clearTimeout(timer));
  const position = fix ?? (await Location.getLastKnownPositionAsync().catch(() => null));
  return position
    ? {
        lat: position.coords.latitude,
        lng: position.coords.longitude,
        acc: position.coords.accuracy,
        t: position.timestamp / 1000,
      }
    : null;
}

async function canText(contact: Contact): Promise<boolean> {
  if (!contact.phone) {
    Alert.alert(
      `${contact.name} has no phone number`,
      'They can add one from their groups screen.',
    );
    return false;
  }
  if (!(await SMS.isAvailableAsync())) {
    Alert.alert('Can’t send SMS', 'This device has no messaging app.');
    return false;
  }
  return true;
}

/** Opens Messages with our position for `contact`; the user still presses Send (iOS never sends on its own). */
export async function sendMyLocation(contact: Contact): Promise<void> {
  const account = useGroups.getState().account;
  if (!account || !(await canText(contact))) return;
  const position = await currentPosition();
  if (!position) {
    Alert.alert(
      'Couldn’t get your location',
      'Check that location is on for WhereUAt and try again.',
    );
    return;
  }
  const location = { ...position, from: account };
  const link = Linking.createURL('loc', { queryParams: locationParams(location) });
  await SMS.sendSMSAsync([contact.phone!], locationMessage(location, link));
}

/** Texts `contact` a link that opens "send your location" on their phone, addressed back to us. */
export async function askForLocation(contact: Contact): Promise<void> {
  const account = useGroups.getState().account;
  if (!account) return;
  if (!myPhone()) {
    Alert.alert('Add your phone number first', `So ${contact.name} can text you back.`, [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Add number', onPress: () => router.push('/phone') },
    ]);
    return;
  }
  if (!(await canText(contact))) return;
  const link = Linking.createURL('req', { queryParams: requestParams(account) });
  await SMS.sendSMSAsync([contact.phone!], requestMessage(link));
}

/** A group we share with `userId` (`preferred` if they're in it), or null for a stranger or ourselves. */
export function sharedGroup(userId: string, preferred?: string | null): string | null {
  const { account, contacts } = useGroups.getState();
  const groupIds = userId === account ? [] : (contacts[userId]?.groupIds ?? []);
  return groupIds.find((g) => g === preferred) ?? groupIds[0] ?? null;
}

/**
 * Pins a texted position on the map, if it comes from someone in one of our groups (links can be
 * written by anyone). Returns the group to show it in, or null for a stranger.
 */
export function receiveLocation(location: SmsLocation, preferred?: string | null): string | null {
  const groupId = sharedGroup(location.from, preferred);
  if (groupId) useSmsPins.getState().add(location);
  return groupId;
}
