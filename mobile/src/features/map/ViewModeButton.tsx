import { Pressable, StyleSheet, Text } from 'react-native';

import { type ViewMode } from './protocol';

type Props = { mode: ViewMode; onPress: () => void };

/** Shows the mode a press switches to: "3D" while the map is flat, "2D" while it is tilted. */
export function ViewModeButton({ mode, onPress }: Props) {
  const next = mode === '2d' ? '3D' : '2D';
  return (
    <Pressable
      onPress={onPress}
      style={({ pressed }) => [styles.button, pressed && styles.pressed]}
      accessibilityRole="button"
      accessibilityLabel={`Switch to ${next} view`}
    >
      <Text style={styles.label}>{next}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: {
    position: 'absolute',
    top: 12,
    right: 12,
    width: 48,
    height: 48,
    borderRadius: 24,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#ffffff',
    boxShadow: '0 2px 8px rgba(0, 0, 0, 0.2)',
  },
  pressed: { opacity: 0.6 },
  label: { fontSize: 15, fontWeight: '700', color: '#111111' },
});
