import { QueryClient } from '@tanstack/react-query';

import { isApiError } from '@/api/errors';

/** Shared TanStack Query client for all REST calls (design §4). */
export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Retry only network failures; a 4xx answer will not change on retry.
      retry: (failureCount, error) => isApiError(error) && error.status === 0 && failureCount < 2,
      staleTime: 30_000,
    },
    mutations: {
      retry: false,
    },
  },
});
