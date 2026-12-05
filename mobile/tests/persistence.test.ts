import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { createCipheriv, createDecipheriv, randomBytes, scrypt } from 'node:crypto';
import { mkdtempSync, rmdirSync, unlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { BookRepository, openCipherRepository, type BookDatabase, type SqlValue } from '../src/persistence/bookRepository.ts';
import { createDemoBook } from '../src/demo/demoData.ts';
import { emptyBook } from '../src/domain/book.ts';
import { applyFinanceCommand } from '../src/domain/bookCommands.ts';
import { accountBalance, bookMovements } from '../src/domain/bookSelectors.ts';
import { FinanceStore } from '../src/application/financeStore.ts';
import { SCRYPT_PROFILE, type CryptoProvider } from '../src/security/envelope.ts';
import { loadOrRecoverInitialBook, stageInitialBook, type PendingBookStorage } from '../src/platform/pendingBook.ts';

function adapter(database: DatabaseSync): BookDatabase {
  return {
    execSync: (sql) => database.exec(sql),
    runSync: (sql, ...parameters: SqlValue[]) => database.prepare(sql).run(...parameters),
    getAllSync: <T>(sql: string, ...parameters: SqlValue[]) => database.prepare(sql).all(...parameters) as T[],
    getFirstSync: <T>(sql: string, ...parameters: SqlValue[]) => database.prepare(sql).get(...parameters) as T ?? null,
    closeSync: () => database.close(),
  };
}
const context = { requestId: 'save-reserve', today: '2026-10-25' as const, recordedAt: '2026-10-25T15:00:00.000Z' };
const nodeCrypto: CryptoProvider = {
  randomBytes: (length) => randomBytes(length),
  deriveKey: (password, salt) => new Promise((resolve, reject) => scrypt(password, salt, 32, SCRYPT_PROFILE,
    (error, key) => error ? reject(error) : resolve(key))),
  encode: (text) => Buffer.from(text, 'utf8'), decode: (bytes) => Buffer.from(bytes).toString('utf8'),
  seal: (key, iv, data, aad) => {
    const cipher = createCipheriv('aes-256-gcm', key, iv); cipher.setAAD(aad);
    return { data: Buffer.concat([cipher.update(data), cipher.final()]), tag: cipher.getAuthTag() };
  },
  open: (key, iv, data, aad, tag) => {
    const decipher = createDecipheriv('aes-256-gcm', key, iv); decipher.setAAD(aad); decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(data), decipher.final()]);
  },
};

function pendingStorage(): PendingBookStorage {
  let contents: string | null = null;
  return {
    get exists() { return contents !== null; },
    read: async () => { if (contents === null) throw new Error('Pending file missing.'); return contents; },
    write: (value) => { contents = value; },
    delete: () => { contents = null; },
  };
}

function runtimeKey(): string { return randomBytes(32).toString('hex'); }

test('an interrupted profile creation restores its encrypted pending book before opening the session', async () => {
  const repository = new BookRepository(adapter(new DatabaseSync(':memory:')));
  const pending = pendingStorage();
  const book = createDemoBook('2026-10', '2026-10-25');
  const key = runtimeKey();
  try {
    repository.initialize();
    await stageInitialBook(book, key, pending, nodeCrypto);
    assert.equal(repository.load(), null);
    assert.deepEqual(await loadOrRecoverInitialBook(repository, pending, key, nodeCrypto), book);
    assert.deepEqual(repository.load(), book);
    assert.equal(pending.exists, false);
  } finally { repository.close(); }
});

test('a missing initial book and pending copy fail closed without inventing an empty balance', async () => {
  const repository = new BookRepository(adapter(new DatabaseSync(':memory:')));
  try {
    repository.initialize();
    await assert.rejects(loadOrRecoverInitialBook(repository, pendingStorage(), runtimeKey(), nodeCrypto), /nenhum saldo vazio será inventado/);
    assert.equal(repository.load(), null);
  } finally { repository.close(); }
});

test('a committed initial book wins over stale pending ciphertext and retries cleanup', async () => {
  const repository = new BookRepository(adapter(new DatabaseSync(':memory:')));
  const pending = pendingStorage();
  const book = createDemoBook('2026-10', '2026-10-25');
  try {
    repository.initialize(); repository.save(book, null);
    pending.write('stale ciphertext');
    assert.deepEqual(await loadOrRecoverInitialBook(repository, pending, runtimeKey(), nodeCrypto), book);
    assert.equal(pending.exists, false);
  } finally { repository.close(); }
});

