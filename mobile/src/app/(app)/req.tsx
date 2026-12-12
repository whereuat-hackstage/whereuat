import { router, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, Text } from 'react-native';

import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { colors } from '@/components/ui/theme';
import { sendMyLocation } from '@/features/sms/actions';
import { parseRequest } from '@/features/sms/contract';
import { useGroups } from '@/groups/store';

/** A location request from an SMS (`whereuat://req?from=…`): answer with our position, or don't. */
export default function SmsRequestScreen() {
  const params = useLocalSearchParams();
  const request = parseRequest(params);
  const contact = useGroups((state) => (request ? state.contacts[request.from] : undefined));
  const [sending, setSending] = useState(false);

  if (!contact) {
    return (
      <Screen title="Location request">
        <Message
          text={
            request
              ? 'This request is from someone who isn’t in your groups, or your groups haven’t loaded on this phone yet.'
              : 'This request link is incomplete.'
          }
        />
        <Button title="Back to groups" onPress={() => router.replace('/')} />
      </Screen>
    );
  }
  return (
    <Screen title="Location request">
      <Text style={styles.text}>{contact.name} is asking where you are.</Text>
      <Text style={styles.muted}>
        Messages opens with your position addressed to them. Nothing is sent until you press Send.
      </Text>
      <Button
        title="Send my location"
        loading={sending}
        onPress={() => {
          setSending(true);
          void sendMyLocation(contact).finally(() => {
            setSending(false);
            router.replace('/');
          });
        }}
      />
      <Button variant="link" title="Decline" onPress={() => router.replace('/')} />
    </Screen>
  );
}

const styles = StyleSheet.create({
  text: { color: colors.text, fontSize: 18, fontWeight: '600' },
  muted: { color: colors.textMuted, fontSize: 15, lineHeight: 22 },
});
