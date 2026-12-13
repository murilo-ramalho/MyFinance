import assert from 'node:assert/strict';
import test from 'node:test';
import { exportMovementsCsv, parseCsv, previewMovementsCsv } from '../src/application/movementCsv.ts';
import { createDemoBook } from '../src/demo/demoData.ts';
import { emptyBook, type CommandContext, type FinanceBook } from '../src/domain/book.ts';
import { applyFinanceCommand } from '../src/domain/bookCommands.ts';
import { paymentMethodForMovement, type Movement } from '../src/domain/movements.ts';

test('CSV round-trip preserves date precision, unknown dates and two distinct equal-value sales', () => {
  const book = createDemoBook('2026-10', '2026-10-25');
  const records = ['LETREIRO', 'ZOKI'].map((title) => ({ ...book.movements[0], id: title.toLowerCase(), title, amountMinor: 12000, paymentMethod: 'pix' as const }));
  const preview = previewMovementsCsv(exportMovementsCsv(records), book);
  assert.equal(preview.records.length, 2);
  assert.equal(preview.records[0].amountMinor, 12000);
  assert.equal(preview.records[1].occurredOn, records[1].occurredOn);
  assert.deepEqual(preview.duplicateIds, []);
  assert.equal(preview.records[0].occurredTime, null);
  assert.equal(preview.records[0].paymentMethod, 'pix');
});

