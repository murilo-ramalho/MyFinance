/** Shared visual tokens for the local finance app. */
export type ThemeMode = 'light' | 'dark';

const palettes = {
light: {
  canvas: '#F3F5F9',
  surface: '#FFFFFF',
  surfaceRaised: '#F5F6FA',
  ink: '#1B2335',
  inkStrong: '#17223D',
  muted: '#657087',
  line: '#DDE2EC',
  primary: '#3D59E8',
  onPrimary: '#FFFFFF',
  primarySoft: '#EBEEFF',
  primaryBorder: '#D8DEFF',
  highlight: '#F2D65C',
  highlightSoft: '#FFF1C7',
  quiet: '#F5F6FA',
  positive: '#23834D',
  positiveStrong: '#11834C',
  positiveSoft: '#D8F9E4',
  danger: '#B53B4B',
  dangerStrong: '#D82C39',
  dangerSoft: '#FFE0E2',
  navigationText: '#C2CBE1',
  navigationBackground: '#17223D',
  overlay: 'rgba(17, 27, 49, 0.58)',
},
dark: {
  canvas: '#101726',
  surface: '#192337',
  surfaceRaised: '#222E44',
  ink: '#EEF2FC',
  inkStrong: '#17223D',
  muted: '#A7B2C8',
  line: '#33415A',
  primary: '#9AA9FF',
  onPrimary: '#17223D',
  primarySoft: '#26335F',
  primaryBorder: '#3A4D87',
  highlight: '#F2D65C',
  highlightSoft: '#433C21',
  quiet: '#202B40',
  positive: '#56C987',
  positiveStrong: '#6EE09B',
  positiveSoft: '#1D4736',
  danger: '#FF8994',
  dangerStrong: '#FF7D89',
  dangerSoft: '#4B2A34',
  navigationText: '#AAB5CB',
  navigationBackground: '#0B111D',
  overlay: 'rgba(0, 0, 0, 0.68)',
},
} as const;

export type ThemePalette = { readonly [Key in keyof typeof palettes.light]: string };

let activeThemeMode: ThemeMode = 'light';

export function getActiveThemeMode(): ThemeMode { return activeThemeMode; }

export function setActiveThemeMode(mode: ThemeMode): void { activeThemeMode = mode; }

export function paletteFor(mode: ThemeMode): ThemePalette { return palettes[mode]; }

export function getThemePalette(): ThemePalette { return palettes[activeThemeMode]; }

/** Existing light-theme alias for static color uses outside theme-aware screens. */
export const palette = palettes.light;

export const radius = {
  card: 18,
  control: 12,
  pill: 999,
} as const;
