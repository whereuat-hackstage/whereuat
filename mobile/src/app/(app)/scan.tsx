import { CameraView, useCameraPermissions } from 'expo-camera';
import { router, useFocusEffect } from 'expo-router';
import { useCallback, useRef, useState } from 'react';
import { ActivityIndicator, AppState, Linking, StyleSheet, Text, View } from 'react-native';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { colors, spacing } from '@/components/ui/theme';
import { scanCode } from '@/features/invite/contract';

export default function ScanScreen() {
  const [permission, request, check] = useCameraPermissions();
  const [active, setActive] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const locked = useRef(false);
  useFocusEffect(
    useCallback(() => {
      locked.current = false;
      setActive(AppState.currentState === 'active');
      const sub = AppState.addEventListener('change', (state) => {
        setActive(state === 'active');
        if (state === 'active') {
          void check()
            .then((response) => {
              if (response.granted && !locked.current) setError(null);
            })
            .catch(() => setError('Couldn’t check camera access. Check your device settings.'));
        }
      });
      return () => {
        sub.remove();
        locked.current = true;
        setActive(false);
      };
    }, [check]),
  );

  function scan({ data }: { data: string }) {
    if (locked.current || AppState.currentState !== 'active') return;
    locked.current = true;
    const code = scanCode(data);
    if (!code) {
      setError('That QR isn’t a WhereUAt group invitation. Ask a member to show their group QR.');
      return;
    }
    router.replace({ pathname: '/join/[code]', params: { code } });
  }
  return (
    <Screen
      title="Scan group QR"
      subtitle="Point your camera at a friend’s invitation. You’ll join automatically."
    >
      {!permission ? (
        <ActivityIndicator color={colors.primary} />
      ) : !permission.granted ? (
        <>
          <Text style={styles.info}>
            Camera access is needed to scan a QR. You can also open an invite link without using the
            camera.
          </Text>
          <Button
            title={permission.canAskAgain ? 'Allow camera access' : 'Open settings'}
            onPress={() =>
              void (permission.canAskAgain ? request() : Linking.openSettings()).catch(() =>
                setError('Couldn’t open camera permissions. Check your device settings.'),
              )
            }
          />
        </>
      ) : (
        <View style={styles.preview}>
          {active && !error && (
            <CameraView
              style={StyleSheet.absoluteFill}
              facing="back"
              barcodeScannerSettings={{ barcodeTypes: ['qr'] }}
              onBarcodeScanned={scan}
              onMountError={() =>
                setError('Camera unavailable. Close other camera apps and try again.')
              }
            />
          )}
          <View pointerEvents="none" style={styles.frame} />
        </View>
      )}
      <Message text={error} />
      {error && (
        <Button
          title="Try again"
          onPress={() => {
            locked.current = false;
            setError(null);
          }}
        />
      )}
      <Button
        title="Cancel"
        variant="link"
        onPress={() => (router.canGoBack() ? router.back() : router.replace('/'))}
      />
    </Screen>
  );
}
const styles = StyleSheet.create({
  info: { color: colors.textMuted, lineHeight: 22 },
  preview: {
    width: '100%',
    maxWidth: 380,
    alignSelf: 'center',
    aspectRatio: 1,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: colors.surface,
    borderRadius: spacing.lg,
    overflow: 'hidden',
  },
  frame: {
    width: '75%',
    aspectRatio: 1,
    borderRadius: spacing.md,
    borderWidth: 3,
    borderColor: colors.primary,
  },
});
