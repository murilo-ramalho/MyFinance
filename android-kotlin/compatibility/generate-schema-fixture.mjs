import { DatabaseSync } from 'node:sqlite';
import { writeFileSync } from 'node:fs';
import { BookRepository } from '../../mobile/src/persistence/bookRepository.ts';
import { createDemoBook } from '../../mobile/src/demo/demoData.ts';
import { DEFAULT_CATEGORIES } from '../../mobile/src/domain/book.ts';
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
let book = createDemoBook('2026-10', '2026-10-25');
book.categories.push({ id: 'legacy-project-category', name: 'Projeto' });
let sequence = 0;
function apply(command, id) {
  sequence += 1;
  book = applyFinanceCommand(book, command, { requestId: id, today: '2026-10-25',
    recordedAt: `2026-10-25T15:00:${String(sequence).padStart(2, '0')}.000Z` });
}
apply({ kind: 'save-reserve', reserve: { id: 'emergency', name: 'Emergência', accountId: 'digital', amountMinor: 20000 } }, 'synthetic-reserve');
apply({ kind: 'create-operation', operation: { id: 'synthetic-cash', title: 'Compra fictícia em parcelas', direction: 'expense',
  amountMinor: 12000, nature: 'commitment', occurredOn: '2026-10-10', expectedOn: '2026-10-20', accountId: 'digital',
  categoryId: 'food', projectId: 'printer-3d', cardId: null, paymentMethod: 'pix', dueOn: '2026-10-20', installmentCount: 2,
  shortMonthPolicy: 'last-day', initialPaidMinor: 5000, settledOn: '2026-10-20', occurredTime: null } }, 'synthetic-operation-cash');
apply({ kind: 'request-refund', refund: { id: 'synthetic-refund-pending', operationId: 'synthetic-cash', amountMinor: 1000,
  status: 'pending', plannedOn: '2026-10-27', receivedOn: null, destination: 'account', accountId: 'digital', cardId: null, reason: 'Teste fictício pendente' } }, 'synthetic-refund-pending');
apply({ kind: 'request-refund', refund: { id: 'synthetic-refund-received', operationId: 'synthetic-cash', amountMinor: 2000,
  status: 'received', plannedOn: '2026-10-22', receivedOn: '2026-10-22', destination: 'account', accountId: 'digital', cardId: null, reason: 'Teste fictício recebido' } }, 'synthetic-refund-received');
apply({ kind: 'create-operation', operation: { id: 'synthetic-card', title: 'Compra fictícia no cartão', direction: 'expense',
  amountMinor: 9000, nature: 'commitment', occurredOn: '2026-10-18', expectedOn: '2026-11-10', accountId: 'digital',
  categoryId: 'food', projectId: 'printer-3d', cardId: 'demo-card', paymentMethod: 'credit-card', dueOn: '2026-11-10',
  installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: 0, settledOn: null, occurredTime: null } }, 'synthetic-operation-card');
apply({ kind: 'request-refund', refund: { id: 'synthetic-card-credit', operationId: 'synthetic-card', amountMinor: 1500,
  status: 'received', plannedOn: '2026-10-22', receivedOn: '2026-10-22', destination: 'card', accountId: null, cardId: 'demo-card', reason: 'Crédito fictício no cartão' } }, 'synthetic-card-credit');
apply({ kind: 'settle', settlement: { id: 'synthetic-card-credit-use', obligationId: 'synthetic-card:installment:1', amountMinor: 1500,
  settledOn: '2026-10-24', accountId: null, method: 'card-credit', creditRefundId: 'synthetic-card-credit' } }, 'synthetic-card-credit-use');
apply({ kind: 'transfer', transfer: { id: 'synthetic-transfer', fromAccountId: 'digital', toAccountId: 'physical', amountMinor: 3000, occurredOn: '2026-10-21' } }, 'synthetic-transfer');
apply({ kind: 'save-plan', plan: { id: 'synthetic-plan', title: 'Aquisição fictícia', currency: 'BRL', estimatedMinor: 15000,
  targetMinor: 14000, notes: 'Somente teste', projectId: 'printer-3d', convertedOperationId: null } }, 'synthetic-plan');
apply({ kind: 'save-budget', budget: { id: 'synthetic-budget', categoryId: 'food', month: '2026-10', amountMinor: 50000, baselineMinor: 50000 } }, 'synthetic-budget');
apply({ kind: 'save-recurrence', rule: { id: 'synthetic-series', title: 'Série fictícia', version: 1, kind: 'monthly', anchorOn: '2026-11-02',
  interval: 1, endOn: '2027-01-02', count: 3, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false,
  amountMinor: 2500, direction: 'expense', accountId: 'digital', categoryId: 'food', projectId: 'printer-3d', lastCompletedOn: null,
  completedCount: 0, conditionNote: null } }, 'synthetic-series');
