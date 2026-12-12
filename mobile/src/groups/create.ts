// Matches the default whereuat.groups.max-groups-per-user. The server enforces the limit.
export const MAX_GROUPS = 10;

export function createGroupError(error?: { code: string; status: number }) {
  if (error?.code === 'GROUP_LIMIT_REACHED') {
    return 'You’ve reached your group limit. Leave a group before creating another.';
  }
  if (error?.code === 'INVALID_NAME' || error?.code === 'VALIDATION_FAILED') {
    return 'Enter a group name with 1 to 40 characters.';
  }
  if (error?.status === 0 || error?.code === 'TIMEOUT') {
    return 'Couldn’t create the group. Check your connection and try again.';
  }
  return 'Couldn’t create the group. Please try again later.';
}
