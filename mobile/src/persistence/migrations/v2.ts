import { DEFAULT_CATEGORIES, type Category } from '../../domain/book.ts';
import type { BookDatabase } from './types.ts';

/** Seeds the built-in category types without changing movement or audit rows. */
export function migrateV2(database: BookDatabase): void {
  const rows = database.getAllSync<{ id: string; payload: string }>('SELECT id, payload FROM categories ORDER BY rowid');
  const categories = rows.map((row) => ({ id: row.id, value: JSON.parse(row.payload) as Category }));
  const byName = new Map(categories.map((entry) => [entry.value.name.trim().toLocaleLowerCase('pt-BR'), entry]));
  const byId = new Map(categories.map((entry) => [entry.id, entry]));
  for (const preset of DEFAULT_CATEGORIES) {
    const existing = byName.get(preset.name.trim().toLocaleLowerCase('pt-BR'));
    if (existing) {
      if (!existing.value.type) {
        const updated = { ...existing.value, type: preset.type };
        database.runSync('UPDATE categories SET payload = ? WHERE id = ?', JSON.stringify(updated), existing.id);
      }
      continue;
    }
    const sameId = byId.get(preset.id);
    if (sameId) {
      if (!sameId.value.type) {
        const updated = { ...sameId.value, type: preset.type };
        database.runSync('UPDATE categories SET payload = ? WHERE id = ?', JSON.stringify(updated), sameId.id);
      }
      continue;
    }
    database.runSync('INSERT INTO categories (id, payload) VALUES (?, ?)', preset.id, JSON.stringify(preset));
  }
}
