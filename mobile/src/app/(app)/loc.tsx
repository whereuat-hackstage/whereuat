import { Redirect, router, useLocalSearchParams } from 'expo-router';
import { useEffect, useState } from 'react';

import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { sharedGroup } from '@/features/sms/actions';
import { parseLocation, type SmsLocation } from '@/features/sms/contract';
import { useSmsPins } from '@/features/sms/store';

/** A location link from an SMS (`whereuat://loc?…`): pins it on the map of a group we share with the sender. */
export default function SmsLocationScreen() {
  const params = useLocalSearchParams();
  // Once: the link is read when it opens, not again on every render.
  const [result] = useState((): { location: SmsLocation; groupId: string } | { error: string } => {
    const location = parseLocation(params);
    if (!location) return { error: 'invalid' };
    const groupId = sharedGroup(location.from);
    return groupId ? { location, groupId } : { error: 'stranger' };
  });
  // Pinned after rendering: the map screen behind us subscribes to the pins.
  useEffect(() => {
    if ('groupId' in result) useSmsPins.getState().add(result.location);
  }, [result]);

  if ('groupId' in result) {
    const { location, groupId } = result;
    return (
      <Redirect
        href={{
          pathname: '/map',
          params: { group: groupId, at: `${location.lat},${location.lng}` },
        }}
      />
    );
  }
  return (
    <Screen title="Location from SMS">
      <Message
        text={
          result.error === 'stranger'
            ? 'This location is from someone who isn’t in your groups, or your groups haven’t loaded on this phone yet. Open them once while online.'
            : 'This location can’t be shown: the link is incomplete, more than a day old, or more than 5 km from the festival.'
        }
      />
      <Button title="Back to groups" onPress={() => router.replace('/')} />
    </Screen>
  );
}
