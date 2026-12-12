import { Stack } from 'expo-router';

import { FestivalMap } from '@/features/map/FestivalMap';

export default function MapScreen() {
  return (
    <>
      <Stack.Screen options={{ title: 'Map' }} />
      <FestivalMap />
    </>
  );
}
