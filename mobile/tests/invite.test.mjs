import assert from 'node:assert/strict';
import test from 'node:test';
import {
  createJoin,
  invitePath,
  joinError,
  scanCode,
  validCode,
} from '../src/features/invite/contract.ts';
import { useInvite } from '../src/features/invite/store.ts';

const code = 'Abcd-123_4567890';
const url = 'whereuat://join/' + code;

test('native links resolve to the same invite as a camera scan', () => {
  assert.equal(invitePath(url), '/join/' + scanCode(url));
  assert.equal(invitePath('whereuat://scan'), 'whereuat://scan');
  assert.equal(invitePath('/sign-in'), '/sign-in');
});

test('incomplete or ambiguous invite links reach the invalid invitation screen', () => {
  for (const path of ['whereuat://join', 'whereuat://join/', url + '/extra', url + '?code=other']) {
    assert.equal(invitePath(path), '/join/invalid');
  }
});

test('a pending invitation survives screen changes and can be dismissed', () => {
  useInvite.getState().remember(code);
  assert.equal(useInvite.getState().pending, code);
  useInvite.getState().clear();
  assert.equal(useInvite.getState().pending, null);
});

test('preserves the case and URL-safe alphabet of a WhereUAt QR', () => {
  assert.equal(scanCode(url), code);
  assert.equal(validCode(code), true);
});

test('rejects malformed, unrelated or ambiguous QR payloads', () => {
  for (const value of [
    code,
    'https://join/' + code,
    'whereuat://other/' + code,
    url + '?foo',
    url + '#x',
    url + '/',
    url.slice(0, -1),
    url + 'a',
    url.replace('_', '%2F'),
  ])
    assert.equal(scanCode(value), null);
  assert.equal(validCode([code]), false);
});

test('invalid codes never reach the API', async () => {
  const join = createJoin(() => assert.fail('unexpected request'));
  await assert.rejects(join('../bad', 'alice'), /Invalid invitation/);
  await assert.rejects(join(code, ''), /Missing account/);
});

test('parallel scans share a POST, later scans can open the same group again', async () => {
  const calls = [];
  const join = createJoin(async (value) => {
    calls.push(value);
    return { id: 'group' };
  });
  const first = join(code, 'alice');
  assert.equal(first, join(code, 'alice'));
  assert.deepEqual(await first, await join(code, 'alice'));
  assert.deepEqual(calls, [code, code]);
});

test('a pending scan cannot join on behalf of another account', async () => {
  const join = createJoin(async () => ({ id: 'group' }));
  const first = join(code, 'alice');
  const second = join(code, 'bob');
  assert.notEqual(first, second);
  await Promise.all([first, second]);
});

test('a failed attempt can be retried', async () => {
  let first = true;
  const join = createJoin(async () => {
    if (first) {
      first = false;
      throw new Error('offline');
    }
    return { id: 'group' };
  });
  await assert.rejects(join(code, 'alice'), /offline/);
  assert.equal((await join(code, 'alice')).id, 'group');
});

test('distinguishes user limit, group capacity and rotated invitations', () => {
  assert.match(joinError('GROUP_LIMIT_REACHED', 10), /10 groups/);
  assert.match(joinError('GROUP_LIMIT_REACHED', 5), /5 groups/);
  assert.match(joinError('GROUP_FULL', 10), /group is full/);
  assert.match(joinError('JOIN_CODE_NOT_FOUND', 10), /no longer valid/);
});
