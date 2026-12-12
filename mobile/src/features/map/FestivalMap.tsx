import { useState } from 'react';
import { ActivityIndicator, StyleSheet, Text, View } from 'react-native';
import { WebView, type WebViewMessageEvent } from 'react-native-webview';

import mapPage from './mapPage.generated';
import { parsePageMessage } from './protocol';

type Status = { kind: 'loading' } | { kind: 'ready' } | { kind: 'failed'; message: string };

// Gives the page a normal https origin instead of about:blank, for the blob URL of MapLibre's worker.
const PAGE_BASE_URL = 'https://map.whereuat.local/';

/** The festival map: a MapLibre page bundled in the app (map-web/), shown in a WebView. */
export function FestivalMap() {
  const [status, setStatus] = useState<Status>({ kind: 'loading' });

  function onMessage(event: WebViewMessageEvent) {
    const message = parsePageMessage(event.nativeEvent.data);
    switch (message?.type) {
      case 'ready':
        setStatus({ kind: 'ready' });
        break;
      case 'error':
        // Once the map is up, errors are usually single tiles failing: log them, keep the map.
        console.warn('[map]', message.message);
        setStatus((current) =>
          current.kind === 'ready' ? current : { kind: 'failed', message: message.message },
        );
        break;
    }
  }

  return (
    <View style={styles.container}>
      <WebView
        style={styles.webView}
        source={{ html: mapPage, baseUrl: PAGE_BASE_URL }}
        originWhitelist={['*']}
        onMessage={onMessage}
        onError={(event) => setStatus({ kind: 'failed', message: event.nativeEvent.description })}
        webviewDebuggingEnabled={__DEV__}
      />
      {status.kind !== 'ready' && (
        <View style={styles.overlay} pointerEvents="none">
          {status.kind === 'loading' ? (
            <ActivityIndicator size="large" />
          ) : (
            <Text style={styles.error}>Map failed to load: {status.message}</Text>
          )}
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1 },
  webView: { flex: 1 },
  overlay: {
    ...StyleSheet.absoluteFill,
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  error: { textAlign: 'center' },
});
