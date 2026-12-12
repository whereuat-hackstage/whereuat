import AsyncStorage from '@react-native-async-storage/async-storage';
import { Directory, File, Paths } from 'expo-file-system';
import { create } from 'zustand';
import { createJSONStorage, persist } from 'zustand/middleware';
import { queryClient } from '@/lib/query-client';
import { isApiError } from '@/api/errors';
import { groupsApi, type Group, type Member } from './api';
import { createCache, type Entry } from './cache';

/** A member of one of our groups, kept on the device so location by SMS works offline. */
export type Contact = { name: string; phone: string | null; groupIds: string[] };
type State = {
  account: string | null;
  groups: Group[];
  index: Record<string, Entry>;
  /** By user id, ourselves included. Updated whenever group details load. */
  contacts: Record<string, Contact>;
};
const empty: State = { account: null, groups: [], index: {}, contacts: {} };
export const useGroups = create<State>()(
  persist(() => empty, {
    name: 'whereuat-groups-v1',
    storage: createJSONStorage(() => AsyncStorage),
    skipHydration: true,
  }),
);
const root = () => new Directory(Paths.document, 'qr');
function directory(id: string) {
  if (!/^[a-zA-Z0-9_-]+$/.test(id)) throw new Error('Invalid group');
  return new Directory(root(), id);
}
export const cache = createCache(
  {
    find({ id, joinCode }) {
      const entry = useGroups.getState().index[id];
      if (entry?.joinCode !== joinCode) return;
      const file = new File(directory(id), joinCode + '.png');
      return file.exists && file.size ? file.uri : undefined;
    },
    save({ id, joinCode }, bytes) {
      const dir = directory(id);
      dir.create({ intermediates: true, idempotent: true });
      const tmp = new File(dir, 'download.tmp');
      tmp.create({ overwrite: true });
      tmp.writeSync(bytes);
      const file = new File(dir, joinCode + '.png');
      if (file.exists) file.delete();
      tmp.moveSync(file);
      return file.uri;
    },
    remove(id) {
      try {
        const dir = id === undefined ? root() : directory(id);
        if (dir.exists) dir.delete();
      } catch {
        // The index was cleared first. Never block sign-out or log a secret path.
        console.warn('Could not remove local invitation files');
      }
    },
  },
  (id, entry) =>
    useGroups.setState((state) => {
      const index = { ...state.index };
      if (entry) index[id] = entry;
      else delete index[id];
      return { index };
    }),
);

let revision = 0;
let session = 0;
export function clearGroups() {
  session++;
  revision++;
  queryClient.removeQueries({ queryKey: ['groups'] });
  useGroups.setState(empty);
  cache.clear();
}

export function setAccount(account: string) {
  if (useGroups.getState().account !== account) {
    clearGroups();
    useGroups.setState({ account });
  }
}
function replace(groups: Group[]) {
  revision++;
  for (const old of useGroups.getState().groups) {
    if (!groups.some((g) => g.id === old.id && g.joinCode === old.joinCode))
      cache.invalidate(old.id);
  }
  useGroups.setState((state) => {
    // A group we've left: its members are no longer our contacts (unless we share another one).
    const ids = new Set(groups.map((g) => g.id));
    const contacts: Record<string, Contact> = {};
    for (const [userId, contact] of Object.entries(state.contacts ?? {})) {
      const groupIds = contact.groupIds.filter((g) => ids.has(g));
      if (groupIds.length) contacts[userId] = { ...contact, groupIds };
    }
    return { groups, contacts };
  });
}
export async function refreshGroups() {
  const start = revision;
  const groups = await groupsApi.list();
  if (start === revision) replace(groups);
  return groups;
}
export function forget(id: string) {
  replace(useGroups.getState().groups.filter((group) => group.id !== id));
  queryClient.removeQueries({ queryKey: ['groups', 'members', id] });
}
/** Replaces what we know about the group's members; people in no group of ours are dropped. */
function rememberMembers(groupId: string, members: Member[]) {
  useGroups.setState((state) => {
    const contacts: Record<string, Contact> = {};
    for (const [userId, contact] of Object.entries(state.contacts ?? {})) {
      const groupIds = contact.groupIds.filter((g) => g !== groupId);
      if (groupIds.length) contacts[userId] = { ...contact, groupIds };
    }
    for (const member of members) {
      contacts[member.userId] = {
        name: member.username,
        phone: member.phone ?? null,
        groupIds: [...(contacts[member.userId]?.groupIds ?? []), groupId],
      };
    }
    return { contacts };
  });
}
export async function refreshDetails(id: string) {
  const start = revision;
  const accountSession = session;
  const membership = useGroups.getState().groups.find((group) => group.id === id);
  try {
    const details = await groupsApi.details(id);
    if (start === revision) {
      const { members, ...group } = details;
      replace(
        useGroups
          .getState()
          .groups.map((g) => (g.id === id ? { ...group, memberCount: members.length } : g)),
      );
      rememberMembers(id, members);
    }
    return details;
  } catch (error) {
    if (session === accountSession && isApiError(error) && [403, 404].includes(error.status)) {
      const current = useGroups.getState().groups.find((group) => group.id === id);
      if (current && current === membership) forget(id);
      else if (current)
        await refreshGroups().catch(() => {
          // The membership changed during this request; retry on the next foreground refresh.
        });
    }
    throw error;
  }
}
export async function loadQr(group: Group) {
  if (!useGroups.getState().groups.some((g) => g.id === group.id && g.joinCode === group.joinCode))
    throw new Error('Group changed');
  return cache.load(group, groupsApi.image);
}
export async function saveGroup(request: Promise<Group>) {
  const accountSession = session;
  const group = await request;
  if (!useGroups.getState().account || session !== accountSession)
    throw new Error('Session changed');
  replace([group, ...useGroups.getState().groups.filter((g) => g.id !== group.id)]);
  void loadQr(group).catch(() => {
    /* The QR screen offers retry and link sharing. */
  });
  return group;
}
export const joinGroup = (code: string) => saveGroup(groupsApi.join(code));

// Entry point for the map subscription (#13). REST refresh also repairs missed events.
export function groupEvent(event: {
  type: 'member.left' | 'group.deleted' | 'group.joinCodeRotated';
  groupId: string;
  userId?: string;
}) {
  const { groupId: id, type } = event;
  if (
    type === 'group.deleted' ||
    (type === 'member.left' && event.userId === useGroups.getState().account)
  )
    forget(id);
  if (type === 'group.joinCodeRotated') {
    cache.invalidate(id);
    useGroups.setState((state) => ({
      groups: state.groups.map((g) => (g.id === id ? { ...g, joinCode: '' } : g)),
    }));
    revision++;
  }
  void queryClient.invalidateQueries({ queryKey: ['groups'] });
}