test('real SQLite schema initializes idempotently and round-trips all demo data and audit', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize(); repository.initialize();
    assert.equal(repository.load(), null);
    const book = applyFinanceCommand(createDemoBook('2026-10', '2026-10-25'), { kind: 'save-reserve',
      reserve: { id: 'emergency', name: 'Emergência', accountId: 'digital', amountMinor: 20000 } }, context);
    repository.save(book, null);
    assert.deepEqual(repository.load(), book);
    assert.equal(database.prepare('PRAGMA foreign_keys').get()!.foreign_keys, 1);
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 3);
    assert.deepEqual(database.prepare('PRAGMA foreign_key_check').all(), []);
  } finally { repository.close(); }
});

test('synthetic data survive a SQLite close/reopen; this is a schema test, not SQLCipher certification', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-synthetic-'));
  const file = join(directory, 'test.sqlite');
  const book = createDemoBook('2026-10', '2026-10-25');
  try {
    const first = new BookRepository(adapter(new DatabaseSync(file)));
    first.initialize(); first.save(book, null); first.close();
    const second = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      second.initialize();
      assert.deepEqual(second.load(), book);
      assert.equal(accountBalance(second.load()!, 'digital', '2026-10-25'), 533600);
    } finally { second.close(); }
  } finally { unlinkSync(file); rmdirSync(directory); }
});

test('a movement retains distinct economic and cash dates after edits and SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-dates-'));
  const file = join(directory, 'test.sqlite');
  const book = createDemoBook('2026-10', '2026-10-25');
  const movement = { ...book.movements[0], id: 'date-persistence', title: 'Teste de datas',
    occurredOn: '2026-10-10' as const, settledOn: '2026-10-10' as const };
  try {
    const first = new BookRepository(adapter(new DatabaseSync(file)));
    first.initialize(); first.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => first.commit(next, previous, revision));
    store.save({ ...context, requestId: 'date-create', movement });
    store.save({ ...context, requestId: 'date-edit', movement: { ...movement,
      occurredOn: '2026-10-08', settledOn: '2026-10-17' } });
    const saved = store.snapshot();
    first.close();
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      const result = loaded.movements.find((entry) => entry.id === movement.id)!;
      assert.equal(result.occurredOn, '2026-10-08');
      assert.equal(result.settledOn, '2026-10-17');
      assert.equal(loaded.audit.length, book.audit.length + 2);
      assert.equal(accountBalance(loaded, 'digital', '2026-10-16'), accountBalance(book, 'digital', '2026-10-16'));
      assert.equal(accountBalance(loaded, 'digital', '2026-10-17'), accountBalance(book, 'digital', '2026-10-17') + movement.amountMinor);
    } finally { reopened.close(); }
  } finally { unlinkSync(file); rmdirSync(directory); }
});

test('retroactive accountless movement preserves its earlier ledger start after reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-retroactive-'));
  const file = join(directory, 'test.sqlite');
  const book = emptyBook('2026-10');
  try {
    const first = new BookRepository(adapter(new DatabaseSync(file)));
    first.initialize(); first.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => first.commit(next, previous, revision));
    store.save({ ...context, requestId: 'retroactive-save', movement: {
      id: 'retroactive-movement', title: 'Movimento fictício', currency: 'BRL', direction: 'expense', moneyType: 'digital', amountMinor: 1234,
      nature: 'realized', cardId: null, projectId: null, occurredOn: '2026-09-10', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-09-10',
    } });
    const saved = store.snapshot();
    first.close();
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      assert.deepEqual(reopened.load(), saved);
      assert.equal(reopened.load()!.openingMonth, '2026-09');
      assert.equal(reopened.load()!.movements[0].settledOn, '2026-09-10');
    } finally { reopened.close(); }
  } finally { unlinkSync(file); rmdirSync(directory); }
});

test('accountless monthly series commits atomically and survives SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-series-'));
  const file = join(directory, 'test.sqlite');
  const initial = emptyBook('2026-10');
  try {
    const first = new BookRepository(adapter(new DatabaseSync(file)));
    first.initialize(); first.save(initial, null);
    const store = new FinanceStore(initial, (next, revision, previous) => first.commit(next, previous, revision));
    store.execute({ kind: 'save-movement-series', months: 3, ruleId: 'synthetic-series', movement: {
      id: 'synthetic-record', title: 'Despesa fictícia', currency: 'BRL', direction: 'expense', moneyType: 'digital', amountMinor: 1234,
      nature: 'realized', cardId: null, projectId: null, occurredOn: '2026-10-15', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-10-15',
    } }, { ...context, requestId: 'series-save' });
    const saved = store.snapshot(); first.close();
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize(); const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(loaded.audit.length, 1);
      assert.equal(loaded.accounts.length, 0);
      assert.equal(bookMovements(loaded, '2026-12-31').length, 3);
    } finally { reopened.close(); }
  } finally { unlinkSync(file); rmdirSync(directory); }
});