apply({ kind: 'recurrence-exception', exception: { id: 'synthetic-series-skip', ruleId: 'synthetic-series', position: 1,
  action: 'skip', date: null, amountMinor: null } }, 'synthetic-series-skip');
apply({ kind: 'save-stock-item', item: { id: 'synthetic-filament', name: 'Filamento fictício', unit: 'kg' } }, 'synthetic-stock-item');
apply({ kind: 'purchase-stock', operation: { id: 'synthetic-stock-purchase', title: 'Compra fictícia de filamento', direction: 'expense',
  amountMinor: 10500, nature: 'commitment', occurredOn: '2026-10-19', expectedOn: '2026-10-20', accountId: 'digital',
  categoryId: 'food', projectId: 'printer-3d', cardId: null, paymentMethod: 'pix', dueOn: '2026-10-20', installmentCount: 1,
  shortMonthPolicy: 'last-day', initialPaidMinor: 0, settledOn: null, occurredTime: null },
  lot: { id: 'synthetic-stock-lot', itemId: 'synthetic-filament', operationId: 'synthetic-stock-purchase', quantity: 3000000,
    costMinor: 10500, acquiredOn: '2026-10-20' } }, 'synthetic-stock-purchase');
apply({ kind: 'consume-stock', id: 'synthetic-stock-use', itemId: 'synthetic-filament', quantity: 200000, occurredOn: '2026-10-21', projectId: 'printer-3d', loss: false }, 'synthetic-stock-use');
apply({ kind: 'create-operation', operation: { id: 'synthetic-sale', title: 'Venda fictícia', direction: 'income', amountMinor: 5000,
  nature: 'commitment', occurredOn: '2026-10-22', expectedOn: '2026-10-27', accountId: 'digital', categoryId: 'income',
  projectId: 'printer-3d', cardId: null, paymentMethod: 'pix', dueOn: '2026-10-27', installmentCount: 1,
  shortMonthPolicy: 'last-day', initialPaidMinor: 0, settledOn: null, occurredTime: null } }, 'synthetic-sale');
apply({ kind: 'save-production-cost', cost: { id: 'synthetic-production-cost', title: 'Custo fictício informado', projectId: 'printer-3d',
  saleOperationId: 'synthetic-sale', amountMinor: 800, occurredOn: '2026-10-22' } }, 'synthetic-production-cost');
apply({ kind: 'save-asset', asset: { id: 'synthetic-asset', name: 'Ativo fictício', marketUnitPriceMinor: 2500, valuedOn: '2026-10-23' } }, 'synthetic-asset');
apply({ kind: 'trade', trade: { id: 'synthetic-trade', assetId: 'synthetic-asset', kind: 'buy', quantity: 2000000,
  amountMinor: 5000, costBasisMinor: 0, accountId: 'investment', occurredOn: '2026-10-23' } }, 'synthetic-trade');
apply({ kind: 'save-tool', tool: { id: 'synthetic-tool', name: 'Ferramenta fictícia', operationId: 'synthetic-stock-purchase',
  attributedMinor: 1000, residualMinor: 3000, uses: 0 } }, 'synthetic-tool');
