import { Stack } from 'expo-router';

import { colors } from '@/components/ui/theme';
import { useEnsureProfile } from '@/features/auth/store';

export default function AppLayout() {
  useEnsureProfile();

  return (
    <Stack
      screenOptions={{
        headerShown: false,
        contentStyle: { backgroundColor: colors.background },
      }}
    />
  );
}
