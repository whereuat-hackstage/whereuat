export type Entry = { joinCode: string; path: string; fetchedAt: number };
type Key = { id: string; joinCode: string };
type Files = {
  find: (group: Key) => string | undefined;
  save: (group: Key, bytes: Uint8Array) => string;
  remove: (id?: string) => void;
};

export function createCache(files: Files, record: (id: string, entry?: Entry) => void) {
  const pending = new Map<string, { code: string; request: Promise<string> }>();
  function invalidate(id: string) {
    pending.delete(id);
    record(id);
    files.remove(id);
  }
  function load(group: Key, download: (code: string) => Promise<Uint8Array>): Promise<string> {
    const { id, joinCode } = group;
    if (!/^[a-zA-Z0-9_-]+$/.test(id) || !/^[a-zA-Z0-9_-]+$/.test(joinCode))
      return Promise.reject(new Error('Invalid QR key'));
    const current = pending.get(id);
    if (current && current.code !== joinCode) invalidate(id);
    if (current?.code === joinCode) return current.request;
    let path: string | undefined;
    try {
      path = files.find(group);
    } catch {
      // An unreadable file is a cache miss, not a failed create/join operation.
      invalidate(id);
    }
    if (path) return Promise.resolve(path);
    const job = download(joinCode)
      .then((bytes) => {
        // A removed membership or rotated code must not reappear after a slow download.
        if (pending.get(id)?.request !== job) throw new Error('QR invalidated');
        const path = files.save(group, bytes);
        record(id, { path, joinCode, fetchedAt: Date.now() });
        return path;
      })
      .finally(() => {
        if (pending.get(id)?.request === job) pending.delete(id);
      });
    pending.set(id, { code: joinCode, request: job });
    return job;
  }
  return {
    load,
    invalidate,
    clear() {
      pending.clear();
      files.remove();
    },
  };
}
