import { Stack } from 'expo-router';

import { colors } from '@/components/ui/theme';
import { FestivalMap } from '@/features/map/FestivalMap';

export default function MapScreen() {
  return (
    <>
      {/* The app hides headers; the map has no other way back, so it shows one. */}
      <Stack.Screen
        options={{
          headerShown: true,
          title: 'Festival map',
          headerStyle: { backgroundColor: colors.surface },
          headerTintColor: colors.text,
        }}
      />
      <FestivalMap />
    </>
  );
}
