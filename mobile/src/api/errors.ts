/**
 * Error codes the backend returns in `ApiEnvelope.error`.
 * Validation errors are `INVALID_<FIELD>` (e.g. INVALID_EMAIL), built from the field name.
 */
export const KNOWN_ERROR_CODES = [
  'VALIDATION_FAILED',
  'INVALID_REQUEST_BODY',
  'UNKNOWN_ERROR',
  'UNAUTHORIZED',
  'FORBIDDEN',
  'RATE_LIMITED',
  'INVALID_CREDENTIALS',
  'EMAIL_NOT_VERIFIED',
  'EMAIL_ALREADY_VERIFIED',
  'EMAIL_TAKEN',
  'USERNAME_TAKEN',
  'WEAK_PASSWORD',
  'INVALID_CODE',
  'CODE_ATTEMPTS_EXCEEDED',
  'INVALID_REFRESH_TOKEN',
  'REFRESH_TOKEN_REUSED',
  'USER_NOT_FOUND',
  'INVALID_PHONE',
  'TRY_AGAIN',
] as const;

export type KnownErrorCode = (typeof KNOWN_ERROR_CODES)[number];

/** Client-side codes, for failures that never reached the backend's envelope. */
export type ClientErrorCode = 'NETWORK_ERROR' | 'TIMEOUT' | 'INVALID_RESPONSE';

/** `string & {}` keeps autocomplete for known codes while still allowing INVALID_<FIELD>. */
export type ApiErrorCode = KnownErrorCode | ClientErrorCode | (string & {});

export class ApiError extends Error {
  constructor(
    readonly code: ApiErrorCode,
    /** HTTP status, or 0 when the request never got a response. */
    readonly status: number,
  ) {
    super(code);
    this.name = 'ApiError';
  }
}

export function isApiError(error: unknown, code?: ApiErrorCode): error is ApiError {
  return error instanceof ApiError && (code === undefined || error.code === code);
}
