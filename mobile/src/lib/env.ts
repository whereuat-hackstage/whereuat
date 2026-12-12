import { z } from 'zod';

/**
 * Public runtime configuration, read from `.env.local` by Expo at bundle time.
 *
 * Each variable must be referenced as `process.env.EXPO_PUBLIC_*` literally:
 * Expo only inlines values that are accessed this way, not via destructuring.
 */
const envSchema = z.object({
  apiUrl: z.url(),
  wsUrl: z.url().optional(),
  // Without a QR service, saved images and shared invitation links still work.
  qrUrl: z.url().optional(),
  useMocks: z
    .enum(['true', 'false'])
    .default('false')
    .transform((value) => value === 'true'),
});

const parsed = envSchema.safeParse({
  apiUrl: process.env.EXPO_PUBLIC_API_URL,
  wsUrl: process.env.EXPO_PUBLIC_WS_URL,
  qrUrl: process.env.EXPO_PUBLIC_QR_URL,
  useMocks: process.env.EXPO_PUBLIC_USE_MOCKS,
});

if (!parsed.success) {
  throw new Error(
    `Invalid environment in mobile/.env.local:\n${z.prettifyError(parsed.error)}\n` +
      'Copy .env.example to .env.local and restart `npx expo start`.',
  );
}

export const env = parsed.data;