test('a failure while saving the series rolls back both the record and its rule', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize(); const book = emptyBook('2026-10'); repository.save(book, null);
    database.exec("CREATE TRIGGER reject_series BEFORE INSERT ON recurrenceRules BEGIN SELECT RAISE(ABORT, 'synthetic series failure'); END");
    const store = new FinanceStore(book, (next, revision, previous) => repository.commit(next, previous, revision));
    assert.throws(() => store.execute({ kind: 'save-movement-series', months: 2, ruleId: 'synthetic-series', movement: {
      id: 'synthetic-record', title: 'Fictício', currency: 'BRL', direction: 'expense', moneyType: 'digital', amountMinor: 100,
      nature: 'realized', cardId: null, projectId: null, occurredOn: '2026-10-15', expectedOn: null, settledOn: '2026-10-15', plannedSettlementOn: null,
    } }, { ...context, requestId: 'fail-series' }), /synthetic series failure/);
    assert.deepEqual(repository.load(), book);
    assert.deepEqual(store.snapshot(), book);
  } finally { repository.close(); }
});

test('real foreign keys and integer constraints reject orphan references and fractional centavos', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    assert.throws(() => database.prepare('INSERT INTO obligations (id,payload) VALUES (?,?)').run('orphan', JSON.stringify({ id: 'orphan', operationId: 'missing', amountMinor: 100 })));
    assert.throws(() => database.prepare('INSERT INTO obligations (id,payload) VALUES (?,?)').run('fraction', JSON.stringify({ id: 'fraction', amountMinor: 1.5 })));
    assert.equal(database.prepare('SELECT count(*) AS total FROM obligations').get()!.total, 0);
  } finally { repository.close(); }
});

test('a real SQLite failure halfway through replacement rolls back records, metadata, requests and audit', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    repository.save(book, null);
    database.exec("CREATE TRIGGER reject_reserve BEFORE INSERT ON reserves BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END");
    const changed = applyFinanceCommand(book, { kind: 'save-reserve', reserve: { ...book.reserves[0], amountMinor: 20000 } }, context);
    assert.throws(() => repository.save(changed, 0));
    assert.deepEqual(repository.load(), book);
  } finally { repository.close(); }
});

test('command commits update changed rows without rewriting unrelated tables', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    repository.save(book, null);
    database.exec(`CREATE TRIGGER reject_account_rewrite BEFORE DELETE ON accounts
      BEGIN SELECT RAISE(ABORT, 'unrelated account rewrite'); END;
      CREATE TRIGGER reject_account_update BEFORE UPDATE ON accounts
      BEGIN SELECT RAISE(ABORT, 'unrelated account update'); END`);
    const movement = { ...book.movements[0], title: 'Salário corrigido' };
    const store = new FinanceStore(book, (next, revision, previous) => repository.commit(next, previous, revision));
    store.execute({ kind: 'save-movement', movement }, context);
    assert.deepEqual(repository.load(), store.snapshot());
    assert.equal(repository.load()!.movements[0].title, 'Salário corrigido');
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit').get()!.total, 1);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests').get()!.total, 1);
  } finally { repository.close(); }
});

test('incremental command failure rolls back changed rows and appended history', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    repository.save(book, null);
    database.exec("CREATE TRIGGER reject_audit BEFORE INSERT ON book_audit BEGIN SELECT RAISE(ABORT, 'synthetic audit failure'); END");
    const changed = applyFinanceCommand(book, { kind: 'save-reserve', reserve: { ...book.reserves[0], amountMinor: 65000 } }, context);
    assert.throws(() => repository.commit(changed, book, 0));
    assert.deepEqual(repository.load(), book);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests').get()!.total, 0);
  } finally { repository.close(); }
});

test('stale revisions cannot overwrite a newer persisted book and failed writes do not publish UI state', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize(); const book = createDemoBook('2026-10', '2026-10-25'); repository.save(book, null);
    const changed = applyFinanceCommand(book, { kind: 'set-cushion', amountMinor: 10000 }, context);
    repository.save(changed, 0);
    assert.throws(() => repository.save(book, 0));
    assert.deepEqual(repository.load(), changed);
    const store = new FinanceStore(book, (next, expected) => repository.save(next, expected));
    assert.throws(() => store.execute({ kind: 'set-cushion', amountMinor: 15000 }, { ...context, requestId: 'stale' }));
    assert.deepEqual(store.snapshot(), book);
  } finally { repository.close(); }
});

test('SQLCipher gate rejects a real plaintext SQLite runtime before sending the key or creating tables', () => {
  const database = new DatabaseSync(':memory:');
  let keySent = false;
  let closed = false;
  const port = adapter(database);
  const observed: BookDatabase = { ...port, execSync: (sql) => { if (sql.includes('PRAGMA key')) keySent = true; port.execSync(sql); },
    closeSync: () => { closed = true; } };
  try {
    assert.throws(() => openCipherRepository(() => observed, randomBytes(32)), /SQLCipher/);
    assert.equal(keySent, false); assert.equal(closed, true);
    assert.equal(database.prepare('SELECT count(*) AS total FROM sqlite_master').get()!.total, 0);
  } finally { database.close(); }
});

