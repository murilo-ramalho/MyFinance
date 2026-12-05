import { DatabaseSync } from 'node:sqlite';
import { writeFileSync } from 'node:fs';
import { BookRepository } from '../../mobile/src/persistence/bookRepository.ts';
import { createDemoBook } from '../../mobile/src/demo/demoData.ts';
import { applyFinanceCommand, BOOK_TABLES, validateBook } from '../../mobile/src/domain/bookCommands.ts';

// Record the real TypeScript repository's SQL against a disposable in-memory database.
// This fixture contains only synthetic demo data and no passwords or encryption keys.
const db = new DatabaseSync(':memory:');
const commands = [];
const adapter = {
  execSync(sql) { db.exec(sql); for (const statement of sql.split(';').map(s => s.trim()).filter(Boolean)) commands.push({ sql: statement, parameters: [] }); },
  runSync(sql, ...parameters) { const result = db.prepare(sql).run(...parameters); commands.push({ sql, parameters }); return result; },
  getAllSync(sql, ...parameters) { return db.prepare(sql).all(...parameters); },
  getFirstSync(sql, ...parameters) { return db.prepare(sql).get(...parameters) ?? null; },
  closeSync() { db.close(); },
};
const repository = new BookRepository(adapter);
repository.initialize();
const book = applyFinanceCommand(createDemoBook('2026-10', '2026-10-25'), { kind: 'save-reserve', reserve: { id: 'emergency', name: 'Emergência', accountId: 'digital', amountMinor: 20000 } }, { requestId: 'synthetic-reserve', today: '2026-10-25', recordedAt: '2026-10-25T15:00:00.000Z' });
repository.save(book, null);
repository.close();
const mutations = [
  ['valid', () => {}], ['wrong-version', b => { b.version = 2; }], ['invalid-month', b => { b.openingMonth = '2026-13'; }],
  ['negative-cushion', b => { b.cushionMinor = -1; }], ['fractional-cushion', b => { b.cushionMinor = 0.5; }],
  ['unsafe-cushion', b => { b.cushionMinor = Number.MAX_SAFE_INTEGER + 1; }], ['missing-table', b => { delete b.projects; }],
  ['duplicate-id', b => { b.movements.push({ ...b.movements[0] }); }], ['empty-id', b => { b.movements[0].id = ' '; }],
  ['missing-baseline', b => { delete b.baselineMovements; }], ['duplicate-request', b => { b.requests.push({ ...b.requests[0] }); }],
  ['orphan-audit', b => { b.audit[0].requestId = 'missing'; }], ['duplicate-audit', b => { b.audit.push({ ...b.audit[0] }); }],
  ['bad-timestamp', b => { b.audit[0].recordedAt = '2026-02-30T15:00:00.000Z'; }],
  ['bad-change-table', b => { b.audit[0].changes[0].table = 'unknown'; }], ['missing-before', b => { delete b.audit[0].changes[0].before; }],
  ['unmatched-request', b => { b.audit = []; }],
  ['orphan-account', b => { b.movements[0].accountId = 'missing'; }],
  ['orphan-category', b => { b.movements[0].categoryId = 'missing'; }],
  ['orphan-project', b => { b.movements[0].projectId = 'missing'; }],
  ['derived-record', b => { b.movements[0].operationId = 'derived'; }],
  ['invalid-amount', b => { b.movements[0].amountMinor = -1; }],
  ['invalid-date', b => { b.movements[0].occurredOn = '2026-02-30'; }],
  ['invalid-method', b => { b.movements[0].paymentMethod = 'unknown'; }],
  ['invalid-account-opening', b => { b.accounts[0].openingOn = '2026-10-02'; }],
  ['eligible-investment', b => { b.accounts[0].kind = 'investment'; b.accounts[0].eligible = true; }],
  ['invalid-category-type', b => { b.categories[0].type = 'unknown'; }],
  ['invalid-project-period', b => { b.projects[0].effectiveFrom = '2026-10-15'; b.projects[0].closedOn = '2026-10-14'; }],
  ['empty-card-name', b => { b.cards[0].name = ' '; }],
];
const validationCases = mutations.map(([name, mutate]) => {
  const candidate = structuredClone(book); mutate(candidate);
  let accepted = true; try { validateBook(candidate); } catch { accepted = false; }
  return { name, book: candidate, accepted };
});
writeFileSync(new URL('../app/src/debug/assets/legacy-schema-proof.json', import.meta.url), JSON.stringify({ commands, tables: BOOK_TABLES, book, validationCases }));
