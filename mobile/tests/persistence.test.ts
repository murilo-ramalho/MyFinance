import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { createCipheriv, createDecipheriv, randomBytes, scrypt } from 'node:crypto';
import { mkdtempSync, readFileSync, rmdirSync, unlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { BookRepository, openCipherRepository, type BookDatabase, type SqlValue } from '../src/persistence/bookRepository.ts';
import { createDemoBook } from '../src/demo/demoData.ts';
import { emptyBook } from '../src/domain/book.ts';
import { applyFinanceCommand } from '../src/domain/bookCommands.ts';
import { accountBalance, assetPosition, bookMovements, budgetSummary, dailyCashForecast, financialPosition, productionSummary, protectedMinor, stockPosition } from '../src/domain/bookSelectors.ts';
import { summarizeMonth } from '../src/domain/movements.ts';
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

interface AcceptanceExample {
  id: string;
  planned?: number;
  actual?: number;
  expectedDifference?: number;
  sale?: number;
  productionCost?: number;
  expectedGrossProfit?: number;
  purchaseMinor?: number;
  refundMinor?: number;
  expectedNetMinor?: number;
}

function acceptanceExample(id: string): AcceptanceExample {
  const fixture = JSON.parse(readFileSync(new URL('../../docs/18-cenarios-de-aceite.json', import.meta.url), 'utf8')) as {
    examples: AcceptanceExample[];
  };
  const example = fixture.examples.find((entry) => entry.id === id);
  if (!example) throw new Error(`Cenário de aceite ${id} ausente.`);
  return example;
}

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

test('canonical budget, production and refund examples survive SQLite close and reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-acceptance-fixtures-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    repository = new BookRepository(adapter(new DatabaseSync(file)));
    repository.initialize();
    const initial = emptyBook('2026-10');
    initial.accounts = [{ id: 'acceptance-cash', name: 'Conta sintética de aceite', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 100000, eligible: true }];
    initial.categories = [{ id: 'acceptance-food', name: 'Alimentação', type: 'custom' }];
    initial.projects = [{ id: 'acceptance-print', name: 'Impressão', description: 'Cenário sintético docs/18',
      effectiveFrom: '2026-10-01', closedOn: null }];
    repository.save(initial, null);

    const store = new FinanceStore(initial, (next, revision, previous) => repository!.commit(next, previous, revision));
    let requestNumber = 0;
    const execute = (command: Parameters<typeof store.execute>[0], label: string) => store.execute(command, {
      requestId: `acceptance-${label}`, today: '2026-10-31',
      recordedAt: `2026-10-31T15:00:${String(requestNumber++).padStart(2, '0')}.000Z`,
    });
    const food = acceptanceExample('FOOD-01');
    const firstPrint = acceptanceExample('PRINT-01');
    const secondPrint = acceptanceExample('PRINT-02');
    const refundFixture = acceptanceExample('REFUND-01');
    assert.equal(food.planned, 60000);
    assert.equal(firstPrint.sale! - firstPrint.productionCost!, firstPrint.expectedGrossProfit);
    assert.equal(secondPrint.sale! - secondPrint.productionCost!, secondPrint.expectedGrossProfit);
    assert.equal(refundFixture.purchaseMinor! + refundFixture.refundMinor!, refundFixture.expectedNetMinor);

    execute({ kind: 'save-budget', budget: { id: 'acceptance-food-budget', categoryId: 'acceptance-food',
      month: '2026-10', amountMinor: food.planned!, baselineMinor: food.planned! } }, 'food-budget');
    execute({ kind: 'create-operation', operation: { id: 'acceptance-food-actual', title: 'Despesa FOOD-01',
      direction: 'expense', amountMinor: food.actual!, nature: 'commitment', occurredOn: '2026-10-21', expectedOn: null,
      accountId: 'acceptance-cash', categoryId: 'acceptance-food', projectId: null, cardId: null, paymentMethod: 'pix',
      dueOn: '2026-10-21', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: food.actual!, settledOn: '2026-10-21' } }, 'food-actual');

    for (const [fixture, id] of [[firstPrint, 'PRINT-01'], [secondPrint, 'PRINT-02']] as const) {
      const operationId = `acceptance-sale-${id}`;
      execute({ kind: 'create-operation', operation: { id: operationId, title: `Venda ${id}`, direction: 'income',
        amountMinor: fixture.sale!, nature: 'commitment', occurredOn: '2026-10-22', expectedOn: null,
        accountId: 'acceptance-cash', categoryId: null, projectId: 'acceptance-print', cardId: null, paymentMethod: 'pix',
        dueOn: '2026-10-22', installmentCount: 1, shortMonthPolicy: 'last-day' } }, `${id}-sale`);
      execute({ kind: 'save-production-cost', cost: { id: `acceptance-cost-${id}`, title: `Custo ${id}`,
        projectId: 'acceptance-print', saleOperationId: operationId, amountMinor: fixture.productionCost!, occurredOn: '2026-10-22' } }, `${id}-cost`);
    }

    const beforeRefundPurchase = accountBalance(store.snapshot(), 'acceptance-cash', '2026-10-24');
    const purchaseAmount = -refundFixture.purchaseMinor!;
    execute({ kind: 'create-operation', operation: { id: 'acceptance-refund-purchase', title: 'Compra REFUND-01',
      direction: 'expense', amountMinor: purchaseAmount, nature: 'commitment', occurredOn: '2026-10-24', expectedOn: null,
      accountId: 'acceptance-cash', categoryId: null, projectId: null, cardId: null, paymentMethod: 'pix',
      dueOn: '2026-10-24', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: purchaseAmount, settledOn: '2026-10-24' } }, 'refund-purchase');
    const refund = { id: 'acceptance-refund', operationId: 'acceptance-refund-purchase', amountMinor: refundFixture.refundMinor!,
      status: 'pending' as const, plannedOn: '2026-10-25' as const, receivedOn: null, destination: 'account' as const,
      accountId: 'acceptance-cash', cardId: null, reason: 'Cenário sintético REFUND-01' };
    execute({ kind: 'request-refund', refund }, 'refund-request');
    assert.equal(accountBalance(store.snapshot(), 'acceptance-cash', '2026-10-24'), beforeRefundPurchase - purchaseAmount);
    assert.equal(accountBalance(store.snapshot(), 'acceptance-cash', '2026-10-25'), beforeRefundPurchase - purchaseAmount);
    execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-10-25' }, 'refund-received');

    const assertCanonicalResults = (book: ReturnType<typeof store.snapshot>) => {
      assert.deepEqual(budgetSummary(book, 'acceptance-food-budget'), {
        baselineMinor: food.planned, plannedMinor: food.planned, spentMinor: food.actual,
        deviationMinor: food.expectedDifference, deviationBasisPoints: 600,
      });
      assert.equal(productionSummary(book, 'acceptance-print').grossResultMinor,
        firstPrint.expectedGrossProfit! + secondPrint.expectedGrossProfit!);
      assert.equal(book.productionCosts.length, 2);
      assert.equal(book.operations.filter((operation) => operation.id.startsWith('acceptance-sale-')).length, 2);
      assert.equal(accountBalance(book, 'acceptance-cash', '2026-10-25'), beforeRefundPurchase);
      assert.equal(book.refunds.find((entry) => entry.id === refund.id)?.status, 'received');
    };

    const committed = store.snapshot();
    assertCanonicalResults(committed);
    assert.deepEqual(repository.load(), committed);
    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    const reopened = reopenedRepository.load()!;
    assert.deepEqual(reopened, committed);
    assertCanonicalResults(reopened);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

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
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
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

test('reconciling a saved forecast replaces the same movement and persists actual cash once', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-reconcile-'));
  const file = join(directory, 'test.sqlite');
  const initial = emptyBook('2026-10');
  const forecast = {
    id: 'reconciled-forecast', title: 'Compra prevista', currency: 'BRL' as const, direction: 'expense' as const,
    moneyType: 'digital' as const, amountMinor: 60000, nature: 'forecast' as const, occurredOn: null,
    expectedOn: '2026-10-25' as const, settledOn: null, plannedSettlementOn: '2026-10-25' as const,
    cardId: null, projectId: null, categoryId: null,
  };
  const actual = { ...forecast, title: 'Compra realizada', amountMinor: 63600, nature: 'realized' as const,
    occurredOn: '2026-10-25' as const, expectedOn: null, settledOn: '2026-10-25' as const,
    plannedSettlementOn: null };
  let first: BookRepository | null = null;
  try {
    first = new BookRepository(adapter(new DatabaseSync(file)));
    first.initialize(); first.save(initial, null);
    const store = new FinanceStore(initial, (next, revision, previous) => first!.commit(next, previous, revision));
    store.save({ ...context, requestId: 'save-reconciliation-forecast', movement: forecast });
    const before = store.snapshot();
    const beforeRows = bookMovements(before, '2026-10-31').filter((row) => row.id === forecast.id);
    const beforeMonth = summarizeMonth(bookMovements(before, '2026-10-31'), '2026-10', 0);
    assert.equal(beforeRows.length, 1);
    assert.equal(beforeMonth.forecastOutflowMinor, 60000);
    assert.equal(beforeMonth.realizedOutflowMinor, 0);

    store.save({ ...context, requestId: 'reconcile-forecast-as-actual', movement: actual });
    const reconciled = store.snapshot();
    const rows = bookMovements(reconciled, '2026-10-31').filter((row) => row.id === forecast.id);
    const month = summarizeMonth(bookMovements(reconciled, '2026-10-31'), '2026-10', 0);
    assert.equal(reconciled.movements.filter((row) => row.id === forecast.id).length, 1);
    assert.equal(rows.length, 1);
    assert.equal(rows[0]!.nature, 'realized');
    assert.equal(month.forecastOutflowMinor, 0);
    assert.equal(month.realizedOutflowMinor, 63600);
    assert.equal(month.closingBalanceMinor, -63600);
    const revision = reconciled.audit.find((entry) => entry.requestId === 'reconcile-forecast-as-actual')!;
    const change = revision.changes.find((entry) => entry.table === 'movements' && entry.id === forecast.id)!;
    assert.deepEqual(change.before, forecast);
    assert.deepEqual(change.after, actual);

    first.close(); first = null;
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      assert.deepEqual(reopened.load(), reconciled);
    } finally { reopened.close(); }
  } finally {
    first?.close(); unlinkSync(file); rmdirSync(directory);
  }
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

test('a materialized recurrence override rolls back on failure and commits the matching operation and obligation on retry', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initial = emptyBook('2026-10');
    initial.accounts = [{ id: 'recurrence-cash', name: 'Conta sintética', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: true }];
    const rule = { id: 'atomic-override-series', title: 'Conta mensal', version: 1, kind: 'monthly' as const,
      anchorOn: '2026-11-10' as const, interval: 1, endOn: '2027-01-10' as const, count: 3,
      shortMonthPolicy: 'last-day' as const, canceledFrom: null, contractual: false, amountMinor: 5000,
      direction: 'expense' as const, accountId: 'recurrence-cash', categoryId: null, projectId: null,
      lastCompletedOn: null, completedCount: 0, conditionNote: null };
    const withRule = applyFinanceCommand(initial, { kind: 'save-recurrence', rule },
      { ...context, requestId: 'create-atomic-override-rule' });
    const seeded = applyFinanceCommand(withRule, { kind: 'materialize-occurrence', ruleId: rule.id, position: 1,
      through: '2026-12-31' }, { ...context, requestId: 'materialize-atomic-override-cycle' });
    repository.save(seeded, null);
    const store = new FinanceStore(seeded, (next, revision, previous) => repository.commit(next, previous, revision));
    const before = store.snapshot();
    const exceptionId = 'atomic-override-exception';
    database.exec(`CREATE TRIGGER reject_materialized_override BEFORE INSERT ON recurrenceExceptions
      WHEN NEW.id = '${exceptionId}' BEGIN SELECT RAISE(ABORT, 'synthetic recurrence override failure'); END`);

    assert.throws(() => store.execute({ kind: 'recurrence-exception', exception: { id: exceptionId,
      ruleId: rule.id, position: 1, action: 'override', date: '2026-12-15', amountMinor: 7000,
      title: 'Ciclo revisado' } }, { ...context, requestId: 'fail-materialized-override' }), /synthetic recurrence override failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare('SELECT count(*) AS total FROM recurrenceExceptions WHERE id = ?').get(exceptionId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('fail-materialized-override')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('fail-materialized-override')!.total, 0);

    database.exec('DROP TRIGGER IF EXISTS reject_materialized_override');
    const successfulRequest = { ...context, requestId: 'save-materialized-override' };
    store.execute({ kind: 'recurrence-exception', exception: { id: exceptionId,
      ruleId: rule.id, position: 1, action: 'override', date: '2026-12-15', amountMinor: 7000,
      title: 'Ciclo revisado' } }, successfulRequest);
    const committed = store.snapshot();
    const revisedOperation = committed.operations.find((entry) => entry.id === before.operations[0].id);
    const revisedObligation = committed.obligations.find((entry) => entry.id === before.obligations[0].id);
    assert.equal(revisedOperation?.amountMinor, 7000);
    assert.equal(revisedOperation?.expectedOn, '2026-12-15');
    assert.equal(revisedObligation?.amountMinor, 7000);
    assert.equal(revisedObligation?.plannedOn, '2026-12-15');
    assert.deepEqual(repository.load(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, before.audit.length + 1);
    const revisionAfterCommit = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;

    store.execute({ kind: 'recurrence-exception', exception: { id: exceptionId,
      ruleId: rule.id, position: 1, action: 'override', date: '2026-12-15', amountMinor: 7000,
      title: 'Ciclo revisado' } }, successfulRequest);
    assert.deepEqual(store.snapshot(), committed);
    assert.deepEqual(repository.load(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterCommit);
  } finally { repository.close(); }
});

test('materializing a recurrence rolls back its operation when saving the obligation fails', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initial = emptyBook('2026-10');
    initial.accounts = [{ id: 'materialize-cash', name: 'Conta sintética', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: true }];
    const rule = { id: 'atomic-materialize-series', title: 'Conta mensal', version: 1, kind: 'monthly' as const,
      anchorOn: '2026-11-10' as const, interval: 1, endOn: '2027-01-10' as const, count: 3,
      shortMonthPolicy: 'last-day' as const, canceledFrom: null, contractual: false, amountMinor: 5000,
      direction: 'expense' as const, accountId: 'materialize-cash', categoryId: null, projectId: null,
      lastCompletedOn: null, completedCount: 0, conditionNote: null };
    const seeded = applyFinanceCommand(initial, { kind: 'save-recurrence', rule },
      { ...context, requestId: 'create-atomic-materialize-rule' });
    repository.save(seeded, null);
    const store = new FinanceStore(seeded, (next, revision, previous) => repository.commit(next, previous, revision));
    const before = store.snapshot();
    const operationId = `occurrence:${rule.id}:0`;
    const obligationId = `${operationId}:installment:1`;
    const request = { ...context, requestId: 'materialize-atomic-occurrence' };
    database.exec(`CREATE TRIGGER reject_materialized_obligation BEFORE INSERT ON obligations
      WHEN NEW.id = '${obligationId}' BEGIN SELECT RAISE(ABORT, 'synthetic occurrence obligation failure'); END`);

    assert.throws(() => store.execute({ kind: 'materialize-occurrence', ruleId: rule.id, position: 0,
      through: '2026-11-30' }, request), /synthetic occurrence obligation failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare('SELECT count(*) AS total FROM operations WHERE id = ?').get(operationId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM obligations WHERE id = ?').get(obligationId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(request.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(request.requestId)!.total, 0);

    database.exec('DROP TRIGGER IF EXISTS reject_materialized_obligation');
    store.execute({ kind: 'materialize-occurrence', ruleId: rule.id, position: 0, through: '2026-11-30' }, request);
    const committed = store.snapshot();
    const committedOperation = committed.operations.find((entry) => entry.id === operationId);
    const committedObligation = committed.obligations.find((entry) => entry.id === obligationId);
    assert.equal(committedOperation?.recurrenceKey, `${rule.id}:0`);
    assert.equal(committedOperation?.expectedOn, '2026-11-10');
    assert.equal(committedObligation?.operationId, operationId);
    assert.equal(committedObligation?.plannedOn, '2026-11-10');
    assert.deepEqual(repository.load(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, before.audit.length + 1);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(request.requestId)!.total, 1);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(request.requestId)!.total, 1);
    const revisionAfterCommit = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;

    store.execute({ kind: 'materialize-occurrence', ruleId: rule.id, position: 0, through: '2026-11-30' }, request);
    assert.deepEqual(store.snapshot(), committed);
    assert.deepEqual(repository.load(), committed);
    assert.equal(database.prepare('SELECT count(*) AS total FROM operations WHERE id = ?').get(operationId)!.total, 1);
    assert.equal(database.prepare('SELECT count(*) AS total FROM obligations WHERE id = ?').get(obligationId)!.total, 1);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterCommit);
  } finally { repository.close(); }
});

test('correcting a payment to before its due date and receiving a refund preserves both cash dates and history after reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-payment-refund-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const initial = emptyBook('2026-11');
    initial.accounts = [
      { id: 'ct050-cash', name: 'Conta sintética CT-050', currency: 'BRL', kind: 'cash',
        moneyType: 'digital', openingOn: '2026-11-01', openingMinor: 50000, eligible: true },
      { id: 'ct050-refund-destination', name: 'Destino sintético CT-050', currency: 'BRL', kind: 'cash',
        moneyType: 'digital', openingOn: '2026-11-01', openingMinor: 7000, eligible: true },
    ];
    const request = (requestId: string, second: string, reason?: string) => ({
      requestId, today: '2026-12-01' as const, recordedAt: `2026-12-01T10:00:${second}.000Z`,
      ...(reason ? { reason } : {}),
    });
    const operationId = 'ct050-early-paid-operation';
    const seeded = applyFinanceCommand(initial, { kind: 'create-operation', operation: {
      id: operationId, title: 'Compra sintética CT-050', direction: 'expense', amountMinor: 25000,
      nature: 'commitment', occurredOn: '2026-11-03', expectedOn: null, accountId: 'ct050-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-30', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 0,
    } }, request('ct050-create-operation', '00'));
    repository.save(seeded, null);
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const obligationId = `${operationId}:installment:1`;
    const dueDatePayment = { id: 'ct050-payment', obligationId, amountMinor: 25000,
      settledOn: '2026-11-30' as const, accountId: 'ct050-cash', method: 'cash' as const, creditRefundId: null };
    store.execute({ kind: 'settle', settlement: dueDatePayment }, request('ct050-settle-on-due-date', '01'));
    const correctionReason = 'Data de pagamento corrigida para a data efetiva.';
    store.execute({ kind: 'correct-settlement', settlement: { ...dueDatePayment, settledOn: '2026-11-10' } },
      request('ct050-correct-payment-date', '02', correctionReason));
    const correctedBook = store.snapshot();
    const correctionAudit = correctedBook.audit.at(-1)!;
    const settlementChange = correctionAudit.changes.find((change) => change.table === 'settlements' && change.id === dueDatePayment.id);
    assert.equal(correctionAudit.kind, 'correct-settlement');
    assert.equal(correctionAudit.reason, correctionReason);
    assert.equal((settlementChange?.before as { settledOn: string }).settledOn, '2026-11-30');
    assert.equal((settlementChange?.after as { settledOn: string }).settledOn, '2026-11-10');

    const refund = { id: 'ct050-refund', operationId, amountMinor: 10000, status: 'pending' as const,
      plannedOn: '2026-11-15' as const, receivedOn: null, destination: 'account' as const,
      accountId: 'ct050-refund-destination', cardId: null, reason: 'Devolução parcial sintética' };
    store.execute({ kind: 'request-refund', refund }, request('ct050-request-refund', '03'));
    const pending = store.snapshot();
    assert.equal(accountBalance(pending, 'ct050-cash', '2026-11-09'), 50000);
    assert.equal(accountBalance(pending, 'ct050-cash', '2026-11-10'), 25000);
    assert.equal(accountBalance(pending, 'ct050-cash', '2026-11-19'), 25000);
    assert.equal(accountBalance(pending, 'ct050-cash', '2026-11-30'), 25000);
    assert.equal(accountBalance(pending, 'ct050-refund-destination', '2026-11-19'), 7000);
    assert.equal(accountBalance(pending, 'ct050-refund-destination', '2026-11-30'), 7000);

    const receivedContext = request('ct050-receive-refund', '04');
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' }, receivedContext);
    const committed = store.snapshot();
    const operation = committed.operations.find((entry) => entry.id === operationId);
    const obligation = committed.obligations.find((entry) => entry.id === obligationId);
    const payment = committed.settlements.find((entry) => entry.id === dueDatePayment.id);
    const received = committed.refunds.find((entry) => entry.id === refund.id);
    assert.equal(accountBalance(committed, 'ct050-cash', '2026-11-19'), 25000);
    assert.equal(accountBalance(committed, 'ct050-cash', '2026-11-20'), 25000);
    assert.equal(accountBalance(committed, 'ct050-cash', '2026-11-30'), 25000);
    assert.equal(accountBalance(committed, 'ct050-refund-destination', '2026-11-19'), 7000);
    assert.equal(accountBalance(committed, 'ct050-refund-destination', '2026-11-20'), 17000);
    assert.equal(accountBalance(committed, 'ct050-refund-destination', '2026-11-30'), 17000);
    assert.equal(operation?.occurredOn, '2026-11-03');
    assert.equal(operation?.amountMinor, 25000);
    assert.equal(obligation?.dueOn, '2026-11-30');
    assert.equal(payment?.settledOn, '2026-11-10');
    assert.equal(received?.status, 'received');
    assert.equal(received?.receivedOn, '2026-11-20');
    assert.equal(received?.accountId, 'ct050-refund-destination');
    assert.equal(committed.settlements.length, 1);
    assert.equal(committed.refunds.length, 1);
    assert.deepEqual(repository.load(), committed);

    const revisionAfterReceipt = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' }, receivedContext);
    assert.deepEqual(store.snapshot(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterReceipt);

    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    const reopened = reopenedRepository.load()!;
    assert.deepEqual(reopened, committed);
    assert.equal(accountBalance(reopened, 'ct050-cash', '2026-11-30'), 25000);
    assert.equal(accountBalance(reopened, 'ct050-refund-destination', '2026-11-30'), 17000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('refund eligibility and payment amount correction stay consistent after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-refund-correction-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const initial = emptyBook('2026-10');
    initial.accounts = [{ id: 'ct238-cash', name: 'Conta sintética CT-238', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true }];
    const request = (requestId: string, second: string, reason?: string) => ({
      requestId, today: '2026-12-01' as const, recordedAt: `2026-12-01T11:00:${second}.000Z`,
      ...(reason ? { reason } : {}),
    });
    const operationId = 'ct238-paid-operation';
    const seeded = applyFinanceCommand(initial, { kind: 'create-operation', operation: {
      id: operationId, title: 'Compra sintética CT-238', direction: 'expense', amountMinor: 10000,
      nature: 'commitment', occurredOn: '2026-10-20', expectedOn: null, accountId: 'ct238-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-10', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 0,
    } }, request('ct238-create-operation', '00'));
    repository.save(seeded, null);
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const payment = { id: 'ct238-payment', obligationId: `${operationId}:installment:1`, amountMinor: 10000,
      settledOn: '2026-10-28' as const, accountId: 'ct238-cash', method: 'cash' as const, creditRefundId: null };
    store.execute({ kind: 'settle', settlement: payment }, request('ct238-settle', '01'));
    const makeRefund = (id: string, amountMinor: number) => ({ id, operationId, amountMinor, status: 'pending' as const,
      plannedOn: '2026-10-31' as const, receivedOn: null, destination: 'account' as const,
      accountId: 'ct238-cash', cardId: null, reason: 'Devolução parcial sintética' });
    store.execute({ kind: 'request-refund', refund: makeRefund('ct238-received-refund', 4000) }, request('ct238-request-received', '02'));
    store.execute({ kind: 'receive-refund', refundId: 'ct238-received-refund', receivedOn: '2026-10-31' }, request('ct238-receive-first', '03'));
    store.execute({ kind: 'request-refund', refund: makeRefund('ct238-pending-refund', 5000) }, request('ct238-request-pending', '04'));

    const reducedPayment = { ...payment, amountMinor: 8000 };
    const beforeInvalidCorrection = store.snapshot();
    const revisionBeforeInvalidCorrection = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    assert.throws(() => store.execute({ kind: 'correct-settlement', settlement: reducedPayment },
      request('ct238-reject-correction', '05', 'Correção de valor após conferência')), /Reembolso excede o valor elegível/);
    assert.deepEqual(store.snapshot(), beforeInvalidCorrection);
    assert.deepEqual(repository.load(), beforeInvalidCorrection);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeInvalidCorrection);

    store.execute({ kind: 'cancel-refund', refundId: 'ct238-pending-refund' }, request('ct238-cancel-pending', '06'));
    const correctionContext = request('ct240-correction-retry', '07', 'Correção de valor após conferência');
    const beforeAuditFailure = store.snapshot();
    const revisionBeforeAuditFailure = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    database.exec("CREATE TRIGGER reject_refund_correction_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'ct240-correction-retry' BEGIN SELECT RAISE(ABORT, 'synthetic correction audit failure'); END");
    assert.throws(() => store.execute({ kind: 'correct-settlement', settlement: reducedPayment }, correctionContext), /synthetic correction audit failure/);
    assert.deepEqual(store.snapshot(), beforeAuditFailure);
    assert.deepEqual(repository.load(), beforeAuditFailure);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(correctionContext.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(correctionContext.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeAuditFailure);
    database.exec('DROP TRIGGER reject_refund_correction_audit');
    store.execute({ kind: 'correct-settlement', settlement: reducedPayment }, correctionContext);
    store.execute({ kind: 'request-refund', refund: makeRefund('ct238-replacement-refund', 4000) }, request('ct238-request-replacement', '08'));
    const beforeExcess = store.snapshot();
    const revisionBeforeExcess = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    assert.throws(() => store.execute({ kind: 'request-refund', refund: makeRefund('ct238-one-cent-over', 1) },
      request('ct238-reject-excess', '09')), /Reembolso excede o valor elegível/);
    assert.deepEqual(store.snapshot(), beforeExcess);
    assert.deepEqual(repository.load(), beforeExcess);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeExcess);
    store.execute({ kind: 'receive-refund', refundId: 'ct238-replacement-refund', receivedOn: '2026-11-10' }, request('ct238-receive-replacement', '10'));

    const committed = store.snapshot();
    assert.equal(committed.operations.find((entry) => entry.id === operationId)?.occurredOn, '2026-10-20');
    assert.equal(committed.obligations.find((entry) => entry.operationId === operationId)?.dueOn, '2026-11-10');
    assert.deepEqual(committed.refunds.map((entry) => [entry.id, entry.status]), [
      ['ct238-received-refund', 'received'], ['ct238-pending-refund', 'cancelled'], ['ct238-replacement-refund', 'received'],
    ]);
    assert.equal(committed.audit.find((entry) => entry.requestId === 'ct240-correction-retry')?.reason,
      'Correção de valor após conferência');
    assert.equal(accountBalance(committed, 'ct238-cash', '2026-10-27'), 500000);
    assert.equal(accountBalance(committed, 'ct238-cash', '2026-10-28'), 492000);
    assert.equal(accountBalance(committed, 'ct238-cash', '2026-10-31'), 496000);
    assert.equal(accountBalance(committed, 'ct238-cash', '2026-11-09'), 496000);
    assert.equal(accountBalance(committed, 'ct238-cash', '2026-11-10'), 500000);

    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    const reopened = reopenedRepository.load()!;
    assert.deepEqual(reopened, committed);
    assert.equal(accountBalance(reopened, 'ct238-cash', '2026-11-10'), 500000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('a received sale return debits its selected account, rolls back audit failure, and survives SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-sale-return-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const seeded = emptyBook('2026-11');
    seeded.accounts = [
      { id: 'ct223-sale-account', name: 'Conta da venda CT-223', currency: 'BRL', kind: 'cash',
        moneyType: 'digital', openingOn: '2026-11-01', openingMinor: 10000, eligible: true },
      { id: 'ct223-return-account', name: 'Conta da devolução CT-223', currency: 'BRL', kind: 'cash',
        moneyType: 'physical', openingOn: '2026-11-01', openingMinor: 40000, eligible: true },
    ];
    repository.save(seeded, null);
    const request = (requestId: string, second: string) => ({ requestId, today: '2026-12-01' as const,
      recordedAt: `2026-12-01T10:00:${second}.000Z` });
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const saleId = 'ct223-customer-sale';
    store.execute({ kind: 'create-operation', operation: {
      id: saleId, title: 'Venda sintética CT-223', direction: 'income', amountMinor: 20000,
      nature: 'commitment', occurredOn: '2026-11-10', expectedOn: '2026-11-10', accountId: 'ct223-sale-account',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-10', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 20000, settledOn: '2026-11-10',
    } }, request('ct223-create-sale', '00'));
    const saleBook = store.snapshot();
    assert.equal(accountBalance(saleBook, 'ct223-sale-account', '2026-11-10'), 30000);
    assert.equal(accountBalance(saleBook, 'ct223-return-account', '2026-11-10'), 40000);

    const refund = { id: 'ct223-customer-return', operationId: saleId, amountMinor: 5000,
      status: 'pending' as const, plannedOn: '2026-11-15' as const, receivedOn: null,
      destination: 'account' as const, accountId: 'ct223-return-account', cardId: null, reason: 'Devolução sintética CT-223' };
    store.execute({ kind: 'request-refund', refund }, request('ct223-request-return', '01'));
    const pending = store.snapshot();
    const pendingMovement = bookMovements(pending, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
    assert.equal(pendingMovement.direction, 'expense');
    assert.equal(pendingMovement.nature, 'commitment');
    assert.equal(pendingMovement.accountId, 'ct223-return-account');
    assert.equal(accountBalance(pending, 'ct223-sale-account', '2026-11-19'), 30000);
    assert.equal(accountBalance(pending, 'ct223-return-account', '2026-11-19'), 40000);

    const receiptRequest = request('ct224-receive-return', '02');
    const beforeReceipt = store.snapshot();
    const revisionBeforeReceipt = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    database.exec("CREATE TRIGGER reject_sale_return_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'ct224-receive-return' BEGIN SELECT RAISE(ABORT, 'synthetic sale return audit failure'); END");
    assert.throws(() => store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' }, receiptRequest),
      /synthetic sale return audit failure/);
    assert.deepEqual(repository.load(), beforeReceipt);
    assert.deepEqual(store.snapshot(), beforeReceipt);
    assert.equal(beforeReceipt.refunds.find((entry) => entry.id === refund.id)?.status, 'pending');
    assert.equal(accountBalance(beforeReceipt, 'ct223-sale-account', '2026-11-20'), 30000);
    assert.equal(accountBalance(beforeReceipt, 'ct223-return-account', '2026-11-20'), 40000);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(receiptRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(receiptRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeReceipt);

    database.exec('DROP TRIGGER reject_sale_return_audit');
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' }, receiptRequest);
    const committed = store.snapshot();
    const receivedMovement = bookMovements(committed, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
    assert.equal(receivedMovement.direction, 'expense');
    assert.equal(receivedMovement.nature, 'realized');
    assert.equal(receivedMovement.settledOn, '2026-11-20');
    assert.equal(receivedMovement.accountId, 'ct223-return-account');
    assert.equal(accountBalance(committed, 'ct223-sale-account', '2026-11-20'), 30000);
    assert.equal(accountBalance(committed, 'ct223-return-account', '2026-11-19'), 40000);
    assert.equal(accountBalance(committed, 'ct223-return-account', '2026-11-20'), 35000);
    assert.equal(committed.operations.find((entry) => entry.id === saleId)?.direction, 'income');
    assert.equal(committed.settlements.length, 1);
    assert.equal(committed.refunds.find((entry) => entry.id === refund.id)?.status, 'received');
    assert.deepEqual(repository.load(), committed);

    const revisionAfterReceipt = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' }, receiptRequest);
    assert.deepEqual(store.snapshot(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterReceipt);

    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    const reopened = reopenedRepository.load()!;
    assert.deepEqual(reopened, committed);
    assert.equal(accountBalance(reopened, 'ct223-sale-account', '2026-11-30'), 30000);
    assert.equal(accountBalance(reopened, 'ct223-return-account', '2026-11-30'), 35000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('canceling an unreceived sale removes its receivable and persists without creating cash outflow', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-unreceived-sale-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const seeded = emptyBook('2026-11');
    seeded.accounts = [{ id: 'ct225-cash', name: 'Conta CT-225', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
    repository.save(seeded, null);
    const request = (requestId: string, second: string) => ({ requestId, today: '2026-12-01' as const,
      recordedAt: `2026-12-01T11:00:${second}.000Z` });
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const saleId = 'ct225-unreceived-sale';
    const obligationId = `${saleId}:installment:1`;
    store.execute({ kind: 'create-operation', operation: {
      id: saleId, title: 'Venda sintética ainda não recebida CT-225', direction: 'income', amountMinor: 20000,
      nature: 'commitment', occurredOn: '2026-11-10', expectedOn: '2026-11-25', accountId: 'ct225-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-25', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 0,
    } }, request('ct225-create-sale', '00'));
    const beforeCancellation = store.snapshot();
    const receivable = bookMovements(beforeCancellation, '2026-11-30').find((entry) => entry.operationId === saleId
      && entry.obligationId === obligationId)!;
    assert.equal(receivable.direction, 'income');
    assert.equal(receivable.nature, 'commitment');
    assert.equal(receivable.plannedSettlementOn, '2026-11-25');
    assert.equal(accountBalance(beforeCancellation, 'ct225-cash', '2026-11-30'), 30000);

    const cancellationRequest = request('ct225-cancel-sale', '01');
    assert.throws(() => store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: false },
      request('ct225-cancel-unconfirmed', '02')), /Confirme que a obrigação foi efetivamente dispensada/);
    assert.deepEqual(store.snapshot(), beforeCancellation);
    assert.deepEqual(repository.load(), beforeCancellation);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, beforeCancellation.audit.length);

    store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequest);
    const committed = store.snapshot();
    assert.equal(committed.operations.find((entry) => entry.id === saleId)?.direction, 'income');
    assert.equal(committed.operations.find((entry) => entry.id === saleId)?.occurredOn, '2026-11-10');
    assert.equal(committed.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
    assert.equal(bookMovements(committed, '2026-11-30').some((entry) => entry.operationId === saleId), false);
    assert.equal(accountBalance(committed, 'ct225-cash', '2026-11-30'), 30000);
    assert.equal(committed.settlements.length, 0);
    assert.equal(committed.refunds.length, 0);
    assert.deepEqual(repository.load(), committed);

    store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequest);
    assert.deepEqual(store.snapshot(), committed);
    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    assert.deepEqual(reopenedRepository.load(), committed);
    assert.equal(accountBalance(reopenedRepository.load()!, 'ct225-cash', '2026-11-30'), 30000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('canceling a partially received sale preserves its receipt and persists only the cancelled remainder', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-partial-sale-cancel-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const seeded = emptyBook('2026-11');
    seeded.accounts = [{ id: 'ct227-cash', name: 'Conta CT-227', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
    repository.save(seeded, null);
    const request = (requestId: string, second: string) => ({ requestId, today: '2026-12-01' as const,
      recordedAt: `2026-12-01T12:00:${second}.000Z` });
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const saleId = 'ct227-partially-received-sale';
    const obligationId = `${saleId}:installment:1`;
    store.execute({ kind: 'create-operation', operation: {
      id: saleId, title: 'Venda parcialmente recebida CT-227', direction: 'income', amountMinor: 20000,
      nature: 'commitment', occurredOn: '2026-11-10', expectedOn: '2026-11-25', accountId: 'ct227-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-25', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 8000, settledOn: '2026-11-20',
    } }, request('ct227-create-sale', '00'));
    const beforeCancellation = store.snapshot();
    const originalSettlement = beforeCancellation.settlements[0]!;
    assert.equal(originalSettlement.obligationId, obligationId);
    assert.equal(originalSettlement.amountMinor, 8000);
    assert.equal(accountBalance(beforeCancellation, 'ct227-cash', '2026-11-19'), 30000);
    assert.equal(accountBalance(beforeCancellation, 'ct227-cash', '2026-11-25'), 38000);

    assert.throws(() => store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: false },
      request('ct227-cancel-unconfirmed', '01')), /Confirme que a obrigação foi efetivamente dispensada/);
    assert.deepEqual(store.snapshot(), beforeCancellation);
    assert.deepEqual(repository.load(), beforeCancellation);

    const cancellationRequest = request('ct227-cancel-remainder', '02');
    const revisionBeforeCancellation = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    database.exec("CREATE TRIGGER reject_partial_sale_cancel_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'ct227-cancel-remainder' BEGIN SELECT RAISE(ABORT, 'synthetic partial sale cancellation audit failure'); END");
    assert.throws(() => store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true },
      cancellationRequest), /synthetic partial sale cancellation audit failure/);
    assert.deepEqual(repository.load(), beforeCancellation);
    assert.deepEqual(store.snapshot(), beforeCancellation);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?')
      .get(cancellationRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?')
      .get(cancellationRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeCancellation);

    database.exec('DROP TRIGGER reject_partial_sale_cancel_audit');
    store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequest);
    const committed = store.snapshot();
    const cashFlows = bookMovements(committed, '2026-11-30').filter((entry) => entry.obligationId === obligationId);
    assert.equal(committed.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
    assert.equal(committed.settlements.length, 1);
    assert.equal(committed.settlements[0]?.id, originalSettlement.id);
    assert.equal(committed.settlements[0]?.amountMinor, originalSettlement.amountMinor);
    assert.equal(committed.settlements[0]?.settledOn, originalSettlement.settledOn);
    assert.equal(cashFlows.length, 1);
    assert.equal(cashFlows[0]?.nature, 'realized');
    assert.equal(cashFlows[0]?.amountMinor, 8000);
    assert.equal(accountBalance(committed, 'ct227-cash', '2026-11-25'), 38000);
    assert.equal(committed.refunds.length, 0);
    assert.deepEqual(repository.load(), committed);
    const revisionAfterCancel = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;

    store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequest);
    assert.deepEqual(store.snapshot(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterCancel);
    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    assert.deepEqual(reopenedRepository.load(), committed);
    assert.equal(accountBalance(reopenedRepository.load()!, 'ct227-cash', '2026-11-25'), 38000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('a partially received sale can be returned explicitly after cancelling its remaining obligation', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-partial-sale-return-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const seeded = emptyBook('2026-11');
    seeded.accounts = [{ id: 'ct229-cash', name: 'Conta CT-229', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
    repository.save(seeded, null);
    const request = (requestId: string, second: string) => ({ requestId, today: '2026-12-01' as const,
      recordedAt: `2026-12-01T13:00:${second}.000Z` });
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const saleId = 'ct229-partial-sale';
    const obligationId = `${saleId}:installment:1`;
    store.execute({ kind: 'create-operation', operation: {
      id: saleId, title: 'Venda parcialmente recebida CT-229', direction: 'income', amountMinor: 20000,
      nature: 'commitment', occurredOn: '2026-11-10', expectedOn: '2026-11-25', accountId: 'ct229-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-25', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 8000, settledOn: '2026-11-20',
    } }, request('ct229-create-sale', '00'));
    store.execute({ kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true },
      request('ct229-cancel-remainder', '01'));
    const afterCancellation = store.snapshot();
    assert.equal(afterCancellation.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
    assert.equal(afterCancellation.settlements.length, 1);
    assert.equal(accountBalance(afterCancellation, 'ct229-cash', '2026-11-25'), 38000);
    assert.equal(afterCancellation.refunds.length, 0);

    const refund = { id: 'ct229-customer-return', operationId: saleId, amountMinor: 8000,
      status: 'pending' as const, plannedOn: '2026-11-26' as const, receivedOn: null,
      destination: 'account' as const, accountId: 'ct229-cash', cardId: null, reason: 'Devolução após cancelamento parcial' };
    const beforeOverRefund = store.snapshot();
    const revisionBeforeOverRefund = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    assert.throws(() => store.execute({ kind: 'request-refund', refund: { ...refund, id: 'ct229-over-refund', amountMinor: 8001 } },
      request('ct229-over-request', '02')), /Reembolso excede o valor elegível/);
    assert.deepEqual(store.snapshot(), beforeOverRefund);
    assert.deepEqual(repository.load(), beforeOverRefund);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?')
      .get('ct229-over-request')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?')
      .get('ct229-over-request')!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeOverRefund);

    store.execute({ kind: 'request-refund', refund }, request('ct229-request-return', '02'));
    const pending = store.snapshot();
    const pendingFlow = bookMovements(pending, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
    assert.equal(pendingFlow.nature, 'commitment');
    assert.equal(pendingFlow.amountMinor, 8000);
    assert.equal(accountBalance(pending, 'ct229-cash', '2026-11-27'), 38000);

    const receiveRequest = request('ct229-receive-return', '03');
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-28' }, receiveRequest);
    const received = store.snapshot();
    const receivedFlow = bookMovements(received, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
    const revisionAfterReceipt = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    assert.equal(receivedFlow.nature, 'realized');
    assert.equal(receivedFlow.settledOn, '2026-11-28');
    assert.equal(accountBalance(received, 'ct229-cash', '2026-11-27'), 38000);
    assert.equal(accountBalance(received, 'ct229-cash', '2026-11-28'), 30000);
    assert.equal(received.operations.find((entry) => entry.id === saleId)?.direction, 'income');
    assert.equal(received.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
    assert.equal(received.settlements.length, 1);
    assert.equal(received.refunds.find((entry) => entry.id === refund.id)?.status, 'received');
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-28' }, receiveRequest);
    assert.deepEqual(store.snapshot(), received);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterReceipt);

    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    assert.deepEqual(reopenedRepository.load(), received);
    assert.equal(accountBalance(reopenedRepository.load()!, 'ct229-cash', '2026-11-28'), 30000);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('SQLite persists cancellation of a pending refund and refuses cancellation after receipt', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-refund-cancel-'));
  const file = join(directory, 'ledger.sqlite');
  let repository: BookRepository | null = null;
  let reopenedRepository: BookRepository | null = null;
  try {
    const database = new DatabaseSync(file);
    repository = new BookRepository(adapter(database));
    repository.initialize();
    const seeded = emptyBook('2026-10');
    seeded.accounts = [{ id: 'ct230-cash', name: 'Conta CT-230', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 500000, eligible: true }];
    repository.save(seeded, null);
    const request = (requestId: string, second: string) => ({ requestId, today: '2026-12-01' as const,
      recordedAt: `2026-12-01T14:00:${second}.000Z` });
    const store = new FinanceStore(seeded, (next, revision, previous) => repository!.commit(next, previous, revision));
    const operationId = 'ct230-paid-purchase';
    store.execute({ kind: 'create-operation', operation: {
      id: operationId, title: 'Compra paga CT-230', direction: 'expense', amountMinor: 16900,
      nature: 'commitment', occurredOn: '2026-10-20', expectedOn: '2026-10-20', accountId: 'ct230-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-10-20', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 16900, settledOn: '2026-10-20',
    } }, request('ct230-create-purchase', '00'));
    const pendingRefund = { id: 'ct230-pending-refund', operationId, amountMinor: 6000,
      status: 'pending' as const, plannedOn: '2026-10-25' as const, receivedOn: null,
      destination: 'account' as const, accountId: 'ct230-cash', cardId: null, reason: 'Previsão de reembolso' };
    store.execute({ kind: 'request-refund', refund: pendingRefund }, request('ct230-request-pending', '01'));
    const beforeCancel = store.snapshot();
    const pendingFlow = bookMovements(beforeCancel, '2026-10-31').find((entry) => entry.id === `refund:${pendingRefund.id}`)!;
    assert.equal(pendingFlow.direction, 'income');
    assert.equal(pendingFlow.nature, 'commitment');
    assert.equal(accountBalance(beforeCancel, 'ct230-cash', '2026-10-31'), 483100);

    const cancelPendingRequest = request('ct230-cancel-pending', '02');
    store.execute({ kind: 'cancel-refund', refundId: pendingRefund.id }, cancelPendingRequest);
    const afterCancel = store.snapshot();
    const canceled = afterCancel.refunds.find((entry) => entry.id === pendingRefund.id)!;
    assert.equal(canceled.status, 'cancelled');
    assert.equal(bookMovements(afterCancel, '2026-10-31').some((entry) => entry.id === `refund:${pendingRefund.id}`), false);
    assert.equal(afterCancel.operations.find((entry) => entry.id === operationId)?.amountMinor, 16900);
    assert.equal(afterCancel.settlements.length, 1);
    assert.equal(accountBalance(afterCancel, 'ct230-cash', '2026-10-31'), 483100);
    assert.deepEqual(repository.load(), afterCancel);
    const revisionAfterCancel = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    store.execute({ kind: 'cancel-refund', refundId: pendingRefund.id }, cancelPendingRequest);
    assert.deepEqual(store.snapshot(), afterCancel);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterCancel);

    const receivedRefund = { ...pendingRefund, id: 'ct230-received-refund', amountMinor: 1000,
      plannedOn: '2026-10-26' as const, reason: 'Reembolso efetivamente recebido' };
    store.execute({ kind: 'request-refund', refund: receivedRefund }, request('ct230-request-received', '03'));
    store.execute({ kind: 'receive-refund', refundId: receivedRefund.id, receivedOn: '2026-10-28' }, request('ct230-receive-refund', '04'));
    const beforeRefusal = store.snapshot();
    const revisionBeforeRefusal = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    const receivedAccountBalance = accountBalance(beforeRefusal, 'ct230-cash', '2026-10-28');
    assert.equal(beforeRefusal.refunds.find((entry) => entry.id === receivedRefund.id)?.status, 'received');
    assert.throws(() => store.execute({ kind: 'cancel-refund', refundId: receivedRefund.id },
      request('ct230-cancel-received', '05')), /Somente a previsão de reembolso pendente pode ser retirada/);
    assert.deepEqual(store.snapshot(), beforeRefusal);
    assert.deepEqual(repository.load(), beforeRefusal);
    assert.equal(accountBalance(store.snapshot(), 'ct230-cash', '2026-10-28'), receivedAccountBalance);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?')
      .get('ct230-cancel-received')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?')
      .get('ct230-cancel-received')!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBeforeRefusal);

    repository.close();
    repository = null;
    reopenedRepository = new BookRepository(adapter(new DatabaseSync(file)));
    reopenedRepository.initialize();
    const reopened = reopenedRepository.load()!;
    assert.deepEqual(reopened, beforeRefusal);
    assert.equal(reopened.refunds.find((entry) => entry.id === pendingRefund.id)?.status, 'cancelled');
    assert.equal(reopened.refunds.find((entry) => entry.id === receivedRefund.id)?.status, 'received');
    assert.equal(accountBalance(reopened, 'ct230-cash', '2026-10-28'), 484100);
  } finally {
    reopenedRepository?.close();
    repository?.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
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

test('a settlement write failure rolls back the payment, audit, request and published book', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const operationId = 'atomic-settlement-operation';
    store.execute({ kind: 'create-operation', operation: {
      id: operationId, title: 'Pagamento com falha sintética', direction: 'expense', amountMinor: 10000,
      nature: 'commitment', occurredOn: '2026-10-20', expectedOn: '2026-10-20', accountId: 'digital',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-10-20', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 0,
    } }, { ...context, requestId: 'create-atomic-settlement-operation' });
    const before = store.snapshot();
    database.exec("CREATE TRIGGER reject_settlement BEFORE INSERT ON settlements WHEN NEW.id = 'atomic-settlement-payment' BEGIN SELECT RAISE(ABORT, 'synthetic settlement failure'); END");

    assert.throws(() => store.execute({ kind: 'settle', settlement: {
      id: 'atomic-settlement-payment', obligationId: `${operationId}:installment:1`, amountMinor: 4000,
      settledOn: '2026-10-25', accountId: 'digital', method: 'cash', creditRefundId: null,
    } }, { ...context, requestId: 'atomic-settlement-request' }), /synthetic settlement failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare('SELECT count(*) AS total FROM settlements WHERE id = ?').get('atomic-settlement-payment')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('atomic-settlement-request')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('atomic-settlement-request')!.total, 0);
  } finally { repository.close(); }
});

test('a dividend audit failure rolls back the receipt and permits an idempotent retry', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    initialBook.assets = [{ id: 'atomic-dividend-asset', name: 'Ativo sintético', marketUnitPriceMinor: 1200, valuedOn: '2026-10-20' }];
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const before = store.snapshot();
    const request = { ...context, requestId: 'atomic-dividend-request' };
    const dividend = { id: 'atomic-dividend-receipt', assetId: 'atomic-dividend-asset', amountMinor: 275,
      receivedOn: '2026-10-25' as const, expectedOn: '2026-10-20' as const, accountId: 'digital' };
    database.exec("CREATE TRIGGER reject_dividend_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'atomic-dividend-request' BEGIN SELECT RAISE(ABORT, 'synthetic dividend audit failure'); END");

    assert.throws(() => store.execute({ kind: 'save-investment-dividend', dividend }, request), /synthetic dividend audit failure/);
    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare('SELECT count(*) AS total FROM investmentDividends WHERE id = ?').get(dividend.id)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(request.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(request.requestId)!.total, 0);

    database.exec('DROP TRIGGER reject_dividend_audit');
    store.execute({ kind: 'save-investment-dividend', dividend }, request);
    const committed = store.snapshot();
    assert.deepEqual(repository.load(), committed);
    assert.equal(committed.investmentDividends.length, 1);
    assert.equal(committed.audit.filter((entry) => entry.requestId === request.requestId).length, 1);
    assert.equal(committed.requests.filter((entry) => entry.id === request.requestId).length, 1);
    const revision = committed.audit.length;

    store.execute({ kind: 'save-investment-dividend', dividend }, request);
    assert.deepEqual(store.snapshot(), committed);
    assert.equal(repository.load()!.audit.length, revision);
  } finally { repository.close(); }
});

test('a refund receipt audit failure keeps the refund pending and permits an idempotent retry', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = emptyBook('2026-10');
    initialBook.accounts = [{ id: 'atomic-refund-cash', name: 'Caixa sintético', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: true }];
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const operationId = 'atomic-refund-operation';
    const request = (requestId: string, second: string) => ({
      ...context, requestId, recordedAt: `2026-10-25T15:00:${second}.000Z`,
    });
    store.execute({ kind: 'create-operation', operation: {
      id: operationId, title: 'Compra sintética com devolução', direction: 'expense', amountMinor: 10000,
      nature: 'commitment', occurredOn: '2026-10-20', expectedOn: '2026-10-20', accountId: 'atomic-refund-cash',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-10-20', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 0,
    } }, request('atomic-refund-operation-request', '00'));
    store.execute({ kind: 'settle', settlement: {
      id: 'atomic-refund-payment', obligationId: `${operationId}:installment:1`, amountMinor: 10000,
      settledOn: '2026-10-20', accountId: 'atomic-refund-cash', method: 'cash', creditRefundId: null,
    } }, request('atomic-refund-payment-request', '01'));
    const refund = { id: 'atomic-refund-record', operationId, amountMinor: 2500, status: 'pending' as const,
      plannedOn: '2026-10-22' as const, receivedOn: null, destination: 'account' as const,
      accountId: 'atomic-refund-cash', cardId: null, reason: 'Devolução parcial sintética' };
    store.execute({ kind: 'request-refund', refund }, request('atomic-refund-request', '02'));

    const before = store.snapshot();
    const receiptRequest = request('atomic-refund-receipt-request', '03');
    const revisionBefore = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;
    database.exec("CREATE TRIGGER reject_refund_receipt_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'atomic-refund-receipt-request' BEGIN SELECT RAISE(ABORT, 'synthetic refund receipt audit failure'); END");

    assert.throws(() => store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-10-25' }, receiptRequest),
      /synthetic refund receipt audit failure/);
    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(before.refunds.find((entry) => entry.id === refund.id)?.status, 'pending');
    assert.equal(accountBalance(before, 'atomic-refund-cash', '2026-10-25'), -10000);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get(receiptRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get(receiptRequest.requestId)!.total, 0);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionBefore);

    database.exec('DROP TRIGGER reject_refund_receipt_audit');
    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-10-25' }, receiptRequest);
    const committed = store.snapshot();
    assert.deepEqual(repository.load(), committed);
    assert.equal(committed.refunds.find((entry) => entry.id === refund.id)?.status, 'received');
    assert.equal(committed.refunds.find((entry) => entry.id === refund.id)?.receivedOn, '2026-10-25');
    assert.equal(accountBalance(committed, 'atomic-refund-cash', '2026-10-25'), -7500);
    assert.equal(committed.audit.filter((entry) => entry.requestId === receiptRequest.requestId).length, 1);
    assert.equal(committed.requests.filter((entry) => entry.id === receiptRequest.requestId).length, 1);
    const revisionAfterReceipt = database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision;

    store.execute({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-10-25' }, receiptRequest);
    assert.deepEqual(store.snapshot(), committed);
    assert.equal(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()!.revision, revisionAfterReceipt);
    assert.equal(accountBalance(repository.load()!, 'atomic-refund-cash', '2026-10-25'), -7500);
  } finally { repository.close(); }
});

test('a multi-obligation invoice write failure rolls back the first payment row', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    for (const operationId of ['atomic-invoice-a', 'atomic-invoice-b']) {
      store.execute({ kind: 'create-operation', operation: {
        id: operationId, title: operationId, direction: 'expense', amountMinor: 5000, nature: 'commitment',
        occurredOn: '2026-10-20', expectedOn: null, accountId: 'digital', categoryId: null, projectId: null,
        cardId: 'demo-card', paymentMethod: 'credit-card', dueOn: '2026-11-10', installmentCount: 1,
        shortMonthPolicy: 'last-day',
      } }, { ...context, requestId: `create-${operationId}` });
    }
    const before = store.snapshot();
    assert.deepEqual(before.obligations.filter((entry) => entry.operationId.startsWith('atomic-invoice-')).map((entry) => entry.id), [
      'atomic-invoice-a:installment:1', 'atomic-invoice-b:installment:1',
    ]);
    database.exec("CREATE TRIGGER reject_second_invoice_payment BEFORE INSERT ON settlements WHEN NEW.id = 'atomic-invoice-payment:cash:atomic-invoice-b:installment:1' BEGIN SELECT RAISE(ABORT, 'synthetic second invoice payment failure'); END");

    assert.throws(() => store.execute({ kind: 'pay-invoice', cardId: 'demo-card', month: '2026-11', amountMinor: 7000,
      accountId: 'digital', settledOn: '2026-10-25', paymentMethod: 'pix' },
    { ...context, requestId: 'atomic-invoice-payment' }), /synthetic second invoice payment failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare("SELECT count(*) AS total FROM settlements WHERE id LIKE 'atomic-invoice-payment:%'").get()!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('atomic-invoice-payment')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('atomic-invoice-payment')!.total, 0);
  } finally { repository.close(); }
});

test('a batch waiver failure preserves four paid and eight open installments', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const operationId = 'atomic-waiver-operation';
    store.execute({ kind: 'create-operation', operation: {
      id: operationId, title: 'Parcelamento para rollback', direction: 'expense', amountMinor: 12000,
      nature: 'commitment', occurredOn: '2026-01-20', expectedOn: '2026-01-31', accountId: 'digital',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-01-31', installmentCount: 12,
      shortMonthPolicy: 'last-day', initialPaidMinor: 4000, settledOn: '2026-02-02',
    } }, { ...context, requestId: 'create-atomic-waiver-operation' });
    const before = store.snapshot();
    const operationObligations = before.obligations.filter((entry) => entry.operationId === operationId);
    assert.equal(operationObligations.length, 12);
    assert.equal(before.settlements.filter((entry) => operationObligations.some((obligation) => obligation.id === entry.obligationId)).length, 4);
    const pendingIds = operationObligations.filter((entry) => entry.position >= 5).map((entry) => entry.id);
    assert.equal(pendingIds.length, 8);
    database.exec(`CREATE TRIGGER reject_last_waiver BEFORE UPDATE ON obligations WHEN NEW.id = '${operationId}:installment:12' BEGIN SELECT RAISE(ABORT, 'synthetic batch waiver failure'); END`);

    assert.throws(() => store.execute({ kind: 'waive', obligationIds: pendingIds, legalReleaseConfirmed: true },
      { ...context, requestId: 'atomic-waiver-request' }), /synthetic batch waiver failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('atomic-waiver-request')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('atomic-waiver-request')!.total, 0);
  } finally { repository.close(); }
});

test('an import batch write failure rolls back earlier records, audit, request and published book', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const source = initialBook.movements.find((movement) => movement.id === 'demo-salary')!;
    const imported = ['atomic-import-a', 'atomic-import-b', 'atomic-import-c'].map((id, index) => ({
      ...source, id, title: `Venda distinta ${index + 1}`,
    }));
    const before = store.snapshot();
    database.exec("CREATE TRIGGER reject_last_import BEFORE INSERT ON movements WHEN NEW.id = 'atomic-import-c' BEGIN SELECT RAISE(ABORT, 'synthetic last import failure'); END");

    assert.throws(() => store.execute({ kind: 'import-movements', movements: imported }, {
      ...context, requestId: 'atomic-import-request',
    }), /synthetic last import failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare("SELECT count(*) AS total FROM movements WHERE id LIKE 'atomic-import-%'").get()!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('atomic-import-request')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('atomic-import-request')!.total, 0);
  } finally { repository.close(); }
});

test('an import audit write failure rolls back imported records and request marker', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const initialBook = createDemoBook('2026-10', '2026-10-25');
    repository.save(initialBook, null);
    const store = new FinanceStore(initialBook, (next, revision, previous) => repository.commit(next, previous, revision));
    const source = initialBook.movements.find((movement) => movement.id === 'demo-salary')!;
    const imported = ['atomic-audit-import-a', 'atomic-audit-import-b', 'atomic-audit-import-c'].map((id) => ({
      ...source, id, title: 'Importação sintética',
    }));
    const before = store.snapshot();
    database.exec("CREATE TRIGGER reject_import_audit BEFORE INSERT ON book_audit WHEN NEW.request_id = 'atomic-import-audit-request' BEGIN SELECT RAISE(ABORT, 'synthetic import audit failure'); END");

    assert.throws(() => store.execute({ kind: 'import-movements', movements: imported }, {
      ...context, requestId: 'atomic-import-audit-request',
    }), /synthetic import audit failure/);

    assert.deepEqual(repository.load(), before);
    assert.deepEqual(store.snapshot(), before);
    assert.equal(database.prepare("SELECT count(*) AS total FROM movements WHERE id LIKE 'atomic-audit-import-%'").get()!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_audit WHERE request_id = ?').get('atomic-import-audit-request')!.total, 0);
    assert.equal(database.prepare('SELECT count(*) AS total FROM book_requests WHERE id = ?').get('atomic-import-audit-request')!.total, 0);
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
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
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
    const prior = repository.load()!;
    const priorRows = database.prepare('SELECT id, payload FROM categories ORDER BY rowid').all();
    database.prepare('DELETE FROM categories WHERE id LIKE ?').run('system-category-%');
    database.exec('DROP TABLE investmentDividends; PRAGMA user_version = 1');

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
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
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
    database.exec('DROP TABLE investmentDividends; PRAGMA user_version = 2');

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
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
    assert.deepEqual(migrated.projects.map((project) => [project.effectiveFrom, project.closedOn]), [[null, null], [null, null]]);
    assert.deepEqual(migrated.movements, prior.movements);
    assert.deepEqual(migrated.audit, prior.audit);
    assert.deepEqual(migrated.requests, prior.requests);
  } finally { repository.close(); }
});

test('schema v3 upgrade adds the dividend table without changing prior rows or audit history', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const book = emptyBook('2026-10');
    book.accounts = [{ id: 'migration-cash', name: 'Caixa sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 5000, eligible: true }];
    book.assets = [{ id: 'migration-asset', name: 'Ativo sintético', marketUnitPriceMinor: 1200, valuedOn: '2026-10-10' }];
    repository.save(book, null);
    const prior = repository.load()!;
    database.exec('DROP TABLE investmentDividends; PRAGMA user_version = 3');

    repository.initialize();
    const migrated = repository.load()!;
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
    assert.deepEqual(migrated, prior);
    assert.deepEqual(database.prepare('PRAGMA foreign_key_check').all(), []);
    const dividendForeignKeys = database.prepare('PRAGMA foreign_key_list(investmentDividends)').all() as { table: string }[];
    assert.deepEqual(new Set(dividendForeignKeys.map((row) => row.table)), new Set(['assets', 'accounts']));
  } finally { repository.close(); }
});

test('failed v4 table creation rolls back its version and leaves legacy records intact', () => {
  const database = new DatabaseSync(':memory:');
  const repository = new BookRepository(adapter(database));
  try {
    repository.initialize();
    const book = createDemoBook('2026-10', '2026-10-25');
    repository.save(book, null);
    const prior = repository.load()!;
    // A colliding table forces the additive v4 migration to fail inside its transaction.
    database.exec('PRAGMA user_version = 3');
    assert.throws(() => repository.initialize());
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 3);
    assert.equal(database.prepare("SELECT count(*) AS total FROM sqlite_master WHERE type = 'table' AND name = 'investmentDividends'").get()!.total, 1);
    assert.deepEqual(repository.load(), prior);
    const legacyMovement = database.prepare('SELECT payload FROM movements WHERE id = ?').get(book.movements[0]!.id)!.payload;
    assert.deepEqual(JSON.parse(legacyMovement as string), book.movements[0]);
    database.exec('DROP TABLE investmentDividends');
    repository.initialize();
    assert.equal(database.prepare('PRAGMA user_version').get()!.user_version, 4);
    assert.deepEqual(repository.load(), prior);
  } finally { repository.close(); }
});

test('a general reserve and internal transfer retain their cash position after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-reserve-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'reserve-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'reserve-wallet', name: 'Carteira sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: { id: 'general-reserve', name: 'Reserva geral', amountMinor: 300000 } },
      { ...context, requestId: 'persist-general-reserve' });
    store.execute({ kind: 'transfer', transfer: {
      id: 'reserve-internal-transfer', fromAccountId: 'reserve-bank', toAccountId: 'reserve-wallet', amountMinor: 200000, occurredOn: '2026-10-21',
    } }, { ...context, requestId: 'persist-reserve-transfer' });
    const saved = store.snapshot();
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(accountBalance(loaded, 'reserve-bank', '2026-10-21'), 300000);
      assert.equal(accountBalance(loaded, 'reserve-wallet', '2026-10-21'), 200000);
      assert.equal(financialPosition(loaded, '2026-10-21').cashMinor, 500000);
      assert.equal(protectedMinor(loaded), 300000);
      assert.equal(dailyCashForecast(loaded, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('an account-linked reserve permits a recorded transfer beyond its amount and persists normally', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-linked-reserve-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'linked-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'linked-wallet', name: 'Carteira sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: {
      id: 'linked-emergency', name: 'Reserva vinculada', accountId: 'linked-bank', amountMinor: 300000,
    } }, { ...context, requestId: 'persist-linked-reserve' });
    store.execute({ kind: 'transfer', transfer: {
      id: 'linked-reserve-transfer', fromAccountId: 'linked-bank', toAccountId: 'linked-wallet', amountMinor: 350000,
      occurredOn: '2026-10-21',
    } }, { ...context, requestId: 'persist-linked-reserve-transfer' });
    const saved = store.snapshot();
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(loaded.transfers.length, 1);
      assert.equal(loaded.movements.length, 0);
      assert.deepEqual(loaded.reserves.map(({ id, accountId, amountMinor }) => ({ id, accountId, amountMinor })), [
        { id: 'linked-emergency', accountId: 'linked-bank', amountMinor: 300000 },
      ]);
      assert.equal(accountBalance(loaded, 'linked-bank', '2026-10-21'), 150000);
      assert.equal(accountBalance(loaded, 'linked-wallet', '2026-10-21'), 350000);
      assert.equal(financialPosition(loaded, '2026-10-21').cashMinor, 500000);
      assert.equal(protectedMinor(loaded), 300000);
      assert.equal(dailyCashForecast(loaded, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a transfer that makes a linked-reserve account negative remains balanced after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-negative-linked-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'negative-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'negative-wallet', name: 'Carteira sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: {
      id: 'negative-linked-reserve', name: 'Reserva vinculada', accountId: 'negative-bank', amountMinor: 300000,
    } }, { ...context, requestId: 'persist-negative-linked-reserve' });
    store.execute({ kind: 'transfer', transfer: {
      id: 'negative-linked-transfer', fromAccountId: 'negative-bank', toAccountId: 'negative-wallet', amountMinor: 500001,
      occurredOn: '2026-10-21',
    } }, { ...context, requestId: 'persist-negative-linked-transfer' });
    const saved = store.snapshot();
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(loaded.transfers.length, 1);
      assert.equal(accountBalance(loaded, 'negative-bank', '2026-10-21'), -1);
      assert.equal(accountBalance(loaded, 'negative-wallet', '2026-10-21'), 500001);
      assert.equal(financialPosition(loaded, '2026-10-21').cashMinor, 500000);
      assert.equal(protectedMinor(loaded), 300000);
      assert.equal(dailyCashForecast(loaded, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a destination-account payment after a linked-reserve transfer persists without double counting cash', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-linked-reserve-payment-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'linked-payment-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'linked-payment-wallet', name: 'Carteira sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: {
      id: 'linked-payment-reserve', name: 'Reserva vinculada', accountId: 'linked-payment-bank', amountMinor: 300000,
    } }, { ...context, requestId: 'persist-linked-payment-reserve' });
    store.execute({ kind: 'transfer', transfer: {
      id: 'linked-payment-transfer', fromAccountId: 'linked-payment-bank', toAccountId: 'linked-payment-wallet',
      amountMinor: 350000, occurredOn: '2026-10-21',
    } }, { ...context, requestId: 'persist-linked-payment-transfer' });
    store.execute({ kind: 'create-operation', operation: {
      id: 'linked-destination-expense', title: 'Pagamento após transferência', direction: 'expense', amountMinor: 10000,
      nature: 'commitment', occurredOn: '2026-10-21', expectedOn: null, accountId: 'linked-payment-wallet',
      categoryId: null, projectId: null, cardId: null, dueOn: '2026-10-31', installmentCount: 1,
      shortMonthPolicy: 'last-day',
    } }, { ...context, requestId: 'persist-linked-destination-expense' });
    const obligationId = store.snapshot().obligations.find((entry) => entry.operationId === 'linked-destination-expense')!.id;
    store.execute({ kind: 'settle', settlement: {
      id: 'linked-destination-payment', obligationId, amountMinor: 10000, settledOn: '2026-10-22',
      accountId: 'linked-payment-wallet', method: 'cash', creditRefundId: null, paymentMethod: 'physical-cash',
    } }, { ...context, requestId: 'persist-linked-destination-payment' });
    const saved = store.snapshot();
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(loaded.transfers.length, 1);
      assert.equal(loaded.settlements.filter((entry) => entry.id === 'linked-destination-payment').length, 1);
      assert.equal(accountBalance(loaded, 'linked-payment-bank', '2026-10-22'), 150000);
      assert.equal(accountBalance(loaded, 'linked-payment-wallet', '2026-10-22'), 340000);
      assert.equal(financialPosition(loaded, '2026-10-22').cashMinor, 490000);
      assert.equal(protectedMinor(loaded), 300000);
      assert.equal(dailyCashForecast(loaded, '2026-10-22', '2026-10-22', true)[0]!.freeMinor, 190000);
      assert.equal(bookMovements(loaded, '2026-10-31').filter((entry) => entry.id === 'payment:linked-destination-payment').length, 1);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a linked-reserve transfer audit failure rolls back and permits an idempotent retry', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-linked-reserve-transfer-rollback-'));
  const file = join(directory, 'book.sqlite');
  const database = new DatabaseSync(file);
  const repository = new BookRepository(adapter(database));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'rollback-linked-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'rollback-linked-wallet', name: 'Carteira sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: {
      id: 'rollback-linked-reserve', name: 'Reserva vinculada', accountId: 'rollback-linked-bank', amountMinor: 300000,
    } }, { ...context, requestId: 'rollback-linked-reserve' });
    const transfer = { id: 'rollback-linked-transfer', fromAccountId: 'rollback-linked-bank',
      toAccountId: 'rollback-linked-wallet', amountMinor: 350000, occurredOn: '2026-10-21' as const };
    const request = { ...context, requestId: 'rollback-linked-transfer-request' };
    const before = store.snapshot();
    const revisionBefore = Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision);
    database.exec(`CREATE TRIGGER reject_linked_transfer_audit BEFORE INSERT ON book_audit
      WHEN NEW.request_id = '${request.requestId}'
      BEGIN SELECT RAISE(ABORT, 'synthetic linked-reserve transfer audit failure'); END`);

    assert.throws(() => store.execute({ kind: 'transfer', transfer }, request), /synthetic linked-reserve transfer audit failure/);
    assert.deepEqual(store.snapshot(), before);
    assert.deepEqual(repository.load(), before);
    assert.equal(Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision), revisionBefore);
    assert.equal(before.transfers.length, 0);
    assert.equal(before.reserves[0]?.amountMinor, 300000);
    assert.equal(before.audit.some((entry) => entry.requestId === request.requestId), false);
    assert.equal(before.requests.some((entry) => entry.id === request.requestId), false);

    database.exec('DROP TRIGGER reject_linked_transfer_audit');
    store.execute({ kind: 'transfer', transfer }, request);
    const committed = store.snapshot();
    const revisionAfterCommit = Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision);
    store.execute({ kind: 'transfer', transfer }, request);
    const retried = store.snapshot();
    assert.deepEqual(retried, committed);
    assert.equal(Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision), revisionAfterCommit);
    assert.equal(revisionAfterCommit, revisionBefore + 1);
    assert.equal(committed.transfers.length, 1);
    assert.equal(committed.reserves[0]?.amountMinor, 300000);
    assert.equal(committed.audit.filter((entry) => entry.requestId === request.requestId).length, 1);
    assert.equal(committed.requests.filter((entry) => entry.id === request.requestId).length, 1);
    assert.equal(accountBalance(committed, 'rollback-linked-bank', '2026-10-21'), 150000);
    assert.equal(accountBalance(committed, 'rollback-linked-wallet', '2026-10-21'), 350000);
  } finally {
    database.exec('DROP TRIGGER IF EXISTS reject_linked_transfer_audit');
    repository.close();
    unlinkSync(file);
    rmdirSync(directory);
  }
});

