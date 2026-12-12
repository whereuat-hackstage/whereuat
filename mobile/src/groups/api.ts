import { apiRequest, withAccessToken } from '@/api/client';
import { ApiError } from '@/api/errors';
import { env } from '@/lib/env';

export type Group = {
  id: string;
  name: string;
  ownerId: string;
  joinCode: string;
  memberCount: number;
  createdAt: string;
};
/** `phone`: E.164 or null; for location by SMS. Missing from servers older than that feature. */
export type Member = { userId: string; username: string; phone?: string | null };
export type Details = Omit<Group, 'memberCount'> & { members: Member[] };
export const link = (code: string) => 'whereuat://join/' + code;

export const groupsApi = {
  list: () => apiRequest<Group[]>('/me/groups'),
  details: (id: string) => apiRequest<Details>('/groups/' + id),
  create: (name: string) => apiRequest<Group>('/groups', { method: 'POST', body: { name } }),
  join: (code: string) =>
    apiRequest<Group>('/groups/join/' + encodeURIComponent(code), { method: 'POST' }),
  remove: (id: string, user: string) =>
    apiRequest<void>('/groups/' + id + '/members/' + encodeURIComponent(user), {
      method: 'DELETE',
    }),
  rotate: (id: string) => apiRequest<Group>('/groups/' + id + '/join-code', { method: 'POST' }),
  image: (code: string) =>
    withAccessToken(async (token) => {
      if (!env.qrUrl) throw new Error('QR service unavailable');
      const controller = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 15000);
      try {
        const response = await fetch(env.qrUrl.replace(/\/$/, '') + '/' + code + '?size=512', {
          headers: { Authorization: 'Bearer ' + token },
          signal: controller.signal,
        });
        if (!response.ok) throw new ApiError('QR_FAILED', response.status);
        const bytes = new Uint8Array(await response.arrayBuffer());
        if (![137, 80, 78, 71, 13, 10, 26, 10].every((v, i) => bytes[i] === v))
          throw new Error('Invalid PNG');
        return bytes;
      } finally {
        clearTimeout(timeout);
      }
    }),
};
