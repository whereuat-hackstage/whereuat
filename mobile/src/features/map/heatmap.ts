import { useQuery } from '@tanstack/react-query';
import { useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { AppState } from 'react-native';

import { apiRequest } from '@/api/client';

import { type HeatCell } from './protocol';

/** The backend recomputes the heatmap every 30 s (design §8.7): polling faster shows nothing new. */
const POLL_INTERVAL_MS = 30_000;

const NO_CELLS: HeatCell[] = [];

/**
 * The festival heatmap (#28, #30), polled every 30 s while the map screen is focused and the
 * app is in the foreground. A failed poll keeps the last cells; the next one tries again.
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

  const { data } = useQuery({
    queryKey: ['festival', 'heatmap'],
    queryFn: () => apiRequest<HeatCell[]>('/festival/heatmap'),
    enabled: watching,
    refetchInterval: watching ? POLL_INTERVAL_MS : false,
    retry: false,
  });
  return data ?? NO_CELLS;
}
