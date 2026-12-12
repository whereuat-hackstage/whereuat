import { useMutation } from '@tanstack/react-query';
import { StyleSheet, Text } from 'react-native';

import { Button } from '@/components/ui/button';
import { Screen } from '@/components/ui/screen';
import { colors } from '@/components/ui/theme';
import { useAuthStore } from '@/features/auth/store';

/** Placeholder home until the groups list (#11) replaces it. */
export default function HomeScreen() {
  const user = useAuthStore((state) => state.user);
  const signOut = useAuthStore((state) => state.signOut);
  const logout = useMutation({ mutationFn: signOut });

  return (
    <Screen title={user ? `Hi, ${user.username}` : 'Hi!'} subtitle={user?.email}>
      <Text style={styles.text}>You are logged in. Groups and the map come next.</Text>
      <Button title="Log out" onPress={() => logout.mutate()} loading={logout.isPending} />
    </Screen>
  );
}

const styles = StyleSheet.create({
  text: { color: colors.text, fontSize: 16 },
});
