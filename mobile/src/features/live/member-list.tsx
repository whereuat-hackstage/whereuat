import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { colors, radius, spacing } from '@/components/ui/theme';

import { type MemberInfo } from './use-live-group';

function formatAge(ms: number): string {
  const seconds = Math.round(ms / 1000);
  if (seconds < 15) return 'just now';
  if (seconds < 60) return `${seconds} s ago`;
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes} min ago`;
  return `${Math.round(minutes / 60)} h ago`;
}

function formatDistance(metres: number): string {
  return metres < 1000 ? `${Math.round(metres)} m away` : `${(metres / 1000).toFixed(1)} km away`;
}

function statusLine(member: MemberInfo): string {
  if (member.ageMs === null) return 'No location yet';
  const parts = [member.stale ? `Last seen ${formatAge(member.ageMs)}` : 'Live'];
  if (member.relayed) parts.push('via a phone nearby');
  if (member.distanceM !== null) parts.push(formatDistance(member.distanceM));
  return parts.join(' · ');
}

type Props = {
  members: MemberInfo[];
  /** Called with a member that has a position; the map centres on them. */
  onSelect: (member: MemberInfo) => void;
};

/** Toggleable list of the group's members at the bottom of the map (#13). */
export function MemberList({ members, onSelect }: Props) {
  const insets = useSafeAreaInsets();
  const [open, setOpen] = useState(false);
  const live = members.filter((m) => !m.me && !m.stale).length;
  const total = members.filter((m) => !m.me).length;

  return (
    <View style={[styles.container, { paddingBottom: insets.bottom + spacing.sm }]}>
      <Pressable
        accessibilityRole="button"
        accessibilityState={{ expanded: open }}
        onPress={() => setOpen((value) => !value)}
        style={({ pressed }) => [styles.toggle, pressed && styles.pressed]}
      >
        <Text style={styles.toggleText}>
          {open ? '▼' : '▲'} Members · {live}/{total} live
        </Text>
      </Pressable>

      {open && (
        <ScrollView style={styles.list} contentContainerStyle={styles.listContent}>
          {members.length === 0 && <Text style={styles.muted}>Nobody to show yet.</Text>}
          {members.map((member) => {
            const located = member.lat !== null;
            return (
              <Pressable
                key={member.id}
                disabled={!located}
                onPress={() => onSelect(member)}
                style={({ pressed }) => [styles.row, pressed && styles.pressed]}
              >
                <View
                  style={[
                    styles.dot,
                    {
                      backgroundColor: member.me
                        ? '#3B82F6'
                        : member.stale
                          ? colors.textMuted
                          : colors.primary,
                    },
                  ]}
                />
                <View style={styles.text}>
                  <Text style={styles.name}>{member.name}</Text>
                  <Text style={styles.muted}>{statusLine(member)}</Text>
                </View>
                <View style={styles.meta}>
                  {member.bat !== null && <Text style={styles.muted}>Battery {member.bat}%</Text>}
                  {member.acc !== null && (
                    <Text style={styles.muted}>±{Math.round(member.acc)} m</Text>
                  )}
                </View>
              </Pressable>
            );
          })}
        </ScrollView>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    position: 'absolute',
    left: spacing.md,
    right: spacing.md,
    bottom: 0,
    gap: spacing.sm,
  },
  toggle: {
    alignSelf: 'center',
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 999,
    paddingVertical: spacing.sm,
    paddingHorizontal: spacing.md,
  },
  toggleText: { color: colors.text, fontSize: 15, fontWeight: '600' },
  list: {
    maxHeight: 320,
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
  },
  listContent: { padding: spacing.sm },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
    paddingVertical: spacing.sm,
    paddingHorizontal: spacing.xs,
    borderRadius: radius.md,
  },
  dot: { width: 12, height: 12, borderRadius: 6, borderWidth: 2, borderColor: '#ffffff' },
  text: { flex: 1 },
  name: { color: colors.text, fontSize: 16, fontWeight: '600' },
  meta: { alignItems: 'flex-end' },
  muted: { color: colors.textMuted, fontSize: 13 },
  pressed: { opacity: 0.6 },
});