test('parameter binding preserves SQL-shaped titles without executing them', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize(); const book = createDemoBook('2026-10', '2026-10-25');
    book.movements[0].title = "'); DROP TABLE accounts; --";
    repository.save(book, null);
    assert.equal(repository.load()!.movements[0].title, book.movements[0].title);
    assert.equal(repository.load()!.accounts.length, 3);
  } finally { repository.close(); }
});

test('an unsupported schema version is refused without destructive migration', () => {
  const database = new DatabaseSync(':memory:');
  try {
    database.exec('PRAGMA user_version = 99');
    assert.throws(() => new BookRepository(adapter(database)).initialize(), /mais recente/);
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 99);
  } finally { database.close(); }
});

test('an interrupted schema migration rolls back tables and version and can be retried cleanly', () => {
  const database = new DatabaseSync(':memory:');
  const port = adapter(database);
  try {
    const failing = new BookRepository({ ...port, execSync: (sql) => {
      if (sql.includes('CREATE TABLE obligations')) throw new Error('synthetic migration failure');
      port.execSync(sql);
    } });
    assert.throws(() => failing.initialize());
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM sqlite_master').get()!.total, 0);
    new BookRepository(port).initialize();
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 3);
  } finally { database.close(); }
});

test('category defaults migrate additively, preserve linked movements, and roll back before retry', () => {
  const database = new DatabaseSync(':memory:');
  const port = adapter(database);
  const repository = new BookRepository(port);
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    book.categories.push({ id: 'old-unexpected-category', name: 'Imprevisto' });
    book.movements[0] = { ...book.movements[0]!, categoryId: 'old-unexpected-category' };
    repository.save(book, null);
    database.prepare('DELETE FROM categories WHERE id LIKE ?').run('system-category-%');
    database.exec('PRAGMA user_version = 1');
    const prior = repository.load()!;
    const priorRows = database.prepare('SELECT id, payload FROM categories ORDER BY rowid').all();

    let inserted = 0;
    const failing = new BookRepository({ ...port, runSync: (sql, ...parameters) => {
      if (sql.startsWith('INSERT INTO categories') && ++inserted === 2) throw new Error('synthetic v2 migration failure');
      return port.runSync(sql, ...parameters);
    } });
    assert.throws(() => failing.initialize(), /synthetic v2 migration failure/);
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 1);
    assert.deepEqual(database.prepare('SELECT id, payload FROM categories ORDER BY rowid').all(), priorRows);

    repository.initialize();
    const migrated = repository.load()!;
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 3);
    assert.deepEqual(migrated.movements, prior.movements);
    assert.deepEqual(migrated.audit, prior.audit);
    assert.deepEqual(migrated.requests, prior.requests);
    assert.equal(migrated.categories.find((entry) => entry.id === 'old-unexpected-category')?.type, 'unexpected');
    assert.deepEqual(migrated.categories.filter((entry) => entry.id.startsWith('system-category-')).map((entry) => entry.type),
      ['project', 'leisure', 'recurring', 'extra']);
  } finally { repository.close(); }
});

test('project lifecycle migration marks legacy dates unknown and preserves the book transactionally', () => {
  const database = new DatabaseSync(':memory:');
  const port = adapter(database);
  const repository = new BookRepository(port);
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    book.projects = book.projects.map(({ id, name, description }) => ({ id, name, description }));
    repository.save(book, null);
    const prior = repository.load()!;
    database.exec('PRAGMA user_version = 2');

    let updates = 0;
    const failing = new BookRepository({ ...port, runSync: (sql, ...parameters) => {
      if (sql.startsWith('UPDATE projects') && ++updates === 1) throw new Error('synthetic v3 migration failure');
      return port.runSync(sql, ...parameters);
    } });
    assert.throws(() => failing.initialize(), /synthetic v3 migration failure/);
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 2);
    assert.equal(JSON.parse(database.prepare('SELECT payload FROM projects WHERE id = ?').get('food')!.payload as string).effectiveFrom, undefined);

    repository.initialize();
    const migrated = repository.load()!;
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 3);
    assert.deepEqual(migrated.projects.map((project) => [project.effectiveFrom, project.closedOn]), [[null, null], [null, null]]);
    assert.deepEqual(migrated.movements, prior.movements);
    assert.deepEqual(migrated.audit, prior.audit);
    assert.deepEqual(migrated.requests, prior.requests);
  } finally { repository.close(); }
});
