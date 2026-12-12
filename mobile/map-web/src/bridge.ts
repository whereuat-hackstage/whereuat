import { type AppMessage, type PageMessage } from '../../src/features/map/protocol';

declare global {
  interface Window {
    // Injected by react-native-webview; missing when the page runs in a desktop browser.
    ReactNativeWebView?: { postMessage(data: string): void };
    // Called by the app through `injectJavaScript` (see `toPageScript` in protocol.ts).
    whereuat?: { receive(message: AppMessage): void };
  }
}

export function send(message: PageMessage): void {
  if (window.ReactNativeWebView) {
    window.ReactNativeWebView.postMessage(JSON.stringify(message));
  } else {
    console.warn('[map → app]', message);
  }
}

export function onAppMessage(handler: (message: AppMessage) => void): void {
  window.whereuat = { receive: handler };
}
