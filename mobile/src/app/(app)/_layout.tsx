import { Redirect, Stack } from 'expo-router';

import { colors } from '@/components/ui/theme';
import { useEnsureProfile } from '@/features/auth/store';
import { useInvite } from '@/features/invite/store';

export default function AppLayout() {
  useEnsureProfile();
  const code = useInvite((state) => state.pending);
  if (code) return <Redirect href={{ pathname: '/join/[code]', params: { code } }} />;

  return (
    <Stack
      screenOptions={{
        headerShown: false,
        contentStyle: { backgroundColor: colors.background },
      }}
    />
  );
}