test('SQLite rejects a transfer that overflows one account without changing the saved book', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-account-overflow-transfer-'));
  const file = join(directory, 'book.sqlite');
  const database = new DatabaseSync(file);
  const repository = new BookRepository(adapter(database));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'overflow-source', name: 'Origem sintética', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: -1, eligible: true },
    { id: 'overflow-destination', name: 'Destino sintético', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: Number.MAX_SAFE_INTEGER, eligible: true },
    { id: 'underflow-source', name: 'Origem negativa sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: -Number.MAX_SAFE_INTEGER, eligible: true },
    { id: 'underflow-destination', name: 'Destino positivo sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 1, eligible: true },
  ];
  try {
    repository.initialize(); repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository.commit(next, previous, revision));
    const before = store.snapshot();
    const revisionBefore = Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision);
    assert.equal(financialPosition(before, '2026-10-25').cashMinor, 0);

    assert.throws(() => store.execute({ kind: 'transfer', transfer: {
      id: 'sqlite-overflow-transfer', fromAccountId: 'overflow-source', toAccountId: 'overflow-destination',
      amountMinor: 2, occurredOn: '2026-10-25',
    } }, { ...context, requestId: 'sqlite-overflow-transfer-request' }), RangeError);
    assert.deepEqual(store.snapshot(), before);
    assert.throws(() => store.execute({ kind: 'transfer', transfer: {
      id: 'sqlite-underflow-transfer', fromAccountId: 'underflow-source', toAccountId: 'underflow-destination',
      amountMinor: 2, occurredOn: '2026-10-25',
    } }, { ...context, requestId: 'sqlite-underflow-transfer-request' }), RangeError);

    assert.deepEqual(store.snapshot(), before);
    assert.deepEqual(repository.load(), before);
    assert.equal(Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision), revisionBefore);
    assert.equal(before.transfers.length, 0);
    assert.equal(before.audit.length, 0);
    assert.equal(before.requests.length, 0);
  } finally { repository.close(); unlinkSync(file); rmdirSync(directory); }
});

