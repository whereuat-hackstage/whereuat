import { router } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, Text } from 'react-native';

import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { colors } from '@/components/ui/theme';
import { useLocationPermission } from '@/features/location/permissions';
import { locationSharing } from '@/features/location/sharing';

/**
 * Asks for location in two steps, each with its own explanation (issue #14): first "while
 * using the app", then "all the time". Android 11+ and iOS only allow this order.
 */
export default function ShareLocationScreen() {
  const foreground = useLocationPermission((state) => state.foreground);
  const canAskAgain = useLocationPermission((state) => state.canAskAgain);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const askingBackground = foreground === 'granted';

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await action();
      await locationSharing.start();
      const state = useLocationPermission.getState();
      // Done once background was answered, or foreground was refused for good.
      if (state.background !== 'undetermined' || state.foreground === 'denied') {
        finish();
      }
    } catch {
      setError('Couldn’t ask for location access. Check your device settings.');
    } finally {
      setBusy(false);
    }
  }

  function finish() {
    useLocationPermission.getState().dismiss();
    router.replace('/');
  }

  const { requestForeground, requestBackground, openSettings } = useLocationPermission.getState();

  return (
    <Screen
      title={askingBackground ? 'Keep sharing in the background' : 'Share your location'}
      subtitle={
        askingBackground
          ? 'So your friends can still find you when your phone is in your pocket. ' +
            'Choose “Allow all the time” on the next screen.'
          : 'Your groups see you on the festival map. WhereUAt sends your position every ' +
            '5 seconds while you are signed in, and stops when you log out.'
      }
    >
      {!askingBackground && !canAskAgain ? (
        <>
          <Text style={styles.info}>Location is turned off for WhereUAt in your settings.</Text>
          <Button title="Open settings" onPress={() => void openSettings()} />
        </>
      ) : (
        <Button
          title={askingBackground ? 'Allow in the background' : 'Allow location'}
          loading={busy}
          onPress={() => void run(askingBackground ? requestBackground : requestForeground)}
        />
      )}
      <Message text={error} />
      <Button title="Not now" variant="link" onPress={finish} />
    </Screen>
  );
}

const styles = StyleSheet.create({
  info: { color: colors.textMuted, fontSize: 15 },
});
