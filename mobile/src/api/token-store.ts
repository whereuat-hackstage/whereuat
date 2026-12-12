import * as SecureStore from 'expo-secure-store';

import { type TokenResponse } from './types';

/**
 * Where the tokens live (design §11.2):
 * - access token: memory only. It lives 15 min, so losing it on restart costs one refresh.
 * - refresh token: expo-secure-store (Android Keystore / iOS Keychain), survives restarts.
 */
const REFRESH_TOKEN_KEY = 'whereuat.refreshToken';

/** Refresh this long before the access token actually expires, to absorb clock skew. */
const EXPIRY_MARGIN_MS = 30_000;

let accessToken: string | null = null;
let accessTokenExpiresAt = 0;

export const tokenStore = {
  /** Access token if it is still valid for at least the safety margin, otherwise null. */
  getValidAccessToken(): string | null {
    if (accessToken && Date.now() < accessTokenExpiresAt - EXPIRY_MARGIN_MS) {
      return accessToken;
    }
    return null;
  },

  getRefreshToken(): Promise<string | null> {
    return SecureStore.getItemAsync(REFRESH_TOKEN_KEY);
  },

  async save(tokens: TokenResponse): Promise<void> {
    accessToken = tokens.accessToken;
    accessTokenExpiresAt = Date.now() + tokens.accessTokenExpiresIn * 1000;
    await SecureStore.setItemAsync(REFRESH_TOKEN_KEY, tokens.refreshToken);
  },

  async clear(): Promise<void> {
    accessToken = null;
    accessTokenExpiresAt = 0;
    await SecureStore.deleteItemAsync(REFRESH_TOKEN_KEY);
  },
};
