import { type PageMessage } from '../../src/features/map/protocol';

declare global {
  interface Window {
    // Injected by react-native-webview; missing when the page runs in a desktop browser.
    ReactNativeWebView?: { postMessage(data: string): void };
  }
}

export function send(message: PageMessage): void {
  if (window.ReactNativeWebView) {
    window.ReactNativeWebView.postMessage(JSON.stringify(message));
  } else {
    console.warn('[map → app]', message);
  }
}
