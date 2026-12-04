import { useState } from 'react';
import { Pressable, Text, View } from 'react-native';
import { daysInMonth, formatBrazilianDate, parseBrazilianDate } from '../domain/dates';
import type { CivilDate } from '../domain/movements';
import { paletteFor, getActiveThemeMode } from './theme';

/** Inline calendar avoids opening a second native modal over an existing form. */
export function DateCalendar({ value, onChange, label, allowClear = false }: { value: string; onChange(value: string): void; label?: string; allowClear?: boolean }) {
  const [open, setOpen] = useState(false);
  const [month, setMonth] = useState('');
  const colors = paletteFor(getActiveThemeMode());
  const selected = parseBrazilianDate(value);
  const show = () => {
    const now = new Date();
    setMonth(selected?.slice(0, 7) ?? `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`);
    setOpen(!open);
  };
  const [year, monthNumber] = (month || '2000-01').split('-').map(Number);
  const shift = (offset: number) => {
    const index = year * 12 + monthNumber - 1 + offset;
    const y = Math.floor(index / 12);
    if (y < 1 || y > 9999) return;
    setMonth(`${String(y).padStart(4, '0')}-${String(index % 12 + 1).padStart(2, '0')}`);
  };
  const first = new Date(0);
  first.setUTCFullYear(year, monthNumber - 1, 1);
  const cells = Array.from({ length: first.getUTCDay() + daysInMonth(year, monthNumber) }, (_, i) => i - first.getUTCDay() + 1);
  return <View>
    <Pressable accessibilityRole="button" accessibilityLabel={label ?? "Selecionar data no calendário"} accessibilityValue={label ? { text: value || "Não informada" } : undefined} accessibilityState={{ expanded: open }} onPress={show} style={label ? { backgroundColor: colors.surface, borderWidth: 1, borderColor: colors.line, borderRadius: 11, padding: 12 } : { paddingVertical: 10 }}><Text style={{ color: label ? colors.ink : colors.primary, fontWeight: '700' }}>{label ? `${value || "Selecionar data"}  ▾` : open ? 'Fechar calendário' : 'Selecionar data'}</Text></Pressable>
    {open ? <View style={{ backgroundColor: colors.surface, padding: 10, borderRadius: 12 }}>
      <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
        <Pressable accessibilityRole="button" accessibilityLabel="Mês anterior" onPress={() => shift(-1)}><Text style={{ color: colors.primary, padding: 8 }}>‹</Text></Pressable>
        <Text testID="calendar-month-label" style={{ color: colors.ink, fontWeight: '700' }}>{String(monthNumber).padStart(2, '0')}/{year}</Text>
        <Pressable accessibilityRole="button" accessibilityLabel="Próximo mês" onPress={() => shift(1)}><Text style={{ color: colors.primary, padding: 8 }}>›</Text></Pressable>
      </View>
      <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>{['D', 'S', 'T', 'Q', 'Q', 'S', 'S'].map((day, i) => <Text key={i} style={{ width: '14.285%', textAlign: 'center', color: colors.muted }}>{day}</Text>)}
        {cells.map((day, i) => day < 1 ? <View key={i} style={{ width: '14.285%', height: 40 }} /> : <Pressable key={i} accessibilityRole="button" accessibilityLabel={`Dia ${day}`} onPress={() => { onChange(formatBrazilianDate(`${month}-${String(day).padStart(2, '0')}` as CivilDate)); setOpen(false); }} style={{ width: '14.285%', height: 40, justifyContent: 'center', alignItems: 'center' }}><Text style={{ color: colors.ink, fontWeight: selected === `${month}-${String(day).padStart(2, '0')}` ? '900' : '400' }}>{day}</Text></Pressable>)}
      </View>
      {allowClear && value ? <Pressable accessibilityRole="button" accessibilityLabel="Limpar data" onPress={() => { onChange(''); setOpen(false); }}><Text style={{ color: colors.primary, padding: 10 }}>Limpar data</Text></Pressable> : null}
    </View> : null}
  </View>;
}
