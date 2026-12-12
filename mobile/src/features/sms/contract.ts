// Location by SMS when there's no data connection: the links and texts two group members send each
// other. Pure functions, no React Native imports, so tests/sms.test.mjs can run them in Node.

/** A position someone texted us. `t`: when their phone got the fix, epoch seconds. */
export type SmsLocation = { lat: number; lng: number; acc: number | null; t: number; from: string };

/** Query parameters as expo-router hands them to a screen. */
export type Params = Record<string, string | string[] | undefined>;

// Backend user ids are UUIDs.
const USER_ID = /^[0-9a-f-]{36}$/i;
const FESTIVAL_CENTER = { lat: 43.964637, lng: 28.64339 };
/** Camping and parking are outside the fence: accept anything around the festival, not just inside it. */
const MAX_DISTANCE_FROM_FESTIVAL_M = 5_000;
/** A fix older than this isn't worth a pin; a little in the future allows for clock drift. */
const MAX_AGE_S = 24 * 3600;
const MAX_AHEAD_S = 10 * 60;

/** Spots everyone at the festival knows, from map-web/data/beach-please.geojson. [lng, lat] */
const LANDMARKS: { name: string; center: [number, number] }[] = [
  { name: 'Beach, Please! Stage', center: [28.6410413, 43.9636321] },
  { name: 'Essence Stage', center: [28.6462696, 43.9648469] },
  { name: 'Nibiru Arena', center: [28.6429879, 43.9630292] },
  { name: 'The Fool Stand-Up Comedy', center: [28.6443997, 43.9637451] },
  { name: 'Eclipse Music Spot', center: [28.6412939, 43.9654687] },
  { name: 'Domeniile Mitroi', center: [28.6457856, 43.9640227] },
  { name: 'The Bus', center: [28.6423265, 43.9651078] },
  { name: 'VIP Zone', center: [28.6405047, 43.9648919] },
  { name: 'Entrance (north)', center: [28.6411661, 43.9667095] },
  { name: 'Entrance (south-east)', center: [28.6449969, 43.9622194] },
];
/** Past this, "near <landmark>" would mislead: the message gives only the link. */
const MAX_LANDMARK_DISTANCE_M = 250;

/** Great-circle distance in metres (haversine). */
export function distanceMetres(aLat: number, aLng: number, bLat: number, bLng: number): number {
  const rad = Math.PI / 180;
  const dLat = (bLat - aLat) * rad;
  const dLng = (bLng - aLng) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 + Math.cos(aLat * rad) * Math.cos(bLat * rad) * Math.sin(dLng / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
}

export function nearestLandmark(lat: number, lng: number): { name: string; metres: number } | null {
  let best: { name: string; metres: number } | null = null;
  for (const { name, center } of LANDMARKS) {
    const metres = distanceMetres(lat, lng, center[1], center[0]);
    if (!best || metres < best.metres) best = { name, metres };
  }
  return best && best.metres <= MAX_LANDMARK_DISTANCE_M ? best : null;
}

/** Query parameters of a location link (`whereuat://loc?…`). Five decimals: about a metre. */
export function locationParams(location: SmsLocation): Record<string, string> {
  return {
    lat: location.lat.toFixed(5),
    lng: location.lng.toFixed(5),
    ...(location.acc !== null && { acc: String(Math.round(location.acc)) }),
    t: String(Math.round(location.t)),
    from: location.from,
  };
}

/** Query parameters of a request link (`whereuat://req?…`): "send me your location". */
export function requestParams(from: string): Record<string, string> {
  return { from };
}

function single(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

/** Checks a location link's parameters; null if anything is missing, malformed or implausible. */
export function parseLocation(params: Params, nowS = Date.now() / 1000): SmsLocation | null {
  const lat = Number(single(params.lat));
  const lng = Number(single(params.lng));
  const acc = single(params.acc);
  const t = Number(single(params.t));
  const from = single(params.from) ?? '';
  if (
    !Number.isFinite(lat) ||
    !Number.isFinite(lng) ||
    !Number.isFinite(t) ||
    !USER_ID.test(from)
  ) {
    return null;
  }
  if (
    distanceMetres(lat, lng, FESTIVAL_CENTER.lat, FESTIVAL_CENTER.lng) >
    MAX_DISTANCE_FROM_FESTIVAL_M
  ) {
    return null;
  }
  if (t < nowS - MAX_AGE_S || t > nowS + MAX_AHEAD_S) {
    return null;
  }
  const accuracy = acc === undefined ? null : Number(acc);
  return {
    lat,
    lng,
    acc: accuracy !== null && Number.isFinite(accuracy) && accuracy >= 0 ? accuracy : null,
    t,
    from,
  };
}

export function parseRequest(params: Params): { from: string } | null {
  const from = single(params.from) ?? '';
  return USER_ID.test(from) ? { from } : null;
}

/**
 * Finds our link in a pasted SMS, whatever the scheme: `whereuat://loc?…` in a build,
 * `exp://<host>/--/loc?…` in Expo Go.
 */
export function parseSmsText(
  text: string,
  nowS = Date.now() / 1000,
): { kind: 'loc'; location: SmsLocation } | { kind: 'req'; from: string } | null {
  const match = /(?:\/\/|\/--\/)(loc|req)\?(\S+)/.exec(text);
  if (!match) return null;
  const params: Params = {};
  for (const pair of match[2]!.split('&')) {
    const [key, value = ''] = pair.split('=');
    if (key) {
      try {
        params[decodeURIComponent(key)] = decodeURIComponent(value);
      } catch {
        return null;
      }
    }
  }
  if (match[1] === 'req') {
    const request = parseRequest(params);
    return request && { kind: 'req', from: request.from };
  }
  const location = parseLocation(params, nowS);
  return location && { kind: 'loc', location };
}

function clock(epochS: number): string {
  const date = new Date(epochS * 1000);
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}

/**
 * The SMS with our position. Readable without the app: the landmark and time come first.
 * Plain ASCII on purpose: one character outside the GSM alphabet (e.g. ±) makes the phone send
 * it as Unicode, 70 characters per SMS instead of 160.
 */
export function locationMessage(location: SmsLocation, link: string): string {
  const landmark = nearestLandmark(location.lat, location.lng);
  const where = landmark
    ? landmark.metres < 30
      ? `at ${landmark.name}`
      : `${Math.round(landmark.metres / 10) * 10} m from ${landmark.name}`
    : 'here';
  const accuracy = location.acc === null ? '' : `, within ${Math.round(location.acc)} m`;
  return `WhereUAt: I'm ${where} (${clock(location.t)}${accuracy}). Open in the app: ${link}`;
}

export function requestMessage(link: string): string {
  return `WhereUAt: where are you? Tap to send me your location: ${link}`;
}
