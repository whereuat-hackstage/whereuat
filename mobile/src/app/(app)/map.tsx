import { Stack, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';

import { colors } from '@/components/ui/theme';
import { GroupPicker } from '@/features/live/group-picker';
import { MemberList } from '@/features/live/member-list';
import { useGroupMembers } from '@/features/live/use-live-group';
import { FestivalMap } from '@/features/map/FestivalMap';
import { useFestivalHeatmap } from '@/features/map/heatmap';
import { useGroups } from '@/groups/store';

/**
 * The festival map with live people (#13). A row at the top picks which group to watch, or
 * none; opening it from a group (`/map?group=<id>`) preselects that group. We always see
 * ourselves.
 */
export default function MapScreen() {
  const params = useLocalSearchParams<{ group?: string }>();
  const groups = useGroups((state) => state.groups);
  const [picked, setPicked] = useState<string | null>(params.group ?? null);
  // A group we've just left disappears from the list: fall back to "No group".
  const groupId = groups.some((g) => g.id === picked) ? picked : null;

  const { groupName, members, pins } = useGroupMembers(groupId);
  const heatmap = useFestivalHeatmap();
  const [focus, setFocus] = useState<{ lat: number; lng: number } | null>(null);

  // Centre on us once, when our first position is known: the festival may be far away.
  // (Adjusting state while rendering, React's pattern for "derived once" state.)
  const me = members.find((m) => m.me);
  const [centred, setCentred] = useState(false);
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
      <FestivalMap members={pins} heatmap={heatmap} focus={focus}>
        <GroupPicker groups={groups} selected={groupId} onSelect={setPicked} />
        {groupId !== null && (
          <MemberList
            members={members}
            onSelect={(member) => {
              if (member.lat !== null && member.lng !== null) {
                setFocus({ lat: member.lat, lng: member.lng });
              }
            }}
          />
        )}
      </FestivalMap>
    </>
  );
}
