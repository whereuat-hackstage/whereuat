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
 * A person on the live map (#13). `me`: our own position, drawn blue. `stale`: no update for a
 * while, drawn grey.
 */
export type MemberPin = {
  id: string;
  name: string;
  lat: number;
  lng: number;
  me: boolean;
  stale: boolean;
};

/**
 * A festival heatmap cell from `GET /festival/heatmap` (#28): an H3 cell (resolution 11), its
 * centre and how many people were in it in the last 5 minutes (at least 3).
 */
export type HeatCell = {
  h3: string;
  lat: number;
  lng: number;
  people: number;
};

/** Sent by the app with `injectJavaScript`, received by `window.whereuat.receive`. */
export type AppMessage =
  | { type: 'clearSelection' }
  | { type: 'setViewMode'; mode: ViewMode }
  | { type: 'setMembers'; members: MemberPin[] }
  | { type: 'focus'; lat: number; lng: number }
  | { type: 'setHeatmap'; cells: HeatCell[] };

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
