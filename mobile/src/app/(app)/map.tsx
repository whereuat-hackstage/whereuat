import * as Clipboard from 'expo-clipboard';
import { router, Stack, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Alert } from 'react-native';

import { colors } from '@/components/ui/theme';
import { GroupPicker } from '@/features/live/group-picker';
import { MemberList } from '@/features/live/member-list';
import { useGroupMembers } from '@/features/live/use-live-group';
import { FestivalMap } from '@/features/map/FestivalMap';
import { receiveLocation } from '@/features/sms/actions';
import { parseSmsText } from '@/features/sms/contract';
import { useGroups } from '@/groups/store';

/** `at=<lat>,<lng>`: where to centre first, e.g. a position someone texted us. */
function parseAt(at: string | undefined): { lat: number; lng: number } | null {
  const [lat, lng] = (at ?? '').split(',').map(Number);
  return lat !== undefined && lng !== undefined && Number.isFinite(lat) && Number.isFinite(lng)
    ? { lat, lng }
    : null;
}

/**
 * The festival map with live people (#13). A row at the top picks which group to watch, or
 * none; opening it from a group (`/map?group=<id>`) preselects that group. We always see
 * ourselves.
 */
export default function MapScreen() {
  const params = useLocalSearchParams<{ group?: string; at?: string }>();
  const groups = useGroups((state) => state.groups);
  const [picked, setPicked] = useState<string | null>(params.group ?? null);
  // A group we've just left disappears from the list: fall back to "No group".
  const groupId = groups.some((g) => g.id === picked) ? picked : null;

  const { groupName, members, pins } = useGroupMembers(groupId);
  const [focus, setFocus] = useState(() => parseAt(params.at));

  // Centre on us once, when our first position is known: the festival may be far away.
  // (Adjusting state while rendering, React's pattern for "derived once" state.)
  const me = members.find((m) => m.me);
  const [centred, setCentred] = useState(focus !== null);
  if (!centred && me && me.lat !== null && me.lng !== null) {
    setCentred(true);
    setFocus({ lat: me.lat, lng: me.lng });
  }

  return (
    <>
      {/* The app hides headers; the map has no other way back, so it shows one. */}
      <Stack.Screen
        options={{
          headerShown: true,
          title: groupName ?? 'Festival map',
          headerStyle: { backgroundColor: colors.surface },
          headerTintColor: colors.text,
        }}
      />
      <FestivalMap members={pins} focus={focus}>
        <GroupPicker groups={groups} selected={groupId} onSelect={setPicked} />
        {groupId !== null && (
          <MemberList
            members={members}
            onSelect={(member) => {
              if (member.lat !== null && member.lng !== null) {
                setFocus({ lat: member.lat, lng: member.lng });
              }
            }}
            onPasteSms={async () => {
              const pasted = parseSmsText(await Clipboard.getStringAsync());
              if (pasted?.kind === 'req') {
                router.push({ pathname: '/req', params: { from: pasted.from } });
              } else if (pasted?.kind === 'loc') {
                const group = receiveLocation(pasted.location, groupId);
                if (group) {
                  setPicked(group);
                  setFocus({ lat: pasted.location.lat, lng: pasted.location.lng });
                } else {
                  Alert.alert(
                    'Not from your groups',
                    'This location is from someone who isn’t in your groups.',
                  );
                }
              } else {
                Alert.alert(
                  'Nothing to paste',
                  'Copy the whole WhereUAt SMS first, then tap again.',
                );
              }
            }}
          />
        )}
      </FestivalMap>
    </>
  );
}
