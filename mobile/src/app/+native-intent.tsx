import { invitePath } from '@/features/invite/contract';

export function redirectSystemPath({ path }: { path: string; initial: boolean }) {
  return invitePath(path);
}
