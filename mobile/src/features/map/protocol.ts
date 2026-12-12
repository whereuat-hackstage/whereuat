// Messages between the app and the map page in map-web/ (documented in map-web/README.md).
// The page imports these types too, so keep this file free of React Native imports.

import { type Place } from './places';

/** Sent by the page with `window.ReactNativeWebView.postMessage`. */
export type PageMessage =
  | { type: 'ready' }
  | { type: 'error'; message: string }
  | { type: 'placeTapped'; place: Place }
  | { type: 'selectionCleared' };

/** Sent by the app with `injectJavaScript`, received by `window.whereuat.receive`. */
export type AppMessage = { type: 'clearSelection' };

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

/** JavaScript for `WebView.injectJavaScript` that delivers `message` to the page. */
export function toPageScript(message: AppMessage): string {
  return `window.whereuat && window.whereuat.receive(${JSON.stringify(message)}); true;`;
}
