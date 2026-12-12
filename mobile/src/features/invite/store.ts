import { create } from 'zustand';

// Keep the invitation through sign-in and email verification, never in persistent storage.
export const useInvite = create<{
  pending: string | null;
  remember: (code: string) => void;
  clear: () => void;
}>((set) => ({
  pending: null,
  remember: (pending) => set({ pending }),
  clear: () => set({ pending: null }),
}));
