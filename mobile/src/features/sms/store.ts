import { create } from 'zustand';

import { useGroups } from '@/groups/store';

import { type SmsLocation } from './contract';

type SmsPinsState = {
  /** Latest position each member texted us, by user id. Kept in memory: the SMS itself stays in Messages. */
  pins: Record<string, SmsLocation>;
  /** Keeps the newer fix if one is already there; returns whether the pin changed. */
  add: (location: SmsLocation) => boolean;
};

export const useSmsPins = create<SmsPinsState>()((set, get) => ({
  pins: {},
  add(location) {
    const current = get().pins[location.from];
    if (current && current.t >= location.t) return false;
    set({ pins: { ...get().pins, [location.from]: location } });
    return true;
  },
}));

// Another account on this phone must not see the previous one's pins.
useGroups.subscribe((state, previous) => {
  if (state.account !== previous.account) useSmsPins.setState({ pins: {} });
});
