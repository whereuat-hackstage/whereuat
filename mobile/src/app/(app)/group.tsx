import { useMutation, useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { router, useLocalSearchParams, useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { ActivityIndicator, Alert, AppState, Share, StyleSheet, Text, View } from 'react-native';
import { Button } from '@/components/ui/button';
import { Screen } from '@/components/ui/screen';
import { colors, radius, spacing } from '@/components/ui/theme';
import { groupsApi, link, type Group } from '@/groups/api';
import {
  cache,
  forget,
  loadQr,
  refreshDetails,
  refreshGroups,
  saveGroup,
  useGroups,
} from '@/groups/store';

function Invite({ group }: { group: Group }) {
  const [failed, setFailed] = useState(false);
  const qr = useQuery({
    queryKey: ['groups', 'qr', group.id, group.joinCode],
    queryFn: () => loadQr(group),
    retry: false,
    gcTime: 0,
    networkMode: 'always',
  });
  async function share() {
    try {
      await Share.share({ message: link(group.joinCode) });
    } catch {
      Alert.alert('Couldn’t share the invite. Please try again.');
    }
  }
  return (
    <>
      {qr.isFetching ? (
        <ActivityIndicator color={colors.primary} />
      ) : failed || qr.isError ? (
        <View>
          <Text style={styles.muted}>QR unavailable. You can still share the invite link.</Text>
          <Button
            variant="link"
            title="Retry QR"
            onPress={() => {
              cache.invalidate(group.id);
              setFailed(false);
              void qr.refetch();
            }}
          />
        </View>
      ) : qr.data ? (
        <View style={styles.frame}>
          <Image
            style={styles.image}
            cachePolicy="none"
            source={{ uri: qr.data }}
            accessibilityLabel="Group invitation QR code"
            onError={() => setFailed(true)}
          />
        </View>
      ) : null}
      <Button title="Share invite link" onPress={() => void share()} />
    </>
  );
}
function confirm(title: string, message: string, label: string, action: () => void) {
  Alert.alert(title, message, [
    { text: 'Cancel', style: 'cancel' },
    { text: label, style: 'destructive', onPress: action },
  ]);
}
export default function GroupScreen() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const group = useGroups((s) => s.groups.find((g) => g.id === id));
  const account = useGroups((s) => s.account);
  const details = useQuery({
    queryKey: ['groups', 'members', id],
    enabled: !!group,
    queryFn: () => refreshDetails(id),
    retry: false,
    staleTime: 0,
  });
  const { refetch } = details;
  useFocusEffect(
    useCallback(() => {
      const subscription = AppState.addEventListener('change', (state) => {
        if (state === 'active' && useGroups.getState().groups.some((g) => g.id === id))
          void refetch();
      });
      return () => subscription.remove();
    }, [id, refetch]),
  );
  const action = useMutation({
    mutationFn: async (target: string) => {
      if (target === 'rotate') await saveGroup(groupsApi.rotate(id));
      else {
        await groupsApi.remove(id, target);
        if (target === account) {
          forget(id);
          if (router.canGoBack()) router.back();
          else router.replace('/');
          return;
        }
      }
      await refetch();
    },
  });
  if (!group)
    return (
      <Screen title="Group unavailable">
        <Button title="Back to groups" onPress={() => router.replace('/')} />
      </Screen>
    );
  const owner = account === group.ownerId;
  return (
    <Screen title={group.name} subtitle="Friends can scan this code to join.">
      {group.joinCode ? (
        <Invite key={group.joinCode} group={group} />
      ) : (
        <Button
          title="Refresh invite"
          onPress={() => void refreshGroups().catch(() => Alert.alert('Unable to refresh'))}
        />
      )}
      {owner && (
        <Button
          title="Replace invite code"
          variant="link"
          disabled={action.isPending}
          onPress={() =>
            confirm(
              'Replace invite code?',
              'The old QR code and link will stop working.',
              'Replace',
              () => action.mutate('rotate'),
            )
          }
        />
      )}
            <Button
        title="Open map"
        onPress={() => router.push({ pathname: '/map', params: { group: group.id } })}
      />
      <Text style={styles.heading}>
        Members · {details.data?.members.length ?? group.memberCount}
      </Text>
      {details.isLoading && <ActivityIndicator />}
      {details.isError && (
        <Button title="Reload members" variant="link" onPress={() => void refetch()} />
      )}
      {details.data?.members.map((m) => (
        <View key={m.userId} style={styles.row}>
          <Text style={styles.name}>
            {m.username}
            {m.userId === account ? ' (you)' : ''}
          </Text>
          {m.userId === group.ownerId ? (
            <Text style={styles.muted}>Owner</Text>
          ) : owner ? (
            <Button
              title="Remove"
              variant="link"
              disabled={action.isPending}
              onPress={() =>
                confirm(
                  'Remove ' + m.username + '?',
                  'They will lose access to this group.',
                  'Remove',
                  () => action.mutate(m.userId),
                )
              }
            />
          ) : null}
        </View>
      ))}
      {action.isError && (
        <Text style={{ color: colors.danger }}>
          Couldn’t update the group. Refresh and try again.
        </Text>
      )}
      {account && (
        <Button
          title="Leave group"
          variant="link"
          loading={action.isPending}
          onPress={() =>
            confirm(
              'Leave ' + group.name + '?',
              'Your saved QR will be removed. You’ll need an invite to rejoin.',
              'Leave',
              () => action.mutate(account),
            )
          }
        />
      )}
      <Button
        title="Back to groups"
        variant="link"
        onPress={() => (router.canGoBack() ? router.back() : router.replace('/'))}
      />
    </Screen>
  );
}
const styles = StyleSheet.create({
  frame: {
    alignSelf: 'center',
    width: '100%',
    maxWidth: 276,
    aspectRatio: 1,
    backgroundColor: 'white',
    padding: spacing.sm,
    borderRadius: radius.lg,
  },
  image: { flex: 1 },
  heading: { color: colors.text, fontSize: 19, fontWeight: '700' },
  name: { flex: 1, color: colors.text, fontSize: 16 },
  muted: { color: colors.textMuted, fontSize: 15 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    minHeight: 42,
    borderBottomWidth: 1,
    borderBottomColor: colors.border,
  },
});
