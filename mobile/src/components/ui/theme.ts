/** Design tokens shared by the UI components. One place to restyle the app. */
export const colors = {
  background: '#0F0F14',
  surface: '#1A1A22',
  border: '#2E2E3A',
  text: '#F4F4F6',
  textMuted: '#9A9AA8',
  primary: '#FF2D95',
  primaryText: '#FFFFFF',
  danger: '#FF5A5F',
  success: '#3DDC97',
} as const;

export const spacing = { xs: 4, sm: 8, md: 16, lg: 24, xl: 32 } as const;

export const radius = { md: 10, lg: 14 } as const;
