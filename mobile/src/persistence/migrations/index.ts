import { migrateV1 } from './v1.ts';
import { migrateV2 } from './v2.ts';
import { migrateV3 } from './v3.ts';
import { migrateV4 } from './v4.ts';
import type { SchemaMigration } from './types.ts';

/** Register each immutable numbered migration here in ascending version order. */
export const SCHEMA_MIGRATIONS: readonly SchemaMigration[] = [
  { version: 1, apply: migrateV1 },
  { version: 2, apply: migrateV2 },
  { version: 3, apply: migrateV3 },
  { version: 4, apply: migrateV4 },
];
