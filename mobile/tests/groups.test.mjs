import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createCache } from '../src/groups/cache.ts';
import { createGroupError } from '../src/groups/create.ts';

test('create errors distinguish membership limits and name validation from outages', () => {
  assert.match(createGroupError({ code: 'GROUP_LIMIT_REACHED', status: 409 }), /group limit/);
  for (const code of ['INVALID_NAME', 'VALIDATION_FAILED']) {
    assert.match(createGroupError({ code, status: 400 }), /group name/);
  }
  assert.doesNotMatch(createGroupError({ code: 'UNKNOWN_ERROR', status: 500 }), /connection/);
  assert.doesNotMatch(createGroupError(), /connection/);
});

test('only network failures and timeouts suggest checking connectivity', () => {
  assert.match(createGroupError({ code: 'NETWORK_ERROR', status: 0 }), /connection/);
  assert.match(createGroupError({ code: 'TIMEOUT', status: 408 }), /connection/);
});

const group = { id: 'crew', joinCode: 'old' };
const online = async () => new Uint8Array([1]);
const offline = async () => {
  throw new Error('offline');
};
function fixture() {
  const disk = new Map();
  const index = new Map();
  const restart = () =>
    createCache(
      {
        find: ({ id, joinCode }) =>
          index.get(id)?.joinCode === joinCode ? disk.get(id) : undefined,
        save: ({ id, joinCode }) => {
          const path = 'qr/' + id + '/' + joinCode + '.png';
          disk.set(id, path);
          return path;
        },
        remove: (id) => (id ? disk.delete(id) : disk.clear()),
      },
      (id, entry) => (entry ? index.set(id, entry) : index.delete(id)),
    );
  return { disk, index, restart, cache: restart() };
}
test('cached invite opens after restart with no network', async () => {
  const { cache, restart } = fixture();
  const path = await cache.load(group, online);
  assert.equal(await restart().load(group, offline), path);
});
test('a failed disk read falls back to one fresh download', async () => {
  const removed = [];
  const cache = createCache(
    {
      find() {
        throw new Error('unreadable');
      },
      remove(id) {
        removed.push(id);
      },
      save: () => 'new.png',
    },
    () => {},
  );
  assert.equal(await cache.load(group, online), 'new.png');
  assert.deepEqual(removed, [group.id]);
});
test('missing file retries and a rotated code never uses the old image', async () => {
  const { cache, disk } = fixture();
  await cache.load(group, online);
  await assert.rejects(cache.load({ ...group, joinCode: 'new' }, offline), /offline/);
  disk.clear();
  await assert.rejects(cache.load(group, offline), /offline/);
  assert.equal(await cache.load(group, online), 'qr/crew/old.png');
});
test('prefetch shares a download and invalidation discards late results', async () => {
  const { cache, index } = fixture();
  const first = cache.load(group, online);
  assert.equal(cache.load(group, offline), first);
  cache.invalidate(group.id);
  const next = cache.load({ ...group, joinCode: 'new' }, online);
  await assert.rejects(first, /invalidated/);
  await next;
  assert.equal(index.get(group.id).joinCode, 'new');
});
test('logout blocks late writes and removes all files', async () => {
  const { cache, disk } = fixture();
  await cache.load(group, online);
  const late = cache.load({ ...group, id: 'second' }, online);
  cache.clear();
  await assert.rejects(late, /invalidated/);
  assert.equal(disk.size, 0);
});
test('a different code cannot reuse an unfinished prefetch', async () => {
  const { cache, index } = fixture();
  const stale = cache.load(group, online);
  const current = cache.load({ ...group, joinCode: 'rotated' }, online);
  await assert.rejects(stale, /invalidated/);
  assert.equal(await current, 'qr/crew/rotated.png');
  assert.equal(index.get(group.id).joinCode, 'rotated');
});
test('removing one membership leaves other offline invites intact', async () => {
  const { cache, index, disk } = fixture();
  const second = { ...group, id: 'second' };
  await cache.load(group, online);
  const path = await cache.load(second, online);
  cache.invalidate(group.id);
  assert.equal(index.has(group.id), false);
  assert.equal(disk.has(group.id), false);
  assert.equal(await cache.load(second, offline), path);
});
test('rejects path separators before accessing disk', async () => {
  await assert.rejects(
    fixture().cache.load({ ...group, joinCode: '../bad' }, online),
    /Invalid QR/,
  );
});
