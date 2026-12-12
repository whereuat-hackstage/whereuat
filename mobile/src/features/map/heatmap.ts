import { useQuery } from '@tanstack/react-query';
import { useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { AppState } from 'react-native';
import { z } from 'zod';

import { apiRequest } from '@/api/client';

import { type HeatCell } from './protocol';

/** The backend recomputes the heatmap every 30 s (design §8.7): polling faster shows nothing new. */
const POLL_INTERVAL_MS = 30_000;
/**
 * After 4 failed polls in a row the last cells are too old to trust: hide them rather than show
 * a crowd that may have moved. (The backend's own result expires after 90 s.)
 */
const HIDE_AFTER_MS = 2 * 60_000;

const cellsSchema = z.array(
  z.object({ h3: z.string(), lat: z.number(), lng: z.number(), people: z.number() }),
);

const NO_CELLS: HeatCell[] = [];

/**
 * The festival heatmap (#28, #30), polled every 30 s while the map screen is focused and the
 * app is in the foreground. A failed poll, or a response that doesn't match, keeps the last
 * cells; if polls keep failing for 2 minutes, the heatmap is hidden until one succeeds.
 */
export function useFestivalHeatmap(): HeatCell[] {
  const [watching, setWatching] = useState(false);

  useFocusEffect(
    useCallback(() => {
      setWatching(AppState.currentState === 'active');
      const subscription = AppState.addEventListener('change', (state) =>
        setWatching(state === 'active'),
      );
      return () => {
        subscription.remove();
        setWatching(false);
      };
    }, []),
  );

  const { data, dataUpdatedAt, errorUpdatedAt } = useQuery({
    queryKey: ['festival', 'heatmap'],
    queryFn: async (): Promise<HeatCell[]> =>
      cellsSchema.parse(await apiRequest<unknown>('/festival/heatmap')),
    enabled: watching,
    refetchInterval: watching ? POLL_INTERVAL_MS : false,
    retry: false,
  });
  // Both times come from the polls themselves: nothing changes while nobody is looking.
  if (!data || errorUpdatedAt - dataUpdatedAt > HIDE_AFTER_MS) {
    return NO_CELLS;
  }
  return data;
}
