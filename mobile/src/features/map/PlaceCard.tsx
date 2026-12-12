import { Pressable, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { colors, radius, spacing } from '@/components/ui/theme';

import { PLACE_CATEGORIES, type Place } from './places';

type Props = { place: Place; onClose: () => void };

/** Bottom card for the place tapped on the map. */
export function PlaceCard({ place, onClose }: Props) {
  const insets = useSafeAreaInsets();
  const category = PLACE_CATEGORIES[place.category];

  return (
    <View style={[styles.card, { marginBottom: insets.bottom + spacing.md }]}>
      <View style={styles.text}>
        <Text style={styles.name}>{place.name}</Text>
        <View style={styles.categoryRow}>
          <View style={[styles.dot, { backgroundColor: category.color }]} />
          <Text style={styles.category}>{category.label}</Text>
        </View>
      </View>
      <Pressable onPress={onClose} hitSlop={12} accessibilityLabel="Close">
        <Text style={styles.close}>✕</Text>
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  card: {
    position: 'absolute',
    left: spacing.md,
    right: spacing.md,
    bottom: 0,
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: spacing.md,
    padding: spacing.md,
    borderRadius: radius.lg,
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surface,
    boxShadow: '0 4px 16px rgba(0, 0, 0, 0.4)',
  },
  text: { flex: 1, gap: 6 },
  name: { fontSize: 17, fontWeight: '600', color: colors.text },
  categoryRow: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  dot: { width: 10, height: 10, borderRadius: 5 },
  category: { fontSize: 14, color: colors.textMuted },
  close: { fontSize: 18, color: colors.textMuted },
});
