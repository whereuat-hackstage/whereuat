import { Pressable, ScrollView, StyleSheet, Text } from 'react-native';

import { colors, spacing } from '@/components/ui/theme';
import { type Group } from '@/groups/api';

type Props = {
  groups: Group[];
  /** Selected group id, or null for "No group". */
  selected: string | null;
  onSelect: (groupId: string | null) => void;
};

/** Row of chips at the top of the map: which group's members to show, if any (#13). */
export function GroupPicker({ groups, selected, onSelect }: Props) {
  const options = [{ id: null, name: 'No group' }, ...groups];
  return (
    <ScrollView
      horizontal
      showsHorizontalScrollIndicator={false}
      style={styles.bar}
      contentContainerStyle={styles.content}
    >
      {options.map((option) => {
        const active = option.id === selected;
        return (
          <Pressable
            key={option.id ?? 'none'}
            accessibilityRole="button"
            accessibilityState={{ selected: active }}
            onPress={() => onSelect(option.id)}
            style={({ pressed }) => [
              styles.chip,
              active && styles.chipActive,
              pressed && styles.pressed,
            ]}
          >
            <Text style={[styles.label, active && styles.labelActive]}>{option.name}</Text>
          </Pressable>
        );
      })}
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  // Below the 2D/3D button (top right) and the compass (top left).
  bar: { position: 'absolute', top: spacing.md + 48 + spacing.sm, left: 0, right: 0 },
  content: { gap: spacing.sm, paddingHorizontal: spacing.md },
  chip: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 999,
    paddingVertical: 6,
    paddingHorizontal: spacing.md,
  },
  chipActive: { backgroundColor: colors.primary, borderColor: colors.primary },
  label: { color: colors.text, fontSize: 14, fontWeight: '600' },
  labelActive: { color: colors.primaryText },
  pressed: { opacity: 0.6 },
});
