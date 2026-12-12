import { StyleSheet, Text } from 'react-native';

import { colors, radius, spacing } from './theme';

type MessageProps = {
  text: string | null | undefined;
  tone?: 'error' | 'success';
};

/** Form-level message (server errors, confirmations). Renders nothing when there's no text. */
export function Message({ text, tone = 'error' }: MessageProps) {
  if (!text) {
    return null;
  }
  return (
    <Text
      accessibilityLiveRegion="polite"
      style={[styles.base, tone === 'error' ? styles.error : styles.success]}
    >
      {text}
    </Text>
  );
}

const styles = StyleSheet.create({
  base: { borderRadius: radius.md, padding: spacing.md, fontSize: 14, overflow: 'hidden' },
  error: { backgroundColor: '#3A1518', color: colors.danger },
  success: { backgroundColor: '#123326', color: colors.success },
});