test('CSV imports the prior header and derives only the old debit/credit/physical distinctions', () => {
  const book = createDemoBook('2026-10', '2026-10-25');
  const record = { ...book.movements[0]!, id: 'legacy-import', cardId: null, paymentMethod: undefined };
  const rows = exportMovementsCsv([record]).split('\r\n').map((line) => line.replace(/"/g, '').split(';'));
  rows.forEach((row) => row.splice(14, 1));
  const legacyCsv = rows.map((row) => row.join(';')).join('\r\n');
  const imported = previewMovementsCsv(legacyCsv, book).records[0]!;
  assert.equal(imported.paymentMethod, undefined);
  assert.equal(imported.moneyType, record.moneyType);
  assert.equal(paymentMethodForMovement(imported), 'digital-other');
});

test('quoted separators, quotes and line breaks remain text; spreadsheet formula prefixes are escaped', () => {
  const book = createDemoBook('2026-10', '2026-10-25');
  const record = { ...book.movements[0], title: '=SUM(1;2)\n"texto"' };
  const exported = exportMovementsCsv([record]);
  assert.ok(exported.includes("'=SUM"));
  assert.equal(previewMovementsCsv(exported, book).records[0].title, record.title);
  assert.deepEqual(parseCsv('a;"b;c";"d""e"\r\n'), [['a', 'b;c', 'd"e']]);
  for (const invalid of ['a;"unfinished', 'a;"closed"extra', 'a;b"invalid']) assert.throws(() => parseCsv(invalid));
});

test('duplicate IDs are reported without merging and contradictory installment labels require review', () => {
  const book = createDemoBook('2026-10', '2026-10-25');
  const records = [{ ...book.movements[0], title: 'INGLÊS 1/10' }, { ...book.movements[1], title: 'INGLÊS 2/11' }];
  const preview = previewMovementsCsv(exportMovementsCsv(records), book);
  assert.equal(preview.duplicateIds.length, 2);
  assert.equal(preview.warnings.length, 3);
  assert.throws(() => previewMovementsCsv(exportMovementsCsv([records[0], records[0]]), book));
});

test('invalid currency, references and future confirmations reject the entire import without partial writes', () => {
  const book = createDemoBook('2026-10', '2026-10-25');
  const snapshot = JSON.stringify(book);
  const valid = { ...book.movements[0], id: 'new-record' };
  assert.throws(() => previewMovementsCsv(exportMovementsCsv([{ ...valid, currency: 'USD' as 'BRL' }]), book));
  assert.throws(() => previewMovementsCsv(exportMovementsCsv([{ ...valid, accountId: 'missing' }]), book));
  assert.throws(() => applyFinanceCommand(book, { kind: 'import-movements', movements: [valid, { ...valid, id: 'future', settledOn: '2027-01-01' }] }, {
    requestId: 'import', recordedAt: '2026-10-25T15:00:00.000Z', today: '2026-10-25',
  }));
  assert.equal(JSON.stringify(book), snapshot);
});

test('movement import commits distinct equal-value sales once and rejects duplicate or oversized batches atomically', () => {
  const book: FinanceBook = emptyBook('2026-12');
  const movement = (id: string): Movement => ({
    id, title: id, currency: 'BRL', direction: 'income', moneyType: 'digital', paymentMethod: 'pix',
    amountMinor: 500, nature: 'realized', cardId: null, projectId: null,
    occurredOn: '2026-10-20', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-10-21', flowKind: 'external',
  });
  const batch = { kind: 'import-movements' as const, movements: [movement('sale-a'), movement('sale-b')] };
  const context: CommandContext = { requestId: 'import-distinct-sales', recordedAt: '2026-12-20T15:00:00.000Z', today: '2026-12-20' };
  const imported = applyFinanceCommand(book, batch, context);

  assert.equal(imported.movements.length, 2);
  assert.deepEqual(imported.movements.map(({ id, amountMinor, occurredOn, settledOn }) => ({ id, amountMinor, occurredOn, settledOn })), [
    { id: 'sale-a', amountMinor: 500, occurredOn: '2026-10-20', settledOn: '2026-10-21' },
    { id: 'sale-b', amountMinor: 500, occurredOn: '2026-10-20', settledOn: '2026-10-21' },
  ]);
  assert.equal(imported.openingMonth, '2026-10');
  assert.equal(imported.audit.at(-1)?.kind, 'import-movements');
  assert.equal(imported.audit.at(-1)?.changes.filter(({ table }) => table === 'movements').length, 2);
  assert.strictEqual(applyFinanceCommand(imported, batch, context), imported);

  const snapshot = JSON.stringify(imported);
  assert.throws(() => applyFinanceCommand(imported, {
    kind: 'import-movements', movements: [movement('sale-c'), movement('sale-a')],
  }, { ...context, requestId: 'import-duplicate-in-batch' }));
  assert.equal(JSON.stringify(imported), snapshot);
  assert.throws(() => applyFinanceCommand(imported, {
    kind: 'import-movements', movements: Array.from({ length: 10001 }, (_, index) => movement(`too-many-${index}`)),
  }, { ...context, requestId: 'import-over-limit' }), /10\.000/);
  assert.equal(JSON.stringify(imported), snapshot);
});

test('movement import accepts exactly 10,000 same-day equal-value records without merging identities', () => {
  const movements: Movement[] = Array.from({ length: 10_000 }, (_, index) => ({
    id: `limit-sale-${index}`, title: 'Venda sintética', currency: 'BRL', direction: 'income',
    moneyType: 'digital', paymentMethod: 'pix', amountMinor: 500, nature: 'realized',
    cardId: null, projectId: null, occurredOn: '2026-10-20', expectedOn: null,
    plannedSettlementOn: null, settledOn: '2026-10-21', flowKind: 'external',
  }));
  const imported = applyFinanceCommand(emptyBook('2026-12'), {
    kind: 'import-movements', movements,
  }, { requestId: 'import-exact-limit', recordedAt: '2026-12-20T15:00:00.000Z', today: '2026-12-20' });

  assert.equal(imported.movements.length, 10_000);
  assert.equal(new Set(imported.movements.map(({ id }) => id)).size, 10_000);
  assert.ok(imported.movements.every((movement) => movement.amountMinor === 500
    && movement.occurredOn === '2026-10-20' && movement.settledOn === '2026-10-21'));
  assert.equal(imported.audit.length, 1);
  assert.equal(imported.audit[0]!.changes.filter(({ table }) => table === 'movements').length, 10_000);
  assert.equal(imported.requests.length, 1);
});
