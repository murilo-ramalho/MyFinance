import { useState } from 'react';
import { KeyboardAvoidingView, Modal, Platform, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { KeyboardAwareScrollView } from './KeyboardAwareScrollView';
import { DateCalendar } from './DateCalendar';
import { getActiveThemeMode, paletteFor, type ThemeMode } from './theme';

export interface EditorField {
  key: string;
  label: string;
  value?: string;
  hint?: string;
  choices?: { value: string; label: string }[];
  multiline?: boolean;
  secret?: boolean;
  readOnly?: boolean;
  maxLength?: number;
}
export interface EditorDefinition {
  id: string;
  title: string;
  note?: string;
  fields: EditorField[];
  submitLabel?: string;
  preview?(values: Record<string, string>): string;
  submit(values: Record<string, string>): void | Promise<void>;
}

export function RecordEditor({ definition, onClose }: { definition: EditorDefinition; onClose(): void }) {
  editorStyles = EDITOR_STYLES[getActiveThemeMode()];
  const [values, setValues] = useState<Record<string, string>>(() => Object.fromEntries(definition.fields.map((field) => [field.key, field.value ?? ''])));
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const save = async () => {
    if (busy) return;
    setBusy(true); setError('');
    try { await definition.submit(values); onClose(); }
    catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível salvar o registro.'); }
    finally { setBusy(false); }
  };
  return (
    <Modal visible transparent animationType="slide" onRequestClose={onClose} testID="record-editor">
      <KeyboardAvoidingView style={editorStyles.backdrop} behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
        <View style={editorStyles.sheet} testID="record-editor-sheet">
          <View style={editorStyles.header}>
            <Text style={editorStyles.title}>{definition.title}</Text>
            <Pressable accessibilityRole="button" accessibilityLabel="Fechar formulário sem salvar"
              testID="record-editor-dismiss" disabled={busy} onPress={onClose} style={editorStyles.dismiss}>
              <Text style={editorStyles.dismissText}>×</Text>
            </Pressable>
          </View>
          <KeyboardAwareScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={editorStyles.content}>
            {definition.note ? <Text style={editorStyles.hint}>{definition.note}</Text> : null}
            {definition.fields.map((field) => (
              <View key={field.key} style={editorStyles.field}>
                <Text style={editorStyles.label}>{field.label}</Text>
                {field.choices ? <View style={editorStyles.choices}>{field.choices.map((choice) => (
                  <Pressable key={choice.value} accessibilityRole="button" accessibilityLabel={`${field.label}: ${choice.label}`}
                    accessibilityState={{ selected: values[field.key] === choice.value }} disabled={field.readOnly || busy}
                    onPress={() => setValues((current) => ({ ...current, [field.key]: choice.value }))}
                    style={[editorStyles.choice, values[field.key] === choice.value && editorStyles.selected]}>
                    <Text style={[editorStyles.choiceText, values[field.key] === choice.value && editorStyles.selectedChoiceText]}>{choice.label}</Text>
                  </Pressable>
                ))}</View> : <TextInput accessibilityLabel={field.label} value={values[field.key]}
                  secureTextEntry={field.secret} autoCapitalize={field.secret ? 'none' : 'sentences'}
                  autoCorrect={!field.secret} multiline={field.multiline} editable={!field.readOnly && !busy}
                  onChangeText={(value) => setValues((current) => ({ ...current, [field.key]: value }))}
                  style={[editorStyles.input, field.readOnly && editorStyles.readOnly]} maxLength={field.maxLength ?? (field.multiline ? 2000 : 160)} />}
                {!field.choices && !field.readOnly && /^Data\b/i.test(field.label) ? <DateCalendar value={values[field.key]} onChange={(value) => setValues((current) => ({ ...current, [field.key]: value }))} /> : null}
                {field.hint ? <Text style={editorStyles.hint}>{field.hint}</Text> : null}
              </View>
            ))}
            {definition.preview ? <Text style={editorStyles.hint} testID="record-editor-preview">{definition.preview(values)}</Text> : null}
            {error ? <Text accessibilityRole="alert" style={editorStyles.error}>{error}</Text> : null}
            <Pressable accessibilityRole="button" testID="record-editor-save" disabled={busy} onPress={save} style={editorStyles.save}>
              <Text style={editorStyles.saveText}>{busy ? 'Aguarde…' : definition.submitLabel ?? 'Salvar registro'}</Text>
            </Pressable>
            <Pressable accessibilityRole="button" testID="record-editor-close" disabled={busy} onPress={onClose} style={editorStyles.close}>
              <Text style={editorStyles.closeText}>Voltar</Text>
            </Pressable>
          </KeyboardAwareScrollView>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

function createEditorStyles(mode: ThemeMode) {
  const themePalette = paletteFor(mode);
  return StyleSheet.create({
    backdrop: { flex: 1, backgroundColor: themePalette.overlay, justifyContent: 'flex-end' },
    sheet: { backgroundColor: themePalette.canvas, borderTopLeftRadius: 24, borderTopRightRadius: 24, maxHeight: '94%', padding: 20 },
    header: { flexDirection: 'row', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, marginBottom: 16 },
    title: { color: themePalette.ink, fontWeight: '900', fontSize: 23, flex: 1, letterSpacing: -0.4 },
    dismiss: { width: 38, height: 38, borderRadius: 19, backgroundColor: themePalette.surface, alignItems: 'center', justifyContent: 'center' },
    dismissText: { color: themePalette.muted, fontSize: 25, lineHeight: 28, fontWeight: '600' },
    content: { paddingBottom: 30, gap: 16 }, field: { gap: 8 }, label: { color: themePalette.ink, fontWeight: '800' },
    input: { backgroundColor: themePalette.surface, borderWidth: 1, borderColor: themePalette.line, padding: 12, borderRadius: 11, color: themePalette.ink },
    readOnly: { backgroundColor: themePalette.quiet }, choices: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
    choice: { paddingHorizontal: 12, paddingVertical: 10, backgroundColor: themePalette.surface, borderRadius: 11, borderWidth: 1, borderColor: themePalette.line },
    choiceText: { color: themePalette.muted, fontWeight: '700' }, selected: { backgroundColor: themePalette.highlight, borderColor: themePalette.primary }, selectedChoiceText: { color: themePalette.ink, fontWeight: '900' },
    hint: { color: themePalette.muted, fontSize: 12, lineHeight: 18 },
    save: { backgroundColor: themePalette.primary, borderRadius: 12, padding: 15, alignItems: 'center' }, saveText: { color: themePalette.onPrimary, fontWeight: '800' },
    close: { padding: 12, alignItems: 'center' }, closeText: { color: themePalette.muted, fontWeight: '700' }, error: { color: themePalette.danger, lineHeight: 20 },
  });
}

const EDITOR_STYLES = { light: createEditorStyles('light'), dark: createEditorStyles('dark') };
let editorStyles = EDITOR_STYLES.light;
