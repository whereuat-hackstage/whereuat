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
      }}
    />
  );
}
