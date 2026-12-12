// Messages between the app and the map page in map-web/ (documented in map-web/README.md).
// The page imports these types too, so keep this file free of React Native imports.

import { type Place } from './places';

/** `2d`: flat, north up. `3d`: tilted. */
export type ViewMode = '2d' | '3d';

/** Sent by the page with `window.ReactNativeWebView.postMessage`. */
export type PageMessage =
  | { type: 'ready' }
  | { type: 'error'; message: string }
  | { type: 'placeTapped'; place: Place }
  | { type: 'selectionCleared' }
  | { type: 'viewModeChanged'; mode: ViewMode };

/**
 * A person on the live map (#13). `me`: our own position, drawn blue. `sms`: a position they
 * texted us, drawn amber, its age in the name. `stale`: no update for a while, drawn grey.
 */
export type MemberPin = {
  id: string;
  name: string;
  lat: number;
  lng: number;
  me: boolean;
  stale: boolean;
  sms: boolean;
};

/** Sent by the app with `injectJavaScript`, received by `window.whereuat.receive`. */
export type AppMessage =
  | { type: 'clearSelection' }
  | { type: 'setViewMode'; mode: ViewMode }
  | { type: 'setMembers'; members: MemberPin[] }
  | { type: 'focus'; lat: number; lng: number };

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
