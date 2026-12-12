import assert from 'node:assert/strict';
import test from 'node:test';
import {
  locationMessage,
  locationParams,
  nearestLandmark,
  parseLocation,
  parseRequest,
  parseSmsText,
  requestMessage,
  requestParams,
} from '../src/features/sms/contract.ts';

const from = '2f9c1b4e-8d3a-4c6f-9e21-7a5b0c3d4e5f';
const now = 1_797_066_000;
const nibiru = { lat: 43.963029, lng: 28.642988, acc: 7.6, t: now - 60, from };
const query = (params) =>
  Object.entries(params)
    .map(([key, value]) => key + '=' + encodeURIComponent(value))
    .join('&');

test('a location link round-trips to about a metre', () => {
  const parsed = parseLocation(locationParams(nibiru), now);
  assert.equal(parsed.from, from);
  assert.equal(parsed.acc, 8);
  assert.equal(parsed.t, nibiru.t);
  assert.ok(Math.abs(parsed.lat - nibiru.lat) < 1e-5 && Math.abs(parsed.lng - nibiru.lng) < 1e-5);
  assert.equal(parseLocation({ ...locationParams({ ...nibiru, acc: null }) }, now).acc, null);
});

test('links that are malformed, far from the festival or too old are ignored', () => {
  const good = locationParams(nibiru);
  for (const bad of [
    { ...good, lat: 'abc' },
    { ...good, lng: undefined },
    { ...good, from: 'not-a-user' },
    { ...good, lat: '44.4268', lng: '26.1025' },
    { ...good, t: String(now - 2 * 86_400) },
    { ...good, t: String(now + 3_600) },
  ]) {
    assert.equal(parseLocation(bad, now), null);
  }
  assert.equal(parseLocation({ ...good, acc: '-3' }, now).acc, null);
  assert.equal(parseRequest({ from: 'x' }), null);
  assert.deepEqual(parseRequest(requestParams(from)), { from });
});

test('a pasted SMS is read whichever scheme the link uses', () => {
  const text = (link) => locationMessage(nibiru, link);
  for (const prefix of ['whereuat://loc?', 'exp://172.20.10.2:8081/--/loc?']) {
    const pasted = parseSmsText(text(prefix + query(locationParams(nibiru))), now);
    assert.equal(pasted.kind, 'loc');
    assert.equal(pasted.location.from, from);
  }
  const request = parseSmsText(requestMessage('whereuat://req?from=' + from), now);
  assert.deepEqual(request, { kind: 'req', from });
  assert.equal(parseSmsText('See you at the main stage!', now), null);
  assert.equal(parseSmsText('whereuat://loc?lat=%E0%A4%A&lng=1', now), null);
});

test('the message names the nearest landmark only when it is close', () => {
  assert.equal(nearestLandmark(nibiru.lat, nibiru.lng).name, 'Nibiru Arena');
  assert.match(
    locationMessage(nibiru, 'L'),
    /^WhereUAt: I'm at Nibiru Arena \(\d\d:\d\d, within 8 m\)\. Open in the app: L$/,
  );
  const between = { ...nibiru, lat: 43.9646, lng: 28.6434 };
  assert.match(locationMessage(between, 'L'), /I'm \d+ m from /);
  const parking = { ...nibiru, lat: 43.97, lng: 28.655, acc: null };
  assert.match(locationMessage(parking, 'L'), /I'm here \(\d\d:\d\d\)\./);
});

test('messages stay in the GSM alphabet, so a location fits in two SMS', () => {
  const link = 'whereuat://loc?' + query(locationParams(nibiru));
  const far = { ...nibiru, lat: 43.9646, lng: 28.6434 };
  for (const text of [locationMessage(far, link), requestMessage('whereuat://req?from=' + from)]) {
    assert.match(text, /^[ -~]+$/);
  }
  assert.ok(locationMessage(far, link).length <= 2 * 153);
});
