import { create } from 'zustand';

import { authApi } from '@/api/auth';
import { setSessionExpiredHandler } from '@/api/client';
import { isApiError } from '@/api/errors';
import { type UserProfile } from '@/api/types';

type AuthStatus = 'loading' | 'signedOut' | 'signedIn';

type AuthState = {
  status: AuthStatus;
  /** Null until /me has loaded (e.g. the app started offline). */
  user: UserProfile | null;
  /** Called once at startup: restores the session from the stored refresh token. */
  bootstrap: () => Promise<void>;
  /** Called after login or email verification stored the tokens. */
  signedIn: () => Promise<void>;
  signOut: () => Promise<void>;
};

export const useAuthStore = create<AuthState>()((set) => ({
  status: 'loading',
  user: null,

  async bootstrap() {
    if (!(await authApi.hasStoredSession())) {
      set({ status: 'signedOut', user: null });
      return;
    }
    try {
      // Uses the stored refresh token to get a fresh access token, then loads the profile.
      set({ status: 'signedIn', user: await authApi.getMe() });
    } catch (error) {
      // Offline at startup: keep the session, the profile loads later.
      // Any other failure has already cleared the tokens in the API layer.
      const offline = isApiError(error) && error.status === 0;
      set({ status: offline ? 'signedIn' : 'signedOut', user: null });
    }
  },

  async signedIn() {
    set({ status: 'signedIn' });
    try {
      set({ user: await authApi.getMe() });
    } catch {
      // Not fatal: the tokens are valid, the profile can be fetched again later.
    }
  },

  async signOut() {
    try {
      await authApi.logout();
    } finally {
      set({ status: 'signedOut', user: null });
    }
  },
}));

// When the API layer finds the session is over (refresh token revoked or expired),
// switch to signed-out; the router guard then shows the sign-in screen.
setSessionExpiredHandler(() => {
  useAuthStore.setState({ status: 'signedOut', user: null });
});
