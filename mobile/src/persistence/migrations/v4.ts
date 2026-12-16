import type { BookDatabase } from './types.ts';

/** Adds asset-linked dividend receipts. Existing assets and financial events are left untouched. */
export function migrateV4(database: BookDatabase): void {
  database.execSync(`CREATE TABLE investmentDividends (id TEXT PRIMARY KEY NOT NULL,
    payload TEXT NOT NULL CHECK(json_valid(payload)) CHECK(json_extract(payload, '$.id') = id),
    assetId TEXT GENERATED ALWAYS AS (json_extract(payload, '$.assetId')) STORED REFERENCES assets(id) DEFERRABLE INITIALLY DEFERRED,
    accountId TEXT GENERATED ALWAYS AS (json_extract(payload, '$.accountId')) STORED REFERENCES accounts(id) DEFERRABLE INITIALLY DEFERRED,
    CHECK(json_extract(payload, '$.amountMinor') IS NULL OR
      (typeof(json_extract(payload, '$.amountMinor')) = 'integer' AND json_extract(payload, '$.amountMinor') BETWEEN 0 AND 9007199254740991)))`);
}
