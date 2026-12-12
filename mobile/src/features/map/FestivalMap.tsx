import { type ReactNode, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, StyleSheet, Text, View } from 'react-native';
import { WebView, type WebViewMessageEvent } from 'react-native-webview';

import { loadMapPage } from './mapPage';
import { PlaceCard } from './PlaceCard';
import { type Place } from './places';
import {
  type AppMessage,
  type HeatCell,
  type MemberPin,
  parsePageMessage,
  toPageScript,
  type ViewMode,
} from './protocol';
import { ViewModeButton } from './ViewModeButton';

type Status = { kind: 'loading' } | { kind: 'ready' } | { kind: 'failed'; message: string };

// Gives the page a normal https origin instead of about:blank, for the blob URL of MapLibre's worker.
const PAGE_BASE_URL = 'https://map.whereuat.local/';

type FestivalMapProps = {
  /** Group members to show as live dots (#13). Omit for the plain festival map. */
  members?: MemberPin[];
  /** Festival heatmap cells (#30), drawn on the ground under the model. */
  heatmap?: HeatCell[];
  /** Centres the map here; a new object (even with the same coordinates) centres again. */
  focus?: { lat: number; lng: number } | null;
  /** Overlays drawn above the map, e.g. the member list. */
  children?: ReactNode;
};

/** The festival map: a MapLibre page bundled in the app (map-web/), shown in a WebView. */
export function FestivalMap({ members, heatmap, focus, children }: FestivalMapProps) {
  const webView = useRef<Pick<WebView, 'injectJavaScript'> | null>(null);
  const [html, setHtml] = useState<string | null>(null);
  const [status, setStatus] = useState<Status>({ kind: 'loading' });
  const [selected, setSelected] = useState<Place | null>(null);
  // Follows the page: it reports every change, including tilting with two fingers.
  const [viewMode, setViewMode] = useState<ViewMode>('2d');

  useEffect(() => {
    let cancelled = false;
    loadMapPage()
      .then((page) => !cancelled && setHtml(page))
      .catch(
        (error: unknown) => !cancelled && setStatus({ kind: 'failed', message: String(error) }),
      );
    return () => {
      cancelled = true;
    };
  }, []);

  function sendToPage(message: AppMessage) {
    webView.current?.injectJavaScript(toPageScript(message));
  }

  // The page can only draw once it is ready. After that, members are sent again only when
  // their content changes: the parent builds a new array on every render.
  const ready = status.kind === 'ready';
  const membersJson = members ? JSON.stringify(members) : null;
  useEffect(() => {
    if (ready && membersJson !== null) {
      webView.current?.injectJavaScript(
        toPageScript({ type: 'setMembers', members: JSON.parse(membersJson) as MemberPin[] }),
      );
    }
  }, [ready, membersJson]);

  useEffect(() => {
    if (ready && heatmap) {
      webView.current?.injectJavaScript(toPageScript({ type: 'setHeatmap', cells: heatmap }));
    }
  }, [ready, heatmap]);

  useEffect(() => {
    if (ready && focus) {
      webView.current?.injectJavaScript(
        toPageScript({ type: 'focus', lat: focus.lat, lng: focus.lng }),
      );
    }
  }, [ready, focus]);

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
      case 'placeTapped':
        setSelected(message.place);
        break;
      case 'selectionCleared':
        setSelected(null);
        break;
      case 'viewModeChanged':
        setViewMode(message.mode);
        break;
    }
  }

  function closePlace() {
    setSelected(null);
    sendToPage({ type: 'clearSelection' });
  }

  return (
    <View style={styles.container}>
      {html !== null && (
        <WebView
          // WebView's typings default its props generic to `undefined`, which makes `WebView` (and
          // a RefObject of it) unusable as a type. A callback ref keeping only what we call works.
          ref={(instance) => {
            webView.current = instance;
          }}
          style={styles.webView}
          source={{ html, baseUrl: PAGE_BASE_URL }}
          originWhitelist={['*']}
          onMessage={onMessage}
          onError={(event) => setStatus({ kind: 'failed', message: event.nativeEvent.description })}
          webviewDebuggingEnabled={__DEV__}
        />
      )}
      {status.kind !== 'ready' && (
        <View style={styles.overlay} pointerEvents="none">
          {status.kind === 'loading' ? (
            <ActivityIndicator size="large" color="#f2f2f2" />
          ) : (
            <Text style={styles.error}>Map failed to load: {status.message}</Text>
          )}
        </View>
      )}
      {status.kind === 'ready' && (
        <ViewModeButton
          mode={viewMode}
          onPress={() => sendToPage({ type: 'setViewMode', mode: viewMode === '2d' ? '3d' : '2d' })}
        />
      )}
      {status.kind === 'ready' && children}
      {selected && <PlaceCard place={selected} onClose={closePlace} />}
    </View>
  );
}

const styles = StyleSheet.create({
  // Matches the map's dark background while the page loads.
  container: { flex: 1, backgroundColor: '#0e0e0e' },
  webView: { flex: 1, backgroundColor: '#0e0e0e' },
  overlay: {
    ...StyleSheet.absoluteFill,
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  error: { textAlign: 'center', color: '#f2f2f2' },
});
