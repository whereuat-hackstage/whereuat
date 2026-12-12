import { z } from 'zod';
import { create } from 'zustand';

/** One entry of a `/user/queue/locations` frame (backend LocationUpdate, design §8.1). */
const locationUpdateSchema = z.object({
  groupIds: z.array(z.string()),
  userId: z.string(),
  lat: z.number(),
  lng: z.number(),
  acc: z.number().nullish(),
  bat: z.number().nullish(),
  /** Server time of the fix, epoch seconds. */
  ts: z.number(),
  /** `ble`: relayed by a phone nearby that heard the member's Bluetooth beacon (design §8.8). */
  src: z.string().nullish(),
});

const framesSchema = z.array(locationUpdateSchema);

export type LivePosition = {
  lat: number;
  lng: number;
  /** Accuracy in metres and battery 0–100, when the phone reported them. */
  acc: number | null;
  bat: number | null;
  /** Server time of the fix, epoch seconds. */
  ts: number;
  /** The member's phone is offline; a phone nearby heard it over Bluetooth. */
  relayed: boolean;
};

type LiveState = {
  /** Group whose map is open, or null. Updates for other groups are ignored. */
  groupId: string | null;
  /** Latest position per member (user id), other members only. */
  positions: Record<string, LivePosition>;
  watch: (groupId: string) => void;
  unwatch: () => void;
  /** Applies a snapshot or a live batch; both arrive on the same queue, in the same shape. */
  apply: (frame: unknown) => void;
};

export const useLivePositions = create<LiveState>()((set, get) => ({
  groupId: null,
  positions: {},

  watch(groupId) {
    if (get().groupId !== groupId) {
      set({ groupId, positions: {} });
    }
  },

  unwatch() {
    set({ groupId: null, positions: {} });
  },

  apply(frame) {
    const { groupId, positions } = get();
    const parsed = framesSchema.safeParse(frame);
    if (!groupId || !parsed.success) {
      return;
    }
    const next = { ...positions };
    for (const update of parsed.data) {
      const current = next[update.userId];
      // Batches can arrive out of order around a reconnect: keep the newest fix.
      if (update.groupIds.includes(groupId) && (!current || current.ts <= update.ts)) {
        next[update.userId] = {
          lat: update.lat,
          lng: update.lng,
          acc: update.acc ?? null,
          bat: update.bat ?? null,
          ts: update.ts,
          relayed: update.src === 'ble',
        };
      }
    }
    set({ positions: next });
  },
}));
