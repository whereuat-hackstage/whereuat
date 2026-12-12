/**
 * Request and response shapes of the backend REST API (design §10).
 * Kept in sync by hand with the Java DTOs in backend/src/main/java/app/whereuat.
 */

/** Every backend response is wrapped in this envelope (common/BaseResponse.java). */
export type ApiEnvelope<T> = {
  success: boolean;
  error: string | null;
  data: T | null;
};

// ---- auth (auth/dto/*.java) ----

export type RegisterRequest = {
  username: string;
  email: string;
  password: string;
};

export type VerifyEmailRequest = {
  email: string;
  code: string;
};

export type EmailRequest = {
  email: string;
};

/** `identifier` is either the username or the email address. */
export type LoginRequest = {
  identifier: string;
  password: string;
};

export type ResetPasswordRequest = {
  email: string;
  code: string;
  newPassword: string;
};

export type TokenResponse = {
  tokenType: 'Bearer';
  accessToken: string;
  /** Seconds until the access token expires (15 min). */
  accessTokenExpiresIn: number;
  refreshToken: string;
  /** Seconds until the refresh token expires (7 days). */
  refreshTokenExpiresIn: number;
};

// ---- user (user/MeController.java) ----

export type UserProfile = {
  id: string;
  username: string;
  email: string;
  /** E.164, shown to our group members for location by SMS; null if not set. */
  phone?: string | null;
  /** ISO-8601 instant. */
  createdAt: string;
  /** ISO-8601 instant, null while the account is pending. */
  emailVerifiedAt: string | null;
};
