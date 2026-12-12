import { env } from '@/lib/env';

import { ApiError } from './errors';
import { tokenStore } from './token-store';
import { type ApiEnvelope, type TokenResponse } from './types';

const REQUEST_TIMEOUT_MS = 15_000;

type HttpMethod = 'GET' | 'POST' | 'PUT' | 'DELETE';

type RequestOptions = {
  method?: HttpMethod;
  body?: unknown;
  /** Send the access token. Defaults to true; auth endpoints pass false. */
  auth?: boolean;
};

// ---------------------------------------------------------------------------
// Session-expired hook: the auth store registers a callback here, so the API
// layer can log the user out without importing UI or state code.
// ---------------------------------------------------------------------------

let onSessionExpired: (() => void) | null = null;

export function setSessionExpiredHandler(handler: (() => void) | null): void {
  onSessionExpired = handler;
}

// ---------------------------------------------------------------------------
// Public API
// ---------------------------------------------------------------------------

/**
 * Calls the backend and returns `data` from the `{ success, error, data }` envelope.
 * Throws `ApiError` with the backend's error code (or a client code) on failure.
 *
 * On a 401 it refreshes the tokens once and retries the request once.
 */
export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { auth = true } = options;

  if (!auth) {
    return send<T>(path, options, null);
  }

  const token = tokenStore.getValidAccessToken() ?? (await refreshTokens());
  try {
    return await send<T>(path, options, token);
  } catch (error) {
    // The token can still be rejected (e.g. revoked by a password reset): refresh once and retry.
    if (error instanceof ApiError && error.status === 401) {
      return send<T>(path, options, await refreshTokens());
    }
    throw error;
  }
}

// ---------------------------------------------------------------------------
// Token refresh (single-flight)
// ---------------------------------------------------------------------------

let refreshInFlight: Promise<string> | null = null;

/**
 * Gets a new access token with the stored refresh token.
 *
 * Single-flight: if several requests hit an expired token at the same time, they all
 * wait for the same refresh call. This matters because the backend rotates refresh
 * tokens and treats a reused one as theft (REFRESH_TOKEN_REUSED revokes the session).
 */
function refreshTokens(): Promise<string> {
  refreshInFlight ??= doRefresh().finally(() => {
    refreshInFlight = null;
  });
  return refreshInFlight;
}

async function doRefresh(): Promise<string> {
  const refreshToken = await tokenStore.getRefreshToken();
  if (!refreshToken) {
    throw await endSession();
  }

  try {
    const tokens = await send<TokenResponse>(
      '/auth/refresh',
      { method: 'POST', body: { refreshToken } },
      null,
    );
    await tokenStore.save(tokens);
    return tokens.accessToken;
  } catch (error) {
    // Network problems keep the session: the user is just offline.
    if (error instanceof ApiError && error.status === 0) {
      throw error;
    }
    // INVALID_REFRESH_TOKEN, REFRESH_TOKEN_REUSED, expired...: the session is over.
    throw await endSession();
  }
}

async function endSession(): Promise<ApiError> {
  await tokenStore.clear();
  onSessionExpired?.();
  return new ApiError('UNAUTHORIZED', 401);
}

// ---------------------------------------------------------------------------
// Low-level fetch
// ---------------------------------------------------------------------------

/** Backend messages are localised from Accept-Language (en, ro). */
function preferredLanguage(): 'ro' | 'en' {
  const locale = Intl.DateTimeFormat().resolvedOptions().locale;
  return locale.toLowerCase().startsWith('ro') ? 'ro' : 'en';
}

async function send<T>(path: string, options: RequestOptions, token: string | null): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'Accept-Language': preferredLanguage(),
  };
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  let response: Response;
  try {
    response = await fetch(`${env.apiUrl}${path}`, {
      method: options.method ?? 'GET',
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: controller.signal,
    });
  } catch {
    throw new ApiError(controller.signal.aborted ? 'TIMEOUT' : 'NETWORK_ERROR', 0);
  } finally {
    clearTimeout(timeout);
  }

  let envelope: ApiEnvelope<T>;
  try {
    envelope = (await response.json()) as ApiEnvelope<T>;
  } catch {
    throw new ApiError('INVALID_RESPONSE', response.status);
  }

  if (!response.ok || !envelope.success) {
    throw new ApiError(envelope.error ?? 'UNKNOWN_ERROR', response.status);
  }
  return envelope.data as T;
}
