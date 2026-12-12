import { type ApiErrorCode, isApiError } from '@/api/errors';

/** User-facing text for backend and client error codes. */
const MESSAGES: Partial<Record<ApiErrorCode, string>> = {
  NETWORK_ERROR: "Can't reach the server. Check your connection and try again.",
  TIMEOUT: 'The server took too long to answer. Try again.',
  RATE_LIMITED: 'Too many attempts. Wait a minute and try again.',
  TRY_AGAIN: 'Something went wrong on our side. Try again in a moment.',
  INVALID_CREDENTIALS: 'Wrong username, email or password.',
  EMAIL_NOT_VERIFIED: 'Confirm your email address first.',
  EMAIL_TAKEN: 'This email is already registered.',
  USERNAME_TAKEN: 'This username is taken.',
  WEAK_PASSWORD: 'This password is too common or too similar to your username or email.',
  INVALID_CODE: 'Wrong or expired code.',
  CODE_ATTEMPTS_EXCEEDED: 'Too many wrong codes. Request a new one.',
  EMAIL_ALREADY_VERIFIED: 'This email is already confirmed. You can log in.',
  INVALID_USERNAME: 'Invalid username.',
  INVALID_EMAIL: 'Invalid email address.',
  INVALID_PASSWORD: 'Invalid password.',
};

const FALLBACK = 'Something went wrong. Try again.';

export function errorMessage(error: unknown): string {
  if (isApiError(error)) {
    return MESSAGES[error.code] ?? FALLBACK;
  }
  return FALLBACK;
}
