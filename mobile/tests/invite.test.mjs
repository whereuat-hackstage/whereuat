import assert from 'node:assert/strict';
import test from 'node:test';
import {
  createJoin,
  invitePath,
  pastedCode,
  scanCode,
  validCode,
} from '../src/features/invite/contract.ts';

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

test('longer invitation codes reach the join API unchanged through either entry point', async () => {
  const join = createJoin(async (value) => value);
  for (const value of [code + 'a', code.repeat(4)]) {
    const link = 'whereuat://join/' + value;
    assert.equal(invitePath(link), '/join/' + value);
    assert.equal(await join(scanCode(link), 'alice'), value);
  }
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

test('15 and 65 characters are rejected before any join request', async () => {
  const join = createJoin(() => assert.fail('unexpected request'));
  for (const value of [code.slice(1), code.repeat(4) + 'a']) {
    const link = 'whereuat://join/' + value;
    assert.equal(scanCode(link), null);
    assert.equal(invitePath(link), '/join/invalid');
    await assert.rejects(join(value, 'alice'), /Invalid invitation/);
  }
});

test('a pasted invitation joins like a scan: the whole link or just its code', () => {
  for (const value of [url, code, '  ' + url + '\n', '\t' + code + ' ']) {
    assert.equal(pastedCode(value), code);
  }
});

test('pasted text that is not exactly one invitation is rejected', () => {
  for (const value of [
    '',
    '   ',
    'Join my group: ' + url,
    url + '/extra',
    url + '?code=other',
    'whereuat://other/' + code,
    'https://join/' + code,
    code.slice(1),
    code + ' ' + code,
  ])
    assert.equal(pastedCode(value), null);
});
