// Design §7.1 sets the minimum. The QR Function accepts up to 64 characters.
export function validCode(code: unknown): code is string {
  return typeof code === 'string' && /^[a-zA-Z0-9_-]{16,64}$/.test(code);
}

export function scanCode(value: string) {
  const prefix = 'whereuat://join/';
  if (!value.startsWith(prefix)) return null;
  const code = value.slice(prefix.length);
  return validCode(code) ? code : null;
}

// A pasted invitation: the shared link or just its code. Same rules as a scan, minus whitespace.
export function pastedCode(value: string) {
  const text = value.trim();
  if (text.startsWith('whereuat://')) return scanCode(text);
  return validCode(text) ? text : null;
}

// Normalize only invitation URLs. Leave dev-client and other app routes untouched.
export function invitePath(path: string) {
  if (!/^whereuat:\/\/join(?:[/?#]|$)/.test(path)) return path;
  const code = scanCode(path);
  return code ? '/join/' + code : '/join/invalid';
}

export function joinError(code: string, maxGroups: number) {
  switch (code) {
    case 'GROUP_LIMIT_REACHED':
      return `You’ve reached the limit of ${maxGroups} groups. Leave one before joining another.`;
    case 'GROUP_FULL':
      return 'This group is full. Try again when someone leaves.';
    case 'JOIN_CODE_NOT_FOUND':
      return 'This invitation is no longer valid. Ask a member for the latest QR code.';
    case 'RATE_LIMITED':
      return 'Too many attempts. Wait a minute before trying again.';
    case 'TRY_AGAIN':
      return 'Your groups are being updated. Try again in a moment.';
    case 'NETWORK_ERROR':
    case 'TIMEOUT':
      return 'Couldn’t reach WhereUAt. Check your connection and try again.';
    default:
      return 'Couldn’t join the group. Please try again.';
  }
}

// A scan must wait for the account before the group store can save the membership.
export function createJoin<T>(joinGroup: (code: string) => Promise<T>) {
  const active = new Map<string, Promise<T>>();
  return (code: string, account: string) => {
    if (!validCode(code)) return Promise.reject(new Error('Invalid invitation'));
    if (!account) return Promise.reject(new Error('Missing account'));
    const key = account + ':' + code;
    const current = active.get(key);
    if (current) return current;
    const request = joinGroup(code).finally(() => active.delete(key));
    active.set(key, request);
    return request;
  };
}
