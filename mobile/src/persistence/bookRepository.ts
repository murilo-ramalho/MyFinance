import { BOOK_TABLES, validateBook } from '../domain/bookCommands.ts';
import { DEFAULT_CATEGORIES, emptyBook, type Category, type FinanceBook } from '../domain/book.ts';

export type SqlValue = string | number | null;
export interface BookDatabase {
  execSync(sql: string): void;
  runSync(sql: string, ...parameters: SqlValue[]): unknown;
  getAllSync<T>(sql: string, ...parameters: SqlValue[]): T[];
  getFirstSync<T>(sql: string, ...parameters: SqlValue[]): T | null;
  closeSync(): void;
}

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

function createSchemaV1(database: BookDatabase): void {
  database.execSync(`CREATE TABLE book_meta (
    id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL CHECK(version = 1),
    opening_month TEXT NOT NULL, cushion_minor INTEGER NOT NULL CHECK(cushion_minor >= 0),
    baseline_json TEXT NOT NULL CHECK(json_valid(baseline_json)), revision INTEGER NOT NULL CHECK(revision >= 0)
  )`);
  // Identifiers and JSON paths below come exclusively from this fixed schema, never user input.
  for (const table of BOOK_TABLES) {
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

function seedDefaultCategories(database: BookDatabase): void {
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

/** Add new, numbered, transactional migrations here; never rewrite an existing migration. */
const SCHEMA_MIGRATIONS: readonly { version: number; apply(database: BookDatabase): void }[] = [
  { version: 1, apply: createSchemaV1 },
  { version: 2, apply: seedDefaultCategories },
];

function sameJson(left: unknown, right: unknown): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

/** Relational schema and transactions are testable in memory; the native opener enforces SQLCipher first. */
export class BookRepository {
  private readonly database: BookDatabase;
  constructor(database: BookDatabase) { this.database = database; }

  initialize(): void {
    this.database.execSync('PRAGMA foreign_keys = ON');
    if (this.database.getFirstSync<{ foreign_keys: number }>('PRAGMA foreign_keys')?.foreign_keys !== 1) throw new Error('Chaves estrangeiras indisponíveis.');
    let version = this.database.getFirstSync<{ user_version: number }>('PRAGMA user_version')?.user_version ?? 0;
    const latestVersion = SCHEMA_MIGRATIONS.at(-1)?.version ?? 0;
    if (!Number.isSafeInteger(version) || version < 0) throw new Error('Versão do banco inválida.');
    if (version > latestVersion) throw new Error('O banco foi criado por uma versão mais recente do aplicativo.');
    for (const migration of SCHEMA_MIGRATIONS) {
      if (migration.version <= version) continue;
      if (migration.version !== version + 1) throw new Error('Sequência de migrations incompleta.');
      this.database.execSync('BEGIN IMMEDIATE');
      try {
        migration.apply(this.database);
        this.database.execSync(`PRAGMA user_version = ${migration.version}`);
        this.database.execSync('COMMIT');
        version = migration.version;
      } catch (error) {
        this.database.execSync('ROLLBACK');
        throw error;
      }
    }
  }

  load(): FinanceBook | null {
    const meta = this.database.getFirstSync<{ version: number; opening_month: FinanceBook['openingMonth']; cushion_minor: number; baseline_json: string; revision: number }>('SELECT * FROM book_meta WHERE id = 1');
    if (!meta) return null;
    try {
      const book = emptyBook(meta.opening_month);
      book.version = meta.version as 1;
      book.cushionMinor = meta.cushion_minor;
      book.baselineMovements = JSON.parse(meta.baseline_json) as FinanceBook['baselineMovements'];
      for (const table of BOOK_TABLES) {
        const rows = this.database.getAllSync<{ payload: string }>(`SELECT payload FROM ${table} ORDER BY rowid`);
        (book[table] as unknown[]) = rows.map((row) => JSON.parse(row.payload) as unknown);
      }
      book.requests = this.database.getAllSync<{ id: string; content: string }>('SELECT id, content FROM book_requests ORDER BY rowid').map((row) => ({ ...row }));
      book.audit = this.database.getAllSync<{ payload: string }>('SELECT payload FROM book_audit ORDER BY rowid').map((row) => JSON.parse(row.payload) as FinanceBook['audit'][number]);
      validateBook(book);
      if (book.audit.length !== meta.revision || book.requests.length !== book.audit.length) throw new Error('Histórico inconsistente.');
      if (this.database.getAllSync('PRAGMA foreign_key_check').length > 0) throw new Error('Vínculos inválidos.');
      return book;
    } catch {
      throw new Error('Os dados locais falharam na validação de integridade.');
    }
  }

  /** Whole-book replacement is atomic, including audit, request identities and cross-module links. */
  save(book: FinanceBook, expectedRevision: number | null): void {
    validateBook(book);
    this.database.execSync('BEGIN IMMEDIATE');
    try {
      const current = this.database.getFirstSync<{ revision: number }>('SELECT revision FROM book_meta WHERE id = 1');
      if ((current?.revision ?? null) !== expectedRevision) throw new Error('Os dados foram alterados. Reabra a sessão antes de gravar.');
      for (const table of BOOK_TABLES) this.database.runSync(`DELETE FROM ${table}`);
      this.database.runSync('DELETE FROM book_audit');
      this.database.runSync('DELETE FROM book_requests');
      for (const table of BOOK_TABLES) for (const entry of book[table]) {
        this.database.runSync(`INSERT INTO ${table} (id, payload) VALUES (?, ?)`, entry.id, JSON.stringify(entry));
      }
      for (const request of book.requests) this.database.runSync('INSERT INTO book_requests (id, content) VALUES (?, ?)', request.id, request.content);
      for (const audit of book.audit) this.database.runSync('INSERT INTO book_audit (request_id, payload) VALUES (?, ?)', audit.requestId, JSON.stringify(audit));
      this.database.runSync(`INSERT INTO book_meta (id, version, opening_month, cushion_minor, baseline_json, revision)
        VALUES (1, ?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET version=excluded.version, opening_month=excluded.opening_month,
        cushion_minor=excluded.cushion_minor, baseline_json=excluded.baseline_json, revision=excluded.revision`,
      book.version, book.openingMonth, book.cushionMinor, JSON.stringify(book.baselineMovements), book.audit.length);
      this.database.execSync('COMMIT');
    } catch (error) {
      this.database.execSync('ROLLBACK');
      throw error;
    }
  }

  /** Commit one command by writing only changed rows and appending its audit/idempotency records. */
  commit(book: FinanceBook, previous: FinanceBook, expectedRevision: number): void {
    validateBook(previous);
    validateBook(book);
    if (expectedRevision !== previous.audit.length
      || book.audit.length !== previous.audit.length + 1
      || book.requests.length !== previous.requests.length + 1
      || !sameJson(book.audit.slice(0, previous.audit.length), previous.audit)
      || !sameJson(book.requests.slice(0, previous.requests.length), previous.requests)
      || book.audit.at(-1)?.requestId !== book.requests.at(-1)?.id) {
      throw new Error('A gravação incremental exige uma única revisão nova e histórico anterior intacto.');
    }

    this.database.execSync('BEGIN IMMEDIATE');
    try {
      const current = this.database.getFirstSync<{ revision: number }>('SELECT revision FROM book_meta WHERE id = 1');
      if (current?.revision !== expectedRevision) throw new Error('Os dados foram alterados. Reabra a sessão antes de gravar.');
      for (const table of BOOK_TABLES) {
        const afterIds = new Set(book[table].map((entry) => entry.id));
        for (const entry of previous[table]) if (!afterIds.has(entry.id)) {
          this.database.runSync(`DELETE FROM ${table} WHERE id = ?`, entry.id);
        }
      }
      for (const table of BOOK_TABLES) {
        const beforePayloads = new Map<string, string>();
        for (const entry of previous[table]) beforePayloads.set(entry.id, JSON.stringify(entry));
        for (const entry of book[table]) {
          if (beforePayloads.get(entry.id) === JSON.stringify(entry)) continue;
          this.database.runSync(`INSERT INTO ${table} (id, payload) VALUES (?, ?)
            ON CONFLICT(id) DO UPDATE SET payload = excluded.payload`, entry.id, JSON.stringify(entry));
        }
      }
      const request = book.requests.at(-1)!;
      const audit = book.audit.at(-1)!;
      this.database.runSync('INSERT INTO book_requests (id, content) VALUES (?, ?)', request.id, request.content);
      this.database.runSync('INSERT INTO book_audit (request_id, payload) VALUES (?, ?)', audit.requestId, JSON.stringify(audit));
      this.database.runSync(`UPDATE book_meta SET version = ?, opening_month = ?, cushion_minor = ?, baseline_json = ?, revision = ? WHERE id = 1`,
        book.version, book.openingMonth, book.cushionMinor, JSON.stringify(book.baselineMovements), book.audit.length);
      this.database.execSync('COMMIT');
    } catch (error) {
      this.database.execSync('ROLLBACK');
      throw error;
    }
  }

  close(): void { this.database.closeSync(); }
}

/** No schema or financial record is written until the runtime reports real SQLCipher. */
export function openCipherRepository(open: () => BookDatabase, key: Uint8Array): BookRepository {
  if (key.length !== 32) throw new Error('Material de chave inválido.');
  const database = open();
  let failureMessage = 'Não foi possível abrir o banco com essa chave ou validar sua integridade.';
  try {
    const cipher = database.getFirstSync<{ cipher_version?: string }>('PRAGMA cipher_version');
    if (!cipher || typeof cipher.cipher_version !== 'string' || !cipher.cipher_version.trim()) {
      failureMessage = 'SQLCipher não está disponível neste build. O banco permanece bloqueado.';
      throw new Error(failureMessage);
    }
    // SQLCipher cannot bind PRAGMA key. Only the exact 32-byte OS-generated key is encoded here.
    const hex = Array.from(key, (byte) => byte.toString(16).padStart(2, '0')).join('');
    if (!/^[0-9a-f]{64}$/.test(hex)) throw new Error('Material de chave inválido.');
    database.execSync(`PRAGMA key = "x'${hex}'"`);
    database.getFirstSync('SELECT count(*) FROM sqlite_master');
    if (database.getFirstSync<{ integrity_check: string }>('PRAGMA integrity_check')?.integrity_check !== 'ok') throw new Error('Falha de integridade do banco.');
    const repository = new BookRepository(database);
    repository.initialize();
    return repository;
  } catch {
    // Native exception text may contain SQL arguments; expose only this redacted message.
    database.closeSync();
    throw new Error(failureMessage);
  }
}