apply({ kind: 'tool-use', toolId: 'synthetic-tool', count: 2 }, 'synthetic-tool-use');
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
  ['operation-total-mismatch', b => { b.operations.find(x => x.id === 'synthetic-cash').amountMinor = 11999; }],
  ['orphan-obligation', b => { b.obligations[0].operationId = 'missing'; }],
  ['settlement-over-obligation', b => { b.settlements.find(x => x.obligationId === 'synthetic-cash:installment:1').amountMinor = 6001; }],
  ['investment-used-as-settlement-account', b => { b.settlements.find(x => x.obligationId === 'synthetic-cash:installment:1').accountId = 'investment'; }],
  ['refund-exceeds-cash-paid', b => { b.refunds.find(x => x.id === 'synthetic-refund-pending').amountMinor = 4000; }],
  ['card-credit-before-refund-received', b => { b.settlements.find(x => x.id === 'synthetic-card-credit-use').settledOn = '2026-10-20'; }],
  ['card-credit-to-cash-account', b => { b.settlements.find(x => x.id === 'synthetic-card-credit-use').accountId = 'digital'; }],
  ['refund-to-different-card', b => { b.refunds.find(x => x.id === 'synthetic-card-credit').cardId = 'missing'; }],
  ['self-transfer', b => { b.transfers[0].toAccountId = b.transfers[0].fromAccountId; }],
  ['duplicate-budget-category-month', b => { b.budgets.push({ ...b.budgets[0], id: 'another-budget' }); }],
  ['contractual-series-skip', b => { b.recurrenceRules[0].contractual = true; }],
  ['duplicate-materialized-occurrence', b => { b.operations[0].recurrenceKey = 'series:0'; b.operations[1].recurrenceKey = 'series:0'; }],
  ['stock-consumption-exceeds-acquisition', b => { b.stockUses[0].quantity = 4000000; }],
  ['stock-cost-exceeds-purchase', b => { b.stockLots[0].costMinor = 10501; }],
  ['production-cost-links-expense-as-sale', b => { b.productionCosts[0].saleOperationId = 'synthetic-stock-purchase'; }],
  ['investment-sells-more-than-owned', b => { b.trades.push({ ...b.trades[0], id: 'synthetic-oversell', kind: 'sell', quantity: 3000000, amountMinor: 6000, costBasisMinor: 5000 }); }],
  ['tool-residual-exceeds-source-cost', b => { b.tools[0].residualMinor = 12000; }],
  ['credit-card-account-must-be-digital', b => { b.operations.find(x => x.id === 'synthetic-card').accountId = 'physical'; }],
  ['debit-on-income-operation', b => { b.operations.find(x => x.id === 'synthetic-sale').paymentMethod = 'debit'; }],
  ['operation-without-obligations', b => { b.obligations = b.obligations.filter(x => x.operationId !== 'synthetic-cash'); }],
  ['unknown-obligation-status', b => { b.obligations[0].status = 'paid'; }],
  ['card-refund-over-original-operation', b => { b.refunds.find(x => x.id === 'synthetic-card-credit').amountMinor = 9001; }],
  ['zero-transfer', b => { b.transfers[0].amountMinor = 0; }],
  ['plan-with-wrong-currency', b => { b.plans[0].currency = 'USD'; }],
  ['plan-missing-required-nullable-value', b => { delete b.plans[0].estimatedMinor; }],
  ['duplicate-recurrence-exception', b => { b.recurrenceExceptions.push({ ...b.recurrenceExceptions[0], id: 'another-exception' }); }],
  ['series-with-missing-account', b => { b.recurrenceRules[0].accountId = 'missing'; }],
  ['series-end-before-anchor', b => { b.recurrenceRules[0].endOn = '2026-10-31'; }],
  ['empty-stock-item-name', b => { b.stockItems[0].name = ' '; }],
  ['unknown-stock-unit', b => { b.stockItems[0].unit = 'roll'; }],
  ['negative-production-cost', b => { b.productionCosts[0].amountMinor = -1; }],
  ['negative-asset-market-price', b => { b.assets[0].marketUnitPriceMinor = -1; }],
  ['trade-with-missing-account', b => { b.trades[0].accountId = 'missing'; }],
  ['zero-trade-quantity', b => { b.trades[0].quantity = 0; }],
  ['tool-linked-to-income', b => { b.tools[0].operationId = 'synthetic-sale'; }],
  ['unknown-preference', b => { b.preferences.push({ id: 'unknown', value: 'value' }); }],
  ['invalid-time-zone', b => { b.preferences.find(x => x.id === 'time-zone').value = 'not/a-time-zone'; }],
  ['profile-name-control-character', b => { b.preferences.push({ id: 'profile-name', value: 'Ana\nSilva' }); }],
];
const validationCases = mutations.map(([name, mutate]) => {
  const candidate = structuredClone(book); mutate(candidate);
  let accepted = true; try { validateBook(candidate); } catch { accepted = false; }
  return { name, book: candidate, accepted };
});
const migratedBook = structuredClone(book);
const byName = new Map(migratedBook.categories.map(category => [category.name.trim().toLocaleLowerCase('pt-BR'), category]));
const byId = new Map(migratedBook.categories.map(category => [category.id, category]));
for (const preset of DEFAULT_CATEGORIES) {
  const existing = byName.get(preset.name.trim().toLocaleLowerCase('pt-BR'));
  if (existing) {
    if (!existing.type) existing.type = preset.type;
    continue;
  }
  const sameId = byId.get(preset.id);
  if (sameId) {
    if (!sameId.type) sameId.type = preset.type;
    continue;
  }
  const copy = { ...preset };
  migratedBook.categories.push(copy);
  byName.set(copy.name.trim().toLocaleLowerCase('pt-BR'), copy);
  byId.set(copy.id, copy);
}
migratedBook.projects = migratedBook.projects.map(project => ({ ...project,
  effectiveFrom: project.effectiveFrom ?? null, closedOn: project.closedOn ?? null }));
writeFileSync(new URL('../app/src/debug/assets/legacy-schema-proof.json', import.meta.url), JSON.stringify({ commands, tables: BOOK_TABLES, book, migratedBook, validationCases }));
