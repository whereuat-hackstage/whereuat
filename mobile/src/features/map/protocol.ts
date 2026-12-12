// Messages between the app and the map page in map-web/ (documented in map-web/README.md).
// The page imports these types too, so keep this file free of React Native imports.

/** Sent by the page with `window.ReactNativeWebView.postMessage`. */
export type PageMessage = { type: 'ready' } | { type: 'error'; message: string };

export function parsePageMessage(data: string): PageMessage | null {
  try {
    const message: unknown = JSON.parse(data);
    if (typeof message === 'object' && message !== null && 'type' in message) {
      return message as PageMessage;
    }
  } catch {
    // Not JSON: ignore it.
  }
  return null;
}