test('SQLite rejects cash/investment transfers that overflow a single investment account', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-investment-transfer-overflow-'));
  const file = join(directory, 'book.sqlite');
  const database = new DatabaseSync(file);
  const repository = new BookRepository(adapter(database));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'cash-source', name: 'Origem de caixa sintética', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: -1, eligible: true },
    { id: 'cash-destination', name: 'Destino de caixa sintético', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: 1, eligible: true },
    { id: 'investment-maximum', name: 'Investimento máximo sintético', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: Number.MAX_SAFE_INTEGER, eligible: false },
    { id: 'investment-minimum', name: 'Investimento mínimo sintético', currency: 'BRL', kind: 'investment', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: -Number.MAX_SAFE_INTEGER, eligible: false },
  ];
  try {
    repository.initialize(); repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository.commit(next, previous, revision));
    const before = store.snapshot();
    const revisionBefore = Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision);
    assert.equal(financialPosition(before, '2026-10-25').cashMinor, 0);
    assert.equal(financialPosition(before, '2026-10-25').investmentMinor, 0);

    const cases = [
      { id: 'sqlite-investment-overflow-transfer', fromAccountId: 'cash-source', toAccountId: 'investment-maximum', requestId: 'sqlite-investment-overflow-request' },
      { id: 'sqlite-investment-underflow-transfer', fromAccountId: 'investment-minimum', toAccountId: 'cash-destination', requestId: 'sqlite-investment-underflow-request' },
    ];
    for (const { requestId, ...transfer } of cases) {
      assert.throws(() => store.execute({ kind: 'transfer', transfer: {
        ...transfer, amountMinor: 2, occurredOn: '2026-10-25',
      } }, { ...context, requestId }), RangeError);
      assert.deepEqual(store.snapshot(), before);
      assert.deepEqual(repository.load(), before);
      assert.equal(Number(database.prepare('SELECT revision FROM book_meta WHERE id = 1').get()?.revision), revisionBefore);
    }
    assert.equal(before.transfers.length, 0);
    assert.equal(before.audit.length, 0);
    assert.equal(before.requests.length, 0);
  } finally { repository.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a manual cash-to-investment transfer keeps the saved net worth unchanged after reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-cash-investment-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'transfer-cash', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 100000, eligible: true },
    { id: 'transfer-investment', name: 'Corretora sintética', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 50000, eligible: false },
  ];
  try {
    repository.initialize(); repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    const netWorthBefore = financialPosition(store.snapshot(), '2026-10-25').netMinor;
    store.execute({ kind: 'transfer', transfer: { id: 'persist-cash-investment-transfer', fromAccountId: 'transfer-cash',
      toAccountId: 'transfer-investment', amountMinor: 25000, occurredOn: '2026-10-25' } },
    { ...context, requestId: 'persist-cash-investment-transfer' });
    const saved = store.snapshot();
    assert.equal(accountBalance(saved, 'transfer-cash', '2026-10-25'), 75000);
    assert.equal(accountBalance(saved, 'transfer-investment', '2026-10-25'), 75000);
    assert.equal(financialPosition(saved, '2026-10-25').netMinor, netWorthBefore);
    assert.equal(saved.transfers.length, 1);
    assert.equal(saved.movements.length, 0);
    assert.deepEqual(repository.load(), saved);

    repository.close(); repository = null;
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(accountBalance(loaded, 'transfer-cash', '2026-10-25'), 75000);
      assert.equal(accountBalance(loaded, 'transfer-investment', '2026-10-25'), 75000);
      assert.equal(financialPosition(loaded, '2026-10-25').netMinor, netWorthBefore);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a cash-to-investment transfer preserves a linked reserve and negative available cash after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-linked-reserve-investment-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'reserve-investment-cash', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'reserve-investment-account', name: 'Corretora sintética', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 0, eligible: false },
  ];
  try {
    repository.initialize(); repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-reserve', reserve: { id: 'persisted-linked-investment-reserve', name: 'Reserva sintética',
      accountId: 'reserve-investment-cash', amountMinor: 300000 } }, { ...context, requestId: 'persist-linked-investment-reserve' });
    const netWorthBefore = financialPosition(store.snapshot(), '2026-10-25').netMinor;
    const transfer = { id: 'persist-linked-cash-investment-transfer', fromAccountId: 'reserve-investment-cash',
      toAccountId: 'reserve-investment-account', amountMinor: 350000, occurredOn: '2026-10-21' as const };
    const request = { ...context, requestId: 'persist-linked-cash-investment-transfer' };
    store.execute({ kind: 'transfer', transfer }, request);
    const saved = store.snapshot();
    const position = financialPosition(saved, '2026-10-25');
    assert.equal(accountBalance(saved, 'reserve-investment-cash', '2026-10-25'), 150000);
    assert.equal(accountBalance(saved, 'reserve-investment-account', '2026-10-25'), 350000);
    assert.equal(position.cashMinor, 150000);
    assert.equal(position.investmentMinor, 350000);
    assert.equal(position.netMinor, netWorthBefore);
    assert.equal(protectedMinor(saved), 300000);
    assert.equal(dailyCashForecast(saved, '2026-10-25', '2026-10-25', true)[0]!.freeMinor, -150000);
    assert.equal(saved.reserves[0]?.amountMinor, 300000);
    assert.equal(saved.transfers.length, 1);
    assert.equal(saved.movements.length, 0);
    assert.deepEqual(repository.load(), saved);
    const revision = saved.audit.length;
    store.execute({ kind: 'transfer', transfer }, request);
    assert.equal(store.snapshot().audit.length, revision);

    repository.close(); repository = null;
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(accountBalance(loaded, 'reserve-investment-cash', '2026-10-25'), 150000);
      assert.equal(accountBalance(loaded, 'reserve-investment-account', '2026-10-25'), 350000);
      assert.equal(financialPosition(loaded, '2026-10-25').netMinor, netWorthBefore);
      assert.equal(protectedMinor(loaded), 300000);
      assert.equal(dailyCashForecast(loaded, '2026-10-25', '2026-10-25', true)[0]!.freeMinor, -150000);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('a manual investment-to-cash transfer remains balanced after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-investment-cash-transfer-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'transfer-cash', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 100000, eligible: true },
    { id: 'transfer-investment', name: 'Corretora sintética', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 50000, eligible: false },
  ];
  try {
    repository.initialize(); repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    const netWorthBefore = financialPosition(store.snapshot(), '2026-10-25').netMinor;
    store.execute({ kind: 'transfer', transfer: { id: 'persist-cash-investment-transfer', fromAccountId: 'transfer-cash',
      toAccountId: 'transfer-investment', amountMinor: 25000, occurredOn: '2026-10-25' } },
    { ...context, requestId: 'persist-cash-investment-transfer' });
    store.execute({ kind: 'transfer', transfer: { id: 'persist-investment-cash-transfer', fromAccountId: 'transfer-investment',
      toAccountId: 'transfer-cash', amountMinor: 10000, occurredOn: '2026-10-25' } },
    { ...context, requestId: 'persist-investment-cash-transfer', recordedAt: '2026-10-25T15:00:01.000Z' });
    const saved = store.snapshot();
    assert.equal(accountBalance(saved, 'transfer-cash', '2026-10-25'), 85000);
    assert.equal(accountBalance(saved, 'transfer-investment', '2026-10-25'), 65000);
    assert.equal(financialPosition(saved, '2026-10-25').netMinor, netWorthBefore);
    assert.equal(saved.transfers.length, 2);
    assert.equal(saved.movements.length, 0);
    assert.deepEqual(repository.load(), saved);

    repository.close(); repository = null;
    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(accountBalance(loaded, 'transfer-cash', '2026-10-25'), 85000);
      assert.equal(accountBalance(loaded, 'transfer-investment', '2026-10-25'), 65000);
      assert.equal(financialPosition(loaded, '2026-10-25').netMinor, netWorthBefore);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('paid stock purchase, consumption, and manual production cost persist without duplicate cash outflow', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-stock-cost-'));
  const file = join(directory, 'book.sqlite');
  const database = new DatabaseSync(file);
  let repository: BookRepository | null = new BookRepository(adapter(database));
  const book = emptyBook('2026-10');
  book.accounts = [{ id: 'stock-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
    openingOn: '2026-10-01', openingMinor: 500000, eligible: true }];
  book.projects = [{ id: 'stock-project', name: 'Projeto sintético', description: 'Projeto de teste',
    effectiveFrom: '2026-10-01', closedOn: null }];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    store.execute({ kind: 'save-stock-item', item: { id: 'stock-filament', name: 'Filamento sintético', unit: 'kg' } },
      { ...context, requestId: 'persist-stock-item' });
    store.execute({ kind: 'purchase-stock', operation: {
      id: 'persist-stock-purchase', title: 'Compra paga de filamento', direction: 'expense', amountMinor: 10500,
      nature: 'commitment', occurredOn: '2026-10-20', expectedOn: null, accountId: 'stock-bank', categoryId: null,
      projectId: 'stock-project', cardId: null, paymentMethod: 'pix', dueOn: '2026-10-20', installmentCount: 1,
      shortMonthPolicy: 'last-day', initialPaidMinor: 4000, settledOn: '2026-10-20',
    }, lot: { id: 'persist-stock-lot', itemId: 'stock-filament', operationId: 'persist-stock-purchase',
      quantity: 3000000, costMinor: 10500, acquiredOn: '2026-10-20' } },
    { ...context, requestId: 'persist-stock-purchase' });
    const cashAfterInitialPayment = accountBalance(store.snapshot(), 'stock-bank', '2026-10-20');
    const remainderPayment = { id: 'persist-stock-remainder',
      obligationId: 'persist-stock-purchase:installment:1', amountMinor: 6500, settledOn: '2026-10-20' as const,
      accountId: 'stock-bank', method: 'cash' as const, creditRefundId: null, paymentMethod: 'pix' as const };
    const paymentContext = { ...context, requestId: 'persist-stock-remainder' };
    const beforeRemainderPayment = store.snapshot();
    database.exec("CREATE TRIGGER reject_stock_remainder BEFORE INSERT ON settlements WHEN NEW.id = 'persist-stock-remainder' BEGIN SELECT RAISE(ABORT, 'synthetic stock remainder failure'); END");
    assert.throws(() => store.execute({ kind: 'settle', settlement: remainderPayment }, paymentContext), /synthetic stock remainder failure/);
    assert.deepEqual(store.snapshot(), beforeRemainderPayment);
    assert.deepEqual(repository.load(), beforeRemainderPayment);
    assert.equal(accountBalance(beforeRemainderPayment, 'stock-bank', '2026-10-20'), 496000);
    assert.equal(beforeRemainderPayment.settlements.length, 1);
    assert.equal(stockPosition(beforeRemainderPayment, 'stock-filament').quantity, 3000000);
    assert.equal(beforeRemainderPayment.audit.some((entry) => entry.requestId === paymentContext.requestId), false);
    assert.equal(beforeRemainderPayment.requests.some((entry) => entry.id === paymentContext.requestId), false);
    database.exec('DROP TRIGGER reject_stock_remainder');
    store.execute({ kind: 'settle', settlement: remainderPayment }, paymentContext);
    const cashAfterFullPayment = accountBalance(store.snapshot(), 'stock-bank', '2026-10-20');
    store.execute({ kind: 'consume-stock', id: 'persist-stock-use', itemId: 'stock-filament', quantity: 200000,
      occurredOn: '2026-10-21', projectId: 'stock-project', loss: false }, { ...context, requestId: 'persist-stock-use' });
    store.execute({ kind: 'save-production-cost', cost: { id: 'persist-production-cost', title: 'Custo informado',
      projectId: 'stock-project', saleOperationId: null, amountMinor: 8487, occurredOn: '2026-10-21' } },
    { ...context, requestId: 'persist-production-cost' });
    const saved = store.snapshot();
    assert.equal(cashAfterInitialPayment, 496000);
    assert.equal(cashAfterFullPayment, 489500);
    assert.equal(accountBalance(saved, 'stock-bank', '2026-10-21'), cashAfterFullPayment);
    assert.equal(stockPosition(saved, 'stock-filament').quantity, 2800000);
    assert.equal(saved.settlements.length, 2);
    assert.equal(saved.settlements.reduce((total, settlement) => total + settlement.amountMinor, 0), 10500);
    assert.equal(productionSummary(saved, 'stock-project').informedCostMinor, 8487);
    const afterPaymentRetry = JSON.stringify(saved);
    const committedAuditCount = saved.audit.length;
    store.execute({ kind: 'settle', settlement: remainderPayment }, paymentContext);
    assert.equal(JSON.stringify(store.snapshot()), afterPaymentRetry);
    assert.equal(store.snapshot().audit.length, committedAuditCount);
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(accountBalance(loaded, 'stock-bank', '2026-10-21'), 489500);
      assert.equal(financialPosition(loaded, '2026-10-21').cashMinor, 489500);
      assert.equal(stockPosition(loaded, 'stock-filament').quantity, 2800000);
      assert.equal(loaded.settlements.length, 2);
      assert.equal(loaded.settlements.reduce((total, settlement) => total + settlement.amountMinor, 0), 10500);
      assert.equal(loaded.productionCosts.length, 1);
      assert.equal(productionSummary(loaded, 'stock-project').informedCostMinor, 8487);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});

