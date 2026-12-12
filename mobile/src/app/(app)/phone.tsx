import { useMutation } from '@tanstack/react-query';
import { router } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, Text } from 'react-native';

import { authApi } from '@/api/auth';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { colors } from '@/components/ui/theme';
import { useAuthStore } from '@/features/auth/store';
import { queryClient } from '@/lib/query-client';

function phoneError(error: unknown): string {
  if (isApiError(error, 'INVALID_PHONE'))
    return 'Enter the number with its country code, e.g. +40 712 345 678.';
  if (isApiError(error) && ['NETWORK_ERROR', 'TIMEOUT'].includes(error.code))
    return 'Couldn’t reach WhereUAt. Check your connection and try again.';
  return 'Couldn’t save the number. Please try again.';
}

/** Our phone number, for location by SMS when there's no data connection. */
export default function PhoneScreen() {
  const user = useAuthStore((state) => state.user);
  const [phone, setPhone] = useState(user?.phone ?? '+40 ');
  const save = useMutation({
    mutationFn: (value: string | null) => (value ? authApi.setPhone(value) : authApi.deletePhone()),
    onSuccess: (profile) => {
      useAuthStore.setState({ user: profile });
      setPhone(profile.phone ?? '+40 ');
      // Group members now carry the new number: refresh the cached copies.
      void queryClient.invalidateQueries({ queryKey: ['groups'] });
    },
  });

  return (
    <Screen
      title="Phone number"
      subtitle="When the festival network is down, your group can text you their location, or ask for yours."
    >
      <TextField
        label="Mobile number"
        keyboardType="phone-pad"
        autoComplete="tel"
        textContentType="telephoneNumber"
        value={phone}
        onChangeText={(text) => {
          setPhone(text);
          save.reset();
        }}
      />
      <Text style={styles.muted}>
        Members of your groups can see this number. It’s only used for texting locations, and you
        can remove it at any time.
      </Text>
      <Message text={save.isError ? phoneError(save.error) : null} />
      <Message
        tone="success"
        text={save.isSuccess ? (save.data.phone ? 'Saved.' : 'Number removed.') : null}
      />
      <Button
        title="Save"
        loading={save.isPending && save.variables !== null}
        disabled={!user || save.isPending}
        onPress={() => save.mutate(phone)}
      />
      {user?.phone && (
        <Button
          variant="link"
          title="Remove my number"
          disabled={save.isPending}
          onPress={() => save.mutate(null)}
        />
      )}
      {!user && (
        <Message text="Your profile hasn’t loaded yet. Connect to the internet to change your number." />
      )}
      <Button variant="link" title="Back" onPress={() => router.back()} />
    </Screen>
  );
}

const styles = StyleSheet.create({
  muted: { color: colors.textMuted, fontSize: 14, lineHeight: 20 },
});
