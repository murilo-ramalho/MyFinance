import type { BookProject } from '../../domain/book.ts';
import type { BookDatabase } from './types.ts';

/** Adds explicit lifecycle fields to project payloads without guessing legacy start or end dates. */
export function migrateV3(database: BookDatabase): void {
  const rows = database.getAllSync<{ id: string; payload: string }>('SELECT id, payload FROM projects ORDER BY rowid');
  for (const row of rows) {
    const project = JSON.parse(row.payload) as BookProject;
    if (project.effectiveFrom !== undefined && project.closedOn !== undefined) continue;
    const updated: BookProject = {
      ...project,
      effectiveFrom: project.effectiveFrom ?? null,
      closedOn: project.closedOn ?? null,
    };
    database.runSync('UPDATE projects SET payload = ? WHERE id = ?', JSON.stringify(updated), row.id);
  }
}
