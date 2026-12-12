import { useQuery } from '@tanstack/react-query';
import { router, useIsFocused, useLocalSearchParams } from 'expo-router';
import { useEffect } from 'react';
import { ActivityIndicator } from 'react-native';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { colors } from '@/components/ui/theme';
import { useAuthStore } from '@/features/auth/store';
import { createJoin, joinError, validCode } from '@/features/invite/contract';
import { useInvite } from '@/features/invite/store';
import { MAX_GROUPS } from '@/groups/create';
import { joinGroup, useGroups } from '@/groups/store';
import { queryClient } from '@/lib/query-client';

const join = createJoin(joinGroup);

// Public route: the protected app routes are unavailable until sign-in finishes.
export default function InviteScreen() {
  const { code } = useLocalSearchParams<{ code: string }>();
  const status = useAuthStore((s) => s.status);
  const account = useGroups((s) => s.account);
  const valid = validCode(code);
  const focused = useIsFocused();
  const canJoin = focused && valid && status === 'signedIn';
  const profile = useQuery({
    queryKey: ['groups', 'invite-profile'],
    enabled: canJoin && !account,
    queryFn: async () => {
      await useAuthStore.getState().loadProfile();
      if (!useGroups.getState().account) throw new Error('Profile unavailable');
      return true;
    },
    retry: false,
    gcTime: 0,
    networkMode: 'always',
  });
  const result = useQuery({
    // Membership refreshes invalidate ['groups']. Never replay a join on those events.
    queryKey: ['invite-join', account, code],
    queryFn: async () => (await join(code, account ?? '')).id,
    enabled: canJoin && !!account,
    retry: false,
    networkMode: 'always',
    gcTime: 0,
    staleTime: Infinity,
    refetchOnReconnect: false,
    refetchOnWindowFocus: false,
  });
  useEffect(() => {
    if (!focused || !valid) return;
    const invites = useInvite.getState();
    if (status === 'signedOut') {
      invites.remember(code);
      router.replace('/sign-in');
    } else if (status === 'signedIn') {
      invites.clear();
      if (result.data) {
        void queryClient.invalidateQueries({ queryKey: ['groups', 'list'] });
        router.replace({ pathname: '/group', params: { id: result.data } });
      }
    }
  }, [code, status, valid, focused, result.data]);

  const error = isApiError(result.error) ? result.error.code : 'UNKNOWN_ERROR';
  const missingProfile = !account && profile.isError;
  if (!valid || result.isError || missingProfile)
    return (
      <Screen title="Can’t join group">
        <Message
          text={
            missingProfile
              ? 'Couldn’t load your profile. Please try again.'
              : valid
                ? joinError(error, MAX_GROUPS)
                : 'This invitation link is invalid. Ask for a new one.'
          }
        />
        {valid && status === 'signedIn' && error !== 'JOIN_CODE_NOT_FOUND' && (
          <Button
            title="Try again"
            onPress={() => void (missingProfile ? profile.refetch() : result.refetch())}
          />
        )}
        {status === 'signedIn' && (
          <Button
            title="Try another invitation"
            variant="link"
            onPress={() => router.replace('/scan')}
          />
        )}
        <Button
          title="Close"
          variant="link"
          onPress={() => router.replace(status === 'signedIn' ? '/' : '/sign-in')}
        />
      </Screen>
    );
  return (
    <Screen title="Joining group…">
      <ActivityIndicator color={colors.primary} />
    </Screen>
  );
}
