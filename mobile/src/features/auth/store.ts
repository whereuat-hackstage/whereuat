import { useEffect } from 'react';
import { AppState } from 'react-native';
import { create } from 'zustand';

import { authApi } from '@/api/auth';
import { setSessionExpiredHandler } from '@/api/client';
import { isApiError } from '@/api/errors';
import { type UserProfile } from '@/api/types';
import { clearGroups, setAccount, useGroups } from '@/groups/store';

type AuthStatus = 'loading' | 'signedOut' | 'signedIn';

type AuthState = {
  status: AuthStatus;
  /** Null until /me has loaded (e.g. the app started offline). */
  user: UserProfile | null;
  /** Called once at startup: restores the session from the stored refresh token. */
  bootstrap: () => Promise<void>;
  /** Called after login or email verification stored the tokens. */
  signedIn: () => Promise<void>;
  /** Loads /me; failures are ignored and retried later (see useEnsureProfile). */
  loadProfile: () => Promise<void>;
  signOut: () => Promise<void>;
  deleteAccount: () => Promise<void>;
};

const SIGNED_OUT = { status: 'signedOut', user: null } as const;

export const useAuthStore = create<AuthState>()((set, get) => ({
  status: 'loading',
  user: null,

  async bootstrap() {
    try {
      await useGroups.persist.rehydrate();
      if (!(await authApi.hasStoredSession())) {
        set(SIGNED_OUT);
        return;
      }
      // Uses the stored refresh token to get a fresh access token, then loads the profile.
      set({ status: 'signedIn', user: await authApi.getMe() });
    } catch (error) {
      // Offline or server trouble at startup: keep the session, the profile loads later.
      // A rejected session has already been cleared by the API layer, and a SecureStore
      // read failure (e.g. Android Keystore reset) means we can't use the stored token.
      const keepSession = isApiError(error) && error.status !== 401;
      set(keepSession ? { status: 'signedIn', user: null } : SIGNED_OUT);
    }
  },

  async signedIn() {
    clearGroups();
    set({ status: 'signedIn' });
    await get().loadProfile();
  },

  async loadProfile() {
    const session = get();
    if (session.status !== 'signedIn') return;
    try {
      const user = await authApi.getMe();
      // Another login or logout may have completed while /me was in flight.
      if (get() === session) set({ user });
    } catch {
      // Not fatal: the session is still valid; useEnsureProfile retries later.
    }
  },

  async signOut() {
    try {
      await authApi.logout();
    } finally {
      set(SIGNED_OUT);
    }
  },

  async deleteAccount() {
    await authApi.deleteMe();
    set(SIGNED_OUT);
  },
}));

/**
 * Keeps retrying /me while signed in without a profile: on mount and every time the app
 * comes back to the foreground. Covers starting the app offline.
 */
export function useEnsureProfile(): void {
  const missing = useAuthStore((state) => state.status === 'signedIn' && state.user === null);
  const loadProfile = useAuthStore((state) => state.loadProfile);

  useEffect(() => {
    if (!missing) {
      return;
    }
    void loadProfile();
    const subscription = AppState.addEventListener('change', (state) => {
      if (state === 'active') {
        void loadProfile();
      }
    });
    return () => subscription.remove();
  }, [missing, loadProfile]);
}

useAuthStore.subscribe(({ status, user }) => {
  if (status === 'signedOut') clearGroups();
  else if (user) setAccount(user.id);
});

// When the API layer finds the session is over (refresh token revoked or expired),
// switch to signed-out; the router guard then shows the sign-in screen.
setSessionExpiredHandler(() => {
  useAuthStore.setState(SIGNED_OUT);
});