test('an actual investment dividend replaces its forecast and persists cash and position after SQLite reopen', () => {
  const directory = mkdtempSync(join(tmpdir(), 'myfinance-dividend-reopen-'));
  const file = join(directory, 'book.sqlite');
  let repository: BookRepository | null = new BookRepository(adapter(new DatabaseSync(file)));
  const book = emptyBook('2026-12');
  book.accounts = [{ id: 'dividend-bank', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
    openingOn: '2026-12-01', openingMinor: 500000, eligible: true }];
  try {
    repository.initialize();
    repository.save(book, null);
    const store = new FinanceStore(book, (next, revision, previous) => repository!.commit(next, previous, revision));
    const dividendCommandContext = (requestId: string) => ({ ...context, requestId, today: '2026-12-12' as const,
      recordedAt: '2026-12-12T15:00:00.000Z' });
    store.execute({ kind: 'save-asset', asset: { id: 'dividend-asset', name: 'Ativo sintético',
      marketUnitPriceMinor: 5000, valuedOn: '2026-12-01', estimatedDividendPerUnitMinor: 125,
      dividendPeriodMonths: 1, nextDividendOn: '2026-12-10' } }, dividendCommandContext('persist-dividend-asset'));
    store.execute({ kind: 'trade', trade: { id: 'dividend-buy', assetId: 'dividend-asset', kind: 'buy',
      quantity: 2000000, amountMinor: 10000, costBasisMinor: 0, accountId: 'dividend-bank', occurredOn: '2026-12-02' } },
    dividendCommandContext('persist-dividend-buy'));
    const bought = store.snapshot();
    const positionBeforeReceipt = assetPosition(bought, 'dividend-asset');
    assert.equal(accountBalance(bought, 'dividend-bank', '2026-12-11'), 490000);
    const forecastsBeforeReceipt = bookMovements(bought, '2027-02-28').filter((movement) => movement.flowKind === 'investment-dividend');
    assert.deepEqual(forecastsBeforeReceipt.map((movement) => [movement.expectedOn, movement.amountMinor, movement.nature]), [
      ['2026-12-10', 250, 'forecast'], ['2027-01-10', 250, 'forecast'], ['2027-02-10', 250, 'forecast'],
    ]);

    store.execute({ kind: 'save-investment-dividend', dividend: { id: 'dividend-receipt', assetId: 'dividend-asset',
      amountMinor: 275, receivedOn: '2026-12-12', expectedOn: '2026-12-10', accountId: 'dividend-bank' } },
    dividendCommandContext('persist-dividend-receipt'));
    const saved = store.snapshot();
    assert.equal(accountBalance(saved, 'dividend-bank', '2026-12-11'), 490000);
    assert.equal(accountBalance(saved, 'dividend-bank', '2026-12-12'), 490275);
    assert.deepEqual(assetPosition(saved, 'dividend-asset'), positionBeforeReceipt);
    repository.close();
    repository = null;

    const reopened = new BookRepository(adapter(new DatabaseSync(file)));
    try {
      reopened.initialize();
      const loaded = reopened.load()!;
      assert.deepEqual(loaded, saved);
      assert.equal(financialPosition(loaded, '2026-12-11').cashMinor, 490000);
      assert.equal(financialPosition(loaded, '2026-12-12').cashMinor, 490275);
      assert.deepEqual(assetPosition(loaded, 'dividend-asset'), positionBeforeReceipt);
      const flows = bookMovements(loaded, '2027-02-28').filter((movement) => movement.flowKind === 'investment-dividend')
        .sort((left, right) => left.expectedOn!.localeCompare(right.expectedOn!));
      assert.deepEqual(flows.map((movement) => [movement.expectedOn, movement.settledOn, movement.amountMinor, movement.nature]), [
        ['2026-12-10', '2026-12-12', 275, 'realized'],
        ['2027-01-10', null, 250, 'forecast'],
        ['2027-02-10', null, 250, 'forecast'],
      ]);
      assert.equal(loaded.investmentDividends.length, 1);
      assert.equal(loaded.trades.length, 1);
    } finally { reopened.close(); }
  } finally { repository?.close(); unlinkSync(file); rmdirSync(directory); }
});
