import { apiRequest } from './client';
import { tokenStore } from './token-store';
import {
  type LoginRequest,
  type RegisterRequest,
  type ResetPasswordRequest,
  type TokenResponse,
  type UserProfile,
  type VerifyEmailRequest,
} from './types';

/** Auth and profile endpoints (design §10, §11). Successful sign-ins store the tokens. */
export const authApi = {
  /** 202: account created as pending, a 6-digit code was emailed. */
  register(body: RegisterRequest): Promise<void> {
    return apiRequest('/auth/register', { method: 'POST', body, auth: false });
  },

  async verifyEmail(body: VerifyEmailRequest): Promise<TokenResponse> {
    const tokens = await apiRequest<TokenResponse>('/auth/verify-email', {
      method: 'POST',
      body,
      auth: false,
    });
    await tokenStore.save(tokens);
    return tokens;
  },

  /** Always 202, whether or not the email exists (no account enumeration). */
  resendVerification(email: string): Promise<void> {
    return apiRequest('/auth/resend-verification', {
      method: 'POST',
      body: { email },
      auth: false,
    });
  },

  /** Throws EMAIL_NOT_VERIFIED (403) for pending accounts, INVALID_CREDENTIALS (401) otherwise. */
  async login(body: LoginRequest): Promise<TokenResponse> {
    const tokens = await apiRequest<TokenResponse>('/auth/login', {
      method: 'POST',
      body,
      auth: false,
    });
    await tokenStore.save(tokens);
    return tokens;
  },

  /** Revokes the refresh token on the server, then forgets the tokens locally either way. */
  async logout(): Promise<void> {
    const refreshToken = await tokenStore.getRefreshToken();
    try {
      if (refreshToken) {
        await apiRequest('/auth/logout', { method: 'POST', body: { refreshToken }, auth: false });
      }
    } finally {
      await tokenStore.clear();
    }
  },

  /** Always 202; emails a reset code if the account exists. */
  forgotPassword(email: string): Promise<void> {
    return apiRequest('/auth/forgot-password', { method: 'POST', body: { email }, auth: false });
  },

  /** Revokes every session of the user; they must log in again. */
  resetPassword(body: ResetPasswordRequest): Promise<void> {
    return apiRequest('/auth/reset-password', { method: 'POST', body, auth: false });
  },

  /** True if a refresh token is stored, i.e. the user was logged in before the app restarted. */
  async hasStoredSession(): Promise<boolean> {
    return (await tokenStore.getRefreshToken()) !== null;
  },

  getMe(): Promise<UserProfile> {
    return apiRequest('/me');
  },

  /** Stored as E.164; `400 INVALID_PHONE` if it isn't an international number. */
  setPhone(phone: string): Promise<UserProfile> {
    return apiRequest('/me/phone', { method: 'PUT', body: { phone } });
  },

  deletePhone(): Promise<UserProfile> {
    return apiRequest('/me/phone', { method: 'DELETE' });
  },

  async deleteMe(): Promise<void> {
    await apiRequest('/me', { method: 'DELETE' });
    await tokenStore.clear();
  },
};
