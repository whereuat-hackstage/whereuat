import { Redirect, Stack, useSegments } from 'expo-router';

import { colors } from '@/components/ui/theme';
import { useEnsureProfile } from '@/features/auth/store';
import { useInvite } from '@/features/invite/store';
import { needsLocationPrompt, useLocationPermission } from '@/features/location/permissions';
import { useLocationSharing } from '@/features/location/sharing';

export default function AppLayout() {
  useEnsureProfile();
  useLocationSharing();
  const segments = useSegments();
  const code = useInvite((state) => state.pending);
  const askLocation = useLocationPermission(needsLocationPrompt);

  if (code) return <Redirect href={{ pathname: '/join/[code]', params: { code } }} />;
  if (askLocation && segments.at(-1) !== 'share-location') {
    return <Redirect href="/share-location" />;
  }

  return (
    <Stack
      screenOptions={{
        headerShown: false,
        contentStyle: { backgroundColor: colors.background },
        // Screens that show a header (e.g. the map) get a plain back chevron: iOS would otherwise label it with the
        // previous screen's title, which falls back to the route name ("index").
        headerBackButtonDisplayMode: 'minimal',
      }}
    >
      {/* Read by VoiceOver for the back button. */}
      <Stack.Screen name="index" options={{ title: 'Groups' }} />
      {/* The map also opens from a group (/map?group=<id>). */}
      <Stack.Screen name="group" options={{ title: 'Group' }} />
    </Stack>
  );
}
