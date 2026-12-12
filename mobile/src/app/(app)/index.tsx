import { useMutation, useQuery } from '@tanstack/react-query';
import { router, useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { ActivityIndicator, AppState, Pressable, StyleSheet, Text, View } from 'react-native';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { colors, spacing, radius } from '@/components/ui/theme';
import { useAuthStore } from '@/features/auth/store';
import { groupsApi } from '@/groups/api';
import { createGroupError, MAX_GROUPS } from '@/groups/create';
import { refreshGroups, saveGroup, useGroups } from '@/groups/store';

function open(id: string) {
  router.push({ pathname: '/group', params: { id } });
}
export default function GroupsScreen() {
  const groups = useGroups((s) => s.groups);
  const atLimit = groups.length >= MAX_GROUPS;
  const account = useGroups((s) => s.account);
  const user = useAuthStore((s) => s.user);
  const signOut = useAuthStore((s) => s.signOut);
  const logout = useMutation({ mutationFn: signOut });
  const [name, setName] = useState('');
  const [creating, setCreating] = useState(false);
  const list = useQuery({
    queryKey: ['groups', 'list', account],
    queryFn: refreshGroups,
    enabled: !!account,
    retry: false,
  });
  const { refetch } = list;
  useFocusEffect(
    useCallback(() => {
      if (!account) return;
      void refetch();
      const subscription = AppState.addEventListener('change', (next) => {
        if (next === 'active') void refetch();
      });
      return () => subscription.remove();
    }, [refetch, account]),
  );
  const create = useMutation({
    mutationFn: () => saveGroup(groupsApi.create(name.trim())),
    onError: (error) => {
      if (isApiError(error, 'GROUP_LIMIT_REACHED')) void refetch();
    },
    onSuccess: (group) => {
      setName('');
      setCreating(false);
      open(group.id);
    },
  });
  return (
    <Screen
      title="Your groups"
      subtitle={user ? 'Signed in as @' + user.username : 'Saved on this device'}
    >
      {list.isFetching && <ActivityIndicator color={colors.primary} />}
      {list.isError && (
        <View>
          <Text style={styles.muted}>
            Couldn’t refresh groups. Saved invites still work offline.
          </Text>
          <Button variant="link" title="Try again" onPress={() => void refetch()} />
        </View>
      )}
      {!groups.length && list.isSuccess && (
        <Text style={styles.muted}>
          Create a group to bring your friends together. They can join by scanning your QR code.
        </Text>
      )}
      {groups.map((g) => (
        <Pressable
          accessibilityRole="button"
          key={g.id}
          onPress={() => open(g.id)}
          style={({ pressed }) => [styles.card, pressed && { opacity: 0.7 }]}
        >
          <View style={styles.avatar}>
            <Text style={styles.letter}>{Array.from(g.name)[0]?.toUpperCase()}</Text>
          </View>
          <View style={{ flex: 1 }}>
            <Text style={styles.title}>{g.name}</Text>
            <Text style={styles.muted}>
              {g.memberCount} {g.memberCount === 1 ? 'member' : 'members'}
              {account === g.ownerId ? '  ·  Owner' : ''}
            </Text>
          </View>
          <Text style={styles.letter}>›</Text>
        </Pressable>
      ))}
      <Button title="Join a group" onPress={() => router.push('/scan')} />
      {creating ? (
        <>
          <TextField
            label="Group name"
            autoCapitalize="words"
            placeholder="Festival crew"
            maxLength={40}
            value={name}
            onChangeText={(text) => {
              setName(text);
              if (create.isError && !atLimit) create.reset();
            }}
          />
          {create.isError && (
            <Text style={{ color: colors.danger }}>
              {createGroupError(isApiError(create.error) ? create.error : undefined)}
            </Text>
          )}
          <Button
            title="Create group"
            loading={create.isPending}
            disabled={!name.trim() || atLimit}
            onPress={() => create.mutate()}
          />
          <Button
            title="Cancel"
            disabled={create.isPending}
            variant="link"
            onPress={() => {
              setCreating(false);
              create.reset();
            }}
          />
        </>
      ) : (
        <Button
          title={atLimit ? `Group limit reached (${MAX_GROUPS})` : '＋  New group'}
          disabled={!account || atLimit}
          onPress={() => setCreating(true)}
        />
      )}
      <Button variant="link" title="Festival map" onPress={() => router.push('/map')} />
      <Button
        variant="link"
        title={user?.phone ? `Phone for SMS: ${user.phone}` : 'Add your phone for SMS'}
        onPress={() => router.push('/phone')}
      />
      <Button
        variant="link"
        title="Log out"
        loading={logout.isPending}
        onPress={() => logout.mutate()}
      />
    </Screen>
  );
}
const styles = StyleSheet.create({
  card: {
    backgroundColor: colors.surface,
    borderRadius: radius.lg,
    borderWidth: 1,
    borderColor: colors.border,
    padding: spacing.md,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
  },
  avatar: {
    width: 46,
    height: 46,
    backgroundColor: '#392038',
    borderRadius: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
  letter: { fontSize: 24, color: colors.primary, fontWeight: '700' },
  title: { color: colors.text, fontWeight: '600', fontSize: 18 },
  muted: { color: colors.textMuted, fontSize: 15, lineHeight: 22 },
});
