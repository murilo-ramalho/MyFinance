import { BOOK_TABLES } from '../../domain/bookCommands.ts';
import type { BookDatabase } from './types.ts';

/** Frozen table list for the published v1 schema. New collections belong in later migrations. */
const V1_TABLES = [
  'movements', 'accounts', 'categories', 'projects', 'cards', 'preferences', 'operations', 'obligations',
  'settlements', 'refunds', 'transfers', 'reserves', 'plans', 'budgets', 'recurrenceRules',
  'recurrenceExceptions', 'stockItems', 'stockLots', 'stockUses', 'productionCosts', 'assets', 'trades', 'tools',
] as const satisfies readonly (typeof BOOK_TABLES[number])[];

const RELATIONS: Partial<Record<typeof BOOK_TABLES[number], Record<string, string>>> = {
  movements: { accountId: 'accounts', categoryId: 'categories', projectId: 'projects', cardId: 'cards' },
  operations: { accountId: 'accounts', categoryId: 'categories', projectId: 'projects', cardId: 'cards', planId: 'plans' },
  obligations: { operationId: 'operations' },
  settlements: { obligationId: 'obligations', accountId: 'accounts', creditRefundId: 'refunds' },
  refunds: { operationId: 'operations', accountId: 'accounts', cardId: 'cards' },
  transfers: { fromAccountId: 'accounts', toAccountId: 'accounts' },
  reserves: { accountId: 'accounts' }, plans: { projectId: 'projects', convertedOperationId: 'operations' },
  budgets: { categoryId: 'categories' }, recurrenceRules: { accountId: 'accounts', categoryId: 'categories', projectId: 'projects' },
  recurrenceExceptions: { ruleId: 'recurrenceRules' }, stockLots: { itemId: 'stockItems', operationId: 'operations' },
  stockUses: { itemId: 'stockItems', projectId: 'projects' },
  productionCosts: { projectId: 'projects', saleOperationId: 'operations' }, trades: { assetId: 'assets', accountId: 'accounts' },
  tools: { operationId: 'operations' },
};

const MONEY_FIELDS: Partial<Record<typeof BOOK_TABLES[number], string>> = {
  movements: 'amountMinor', operations: 'amountMinor', obligations: 'amountMinor', settlements: 'amountMinor',
  refunds: 'amountMinor', transfers: 'amountMinor', reserves: 'amountMinor', plans: 'estimatedMinor',
  budgets: 'amountMinor', stockLots: 'costMinor', productionCosts: 'amountMinor', trades: 'amountMinor',
};

/** Initial relational schema. Once published, this migration must remain immutable. */
export function migrateV1(database: BookDatabase): void {
  database.execSync(`CREATE TABLE book_meta (
    id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL CHECK(version = 1),
    opening_month TEXT NOT NULL, cushion_minor INTEGER NOT NULL CHECK(cushion_minor >= 0),
    baseline_json TEXT NOT NULL CHECK(json_valid(baseline_json)), revision INTEGER NOT NULL CHECK(revision >= 0)
  )`);
  // Identifiers and JSON paths below come exclusively from this fixed schema, never user input.
  for (const table of V1_TABLES) {
    const relations = Object.entries(RELATIONS[table] ?? {}).map(([field, target]) =>
      `${field} TEXT GENERATED ALWAYS AS (json_extract(payload, '$.${field}')) STORED REFERENCES ${target}(id) DEFERRABLE INITIALLY DEFERRED`);
    const money = MONEY_FIELDS[table];
    const constraints = money ? [`CHECK(json_extract(payload, '$.${money}') IS NULL OR
      (typeof(json_extract(payload, '$.${money}')) = 'integer' AND json_extract(payload, '$.${money}') BETWEEN 0 AND 9007199254740991))`] : [];
    database.execSync(`CREATE TABLE ${table} (id TEXT PRIMARY KEY NOT NULL,
      payload TEXT NOT NULL CHECK(json_valid(payload)) CHECK(json_extract(payload, '$.id') = id)
      ${[...relations, ...constraints].map((entry) => `, ${entry}`).join('')})`);
  }
  database.execSync(`CREATE TABLE book_requests (id TEXT PRIMARY KEY NOT NULL, content TEXT NOT NULL);
    CREATE TABLE book_audit (request_id TEXT PRIMARY KEY NOT NULL REFERENCES book_requests(id) DEFERRABLE INITIALLY DEFERRED,
      payload TEXT NOT NULL CHECK(json_valid(payload)))`);
}
