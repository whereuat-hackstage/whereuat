import { Client, type IMessage, type StompSubscription } from '@stomp/stompjs';

import { withAccessToken } from '@/api/client';
import { ApiError, isApiError } from '@/api/errors';
import { env } from '@/lib/env';

/**
 * The app's single STOMP connection to the backend (design §8). Shared by every feature:
 * location sending (#14) publishes through it, the live map (#13) subscribes through it.
 *
 * - Connects to `/ws` with `Authorization: Bearer <access token>` in the CONNECT frame.
 * - Heartbeats every 20 s both ways, like the server.
 * - Reconnects with exponential backoff (1 s → 30 s) plus jitter, so thousands of phones
 *   don't all reconnect in the same second after a server restart.
 * - Takes a fresh access token before every (re)connect, refreshing it if needed.
 * - Re-subscribes everything after a reconnect; features don't have to care.
 */

const HEARTBEAT_MS = 20_000;
const MIN_BACKOFF_MS = 1_000;
const MAX_BACKOFF_MS = 30_000;
const STOP_TIMEOUT_MS = 2_000;

type Listener = (body: unknown) => void;

/** `ws://host:8080/ws` from EXPO_PUBLIC_WS_URL, or derived from the API URL. */
const WS_URL = env.wsUrl ?? `${env.apiUrl.replace(/^http/, 'ws')}/ws`;

let client: Client | null = null;
/** Connection attempts since the last successful CONNECT; drives the backoff. */
let failedAttempts = 0;
/** False only for the first attempt after start(), which doesn't wait. */
let retrying = false;
/** Access token the server refused on CONNECT; the next attempt refreshes instead of reusing it. */
let rejectedToken: string | null = null;
let currentToken: string | null = null;

/** What features asked for: destination → listeners. Survives reconnects. */
const listeners = new Map<string, Set<Listener>>();
/** Live STOMP subscriptions of the current connection. */
const active = new Map<string, StompSubscription>();

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Exponential backoff with jitter: 50–100 % of 1 s, 2 s, 4 s … capped at 30 s. */
function backoffMs(attempt: number): number {
  const base = Math.min(MAX_BACKOFF_MS, MIN_BACKOFF_MS * 2 ** (attempt - 1));
  return base / 2 + Math.random() * (base / 2);
}

/** Access token for CONNECT. Never reuses a token the server already refused. */
function tokenForConnect(): Promise<string> {
  return withAccessToken((token) => {
    if (token === rejectedToken) {
      // Looks like a 401 to withAccessToken, which then refreshes the tokens and retries.
      return Promise.reject(new ApiError('UNAUTHORIZED', 401));
    }
    return Promise.resolve(token);
  });
}

function deliver(destination: string, message: IMessage): void {
  let body: unknown;
  try {
    body = JSON.parse(message.body);
  } catch {
    return;
  }
  listeners.get(destination)?.forEach((listener) => listener(body));
}

function subscribeOnServer(stomp: Client, destination: string): void {
  if (!active.has(destination)) {
    active.set(
      destination,
      stomp.subscribe(destination, (message) => deliver(destination, message)),
    );
  }
}

function createClient(): Client {
  const stomp = new Client({
    brokerURL: WS_URL,
    heartbeatIncoming: HEARTBEAT_MS,
    heartbeatOutgoing: HEARTBEAT_MS,
    // stompjs' own retry has no jitter: keep it minimal and wait in beforeConnect instead.
    reconnectDelay: 1,
    connectionTimeout: 10_000,
    // Needed in React Native: its WebSocket mangles text frames containing NULL bytes.
    forceBinaryWSFrames: true,
    appendMissingNULLonIncoming: true,

    // Called by stompjs before every connection attempt, including reconnects.
    beforeConnect: async (self) => {
      if (retrying) {
        await sleep(backoffMs(failedAttempts + 1));
      }
      retrying = true;
      failedAttempts += 1;
      try {
        currentToken = await tokenForConnect();
        self.connectHeaders = { Authorization: `Bearer ${currentToken}` };
      } catch (error) {
        // Never fall back to a previous token: without a fresh one this attempt has no
        // credentials, the server refuses it, and the next attempt tries again.
        currentToken = null;
        self.connectHeaders = {};
        if (isApiError(error) && error.status === 401) {
          // The session is over (the auth store logs out too): stop trying.
          void self.deactivate();
        }
        // Offline or server trouble: this attempt fails and the next one tries again.
      }
    },

    onConnect: () => {
      failedAttempts = 0;
      rejectedToken = null;
      active.clear();
      for (const destination of listeners.keys()) {
        subscribeOnServer(stomp, destination);
      }
    },

    onStompError: (frame) => {
      // The server refuses CONNECT with an ERROR frame whose message is the error code.
      if (frame.headers.message?.includes('UNAUTHORIZED')) {
        rejectedToken = currentToken;
      }
      if (__DEV__) console.warn('[stomp] error', frame.headers.message);
    },

    onWebSocketClose: () => {
      // Subscriptions die with the socket; onConnect recreates them.
      active.clear();
    },
  });
  return stomp;
}

export const realtime = {
  /** Opens the connection (no-op if already open or opening). Call after sign-in. */
  start(): void {
    if (!client) {
      client = createClient();
      retrying = false;
    }
    client.activate();
  },

  /** Closes the connection and stops reconnecting. Call on sign-out. */
  async stop(): Promise<void> {
    const stomp = client;
    client = null;
    failedAttempts = 0;
    retrying = false;
    rejectedToken = null;
    currentToken = null;
    active.clear();
    if (stomp) {
      // Polite DISCONNECT, but don't let a dead network hold up logout for long.
      await Promise.race([stomp.deactivate(), sleep(STOP_TIMEOUT_MS)]);
      if (stomp.active) {
        await stomp.deactivate({ force: true });
      }
    }
  },

  isConnected(): boolean {
    return client?.connected ?? false;
  },

  /**
   * Sends a JSON message. Returns false when not connected: the message is dropped, not
   * queued, because for locations only the newest one matters.
   */
  publish(destination: string, body: unknown): boolean {
    if (!client?.connected) {
      return false;
    }
    client.publish({ destination, body: JSON.stringify(body) });
    return true;
  },

  /**
   * Listens to a destination, e.g. `/user/queue/locations` or `/topic/group.{id}`.
   * Kept across reconnects. Returns the function that stops listening; the server
   * subscription ends when the last listener of a destination stops.
   */
  subscribe(destination: string, listener: Listener): () => void {
    let set = listeners.get(destination);
    if (!set) {
      set = new Set();
      listeners.set(destination, set);
    }
    set.add(listener);
    if (client?.connected) {
      subscribeOnServer(client, destination);
    }

    return () => {
      const current = listeners.get(destination);
      current?.delete(listener);
      if (current?.size === 0) {
        listeners.delete(destination);
        if (client?.connected) {
          active.get(destination)?.unsubscribe();
        }
        active.delete(destination);
      }
    };
  },
};
