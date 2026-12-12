import { useQuery } from '@tanstack/react-query';
import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { AppState } from 'react-native';

import { useMyPosition } from '@/features/location/sender';
import { type MemberPin } from '@/features/map/protocol';
import { useSmsPins } from '@/features/sms/store';
import { refreshDetails, useGroups } from '@/groups/store';
import { realtime } from '@/realtime/stomp-client';

import { useLivePositions } from './store';

/** No update for this long: the dot turns grey, the member may have left or lost signal. */
const STALE_AFTER_MS = 60_000;
/** How often to re-check staleness when no updates arrive. */
const STALE_CHECK_MS = 10_000;

/**
 * Receives the group's member positions while its map is on screen (issue #13, design §8.1).
 *
 * Subscribing to `/topic/group.{id}` is what tells the server "I'm watching": it answers with
 * a snapshot on `/user/queue/locations`, then sends 1 s batches there. We unsubscribe when the
 * screen loses focus or the app goes to the background, so nothing is received while nobody
 * looks; sending our own location (#14) is not affected.
 */
function useGroupSubscription(groupId: string | null): void {
  useFocusEffect(
    useCallback(() => {
      if (!groupId) return;
      const live = useLivePositions.getState();
      let stop: (() => void) | null = null;

      const start = () => {
        if (stop) return;
        live.watch(groupId);
        // The queue first: the snapshot is sent as soon as the group subscription arrives.
        const stopLocations = realtime.subscribe('/user/queue/locations', live.apply);
        // Group events (member left, group deleted) aren't sent by the backend yet.
        const stopGroup = realtime.subscribe(`/topic/group.${groupId}`, () => undefined);
        stop = () => {
          stopGroup();
          stopLocations();
        };
      };
      const pause = () => {
        stop?.();
        stop = null;
      };

      if (AppState.currentState === 'active') start();
      const subscription = AppState.addEventListener('change', (state) =>
        state === 'active' ? start() : pause(),
      );
      return () => {
        subscription.remove();
        pause();
        useLivePositions.getState().unwatch();
      };
    }, [groupId]),
  );
}

/** Ticks every few seconds so stale dots turn grey even when no update arrives. */
function useNow(intervalMs: number): number {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}

/** Everything the map and the member list show about one person. */
export type MemberInfo = {
  id: string;
  name: string;
  me: boolean;
  /** Null until the person has sent a location. */
  lat: number | null;
  lng: number | null;
  /** Milliseconds since the last fix, or null without one. */
  ageMs: number | null;
  /** Not live: no update for a minute, or the position came by SMS. */
  stale: boolean;
  /** The position is one they texted us (newer than any live one). */
  viaSms: boolean;
  acc: number | null;
  bat: number | null;
  /** Metres from us, when both positions are known. */
  distanceM: number | null;
};

/** Great-circle distance in metres (haversine). Plenty precise across a festival. */
function distanceMetres(aLat: number, aLng: number, bLat: number, bLng: number): number {
  const rad = Math.PI / 180;
  const dLat = (bLat - aLat) * rad;
  const dLng = (bLng - aLng) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 + Math.cos(aLat * rad) * Math.cos(bLat * rad) * Math.sin(dLng / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
}

/**
 * The group as the map shows it: us first, then members with a recent position, then the
 * rest. Positions are live, or texted by SMS when newer; names come from the group details,
 * or from the members cached on the device when offline. Without a group: only us.
 */
export function useGroupMembers(groupId: string | null): {
  groupName: string | undefined;
  members: MemberInfo[];
  pins: MemberPin[];
} {
  useGroupSubscription(groupId);
  const positions = useLivePositions((state) => state.positions);
  const smsPins = useSmsPins((state) => state.pins);
  const contacts = useGroups((state) => state.contacts);
  const mine = useMyPosition((state) => state.position);
  const account = useGroups((state) => state.account);
  const now = useNow(STALE_CHECK_MS);
  // Same query as the group screen, so the names are usually cached already.
  const details = useQuery({
    queryKey: ['groups', 'members', groupId],
    queryFn: () => refreshDetails(groupId ?? ''),
    enabled: groupId !== null,
    retry: false,
    staleTime: 0,
  });

  const cached = Object.entries(contacts ?? {}).flatMap(([userId, contact]) =>
    groupId && contact.groupIds.includes(groupId) ? [{ userId, username: contact.name }] : [],
  );
  const others = groupId
    ? (details.data?.members ?? cached).filter((m) => m.userId !== account)
    : [];
  // Someone sending before the details load (or who just joined) still shows up.
  const ids = new Set(groupId ? [...others.map((m) => m.userId), ...Object.keys(positions)] : []);
  const names = new Map(others.map((m) => [m.userId, m.username]));

  const members: MemberInfo[] = [...ids].map((id) => {
    const live = positions[id];
    const sms = smsPins[id];
    const viaSms = sms !== undefined && (!live || sms.t > live.ts);
    const position = viaSms ? { ...sms, bat: null, ts: sms.t } : live;
    const ageMs = position ? now - position.ts * 1000 : null;
    return {
      id,
      name: names.get(id) ?? 'Member',
      me: false,
      lat: position?.lat ?? null,
      lng: position?.lng ?? null,
      ageMs,
      stale: viaSms || ageMs === null || ageMs > STALE_AFTER_MS,
      viaSms,
      acc: position?.acc ?? null,
      bat: position?.bat ?? null,
      distanceM:
        position && mine ? distanceMetres(mine.lat, mine.lng, position.lat, position.lng) : null,
    };
  });
  members.sort(
    (a, b) =>
      Number(a.stale) - Number(b.stale) ||
      (a.ageMs ?? Infinity) - (b.ageMs ?? Infinity) ||
      a.name.localeCompare(b.name),
  );
  if (mine) {
    members.unshift({
      id: account ?? 'me',
      name: 'You',
      me: true,
      lat: mine.lat,
      lng: mine.lng,
      ageMs: now - mine.ts,
      stale: false,
      viaSms: false,
      acc: mine.acc,
      bat: null,
      distanceM: null,
    });
  }

  const pins: MemberPin[] = members.flatMap((m) =>
    m.lat === null || m.lng === null
      ? []
      : [
          {
            id: m.id,
            name: m.viaSms
              ? `${m.name} · SMS ${Math.max(1, Math.round((m.ageMs ?? 0) / 60_000))} min`
              : m.name,
            lat: m.lat,
            lng: m.lng,
            me: m.me,
            stale: m.stale,
            sms: m.viaSms,
          },
        ],
  );
  return { groupName: groupId ? details.data?.name : undefined, members, pins };
}
