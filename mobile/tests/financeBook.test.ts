import assert from 'node:assert/strict';
import test from 'node:test';
import { categoriesWithDefaults, emptyBook, type CommandContext, type FinanceBook, type FinanceCommand, type OperationInput } from '../src/domain/book.ts';
import { applyFinanceCommand, validateBook } from '../src/domain/bookCommands.ts';
import { FinanceStore } from '../src/application/financeStore.ts';
import { accountBalance, acquisitionSimulationPreview, assertBookAmounts, assetPosition, bookMovements, budgetSummary, dailyCashForecast, eligibleMovements, financialPosition, forecastHorizon, historicalMonthSummary, invoiceSummary, monthEnd, productionSummary, protectedMinor, remainingMinor, simulateAcquisition, stockPosition, toolCostPerUse } from '../src/domain/bookSelectors.ts';
import { allocateMinor, formatQuantity, parseQuantity, roundRatio } from '../src/domain/exact.ts';
import { expandRecurrence, type RecurrenceRule } from '../src/domain/recurrences.ts';
import { currentCashByType, summarizeMonth, type Movement } from '../src/domain/movements.ts';

function initial(): FinanceBook {
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'bank', name: 'Banco', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 500000, eligible: true },
    { id: 'wallet', name: 'Carteira', currency: 'BRL', kind: 'cash', moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 0, eligible: true },
  ];
  book.categories = [{ id: 'food', name: 'Alimentação' }];
  book.projects = [{ id: 'printer', name: 'Impressora', description: 'Produção 3D' }];
  book.cards = [{ id: 'card', name: 'Cartão' }];
  return book;
}

test('default category types add the requested classifications without replacing user category IDs', () => {
  const categories = categoriesWithDefaults([
    { id: 'legacy-unexpected', name: 'Imprevisto' },
    { id: 'my-custom-category', name: 'Cuidados pessoais', type: 'custom' },
  ]);
  assert.equal(categories.length, 6);
  assert.equal(categories.find((entry) => entry.id === 'legacy-unexpected')?.type, 'unexpected');
  assert.equal(categories.find((entry) => entry.id === 'my-custom-category')?.name, 'Cuidados pessoais');
  assert.deepEqual(categories.filter((entry) => entry.type !== 'custom').map((entry) => entry.type),
    ['unexpected', 'project', 'leisure', 'recurring', 'extra']);
});

test('a project category has a dated validity period and can close without changing linked cash history', () => {
  let book = initial();
  book.categories = categoriesWithDefaults(book.categories);
  const projectCategoryId = book.categories.find((category) => category.type === 'project')!.id;
  book = apply(book, { kind: 'save-project', project: {
    id: 'trip', name: 'Viagem', description: 'Planejamento das férias', effectiveFrom: '2026-11-01', closedOn: null,
  } }, 'create-trip');
  book = apply(book, { kind: 'save-movement', movement: {
    id: 'trip-ticket', title: 'Passagem', currency: 'BRL', direction: 'expense', moneyType: 'digital',
    amountMinor: 12000, nature: 'realized', cardId: null, projectId: 'trip', accountId: 'bank', categoryId: projectCategoryId,
    occurredOn: '2026-11-05', expectedOn: '2026-11-05', settledOn: '2026-11-05', plannedSettlementOn: null,
  } }, 'trip-ticket');

  book = apply(book, { kind: 'close-project', projectId: 'trip', closedOn: '2026-12-20' }, 'close-trip');
  assert.equal(book.projects.find((project) => project.id === 'trip')!.effectiveFrom, '2026-11-01');
  assert.equal(book.projects.find((project) => project.id === 'trip')!.closedOn, '2026-12-20');
  assert.equal(book.movements[0]!.projectId, 'trip');
  assert.equal(book.audit.at(-1)!.kind, 'close-project');
  assert.deepEqual(book.audit.at(-1)!.changes.map((change) => change.table), ['projects']);
  assert.throws(() => apply(book, { kind: 'close-project', projectId: 'trip', closedOn: '2026-12-20' }, 'close-trip-again'), /já foi encerrado/);
  assert.throws(() => apply(initial(), { kind: 'save-project', project: {
    id: 'missing-start', name: 'Sem início', description: 'Data necessária',
  } }, 'create-missing-start'), /início da vigência/);
  assert.throws(() => apply(initial(), { kind: 'save-project', project: {
    id: 'invalid-start', name: 'Data inválida', description: 'Data necessária', effectiveFrom: '2026-02-30',
  } }, 'create-invalid-start'), /valid civil date/);
  const planned = apply(initial(), { kind: 'save-project', project: {
    id: 'planned', name: 'Projeto futuro', description: 'Ainda não começou', effectiveFrom: '2026-12-21',
  } }, 'create-planned-project');
  assert.throws(() => apply(planned, { kind: 'close-project', projectId: 'planned', closedOn: '2026-12-20' }, 'close-before-start'), /anteceder o início/);
  assert.throws(() => apply(planned, { kind: 'close-project', projectId: 'planned', closedOn: '2026-12-21' }, 'close-in-future'), /não pode estar no futuro/);
});

test('profile display name is validated, persisted as an audited preference, and can be reset', () => {
  let book = initial();
  book = apply(book, { kind: 'set-profile-name', name: '  Ana Souza  ' }, 'profile-name');
  assert.equal(book.preferences.find((entry) => entry.id === 'profile-name')?.value, 'Ana Souza');
  assert.equal(book.audit.at(-1)?.changes[0]?.table, 'preferences');
  assert.throws(() => apply(book, { kind: 'set-profile-name', name: 'x'.repeat(51) }, 'invalid-profile-name'), /50/);
  assert.throws(() => apply(book, { kind: 'set-profile-name', name: 'Ana\nSouza' }, 'invalid-profile-control'), /50/);
  book = apply(book, { kind: 'set-profile-name', name: '' }, 'reset-profile-name');
  assert.equal(book.preferences.find((entry) => entry.id === 'profile-name')?.value, '');
});

test('Pix and physical cash keep distinct labels while both contribute once to total cash', () => {
  let book = initial();
  book.categories = categoriesWithDefaults(book.categories);
  const projectCategory = book.categories.find((entry) => entry.type === 'project')!;
  book = apply(book, { kind: 'save-movement', movement: {
    id: 'pix-expense', title: 'Compra Pix', currency: 'BRL', direction: 'expense', moneyType: 'digital', paymentMethod: 'pix',
    amountMinor: 1000, nature: 'realized', cardId: null, projectId: null, accountId: 'bank', categoryId: projectCategory.id,
    occurredOn: '2026-10-20', expectedOn: '2026-10-20', settledOn: '2026-10-20', plannedSettlementOn: null,
  } }, 'pix-expense');
  book = apply(book, { kind: 'save-movement', movement: {
    id: 'cash-income', title: 'Dinheiro recebido', currency: 'BRL', direction: 'income', moneyType: 'physical', paymentMethod: 'physical-cash',
    amountMinor: 2500, nature: 'realized', cardId: null, projectId: null, accountId: 'wallet', categoryId: null,
    occurredOn: '2026-10-21', expectedOn: '2026-10-21', settledOn: '2026-10-21', plannedSettlementOn: null,
  } }, 'cash-income');

  const movements = bookMovements(book, '2026-10-31');
  assert.deepEqual(currentCashByType(movements, '2026-10', '2026-10-25', { digital: 500000, physical: 0 }),
    { digital: 499000, physical: 2500 });
  assert.equal(financialPosition(book, '2026-10-25').cashMinor, 501500);
});
const context = (id: string): CommandContext => ({ requestId: id, recordedAt: '2026-12-20T15:00:00.000Z', today: '2026-12-20' });
function apply(book: FinanceBook, command: FinanceCommand, id = `r-${book.audit.length}`): FinanceBook {
  return applyFinanceCommand(book, command, context(id));
}

test('commands preserve entered whitespace in text fields', () => {
  let book = initial();
  book = apply(book, { kind: 'save-plan', plan: { id: 'spaced-plan', title: '  Plano  ', currency: 'BRL',
    estimatedMinor: 2000, targetMinor: 1800, projectId: null, notes: '  observação  ', convertedOperationId: null } });
  book = apply(book, { kind: 'save-stock-item', item: { id: 'spaced-stock', name: '  Filamento  ', unit: 'kg' } });
  book = apply(book, { kind: 'save-asset', asset: { id: 'spaced-asset', name: '  Ativo  ', marketUnitPriceMinor: 1000, valuedOn: '2026-12-10' } });
  book = apply(book, { kind: 'save-production-cost', cost: { id: 'spaced-cost', title: '  Custo manual  ',
    projectId: 'printer', saleOperationId: null, amountMinor: 500, occurredOn: '2026-10-21' } });
  book = apply(book, { kind: 'create-operation', operation: operation('spaced-tool') });
  book = apply(book, { kind: 'save-tool', tool: { id: 'spaced-tool', name: '  Ferramenta  ', operationId: 'spaced-tool',
    attributedMinor: 0, residualMinor: 0, uses: 0 } });
  book = apply(book, { kind: 'create-operation', operation: operation('spaced-revision') });
  book = apply(book, { kind: 'revise-operation', operationId: 'spaced-revision', title: '  Fato revisado  ', amountMinor: 10000,
    occurredOn: '2026-10-20', expectedOn: null, accountId: 'bank', categoryId: null, projectId: null });

  assert.equal(book.plans[0]?.title, '  Plano  ');
  assert.equal(book.plans[0]?.notes, '  observação  ');
  assert.equal(book.stockItems[0]?.name, '  Filamento  ');
  assert.equal(book.assets[0]?.name, '  Ativo  ');
  assert.equal(book.productionCosts[0]?.title, '  Custo manual  ');
  assert.equal(book.tools[0]?.name, '  Ferramenta  ');
  assert.equal(book.operations.find((entry) => entry.id === 'spaced-revision')?.title, '  Fato revisado  ');
});

test('an accountless ledger derives historical cash and future projections only from recorded events', () => {
  let book = emptyBook('2026-11');
  const cashMovement = (id: string, direction: 'income' | 'expense', amountMinor: number, nature: 'realized' | 'forecast', date: '2026-10-05' | '2026-10-20' | '2026-11-15') => ({
    id, title: id, currency: 'BRL' as const, direction, moneyType: 'digital' as const, amountMinor, nature,
    cardId: null, projectId: null, categoryId: null, accountId: undefined,
    occurredOn: nature === 'realized' ? date : null, expectedOn: date,
    settledOn: nature === 'realized' ? date : null, plannedSettlementOn: nature === 'forecast' ? date : null,
  });
  book = apply(book, { kind: 'save-movement', movement: cashMovement('income', 'income', 10000, 'realized', '2026-10-05') }, 'income');
  book = apply(book, { kind: 'save-movement', movement: cashMovement('expense', 'expense', 2500, 'realized', '2026-10-20') }, 'expense');
  book = apply(book, { kind: 'save-movement', movement: cashMovement('future', 'expense', 3000, 'forecast', '2026-11-15') }, 'future');

  const records = bookMovements(book, '2026-11-30');
  assert.equal(book.openingMonth, '2026-10');
  assert.equal(book.accounts.length, 0);
  assert.equal(records.every((entry) => entry.accountId === undefined), true);
  assert.equal(historicalMonthSummary(book, '2026-10')?.closingBalanceMinor, 7500);
  assert.equal(financialPosition(book, '2026-10-20').cashMinor, 7500);
  assert.equal(eligibleMovements(book, records).length, 3);
  assert.equal(records.find((entry) => entry.id === 'future')?.plannedSettlementOn, '2026-11-15');
});

test('monthly cash summaries preserve the safe integer boundary and reject overflow', () => {
  const maximum = Number.MAX_SAFE_INTEGER;
  const movement = (id: string, direction: 'income' | 'expense', amountMinor: number, date: '2026-10-01' | '2026-10-02') => ({
    id, title: id, currency: 'BRL' as const, direction, moneyType: 'digital' as const, amountMinor,
    nature: 'realized' as const, occurredOn: date, expectedOn: date, settledOn: date, plannedSettlementOn: null,
    cardId: null, projectId: null, categoryId: null,
  });

  const exact = summarizeMonth([
    movement('boundary-a', 'income', maximum - 1, '2026-10-01'),
    movement('boundary-b', 'income', 1, '2026-10-01'),
  ], '2026-10', 0);
  assert.equal(exact.inflowMinor, maximum);
  assert.equal(exact.closingBalanceMinor, maximum);

  const balanced = summarizeMonth([
    movement('boundary-in', 'income', maximum, '2026-10-01'),
    movement('boundary-out', 'expense', maximum, '2026-10-01'),
  ], '2026-10', 0);
  assert.equal(balanced.inflowMinor, maximum);
  assert.equal(balanced.outflowMinor, maximum);
  assert.equal(balanced.closingBalanceMinor, 0);
  assert.equal(balanced.lowestBalanceMinor, 0);

  const negativeBoundary = summarizeMonth([
    movement('negative-boundary', 'expense', maximum, '2026-10-01'),
  ], '2026-10', 0);
  assert.equal(negativeBoundary.outflowMinor, maximum);
  assert.equal(negativeBoundary.closingBalanceMinor, -maximum);
  assert.equal(negativeBoundary.lowestBalanceMinor, -maximum);

  assert.throws(() => summarizeMonth([
    movement('daily-overflow-a', 'income', maximum, '2026-10-01'),
    movement('daily-overflow-b', 'income', 1, '2026-10-01'),
  ], '2026-10', 0), RangeError);
  assert.throws(() => summarizeMonth([
    movement('monthly-overflow-a', 'income', maximum, '2026-10-01'),
    movement('monthly-overflow-b', 'income', 1, '2026-10-02'),
  ], '2026-10', 0), RangeError);
  assert.throws(() => summarizeMonth([
    movement('daily-negative-overflow-a', 'expense', maximum, '2026-10-01'),
    movement('daily-negative-overflow-b', 'expense', 1, '2026-10-01'),
  ], '2026-10', 0), RangeError);
  assert.throws(() => summarizeMonth([
    movement('monthly-negative-overflow-a', 'expense', maximum, '2026-10-01'),
    movement('monthly-negative-overflow-b', 'expense', 1, '2026-10-02'),
  ], '2026-10', 0), RangeError);
  assert.throws(() => summarizeMonth([
    movement('positive-closing-overflow', 'income', maximum, '2026-10-01'),
  ], '2026-10', 1), RangeError);
  assert.throws(() => summarizeMonth([
    movement('negative-closing-overflow', 'expense', maximum, '2026-10-01'),
  ], '2026-10', -1), RangeError);
});

test('cash account consolidation preserves exact positive and negative safe limits', () => {
  const maximum = Number.MAX_SAFE_INTEGER;
  const account = (id: string, openingMinor: number) => ({ id, name: id, currency: 'BRL' as const,
    kind: 'cash' as const, moneyType: 'digital' as const, openingOn: '2026-10-01' as const, openingMinor, eligible: true });

  const positive = emptyBook('2026-10');
  positive.accounts = [account('positive-a', maximum - 1), account('positive-b', 1)];
  assert.equal(financialPosition(positive, '2026-10-31').cashMinor, maximum);
  assert.equal(historicalMonthSummary(positive, '2026-10')?.closingBalanceMinor, maximum);

  const negative = emptyBook('2026-10');
  negative.accounts = [account('negative-a', -(maximum - 1)), account('negative-b', -1)];
  assert.equal(financialPosition(negative, '2026-10-31').cashMinor, -maximum);
  assert.equal(historicalMonthSummary(negative, '2026-10')?.closingBalanceMinor, -maximum);

  const positiveOverflow = { ...positive, accounts: [...positive.accounts, account('positive-overflow', 1)] };
  assert.throws(() => financialPosition(positiveOverflow, '2026-10-31'), RangeError);
  assert.throws(() => historicalMonthSummary(positiveOverflow, '2026-10'), RangeError);
  const negativeOverflow = { ...negative, accounts: [...negative.accounts, account('negative-overflow', -1)] };
  assert.throws(() => financialPosition(negativeOverflow, '2026-10-31'), RangeError);
  assert.throws(() => historicalMonthSummary(negativeOverflow, '2026-10'), RangeError);
});

test('a transfer that overflows one account is rejected when consolidated cash remains safe', () => {
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'negative-source', name: 'Origem sintética', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: -1, eligible: true },
    { id: 'maximum-destination', name: 'Destino sintético', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: Number.MAX_SAFE_INTEGER, eligible: true },
    { id: 'minimum-source', name: 'Origem negativa sintética', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: -Number.MAX_SAFE_INTEGER, eligible: true },
    { id: 'positive-destination', name: 'Destino positivo sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 1, eligible: true },
  ];
  const store = new FinanceStore(book);
  const before = store.snapshot();
  assert.equal(financialPosition(before, '2026-10-25').cashMinor, 0);
  assert.equal(accountBalance(before, 'negative-source', '2026-10-25'), -1);
  assert.equal(accountBalance(before, 'maximum-destination', '2026-10-25'), Number.MAX_SAFE_INTEGER);
  assert.equal(accountBalance(before, 'minimum-source', '2026-10-25'), -Number.MAX_SAFE_INTEGER);
  assert.equal(accountBalance(before, 'positive-destination', '2026-10-25'), 1);

  assert.throws(() => store.execute({ kind: 'transfer', transfer: {
    id: 'per-account-overflow-transfer', fromAccountId: 'negative-source', toAccountId: 'maximum-destination',
    amountMinor: 2, occurredOn: '2026-10-25',
  } }, context('per-account-overflow-transfer')), RangeError);
  assert.deepEqual(store.snapshot(), before, 'rejected transfer must not change account balances, audit, or requests');
  assert.throws(() => store.execute({ kind: 'transfer', transfer: {
    id: 'per-account-underflow-transfer', fromAccountId: 'minimum-source', toAccountId: 'positive-destination',
    amountMinor: 2, occurredOn: '2026-10-25',
  } }, context('per-account-underflow-transfer')), RangeError);
  assert.deepEqual(store.snapshot(), before, 'rejecting a negative account overflow must also leave the book unchanged');
});

test('cash and investment transfers reject per-account overflow while net worth remains safe', () => {
  const maximum = Number.MAX_SAFE_INTEGER;
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'cash-source', name: 'Origem de caixa sintética', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: -1, eligible: true },
    { id: 'cash-destination', name: 'Destino de caixa sintético', currency: 'BRL', kind: 'cash', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: 1, eligible: true },
    { id: 'investment-maximum', name: 'Investimento máximo sintético', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: maximum, eligible: false },
    { id: 'investment-minimum', name: 'Investimento mínimo sintético', currency: 'BRL', kind: 'investment', moneyType: 'physical',
      openingOn: '2026-10-01', openingMinor: -maximum, eligible: false },
  ];
  const store = new FinanceStore(book);
  const before = store.snapshot();
  assert.equal(financialPosition(before, '2026-10-25').cashMinor, 0);
  assert.equal(financialPosition(before, '2026-10-25').investmentMinor, 0);

  const cases = [
    { id: 'investment-overflow-transfer', fromAccountId: 'cash-source', toAccountId: 'investment-maximum', requestId: 'investment-overflow-request' },
    { id: 'investment-underflow-transfer', fromAccountId: 'investment-minimum', toAccountId: 'cash-destination', requestId: 'investment-underflow-request' },
  ];
  for (const { requestId, ...transfer } of cases) {
    assert.throws(() => store.execute({ kind: 'transfer', transfer: {
      ...transfer, amountMinor: 2, occurredOn: '2026-10-25',
    } }, context(requestId)), RangeError);
    assert.deepEqual(store.snapshot(), before, 'rejected cash/investment transfer must leave the book unchanged');
  }
});

test('safe amount guard covers net position across cash, investments, and open obligations', () => {
  const maximum = Number.MAX_SAFE_INTEGER;
  const account = (id: string, kind: 'cash' | 'investment', openingMinor: number) => ({ id, name: id,
    currency: 'BRL' as const, kind, moneyType: 'digital' as const, openingOn: '2026-10-01' as const,
    openingMinor, eligible: kind === 'cash' });

  const positive = emptyBook('2026-10');
  positive.accounts = [account('cash', 'cash', maximum - 1), account('investment', 'investment', 1)];
  validateBook(positive);
  assertBookAmounts(positive, '2026-10-31');
  assert.equal(financialPosition(positive, '2026-10-31').netMinor, maximum);
  const positiveOverflow = emptyBook('2026-10');
  positiveOverflow.accounts = [account('cash', 'cash', maximum), account('investment', 'investment', 1)];
  validateBook(positiveOverflow);
  assert.throws(() => assertBookAmounts(positiveOverflow, '2026-10-31'), RangeError);

  const negative = emptyBook('2026-10');
  negative.accounts = [account('cash', 'cash', -1)];
  const exactDebt = apply(negative, { kind: 'create-operation', operation: operation('exact-debt', {
    amountMinor: maximum - 1, accountId: 'cash', dueOn: '2026-11-10',
  }) });
  assertBookAmounts(exactDebt, '2026-10-31');
  assert.equal(financialPosition(exactDebt, '2026-10-31').netMinor, -maximum);
  const overflowDebt = apply(negative, { kind: 'create-operation', operation: operation('overflow-debt', {
    amountMinor: maximum, accountId: 'cash', dueOn: '2026-11-10',
  }) });
  assert.throws(() => assertBookAmounts(overflowDebt, '2026-10-31'), RangeError);
});

test('bounded simple recurrence validates its full future cash path before commit', () => {
  const maximum = Number.MAX_SAFE_INTEGER;
  const store = new FinanceStore(emptyBook('2026-10'));
  const commandContext = (requestId: string): CommandContext => ({ requestId, today: '2026-10-31',
    recordedAt: `2026-10-31T12:00:00.000Z` });
  store.execute({ kind: 'save-movement', movement: {
    id: 'future-offset', title: 'Saída futura', currency: 'BRL', direction: 'expense', moneyType: 'digital',
    amountMinor: maximum, nature: 'forecast', occurredOn: null, expectedOn: '2026-11-01', settledOn: null,
    plannedSettlementOn: '2026-11-01', cardId: null, projectId: null, categoryId: null,
  } }, commandContext('future-offset'));

  const before = store.snapshot();
  assert.throws(() => store.execute({ kind: 'save-movement-series', months: 36, ruleId: 'future-income-series', movement: {
    id: 'future-income', title: 'Entrada recorrente', currency: 'BRL', direction: 'income', moneyType: 'digital',
    amountMinor: maximum, nature: 'realized', occurredOn: '2026-10-01', expectedOn: null, settledOn: '2026-10-01',
    plannedSettlementOn: null, cardId: null, projectId: null, categoryId: null,
  } }, commandContext('future-income-series')), RangeError);
  assert.deepEqual(store.snapshot(), before, 'rejecting an unsafe future series must leave the book unchanged');

  let exactBoundary = applyFinanceCommand(emptyBook('2026-10'), { kind: 'save-movement-series', months: 36,
    ruleId: 'balanced-income-series', movement: {
      id: 'balanced-income', title: 'Entrada recorrente', currency: 'BRL', direction: 'income', moneyType: 'digital',
      amountMinor: maximum, nature: 'realized', occurredOn: '2026-10-01', expectedOn: null, settledOn: '2026-10-01',
      plannedSettlementOn: null, cardId: null, projectId: null, categoryId: null,
    } }, commandContext('balanced-income-series'));
  const rule = exactBoundary.recurrenceRules[0]!;
  for (const occurrence of expandRecurrence(rule, exactBoundary.recurrenceExceptions, '2026-10-01', '2029-09-30').slice(1)) {
    exactBoundary = applyFinanceCommand(exactBoundary, { kind: 'save-movement', movement: {
      id: `balanced-offset-${occurrence.position}`, title: 'Saída que compensa', currency: 'BRL', direction: 'expense',
      moneyType: 'digital', amountMinor: maximum, nature: 'forecast', occurredOn: null, expectedOn: occurrence.date,
      settledOn: null, plannedSettlementOn: occurrence.date, cardId: null, projectId: null, categoryId: null,
    } }, commandContext(`balanced-offset-${occurrence.position}`));
  }
  assert.doesNotThrow(() => assertBookAmounts(exactBoundary, '2026-10-31'),
    'the exact safe boundary must remain accepted across the full 36-month series');
});

test('a general reserve protects unassigned cash and daily forecasts start from its recorded balance', () => {
  let book = emptyBook('2026-11');
  const income = { id: 'income', title: 'Entrada manual', currency: 'BRL' as const, direction: 'income' as const,
    moneyType: 'digital' as const, amountMinor: 10000, nature: 'realized' as const, cardId: null, projectId: null,
    categoryId: null, occurredOn: '2026-10-05' as const, expectedOn: '2026-10-05' as const,
    settledOn: '2026-10-05' as const, plannedSettlementOn: null };
  book = apply(book, { kind: 'save-movement', movement: income }, 'general-income');
  book = apply(book, { kind: 'save-reserve', reserve: { id: 'savings', name: 'Guardar', amountMinor: 2500 } }, 'general-reserve');

  const daily = dailyCashForecast(book, '2026-10-25', '2026-10-25', true)[0];
  assert.equal(book.accounts.length, 0);
  assert.equal(financialPosition(book, '2026-10-25').cashMinor, 10000);
  assert.equal(protectedMinor(book, true), 2500);
  assert.equal(daily.settledCashMinor, 10000);
  assert.equal(daily.freeMinor, 7500);
  assert.throws(() => apply(book, { kind: 'save-reserve', reserve: { id: 'too-much', name: 'Excesso', amountMinor: 10001 } }, 'over-reserve'));
});
function operation(id = 'purchase', overrides: Partial<OperationInput> = {}): OperationInput {
  return { id, title: id, direction: 'expense', amountMinor: 10000, nature: 'commitment', occurredOn: '2026-10-20',
    expectedOn: null, accountId: 'bank', categoryId: null, projectId: null, cardId: null, dueOn: '2026-11-10',
    installmentCount: 1, shortMonthPolicy: 'last-day', ...overrides };
}
function rule(overrides: Partial<RecurrenceRule> = {}): RecurrenceRule {
  return { id: 'monthly', title: 'Compra voluntária', version: 1, kind: 'monthly', anchorOn: '2026-11-02',
    interval: 1, endOn: '2027-01-31', count: null, shortMonthPolicy: 'last-day', canceledFrom: null,
    contractual: false, amountMinor: 1000, direction: 'expense', accountId: 'bank', categoryId: null,
    projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null, ...overrides };
}

test('re-saving an unchanged recurrence under a new request preserves it; changed series content is rejected', () => {
  const original = rule();
  const saved = apply(initial(), { kind: 'save-recurrence', rule: original }, 'save-recurrence-original');
  const repeated = apply(saved, { kind: 'save-recurrence', rule: original }, 'save-recurrence-repeat');

  assert.deepEqual(repeated.recurrenceRules[0], original);
  assert.equal(repeated.audit.at(-1)?.kind, 'save-recurrence');
  assert.deepEqual(repeated.audit.at(-1)?.changes, []);
  const versioned = apply(repeated, {
    kind: 'save-recurrence', rule: { ...original, version: original.version + 1 },
  }, 'save-recurrence-version-only');
  assert.equal(versioned.recurrenceRules[0]?.version, original.version + 1);
  assert.equal(versioned.audit.at(-1)?.changes.length, 1);
  const versionChange = versioned.audit.at(-1)?.changes[0];
  assert.equal((versionChange?.before as { version: number } | null)?.version, original.version);
  assert.equal((versionChange?.after as { version: number } | null)?.version, original.version + 1);
  assert.throws(() => apply(repeated, {
    kind: 'save-recurrence', rule: { ...original, version: original.version + 1, amountMinor: original.amountMinor + 1 },
  }, 'save-recurrence-conflict'), /encerre a regra e crie a próxima versão/);
  assert.deepEqual(repeated.recurrenceRules[0], original);
});

test('account commands preserve account identity and opening cash while rejecting type rewrites', () => {
  const book = initial();
  const cashBefore = financialPosition(book, '2026-12-20').cashMinor;
  const account = {
    id: 'new-cash-account', name: '  Conta de teste  ', currency: 'BRL' as const, kind: 'cash' as const,
    moneyType: 'digital' as const, openingOn: '2026-10-01' as const, openingMinor: 0, eligible: true,
  };
  const command = { kind: 'save-account', account } as const;
  const saved = apply(book, command, 'save-account-create');
  assert.deepEqual(saved.accounts.find((entry) => entry.id === account.id), account);
  assert.equal(financialPosition(saved, '2026-12-20').cashMinor, cashBefore);
  assert.equal(saved.audit.at(-1)?.kind, 'save-account');
  assert.deepEqual(saved.audit.at(-1)?.changes.map((change) => change.table), ['accounts']);
  assert.strictEqual(apply(saved, command, 'save-account-create'), saved);
  assert.throws(() => apply(saved, { ...command, account: { ...account, name: 'Outro nome' } }, 'save-account-create'));
  assert.throws(() => apply(saved, { kind: 'save-account', account: { ...account, kind: 'investment', eligible: false } }, 'save-account-invalid'));
  assert.deepEqual(saved.accounts.find((entry) => entry.id === account.id), account);
});

test('category commands preserve display text, validate type and audit idempotently', () => {
  const book = initial();
  const category = { id: 'new-category', name: '  Custos eventuais  ', type: 'custom' as const };
  const command = { kind: 'save-category', category } as const;
  const saved = apply(book, command, 'save-category-create');
  assert.deepEqual(saved.categories.find((entry) => entry.id === category.id), category);
  assert.equal(saved.audit.at(-1)?.kind, 'save-category');
  assert.deepEqual(saved.audit.at(-1)?.changes.map((change) => change.table), ['categories']);
  assert.strictEqual(apply(saved, command, 'save-category-create'), saved);
  assert.throws(() => apply(saved, { kind: 'save-category', category: { ...category, id: 'blank-category', name: '  ' } }, 'save-category-blank'));
  assert.throws(() => apply(saved, { kind: 'save-category', category: { ...category, id: 'invalid-category', type: 'unknown' as never } }, 'save-category-type'));
  assert.equal(saved.categories.find((entry) => entry.id === category.id)?.name, category.name);
});

test('card commands preserve display text and reject blank names without partial history', () => {
  const book = initial();
  const card = { id: 'new-card', name: '  Cartão de teste  ' };
  const command = { kind: 'save-card', card } as const;
  const saved = apply(book, command, 'save-card-create');
  assert.deepEqual(saved.cards.find((entry) => entry.id === card.id), card);
  assert.equal(saved.audit.at(-1)?.kind, 'save-card');
  assert.deepEqual(saved.audit.at(-1)?.changes.map((change) => change.table), ['cards']);
  assert.strictEqual(apply(saved, command, 'save-card-create'), saved);
  assert.throws(() => apply(saved, { kind: 'save-card', card: { ...card, id: 'blank-card', name: '  ' } }, 'save-card-blank'));
  assert.equal(saved.cards.length, book.cards.length + 1);
});

test('operation metadata edits preserve installment and settlement history', () => {
  const input = operation('metadata-target', {
    amountMinor: 10001, installmentCount: 3, initialPaidMinor: 3000, settledOn: '2026-10-25',
    categoryId: 'food', projectId: 'printer',
  });
  const before = apply(initial(), { kind: 'create-operation', operation: input }, 'metadata-create');
  const command = {
    kind: 'edit-operation', operationId: input.id, title: '  Metadados revisados  ',
    categoryId: null, projectId: null, occurredOn: '2026-10-18',
  } as const;
  const after = apply(before, command, 'metadata-edit');
  const edited = after.operations.find((entry) => entry.id === input.id)!;
  assert.equal(edited.title, command.title);
  assert.equal(edited.occurredOn, command.occurredOn);
  assert.equal(edited.categoryId, null);
  assert.equal(edited.projectId, null);
  assert.equal(edited.amountMinor, input.amountMinor);
  assert.equal(edited.baselineAmountMinor, input.amountMinor);
  assert.equal(edited.expectedOn, input.expectedOn);
  assert.equal(edited.accountId, input.accountId);
  assert.deepEqual(after.obligations, before.obligations);
  assert.deepEqual(JSON.parse(JSON.stringify(after.settlements)), JSON.parse(JSON.stringify(before.settlements)));
  assert.equal(financialPosition(after, '2026-12-20').cashMinor, financialPosition(before, '2026-12-20').cashMinor);
  assert.equal(after.audit.at(-1)?.kind, 'edit-operation');
  assert.strictEqual(apply(after, command, 'metadata-edit'), after);
  assert.throws(() => apply(after, { ...command, occurredOn: '2026-12-21' }, 'metadata-future'));
  assert.deepEqual(after.obligations, before.obligations);
  assert.deepEqual(JSON.parse(JSON.stringify(after.settlements)), JSON.parse(JSON.stringify(before.settlements)));
});

test('promoting a realized movement retains its ID and cash exactly once', () => {
  const movement: FinanceBook['movements'][number] = {
    id: 'promoted-movement', title: 'Pagamento registrado', currency: 'BRL', direction: 'expense', moneyType: 'digital',
    amountMinor: 12345, nature: 'realized', cardId: null, projectId: null, accountId: 'bank', categoryId: 'food',
    occurredOn: '2026-10-20', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-10-21',
    occurredTime: '09:15', settledTime: '09:30', paymentMethod: 'pix',
  };
  const withMovement = apply(initial(), { kind: 'save-movement', movement }, 'promote-source');
  const cashBefore = financialPosition(withMovement, '2026-12-20').cashMinor;
  const command = { kind: 'promote-movement', movementId: movement.id } as const;
  const promoted = apply(withMovement, command, 'promote-command');
  const operation = promoted.operations.find((entry) => entry.id === movement.id)!;
  const obligation = promoted.obligations.find((entry) => entry.operationId === movement.id)!;
  const settlement = promoted.settlements.find((entry) => entry.obligationId === obligation.id)!;
  assert.equal(promoted.movements.some((entry) => entry.id === movement.id), false);
  assert.equal(operation.nature, 'commitment');
  assert.equal(operation.amountMinor, movement.amountMinor);
  assert.equal(operation.occurredOn, movement.occurredOn);
  assert.equal(obligation.dueOn, movement.settledOn);
  assert.equal(settlement.amountMinor, movement.amountMinor);
  assert.equal(settlement.settledOn, movement.settledOn);
  assert.equal(settlement.settledTime, movement.settledTime);
  assert.equal(financialPosition(promoted, '2026-12-20').cashMinor, cashBefore);
  assert.equal(promoted.audit.at(-1)?.kind, 'promote-movement');
  assert.strictEqual(apply(promoted, command, 'promote-command'), promoted);
});

test('allocates cents deterministically and handles exact quantities and half-even rounding', () => {
  assert.deepEqual(allocateMinor(10000, 3), [3334, 3333, 3333]);
  for (let count = 1; count <= 50; count += 1) assert.equal(allocateMinor(10007, count).reduce((sum, value) => sum + value, 0), 10007);
  assert.equal(parseQuantity('0,200001'), 200001);
  assert.equal(formatQuantity(200001), '0,200001');
  assert.equal(parseQuantity('0.0000001'), null);
  assert.equal(parseQuantity('-1'), null);
  assert.equal(roundRatio(5n, 2n), 2);
  assert.equal(roundRatio(7n, 2n), 4);
  assert.equal(roundRatio(-5n, 2n), -2);
  assert.throws(() => allocateMinor(2, 3));
});

test('installments preserve the total and contractual due dates across month ends', () => {
  const book = apply(initial(), { kind: 'create-operation', operation: operation('purchase', { installmentCount: 3, dueOn: '2026-10-31' }) });
  assert.deepEqual(book.obligations.map((entry) => entry.amountMinor), [3334, 3333, 3333]);
  assert.deepEqual(book.obligations.map((entry) => entry.dueOn), ['2026-10-31', '2026-11-30', '2026-12-31']);
  validateBook(book);
});

test('operation commands accept 1200 installments and reject 1201 without partial state', () => {
  const operationAtLimit = operation('maximum-installments', {
    amountMinor: 1200, dueOn: '2026-12-31', installmentCount: 1200,
  });
  const command: FinanceCommand = { kind: 'create-operation', operation: operationAtLimit };
  const commandContext = context('maximum-installments-request');
  const book = applyFinanceCommand(initial(), command, commandContext);
  const obligations = book.obligations.filter((entry) => entry.operationId === operationAtLimit.id);

  assert.equal(obligations.length, 1200);
  assert.equal(obligations[0]!.dueOn, '2026-12-31');
  assert.equal(obligations.at(-1)!.dueOn, '2126-11-30');
  assert.ok(obligations.every((entry) => entry.amountMinor === 1));
  assert.equal(obligations.reduce((total, entry) => total + entry.amountMinor, 0), operationAtLimit.amountMinor);
  validateBook(book);
  assert.strictEqual(applyFinanceCommand(book, command, commandContext), book, 'retry must not duplicate 1200 obligations');

  const beforeRejectedCommand = JSON.stringify(book);
  assert.throws(() => applyFinanceCommand(book, {
    kind: 'create-operation', operation: { ...operationAtLimit, id: 'over-limit-installments', amountMinor: 1201, installmentCount: 1201 },
  }, context('over-limit-installments-request')));
  assert.equal(JSON.stringify(book), beforeRejectedCommand, 'rejection must not alter the accepted book');
});

test('partial early and late payments affect cash only on their actual dates and preserve the original due date', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation() });
  const id = book.obligations[0].id;
  book = apply(book, { kind: 'settle', settlement: { id: 'early', obligationId: id, amountMinor: 4000,
    settledOn: '2026-10-28', accountId: 'bank', method: 'cash', creditRefundId: null } });
  assert.equal(remainingMinor(book, book.obligations[0]), 6000);
  assert.equal(accountBalance(book, 'bank', '2026-10-27'), 500000);
  assert.equal(accountBalance(book, 'bank', '2026-10-28'), 496000);
  book = apply(book, { kind: 'reschedule', obligationId: id, plannedOn: '2026-12-02' });
  book = apply(book, { kind: 'settle', settlement: { id: 'late', obligationId: id, amountMinor: 6000,
    settledOn: '2026-12-02', accountId: 'bank', method: 'cash', creditRefundId: null } });
  assert.equal(book.obligations[0].dueOn, '2026-11-10');
  assert.equal(summarizeMonth(bookMovements(book, '2026-12-31'), '2026-11', 496000).outflowMinor, 0);
  assert.equal(accountBalance(book, 'bank', '2026-12-02'), 490000);
  assert.equal(book.operations[0].occurredOn, '2026-10-20');
  assert.throws(() => apply(book, { kind: 'settle', settlement: { id: 'excess', obligationId: id,
    amountMinor: 1, settledOn: '2026-12-02', accountId: 'bank', method: 'cash', creditRefundId: null } }));
});

test('a rescheduled partially paid obligation keeps its due date while refund and late payment use effective cash dates', () => {
  const operationId = 'rescheduled-partial-refund-operation';
  let book = apply(initial(), { kind: 'create-operation', operation: operation(operationId, {
    occurredOn: '2026-10-10', dueOn: '2026-11-10', initialPaidMinor: 0,
  }) }, 'rescheduled-partial-refund-create');
  const obligationId = book.obligations.find((entry) => entry.operationId === operationId)!.id;

  book = apply(book, { kind: 'settle', settlement: { id: 'rescheduled-partial-payment', obligationId,
    amountMinor: 4000, settledOn: '2026-10-28', accountId: 'bank', method: 'cash', creditRefundId: null } },
  'rescheduled-partial-refund-partial-payment');
  assert.equal(accountBalance(book, 'bank', '2026-10-27'), 500000);
  assert.equal(accountBalance(book, 'bank', '2026-10-28'), 496000);

  book = apply(book, { kind: 'reschedule', obligationId, plannedOn: '2026-12-02' }, 'rescheduled-partial-refund-reschedule');
  const rescheduled = book.obligations.find((entry) => entry.id === obligationId)!;
  assert.equal(rescheduled.dueOn, '2026-11-10');
  assert.equal(rescheduled.plannedOn, '2026-12-02');
  assert.equal(remainingMinor(book, rescheduled), 6000);

  const refund = { id: 'rescheduled-partial-refund', operationId, amountMinor: 1500, status: 'pending' as const,
    plannedOn: '2026-11-15' as const, receivedOn: null, destination: 'account' as const,
    accountId: 'bank', cardId: null, reason: 'Devolução parcial sintética' };
  book = apply(book, { kind: 'request-refund', refund }, 'rescheduled-partial-refund-request');
  assert.equal(accountBalance(book, 'bank', '2026-11-19'), 496000,
    'a pending refund is not settled cash even after its planned date');

  book = apply(book, { kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-20' },
    'rescheduled-partial-refund-receive');
  assert.equal(accountBalance(book, 'bank', '2026-11-19'), 496000);
  assert.equal(accountBalance(book, 'bank', '2026-11-20'), 497500);

  book = apply(book, { kind: 'settle', settlement: { id: 'rescheduled-late-remainder', obligationId,
    amountMinor: 6000, settledOn: '2026-12-02', accountId: 'bank', method: 'cash', creditRefundId: null } },
  'rescheduled-partial-refund-settle-remainder');
  const savedObligation = book.obligations.find((entry) => entry.id === obligationId)!;
  const refundFlow = bookMovements(book, '2026-12-31').find((entry) => entry.id === `refund:${refund.id}`)!;
  assert.equal(savedObligation.dueOn, '2026-11-10');
  assert.equal(savedObligation.plannedOn, '2026-12-02');
  assert.equal(remainingMinor(book, savedObligation), 0);
  assert.equal(refundFlow.settledOn, '2026-11-20');
  assert.equal(accountBalance(book, 'bank', '2026-12-01'), 497500);
  assert.equal(accountBalance(book, 'bank', '2026-12-02'), 491500);
  assert.equal(book.operations.find((entry) => entry.id === operationId)?.occurredOn, '2026-10-10');
  validateBook(book);
});

test('pending refunds do not credit settled cash, and partial requests reserve the eligible amount', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('purchase', { amountMinor: 16900, initialPaidMinor: 16900, settledOn: '2026-10-20' }) });
  const refund = { id: 'refund-1', operationId: 'purchase', amountMinor: 6000, status: 'pending' as const,
    plannedOn: '2026-10-25' as const, receivedOn: null, destination: 'account' as const, accountId: 'bank', cardId: null, reason: 'Devolução parcial' };
  book = apply(book, { kind: 'request-refund', refund });
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 483100);
  book = apply(book, { kind: 'request-refund', refund: { ...refund, id: 'refund-2', amountMinor: 10900 } });
  assert.throws(() => apply(book, { kind: 'request-refund', refund: { ...refund, id: 'excess', amountMinor: 1 } }));
  book = apply(book, { kind: 'receive-refund', refundId: 'refund-1', receivedOn: '2026-10-25' });
  book = apply(book, { kind: 'receive-refund', refundId: 'refund-2', receivedOn: '2026-10-26' });
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 489100);
  assert.equal(accountBalance(book, 'bank', '2026-10-26'), 500000);
  assert.equal(book.operations.length, 1);
  assert.equal(book.settlements.length, 1);
  assert.equal(bookMovements(book, '2026-10-31').filter((entry) => entry.flowKind === 'refund').length, 2);
});

test('correcting a paid amount cannot leave received and pending refunds above the new eligible total', () => {
  const operationId = 'refund-eligibility-correction';
  let book = apply(initial(), { kind: 'create-operation', operation: operation(operationId, {
    amountMinor: 10000, initialPaidMinor: 10000, settledOn: '2026-10-28',
  }) }, 'refund-eligibility-create');
  const obligationId = book.obligations.find((entry) => entry.operationId === operationId)!.id;
  const originalPayment = book.settlements.find((entry) => entry.obligationId === obligationId)!;
  const refund = (id: string, amountMinor: number) => ({ id, operationId, amountMinor, status: 'pending' as const,
    plannedOn: '2026-10-31' as const, receivedOn: null, destination: 'account' as const,
    accountId: 'bank', cardId: null, reason: 'Devolução parcial' });

  book = apply(book, { kind: 'request-refund', refund: refund('received-refund', 4000) }, 'refund-eligibility-request-received');
  book = apply(book, { kind: 'receive-refund', refundId: 'received-refund', receivedOn: '2026-10-31' }, 'refund-eligibility-receive');
  book = apply(book, { kind: 'request-refund', refund: refund('pending-refund', 5000) }, 'refund-eligibility-request-pending');

  const beforeInvalidCorrection = structuredClone(book);
  const reducedPayment = { ...originalPayment, amountMinor: 8000 };
  assert.throws(() => applyFinanceCommand(book, { kind: 'correct-settlement', settlement: reducedPayment }, {
    ...context('refund-eligibility-reject-correction'), reason: 'Valor pago corrigido após conferência',
  }), /Reembolso excede o valor elegível/);
  assert.deepEqual(book, beforeInvalidCorrection);

  book = apply(book, { kind: 'cancel-refund', refundId: 'pending-refund' }, 'refund-eligibility-cancel-pending');
  book = applyFinanceCommand(book, { kind: 'correct-settlement', settlement: reducedPayment }, {
    ...context('refund-eligibility-accept-correction'), reason: 'Valor pago corrigido após conferência',
  });
  assert.equal(book.settlements[0]?.amountMinor, 8000);
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.dueOn, '2026-11-10');
  assert.equal(book.operations.find((entry) => entry.id === operationId)?.occurredOn, '2026-10-20');

  book = apply(book, { kind: 'request-refund', refund: refund('replacement-refund', 4000) }, 'refund-eligibility-request-replacement');
  const beforeExcess = structuredClone(book);
  assert.throws(() => apply(book, { kind: 'request-refund', refund: refund('one-cent-over', 1) }, 'refund-eligibility-over-limit'),
    /Reembolso excede o valor elegível/);
  assert.deepEqual(book, beforeExcess);
  book = apply(book, { kind: 'receive-refund', refundId: 'replacement-refund', receivedOn: '2026-11-10' }, 'refund-eligibility-receive-replacement');

  assert.deepEqual(book.refunds.map((entry) => [entry.id, entry.status]), [
    ['received-refund', 'received'], ['pending-refund', 'cancelled'], ['replacement-refund', 'received'],
  ]);
  assert.equal(accountBalance(book, 'bank', '2026-10-27'), 500000);
  assert.equal(accountBalance(book, 'bank', '2026-10-28'), 492000);
  assert.equal(accountBalance(book, 'bank', '2026-10-30'), 492000);
  assert.equal(accountBalance(book, 'bank', '2026-10-31'), 496000);
  assert.equal(accountBalance(book, 'bank', '2026-11-09'), 496000);
  assert.equal(accountBalance(book, 'bank', '2026-11-10'), 500000);
  const correctionAudit = book.audit.find((entry) => entry.kind === 'correct-settlement')!;
  assert.equal(correctionAudit.reason, 'Valor pago corrigido após conferência');
  assert.equal(book.refunds.filter((entry) => entry.operationId === operationId && entry.status !== 'cancelled')
    .reduce((sum, entry) => sum + entry.amountMinor, 0), 8000);
  validateBook(book);
});

test('canceling an unreceived sale removes its receivable without inventing an outflow', () => {
  const seeded = emptyBook('2026-11');
  seeded.accounts = [{ id: 'ct225-cash', name: 'Conta CT-225', currency: 'BRL', kind: 'cash', moneyType: 'digital',
    openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
  const saleId = 'ct225-unreceived-sale';
  const obligationId = `${saleId}:installment:1`;
  let book = apply(seeded, { kind: 'create-operation', operation: operation(saleId, {
    direction: 'income', amountMinor: 20000, nature: 'commitment', occurredOn: '2026-11-10',
    expectedOn: '2026-11-25', dueOn: '2026-11-25', accountId: 'ct225-cash',
  }) }, 'ct225-create-sale');
  const receivable = bookMovements(book, '2026-11-30').find((entry) => entry.operationId === saleId
    && entry.obligationId === obligationId)!;
  assert.equal(receivable.direction, 'income');
  assert.equal(receivable.nature, 'commitment');
  assert.equal(receivable.plannedSettlementOn, '2026-11-25');
  assert.equal(accountBalance(book, 'ct225-cash', '2026-11-30'), 30000);

  const beforeCancellation = structuredClone(book);
  assert.throws(() => apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: false },
    'ct225-cancel-unconfirmed'), /Confirme que a obrigação foi efetivamente dispensada/);
  assert.deepEqual(book, beforeCancellation);

  book = apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, 'ct225-cancel-sale');
  assert.equal(book.operations.find((entry) => entry.id === saleId)?.direction, 'income');
  assert.equal(book.operations.find((entry) => entry.id === saleId)?.occurredOn, '2026-11-10');
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
  assert.equal(bookMovements(book, '2026-11-30').some((entry) => entry.operationId === saleId), false);
  assert.equal(accountBalance(book, 'ct225-cash', '2026-11-30'), 30000);
  assert.equal(book.settlements.length, 0);
  assert.equal(book.refunds.length, 0);
});

test('canceling a partially received sale preserves the cash already received and cancels only the remainder', () => {
  const seeded = emptyBook('2026-11');
  seeded.accounts = [{ id: 'ct227-cash', name: 'Conta CT-227', currency: 'BRL', kind: 'cash', moneyType: 'digital',
    openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
  const saleId = 'ct227-partially-received-sale';
  const obligationId = `${saleId}:installment:1`;
  let book = apply(seeded, { kind: 'create-operation', operation: operation(saleId, {
    direction: 'income', amountMinor: 20000, nature: 'commitment', occurredOn: '2026-11-10',
    expectedOn: '2026-11-25', accountId: 'ct227-cash', dueOn: '2026-11-25', installmentCount: 1,
    initialPaidMinor: 8000, settledOn: '2026-11-20',
  }) }, 'ct227-create-sale');
  const initialSettlement = book.settlements.find((entry) => entry.obligationId === obligationId)!;
  const initialSettlementId = initialSettlement.id;
  assert.equal(initialSettlement.amountMinor, 8000);
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.status, 'open');
  assert.equal(accountBalance(book, 'ct227-cash', '2026-11-19'), 30000);
  assert.equal(accountBalance(book, 'ct227-cash', '2026-11-25'), 38000);
  assert.equal(bookMovements(book, '2026-11-30').filter((entry) => entry.obligationId === obligationId)
    .some((entry) => entry.nature === 'commitment'), true);

  const beforeCancellation = structuredClone(book);
  assert.throws(() => apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: false },
    'ct227-cancel-unconfirmed'), /Confirme que a obrigação foi efetivamente dispensada/);
  assert.deepEqual(book, beforeCancellation);

  const cancellationRequestId = 'ct227-cancel-remainder';
  book = apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequestId);
  const paymentFlow = bookMovements(book, '2026-11-30').filter((entry) => entry.obligationId === obligationId);
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
  const savedSettlements = book.settlements.filter((entry) => entry.obligationId === obligationId);
  assert.equal(savedSettlements.length, 1);
  assert.equal(savedSettlements[0]?.id, initialSettlementId);
  assert.equal(savedSettlements[0]?.amountMinor, 8000);
  assert.equal(savedSettlements[0]?.settledOn, '2026-11-20');
  assert.equal(paymentFlow.length, 1);
  assert.equal(paymentFlow[0]?.nature, 'realized');
  assert.equal(paymentFlow[0]?.amountMinor, 8000);
  assert.equal(paymentFlow[0]?.displayOn, '2026-11-20');
  assert.equal(accountBalance(book, 'ct227-cash', '2026-11-25'), 38000);
  assert.equal(book.refunds.length, 0);
  const committed = structuredClone(book);
  book = apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, cancellationRequestId);
  assert.deepEqual(book, committed);
});

test('a partial sale can be explicitly refunded after its remaining receivable is cancelled', () => {
  const seeded = emptyBook('2026-11');
  seeded.accounts = [{ id: 'ct229-cash', name: 'Conta CT-229', currency: 'BRL', kind: 'cash', moneyType: 'digital',
    openingOn: '2026-11-01', openingMinor: 30000, eligible: true }];
  const saleId = 'ct229-partial-sale';
  const obligationId = `${saleId}:installment:1`;
  let book = apply(seeded, { kind: 'create-operation', operation: operation(saleId, {
    direction: 'income', amountMinor: 20000, nature: 'commitment', occurredOn: '2026-11-10',
    expectedOn: '2026-11-25', accountId: 'ct229-cash', dueOn: '2026-11-25', installmentCount: 1,
    initialPaidMinor: 8000, settledOn: '2026-11-20',
  }) }, 'ct229-create-sale');

  book = apply(book, { kind: 'waive', obligationIds: [obligationId], legalReleaseConfirmed: true }, 'ct229-cancel-remainder');
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
  assert.equal(book.settlements.filter((entry) => entry.obligationId === obligationId).reduce((sum, entry) => sum + entry.amountMinor, 0), 8000);
  assert.equal(accountBalance(book, 'ct229-cash', '2026-11-25'), 38000);

  const refund = { id: 'ct229-customer-return', operationId: saleId, amountMinor: 8000,
    status: 'pending' as const, plannedOn: '2026-11-26' as const, receivedOn: null,
    destination: 'account' as const, accountId: 'ct229-cash', cardId: null, reason: 'Devolução após cancelamento parcial' };
  const beforeOverRefund = structuredClone(book);
  assert.throws(() => apply(book, { kind: 'request-refund', refund: { ...refund, id: 'ct229-over-refund', amountMinor: 8001 } },
    'ct229-over-request'), /Reembolso excede o valor elegível/);
  assert.deepEqual(book, beforeOverRefund);

  book = apply(book, { kind: 'request-refund', refund }, 'ct229-request-return');
  const pendingFlow = bookMovements(book, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
  assert.equal(pendingFlow.direction, 'expense');
  assert.equal(pendingFlow.nature, 'commitment');
  assert.equal(accountBalance(book, 'ct229-cash', '2026-11-27'), 38000);

  book = apply(book, { kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-28' }, 'ct229-receive-return');
  const receivedFlow = bookMovements(book, '2026-11-30').find((entry) => entry.id === `refund:${refund.id}`)!;
  assert.equal(receivedFlow.direction, 'expense');
  assert.equal(receivedFlow.nature, 'realized');
  assert.equal(receivedFlow.settledOn, '2026-11-28');
  assert.equal(accountBalance(book, 'ct229-cash', '2026-11-27'), 38000);
  assert.equal(accountBalance(book, 'ct229-cash', '2026-11-28'), 30000);
  assert.equal(book.operations.find((entry) => entry.id === saleId)?.direction, 'income');
  assert.equal(book.obligations.find((entry) => entry.id === obligationId)?.status, 'waived');
  assert.equal(book.settlements.length, 1);
  assert.equal(book.refunds.find((entry) => entry.id === refund.id)?.status, 'received');
});

test('a received sale return debits only its selected destination account on the effective date', () => {
  const seeded = emptyBook('2026-11');
  seeded.accounts = [
    { id: 'ct223-sale-account', name: 'Conta da venda CT-223', currency: 'BRL', kind: 'cash',
      moneyType: 'digital', openingOn: '2026-11-01', openingMinor: 10000, eligible: true },
    { id: 'ct223-return-account', name: 'Conta da devolução CT-223', currency: 'BRL', kind: 'cash',
      moneyType: 'physical', openingOn: '2026-11-01', openingMinor: 40000, eligible: true },
  ];
  const sale = operation('ct223-customer-sale', {
    direction: 'income', amountMinor: 20000, occurredOn: '2026-11-10', accountId: 'ct223-sale-account',
    dueOn: '2026-11-10', initialPaidMinor: 20000, settledOn: '2026-11-10',
  });
  let book = apply(seeded, { kind: 'create-operation', operation: sale }, 'ct223-create-sale');
  assert.equal(accountBalance(book, 'ct223-sale-account', '2026-11-10'), 30000);
  assert.equal(accountBalance(book, 'ct223-return-account', '2026-11-10'), 40000);

  const returnRequest = { id: 'ct223-customer-return', operationId: sale.id, amountMinor: 5000,
    status: 'pending' as const, plannedOn: '2026-11-15' as const, receivedOn: null,
    destination: 'account' as const, accountId: 'ct223-return-account', cardId: null, reason: 'Devolução sintética CT-223' };
  book = apply(book, { kind: 'request-refund', refund: returnRequest }, 'ct223-request-return');
  const pendingFlow = bookMovements(book, '2026-11-30').find((entry) => entry.id === `refund:${returnRequest.id}`)!;
  assert.equal(pendingFlow.direction, 'expense');
  assert.equal(pendingFlow.nature, 'commitment');
  assert.equal(pendingFlow.accountId, 'ct223-return-account');
  assert.equal(accountBalance(book, 'ct223-sale-account', '2026-11-19'), 30000);
  assert.equal(accountBalance(book, 'ct223-return-account', '2026-11-19'), 40000);
  assert.equal(financialPosition(book, '2026-11-19').cashMinor, 70000);

  book = apply(book, { kind: 'receive-refund', refundId: returnRequest.id, receivedOn: '2026-11-20' }, 'ct223-receive-return');
  const receivedFlow = bookMovements(book, '2026-11-30').find((entry) => entry.id === `refund:${returnRequest.id}`)!;
  assert.equal(receivedFlow.direction, 'expense');
  assert.equal(receivedFlow.nature, 'realized');
  assert.equal(receivedFlow.settledOn, '2026-11-20');
  assert.equal(receivedFlow.accountId, 'ct223-return-account');
  assert.equal(accountBalance(book, 'ct223-sale-account', '2026-11-20'), 30000);
  assert.equal(accountBalance(book, 'ct223-return-account', '2026-11-19'), 40000);
  assert.equal(accountBalance(book, 'ct223-return-account', '2026-11-20'), 35000);
  assert.equal(financialPosition(book, '2026-11-20').cashMinor, 65000);
  assert.equal(book.operations.find((entry) => entry.id === sale.id)?.direction, 'income');
  assert.equal(book.settlements.length, 1);
  assert.equal(book.refunds.find((entry) => entry.id === returnRequest.id)?.status, 'received');
});

test('card credits reduce an invoice without inventing bank income or duplicating purchase plus invoice payment', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('card-purchase', { cardId: 'card', amountMinor: 12000 }) });
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 500000);
  book = apply(book, { kind: 'request-refund', refund: { id: 'credit', operationId: 'card-purchase', amountMinor: 2000,
    status: 'received', plannedOn: '2026-10-25', receivedOn: '2026-10-25', destination: 'card', accountId: null, cardId: 'card', reason: '' } });
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 500000);
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, 10000);
  assert.equal(summarizeMonth(bookMovements(book, '2026-11-30'), '2026-11', 500000).outflowMinor, 10000);
  book = apply(book, { kind: 'pay-invoice', cardId: 'card', month: '2026-11', amountMinor: 10000, accountId: 'bank', settledOn: '2026-10-28' });
  assert.equal(accountBalance(book, 'bank', '2026-10-28'), 490000);
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, 0);
  assert.equal(summarizeMonth(bookMovements(book, '2026-11-30'), '2026-11', 490000).outflowMinor, 0);
  assert.equal(book.operations[0].amountMinor, 12000);
});

test('maximum safe card refund splits remain exact and reject one cent above the eligible limit atomically', () => {
  const totalMinor = Number.MAX_SAFE_INTEGER;
  const firstMinor = Math.floor(totalMinor / 2);
  const secondMinor = totalMinor - firstMinor;
  let book = apply(initial(), { kind: 'create-operation', operation: operation('max-card-purchase', {
    amountMinor: totalMinor, cardId: 'card', paymentMethod: 'credit-card',
  }) }, 'max-card-purchase');
  const cashBefore = accountBalance(book, 'bank', '2026-10-25');
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, totalMinor);

  const firstRefund = { id: 'max-card-refund-a', operationId: 'max-card-purchase', amountMinor: firstMinor, status: 'pending' as const,
    plannedOn: '2026-10-25' as const, receivedOn: null, destination: 'card' as const, accountId: null, cardId: 'card', reason: 'Parcial exato A' };
  const secondRefund = { ...firstRefund, id: 'max-card-refund-b', amountMinor: secondMinor, reason: 'Parcial exato B' };
  book = apply(book, { kind: 'request-refund', refund: firstRefund }, 'max-card-refund-a');
  book = apply(book, { kind: 'request-refund', refund: secondRefund }, 'max-card-refund-b');
  assert.equal(firstMinor + secondMinor, totalMinor);
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, totalMinor);
  const pendingSnapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'request-refund', refund: { ...firstRefund, id: 'max-card-refund-excess', amountMinor: 1 } },
    'max-card-refund-excess'));
  assert.equal(JSON.stringify(book), pendingSnapshot);

  book = apply(book, { kind: 'receive-refund', refundId: firstRefund.id, receivedOn: '2026-10-25' }, 'receive-max-card-refund-a');
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, secondMinor);
  book = apply(book, { kind: 'receive-refund', refundId: secondRefund.id, receivedOn: '2026-10-25' }, 'receive-max-card-refund-b');
  assert.equal(invoiceSummary(book, 'card', '2026-11').payableMinor, 0);
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), cashBefore);
  const receivedSnapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'request-refund', refund: { ...firstRefund, id: 'max-card-refund-after-limit', amountMinor: 1 } },
    'max-card-refund-after-limit'));
  assert.equal(JSON.stringify(book), receivedSnapshot);
});

test('a retroactive invoice payment cannot spend a card credit received on a later date', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('card-purchase', { cardId: 'card', amountMinor: 12000 }) });
  book = apply(book, { kind: 'request-refund', refund: { id: 'credit', operationId: 'card-purchase', amountMinor: 2000,
    status: 'received', plannedOn: '2026-10-25', receivedOn: '2026-10-25', destination: 'card', accountId: null, cardId: 'card', reason: '' } });
  assert.equal(invoiceSummary(book, 'card', '2026-11', '2026-10-24').payableMinor, 12000);
  const snapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'settle', settlement: { id: 'too-early', obligationId: book.obligations[0].id,
    amountMinor: 2000, settledOn: '2026-10-24', accountId: null, method: 'card-credit', creditRefundId: 'credit' } }));
  assert.equal(JSON.stringify(book), snapshot);
  book = apply(book, { kind: 'pay-invoice', cardId: 'card', month: '2026-11', amountMinor: 10000, accountId: 'bank', settledOn: '2026-10-24' });
  assert.equal(book.settlements.length, 1);
  assert.equal(book.settlements[0].method, 'cash');
  assert.equal(remainingMinor(book, book.obligations[0]), 2000);
  book = apply(book, { kind: 'pay-invoice', cardId: 'card', month: '2026-11', amountMinor: 0, accountId: 'bank', settledOn: '2026-10-25' });
  assert.equal(remainingMinor(book, book.obligations[0]), 0);
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 490000);
  const invalidImport = structuredClone(book);
  invalidImport.settlements[1].settledOn = '2026-10-24';
  assert.throws(() => validateBook(invalidImport));
});

test('confirmed cancellation of eight unpaid installments preserves four historic payments', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('contract', { installmentCount: 12, amountMinor: 120000, dueOn: '2026-01-02', occurredOn: '2026-01-01' }) });
  for (const obligation of book.obligations.slice(0, 4)) book = apply(book, { kind: 'settle', settlement: {
    id: `payment-${obligation.position}`, obligationId: obligation.id, amountMinor: 10000,
    settledOn: obligation.dueOn, accountId: 'bank', method: 'cash', creditRefundId: null,
  } });
  const pending = book.obligations.slice(4).map((entry) => entry.id);
  const snapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'waive', obligationIds: pending, legalReleaseConfirmed: false }));
  assert.equal(JSON.stringify(book), snapshot);
  book = apply(book, { kind: 'waive', obligationIds: pending, legalReleaseConfirmed: true });
  assert.equal(book.settlements.length, 4);
  assert.equal(book.obligations.filter((entry) => entry.status === 'waived').length, 8);
  assert.equal(book.refunds.length, 0);
  assert.equal(accountBalance(book, 'bank', '2026-12-20'), 460000);
});

test('failed compound cancellation changes neither earlier obligations nor audit', () => {
  const book = apply(initial(), { kind: 'create-operation', operation: operation() });
  const snapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'waive', obligationIds: [book.obligations[0].id, 'missing'], legalReleaseConfirmed: true }));
  assert.equal(JSON.stringify(book), snapshot);
});

test('internal transfers conserve consolidated cash and do not inflate income and expense totals', () => {
  const book = apply(initial(), { kind: 'transfer', transfer: { id: 'transfer', fromAccountId: 'bank', toAccountId: 'wallet', amountMinor: 30000, occurredOn: '2026-10-21' } });
  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 470000);
  assert.equal(accountBalance(book, 'wallet', '2026-10-21'), 30000);
  const summary = summarizeMonth(bookMovements(book, '2026-10-31'), '2026-10', 500000);
  assert.equal(summary.inflowMinor, 0); assert.equal(summary.outflowMinor, 0); assert.equal(summary.closingBalanceMinor, 500000);
});

test('a manual transfer between cash and an investment account preserves net worth', () => {
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'cash-source', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 100000, eligible: true },
    { id: 'investment-destination', name: 'Corretora sintética', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 50000, eligible: false },
  ];
  const store = new FinanceStore(book);
  const before = store.snapshot();
  const beforePosition = financialPosition(before, '2026-10-25');
  store.execute({ kind: 'transfer', transfer: { id: 'cash-investment-transfer', fromAccountId: 'cash-source',
    toAccountId: 'investment-destination', amountMinor: 25000, occurredOn: '2026-10-25' } }, context('cash-investment-transfer'));
  const after = store.snapshot();

  assert.equal(accountBalance(after, 'cash-source', '2026-10-25'), 75000);
  assert.equal(accountBalance(after, 'investment-destination', '2026-10-25'), 75000);
  assert.equal(financialPosition(after, '2026-10-25').cashMinor, 75000);
  assert.equal(financialPosition(after, '2026-10-25').investmentMinor, 75000);
  assert.equal(financialPosition(after, '2026-10-25').netMinor, beforePosition.netMinor);
  assert.equal(after.transfers.length, 1);
  assert.equal(after.movements.length, 0);
});

test('a manual transfer from cash with a linked reserve to investments is allowed and keeps the reserve protected', () => {
  const book = initial();
  book.accounts.push({ id: 'linked-investment', name: 'Corretora sintética', currency: 'BRL', kind: 'investment',
    moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: false });
  const store = new FinanceStore(book);
  store.execute({ kind: 'save-reserve', reserve: {
    id: 'linked-investment-reserve', name: 'Reserva vinculada', accountId: 'bank', amountMinor: 300000,
  } }, context('linked-investment-reserve'));
  const before = financialPosition(store.snapshot(), '2026-10-25');
  store.execute({ kind: 'transfer', transfer: { id: 'linked-cash-investment-transfer', fromAccountId: 'bank',
    toAccountId: 'linked-investment', amountMinor: 350000, occurredOn: '2026-10-21' } }, context('linked-cash-investment-transfer'));
  const after = store.snapshot();
  const position = financialPosition(after, '2026-10-25');

  assert.equal(accountBalance(after, 'bank', '2026-10-25'), 150000);
  assert.equal(accountBalance(after, 'linked-investment', '2026-10-25'), 350000);
  assert.equal(position.cashMinor, 150000);
  assert.equal(position.investmentMinor, 350000);
  assert.equal(position.netMinor, before.netMinor);
  assert.equal(protectedMinor(after), 300000);
  assert.equal(dailyCashForecast(after, '2026-10-25', '2026-10-25', true)[0]!.freeMinor, -150000);
  assert.deepEqual(after.reserves.map(({ id, accountId, amountMinor }) => ({ id, accountId, amountMinor })), [
    { id: 'linked-investment-reserve', accountId: 'bank', amountMinor: 300000 },
  ]);
  assert.equal(after.transfers.length, 1);
  assert.equal(after.movements.length, 0);
});

test('a manual transfer from an investment account back to cash preserves net worth', () => {
  const book = emptyBook('2026-10');
  book.accounts = [
    { id: 'cash-source', name: 'Banco sintético', currency: 'BRL', kind: 'cash', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 100000, eligible: true },
    { id: 'investment-destination', name: 'Corretora sintética', currency: 'BRL', kind: 'investment', moneyType: 'digital',
      openingOn: '2026-10-01', openingMinor: 50000, eligible: false },
  ];
  const store = new FinanceStore(book);
  const beforePosition = financialPosition(store.snapshot(), '2026-10-25');
  store.execute({ kind: 'transfer', transfer: { id: 'cash-investment-transfer', fromAccountId: 'cash-source',
    toAccountId: 'investment-destination', amountMinor: 25000, occurredOn: '2026-10-25' } }, context('reverse-flow-prerequisite'));
  store.execute({ kind: 'transfer', transfer: { id: 'investment-cash-transfer', fromAccountId: 'investment-destination',
    toAccountId: 'cash-source', amountMinor: 10000, occurredOn: '2026-10-25' } }, context('investment-cash-transfer'));
  const after = store.snapshot();
  const position = financialPosition(after, '2026-10-25');

  assert.equal(accountBalance(after, 'cash-source', '2026-10-25'), 85000);
  assert.equal(accountBalance(after, 'investment-destination', '2026-10-25'), 65000);
  assert.equal(position.cashMinor, 85000);
  assert.equal(position.investmentMinor, 65000);
  assert.equal(position.netMinor, beforePosition.netMinor);
  assert.equal(after.transfers.length, 2);
  assert.equal(after.movements.length, 0);
});

test('a general reserve stays protected when cash is transferred between accounts', () => {
  let book = apply(initial(), { kind: 'save-reserve', reserve: { id: 'general-emergency', name: 'Reserva geral', amountMinor: 300000 } });
  book = apply(book, { kind: 'transfer', transfer: {
    id: 'reserve-transfer', fromAccountId: 'bank', toAccountId: 'wallet', amountMinor: 200000, occurredOn: '2026-10-21',
  } });

  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 300000);
  assert.equal(accountBalance(book, 'wallet', '2026-10-21'), 200000);
  assert.equal(financialPosition(book, '2026-10-21').cashMinor, 500000);
  assert.equal(protectedMinor(book), 300000);
  const summary = summarizeMonth(bookMovements(book, '2026-10-31'), '2026-10', 500000);
  assert.equal(summary.inflowMinor, 0);
  assert.equal(summary.outflowMinor, 0);
  assert.equal(summary.closingBalanceMinor, 500000);
  assert.equal(dailyCashForecast(book, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
});

test('an account-linked reserve does not block an ordinary recorded transfer out', () => {
  let book = apply(initial(), { kind: 'save-reserve', reserve: {
    id: 'linked-emergency', name: 'Reserva vinculada', accountId: 'bank', amountMinor: 300000,
  } });
  book = apply(book, { kind: 'transfer', transfer: {
    id: 'linked-reserve-transfer', fromAccountId: 'bank', toAccountId: 'wallet', amountMinor: 350000, occurredOn: '2026-10-21',
  } });

  assert.equal(book.transfers.length, 1);
  assert.equal(book.movements.length, 0);
  assert.deepEqual(book.reserves.map(({ id, accountId, amountMinor }) => ({ id, accountId, amountMinor })), [
    { id: 'linked-emergency', accountId: 'bank', amountMinor: 300000 },
  ]);
  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 150000);
  assert.equal(accountBalance(book, 'wallet', '2026-10-21'), 350000);
  assert.equal(financialPosition(book, '2026-10-21').cashMinor, 500000);
  assert.equal(protectedMinor(book), 300000);
  assert.equal(dailyCashForecast(book, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
});

test('a manual transfer may leave its source account negative without changing consolidated cash or reserve', () => {
  let book = apply(initial(), { kind: 'save-reserve', reserve: {
    id: 'negative-linked-reserve', name: 'Reserva vinculada', accountId: 'bank', amountMinor: 300000,
  } }, 'negative-linked-reserve');
  book = apply(book, { kind: 'transfer', transfer: {
    id: 'negative-linked-transfer', fromAccountId: 'bank', toAccountId: 'wallet', amountMinor: 500001,
    occurredOn: '2026-10-21',
  } }, 'negative-linked-transfer');

  assert.equal(accountBalance(book, 'bank', '2026-10-21'), -1);
  assert.equal(accountBalance(book, 'wallet', '2026-10-21'), 500001);
  assert.equal(financialPosition(book, '2026-10-21').cashMinor, 500000);
  assert.equal(protectedMinor(book), 300000);
  assert.equal(dailyCashForecast(book, '2026-10-21', '2026-10-21', true)[0]!.freeMinor, 200000);
  assert.equal(book.transfers.length, 1);
  assert.equal(book.movements.length, 0);
  validateBook(book);
});

test('a manual payment from the destination account follows a transfer without consuming the linked reserve', () => {
  let book = apply(initial(), { kind: 'save-reserve', reserve: {
    id: 'linked-payment-reserve', name: 'Reserva vinculada', accountId: 'bank', amountMinor: 300000,
  } }, 'linked-payment-reserve');
  book = apply(book, { kind: 'transfer', transfer: {
    id: 'linked-payment-transfer', fromAccountId: 'bank', toAccountId: 'wallet', amountMinor: 350000,
    occurredOn: '2026-10-21',
  } }, 'linked-payment-transfer');
  const operationId = 'linked-destination-expense';
  book = apply(book, { kind: 'create-operation', operation: operation(operationId, {
    amountMinor: 10000, accountId: 'wallet', occurredOn: '2026-10-21', dueOn: '2026-10-31',
  }) }, 'linked-destination-expense');
  const obligationId = book.obligations.find((entry) => entry.operationId === operationId)!.id;
  assert.equal(financialPosition(book, '2026-10-21').cashMinor, 500000);

  book = apply(book, { kind: 'settle', settlement: {
    id: 'linked-destination-payment', obligationId, amountMinor: 10000, settledOn: '2026-10-22',
    accountId: 'wallet', method: 'cash', creditRefundId: null, paymentMethod: 'physical-cash',
  } }, 'linked-destination-payment');

  assert.equal(accountBalance(book, 'bank', '2026-10-22'), 150000);
  assert.equal(accountBalance(book, 'wallet', '2026-10-22'), 340000);
  assert.equal(financialPosition(book, '2026-10-22').cashMinor, 490000);
  assert.equal(protectedMinor(book), 300000);
  assert.equal(dailyCashForecast(book, '2026-10-22', '2026-10-22', true)[0]!.freeMinor, 190000);
  assert.equal(book.transfers.length, 1);
  assert.equal(book.settlements.filter((entry) => entry.id === 'linked-destination-payment').length, 1);
  assert.equal(bookMovements(book, '2026-10-31').filter((entry) => entry.id === 'payment:linked-destination-payment').length, 1);
  validateBook(book);
});

test('reserves protect existing money without creating payment or wealth', () => {
  const book = apply(initial(), { kind: 'save-reserve', reserve: { id: 'emergency', name: 'Emergência', accountId: 'bank', amountMinor: 30000 } });
  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 500000);
  assert.equal(protectedMinor(book), 30000);
  assert.equal(bookMovements(book, '2026-10-31').length, 0);
  assert.throws(() => apply(book, { kind: 'save-reserve', reserve: { id: 'excess', name: 'Excesso', accountId: 'bank', amountMinor: 480000 } }));
});

test('undated acquisitions have no cash impact; simulations are isolated and conversion is linked once', () => {
  let book = apply(initial(), { kind: 'save-plan', plan: { id: 'printer', title: 'Peça desejada', currency: 'BRL', estimatedMinor: 20000,
    targetMinor: 18000, projectId: null, notes: 'Aguardar promoção', convertedOperationId: null } });
  const snapshot = JSON.stringify(book);
  assert.equal(bookMovements(book, '2026-12-31').length, 0);
  assert.equal(summarizeMonth(simulateAcquisition(book, 'printer', '2026-12-10', 'bank'), '2026-12', 500000).closingBalanceMinor, 480000);
  assert.equal(JSON.stringify(book), snapshot);
  const command: FinanceCommand = { kind: 'convert-plan', planId: 'printer', operation: operation('converted', { amountMinor: 19000 }) };
  book = apply(book, command, 'conversion');
  assert.equal(book.plans[0].convertedOperationId, 'converted');
  assert.equal(book.operations[0].planId, 'printer');
  assert.equal(book.plans[0].targetMinor, 18000);
  assert.equal(applyFinanceCommand(book, command, context('conversion')), book);
  assert.throws(() => apply(book, command, 'second-conversion'));
});

test('categories and projects are independent, and budget comparison uses the economic fact once', () => {
  let book = apply(initial(), { kind: 'save-budget', budget: { id: 'food-budget', categoryId: 'food', month: '2026-10', amountMinor: 60000, baselineMinor: 60000 } });
  book = apply(book, { kind: 'create-operation', operation: operation('food', { amountMinor: 63600, categoryId: 'food', projectId: 'printer', initialPaidMinor: 63600, settledOn: '2026-11-02' }) });
  const summary = budgetSummary(book, 'food-budget');
  assert.equal(summary.spentMinor, 63600); assert.equal(summary.deviationMinor, 3600); assert.equal(summary.deviationBasisPoints, 600);
  book = apply(book, { kind: 'save-budget', budget: { ...book.budgets[0], amountMinor: 65000, baselineMinor: 1 } });
  assert.equal(book.budgets[0].baselineMinor, 60000);
  assert.equal(accountBalance(book, 'bank', '2026-10-31'), 500000);
  assert.equal(accountBalance(book, 'bank', '2026-11-02'), 436400);
});

test('stock consumption only changes exact quantities; production costs are entered manually and never generate cash', () => {
  let book = apply(initial(), { kind: 'save-stock-item', item: { id: 'filament', name: 'Filamento', unit: 'kg' } });
  book = apply(book, { kind: 'purchase-stock', operation: operation('stock-purchase', { amountMinor: 10500, initialPaidMinor: 10500, settledOn: '2026-10-20' }),
    lot: { id: 'lot', itemId: 'filament', operationId: 'stock-purchase', quantity: 3000000, costMinor: 10500, acquiredOn: '2026-10-20' } });
  book = apply(book, { kind: 'consume-stock', id: 'use', itemId: 'filament', quantity: 200000, occurredOn: '2026-10-21', projectId: 'printer', loss: false });
  assert.equal(stockPosition(book, 'filament').quantity, 2800000);
  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 489500);
  assert.equal(book.productionCosts.length, 0);
  book = apply(book, { kind: 'save-production-cost', cost: { id: 'manual-cost', title: 'Custo informado da peça', projectId: 'printer', saleOperationId: null, amountMinor: 8487, occurredOn: '2026-10-21' } });
  assert.equal(accountBalance(book, 'bank', '2026-10-21'), 489500);
  assert.equal(productionSummary(book, 'printer').informedCostMinor, 8487);
  assert.throws(() => apply(book, { kind: 'consume-stock', id: 'excess', itemId: 'filament', quantity: 3000000, occurredOn: '2026-10-21', projectId: null, loss: true }));
  assert.throws(() => apply(book, { kind: 'consume-stock', id: 'too-early', itemId: 'filament', quantity: 1, occurredOn: '2026-10-19', projectId: null, loss: false }));
});

test('manual costs preserve the sample production result and equal-value sales remain distinct', () => {
  let book = initial();
  for (const [id, amountMinor, cost] of [['ZOKI', 12000, 8487], ['Espatulas', 14000, 9032]] as const) {
    book = apply(book, { kind: 'create-operation', operation: operation(id, { title: id, direction: 'income', amountMinor, projectId: 'printer' }) });
    book = apply(book, { kind: 'save-production-cost', cost: { id: `cost-${id}`, title: `Custo ${id}`, projectId: 'printer', saleOperationId: id, amountMinor: cost, occurredOn: '2026-10-20' } });
  }
  assert.equal(productionSummary(book, 'printer').grossResultMinor, 8481);
  book = apply(book, { kind: 'create-operation', operation: operation('LETREIRO', { title: 'LETREIRO', direction: 'income', amountMinor: 12000, projectId: 'printer' }) });
  assert.equal(book.operations.length, 3);
});

test('investments distinguish contributions, manual market valuation, sales and realized gain', () => {
  let book = apply(initial(), { kind: 'save-asset', asset: { id: 'asset', name: 'Ativo', marketUnitPriceMinor: 11000, valuedOn: '2026-10-20' } });
  book = apply(book, { kind: 'trade', trade: { id: 'buy', assetId: 'asset', kind: 'buy', quantity: 2000000, amountMinor: 21000, costBasisMinor: 0, accountId: 'bank', occurredOn: '2026-10-20' } });
  assert.equal(assetPosition(book, 'asset').marketMinor, 22000);
  assert.equal(assetPosition(book, 'asset').unrealizedGainMinor, 1000);
  assert.equal(accountBalance(book, 'bank', '2026-10-20'), 479000);
  book = apply(book, { kind: 'trade', trade: { id: 'sell', assetId: 'asset', kind: 'sell', quantity: 1000000, amountMinor: 11500, costBasisMinor: 10500, accountId: 'bank', occurredOn: '2026-10-21' } });
  assert.equal(assetPosition(book, 'asset').realizedGainMinor, 1000);
  assert.equal(assetPosition(book, 'asset').costMinor, 10500);
  assert.throws(() => apply(book, { kind: 'trade', trade: { id: 'excess', assetId: 'asset', kind: 'sell', quantity: 2000000, amountMinor: 100, costBasisMinor: 0, accountId: 'bank', occurredOn: '2026-10-21' } }));
});

test('tool cost per use is undefined for zero uses rather than infinity', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('tool') });
  book = apply(book, { kind: 'save-tool', tool: { id: 'tool', name: 'Ferramenta', operationId: 'tool', attributedMinor: 0, residualMinor: 0, uses: 0 } });
  assert.equal(toolCostPerUse(book, 'tool'), null);
  book = apply(book, { kind: 'tool-use', toolId: 'tool', count: 10 });
  assert.equal(toolCostPerUse(book, 'tool'), 1000);
});

test('calendar recurrence ends inclusively, skips one optional occurrence and materializes idempotently', () => {
  let book = apply(initial(), { kind: 'save-recurrence', rule: rule() });
  assert.deepEqual(expandRecurrence(book.recurrenceRules[0], [], '2026-11-01', '2027-02-28').map((entry) => entry.date), ['2026-11-02', '2026-12-02', '2027-01-02']);
  book = apply(book, { kind: 'recurrence-exception', exception: { id: 'december', ruleId: 'monthly', position: 1, action: 'skip', date: null, amountMinor: null } });
  assert.deepEqual(expandRecurrence(book.recurrenceRules[0], book.recurrenceExceptions, '2026-11-01', '2027-02-28').map((entry) => entry.date), ['2026-11-02', '2027-01-02']);
  book = apply(book, { kind: 'materialize-occurrence', ruleId: 'monthly', position: 0, through: '2027-02-28' });
  book = apply(book, { kind: 'materialize-occurrence', ruleId: 'monthly', position: 0, through: '2027-02-28' });
  assert.equal(book.operations.length, 1);
  assert.equal(bookMovements(book, '2027-02-28').length, 2);
});

test('single and future recurrence changes preserve stable keys and paid history', () => {
  let book = apply(initial(), { kind: 'save-recurrence', rule: rule() });
  book = apply(book, { kind: 'materialize-occurrence', ruleId: 'monthly', position: 1, through: '2027-01-31' });
  book = apply(book, { kind: 'recurrence-exception', exception: { id: 'change', ruleId: 'monthly', position: 1, action: 'override', date: '2026-12-04', amountMinor: 2000 } });
  assert.equal(book.operations[0].amountMinor, 2000);
  assert.equal(book.operations[0].recurrenceKey, 'monthly:1');
  assert.equal(book.obligations[0].dueOn, '2026-12-02');
  assert.equal(book.obligations[0].plannedOn, '2026-12-04');
  book = apply(book, { kind: 'revise-recurrence', ruleId: 'monthly', fromPosition: 2, amountMinor: 3000, title: 'Valor revisado' });
  assert.deepEqual(expandRecurrence(book.recurrenceRules[0], book.recurrenceExceptions, '2026-11-01', '2027-01-31').map((entry) => entry.amountMinor), [1000, 2000, 3000]);
  book = apply(book, { kind: 'settle', settlement: {
    id: 'paid-occurrence', obligationId: 'occurrence:monthly:1:installment:1', amountMinor: 2000,
    settledOn: '2026-12-04', accountId: 'bank', method: 'cash', creditRefundId: null,
  } }, 'settle-recurrence-occurrence');
  const beforePaidOverride = book;
  assert.throws(() => apply(book, { kind: 'recurrence-exception', exception: {
    id: 'change', ruleId: 'monthly', position: 1, action: 'override', date: '2026-12-06', amountMinor: 1800,
    title: 'Alteração depois de pagar',
  } }, 'override-paid-recurrence'), /pagamento histórico/);
  assert.deepEqual(book, beforePaidOverride);
});

test('contracted recurrence cannot be skipped; cancellation requires real release and preserves payments', () => {
  let book = apply(initial(), { kind: 'save-recurrence', rule: rule({ contractual: true }) });
  assert.throws(() => apply(book, { kind: 'recurrence-exception', exception: { id: 'skip', ruleId: 'monthly', position: 1, action: 'skip', date: null, amountMinor: null } }));
  book = apply(book, { kind: 'materialize-occurrence', ruleId: 'monthly', position: 0, through: '2027-01-31' });
  book = apply(book, { kind: 'settle', settlement: { id: 'paid', obligationId: book.obligations[0].id, amountMinor: 1000, settledOn: '2026-11-02', accountId: 'bank', method: 'cash', creditRefundId: null } });
  book = apply(book, { kind: 'cancel-recurrence', ruleId: 'monthly', from: '2026-12-02', position: 1, scope: 'future', legalReleaseConfirmed: true });
  assert.equal(book.settlements.length, 1);
  assert.equal(bookMovements(book, '2027-02-28').length, 1);
});

test('completion-based maintenance reanchors to the actual execution and conditions never create payments', () => {
  let book = apply(initial(), { kind: 'save-recurrence', rule: rule({ kind: 'after-completion', anchorOn: '2026-07-15', interval: 6, endOn: null }) });
  book = apply(book, { kind: 'complete-recurrence', ruleId: 'monthly', completedOn: '2026-08-02' });
  const occurrences = expandRecurrence(book.recurrenceRules[0], [], '2026-08-01', '2027-08-01');
  assert.deepEqual(occurrences.map((entry) => entry.date), ['2027-02-02']);
  assert.equal(occurrences[0].key, 'monthly:1');
  const condition = rule({ kind: 'condition', conditionNote: 'Estoque baixo' });
  assert.deepEqual(expandRecurrence(condition, [], '2026-11-01', '2027-02-28'), []);
});

test('revising a pending total preserves baseline, and correcting a payment requires an audit reason', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation() });
  book = apply(book, { kind: 'revise-operation', operationId: 'purchase', title: 'Corrigido', amountMinor: 11000,
    occurredOn: '2026-10-20', expectedOn: null, accountId: 'bank', categoryId: null, projectId: null });
  assert.equal(book.operations[0].baselineAmountMinor, 10000);
  const settlement = { id: 'payment', obligationId: book.obligations[0].id, amountMinor: 1000, settledOn: '2026-10-25' as const, accountId: 'bank', method: 'cash' as const, creditRefundId: null };
  book = apply(book, { kind: 'settle', settlement });
  assert.throws(() => apply(book, { kind: 'correct-settlement', settlement: { ...settlement, amountMinor: 1500 } }));
  book = applyFinanceCommand(book, { kind: 'correct-settlement', settlement: { ...settlement, amountMinor: 1500 } }, { ...context('correction'), reason: 'Erro de digitação' });
  assert.equal(book.settlements[0].amountMinor, 1500);
  assert.ok(book.audit.at(-1)!.changes.some((entry) => entry.table === 'settlements'));
});

test('invalid references, future confirmations and conflicting request reuse fail without mutation', () => {
  const book = initial();
  const snapshot = JSON.stringify(book);
  assert.throws(() => apply(book, { kind: 'create-operation', operation: operation('invalid', { accountId: 'missing' }) }));
  assert.throws(() => apply(book, { kind: 'create-operation', operation: operation('future', { initialPaidMinor: 100, settledOn: '2027-01-01' }) }));
  assert.equal(JSON.stringify(book), snapshot);
  const command: FinanceCommand = { kind: 'set-cushion', amountMinor: 100 };
  const after = apply(book, command, 'same-id');
  assert.equal(applyFinanceCommand(after, command, context('same-id')), after);
  assert.throws(() => applyFinanceCommand(after, { kind: 'set-cushion', amountMinor: 101 }, context('same-id')));
  assert.equal(monthEnd('2028-02'), '2028-02-29');
});

test('simulation keeps every other occurrence in the target month and never changes the source book', () => {
  let book = apply(initial(), { kind: 'save-recurrence', rule: rule() });
  book = apply(book, { kind: 'save-plan', plan: { id: 'plan', title: 'Compra possível', currency: 'BRL', estimatedMinor: 2000,
    targetMinor: null, notes: '', projectId: null, convertedOperationId: null } });
  const before = JSON.stringify(book);
  const preview = acquisitionSimulationPreview(book, 'plan', '2027-01-01', 'bank', '2026-12-20');
  assert.equal(preview.impactMinor, -2000);
  assert.equal(preview.scenarioClosingMinor, preview.baselineClosingMinor - 2000);
  assert.equal(JSON.stringify(book), before);
});

test('a shortfall does not prevent reducing existing reserves or create a fictitious receipt', () => {
  let book = apply(initial(), { kind: 'save-reserve', reserve: { id: 'one', name: 'Primeira', accountId: 'bank', amountMinor: 10000 } });
  book = apply(book, { kind: 'save-reserve', reserve: { id: 'two', name: 'Segunda', accountId: 'bank', amountMinor: 10000 } });
  book = apply(book, { kind: 'create-operation', operation: operation('expense', { amountMinor: 600000, initialPaidMinor: 600000, settledOn: '2026-10-20' }) });
  book = apply(book, { kind: 'save-reserve', reserve: { ...book.reserves[0], amountMinor: 0 } });
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), -100000);
  assert.equal(protectedMinor(book), 10000);
});

test('confirming a forecast changes only its remainder and retains the original amount for comparison', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('forecast', { nature: 'forecast', amountMinor: 60000, occurredOn: null }) });
  book = apply(book, { kind: 'confirm-operation', operationId: 'forecast', amountMinor: 63600, occurredOn: '2026-10-25' });
  assert.equal(book.operations[0].baselineAmountMinor, 60000);
  assert.equal(book.operations[0].nature, 'commitment');
  assert.equal(book.settlements.length, 0);
  assert.equal(bookMovements(book, '2026-11-30').filter((entry) => entry.nature === 'commitment')[0].amountMinor, 63600);
});

test('an asset dividend estimate projects by unit and periodicity, then only an actual receipt changes cash', () => {
  let book = initial();
  book.accounts.push({ id: 'broker', name: 'Conta de investimento', currency: 'BRL', kind: 'investment', moneyType: 'digital',
    openingOn: '2026-10-01', openingMinor: 0, eligible: false });
  book = apply(book, { kind: 'save-asset', asset: { id: 'dividend-asset', name: 'FII sintético', marketUnitPriceMinor: 5000,
    valuedOn: '2026-12-01', estimatedDividendPerUnitMinor: 125, dividendPeriodMonths: 1, nextDividendOn: '2026-12-10' } }, 'dividend-asset');
  book = apply(book, { kind: 'trade', trade: { id: 'dividend-buy', assetId: 'dividend-asset', kind: 'buy', quantity: 2_000_000,
    amountMinor: 10000, costBasisMinor: 0, accountId: 'bank', occurredOn: '2026-12-02' } }, 'dividend-buy');
  const positionBeforeDividend = assetPosition(book, 'dividend-asset');
  const afterBuyCash = financialPosition(book, '2026-12-05').cashMinor;
  const estimates = bookMovements(book, '2027-02-28').filter((entry) => entry.flowKind === 'investment-dividend')
    .sort((a, b) => a.expectedOn!.localeCompare(b.expectedOn!));
  assert.deepEqual(estimates.map((entry) => [entry.expectedOn, entry.amountMinor, entry.nature]), [
    ['2026-12-10', 250, 'forecast'], ['2027-01-10', 250, 'forecast'], ['2027-02-10', 250, 'forecast'],
  ]);
  assert.equal(financialPosition(book, '2026-12-09').cashMinor, afterBuyCash);

  book = apply(book, { kind: 'save-investment-dividend', dividend: { id: 'dividend-received', assetId: 'dividend-asset',
    amountMinor: 275, receivedOn: '2026-12-12', expectedOn: '2026-12-10', accountId: 'bank' } }, 'dividend-received');
  const dividendFlows = bookMovements(book, '2027-02-28').filter((entry) => entry.flowKind === 'investment-dividend')
    .sort((a, b) => a.expectedOn!.localeCompare(b.expectedOn!));
  assert.deepEqual(dividendFlows.map((entry) => [entry.expectedOn, entry.settledOn, entry.amountMinor, entry.nature]), [
    ['2026-12-10', '2026-12-12', 275, 'realized'], ['2027-01-10', null, 250, 'forecast'], ['2027-02-10', null, 250, 'forecast'],
  ]);
  assert.equal(financialPosition(book, '2026-12-11').cashMinor, afterBuyCash);
  assert.equal(financialPosition(book, '2026-12-12').cashMinor, afterBuyCash + 275);
  assert.deepEqual(assetPosition(book, 'dividend-asset'), positionBeforeDividend);
  assert.throws(() => apply(book, { kind: 'save-investment-dividend', dividend: { id: 'duplicate-dividend', assetId: 'dividend-asset',
    amountMinor: 100, receivedOn: '2026-12-13', expectedOn: '2026-12-10', accountId: 'bank' } }, 'duplicate-dividend'), /já existe um recebimento/i);
  assert.throws(() => apply(book, { kind: 'save-investment-dividend', dividend: { id: 'investment-account-dividend', assetId: 'dividend-asset',
    amountMinor: 100, receivedOn: '2026-12-13', expectedOn: null, accountId: 'broker' } }, 'investment-account-dividend'), /conta de caixa/);
  assert.throws(() => apply(book, { kind: 'save-asset', asset: { id: 'invalid-estimate', name: 'Hipótese parcial', marketUnitPriceMinor: 100,
    valuedOn: '2026-12-01', estimatedDividendPerUnitMinor: 50 } }, 'invalid-estimate'), /valor por unidade, periodicidade e próxima data/);
});

test('daily cash keeps a temporary negative balance even when a later confirmed receipt restores it', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('bill', { amountMinor: 600000, dueOn: '2026-10-26', occurredOn: null }) });
  book = apply(book, { kind: 'create-operation', operation: operation('receipt', { amountMinor: 200000, dueOn: '2026-10-28', direction: 'income', occurredOn: null }) });
  const days = dailyCashForecast(book, '2026-10-25', '2026-10-29', true);
  assert.equal(days.find((entry) => entry.date === '2026-10-26')!.projectedCashMinor, -100000);
  assert.equal(days.at(-1)!.projectedCashMinor, 100000);
});

test('an explicit 30-day horizon works without inventing a future salary', () => {
  let book = initial();
  assert.equal(forecastHorizon(book, [], '2026-10-25'), null);
  book = apply(book, { kind: 'set-preferences', timeZone: 'America/Sao_Paulo', horizon: '30-days' });
  assert.equal(forecastHorizon(book, [], '2026-10-25'), '2026-11-24');
  assert.equal(book.movements.length, 0);
  assert.throws(() => apply(book, { kind: 'set-preferences', timeZone: 'invalid-zone', horizon: '30-days' }));
});

test('next-income safe horizon ignores investment and ineligible-account receipts', () => {
  const book = initial();
  book.accounts.push(
    { id: 'excluded-cash', name: 'Conta excluída', currency: 'BRL', kind: 'cash', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: false },
    { id: 'investment', name: 'Investimento ilíquido', currency: 'BRL', kind: 'investment', moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 1000000, eligible: false },
  );
  const receipt = (id: string, date: Movement['plannedSettlementOn'], accountId?: string, flowKind?: Movement['flowKind']): Movement => ({
    id, title: id, currency: 'BRL', direction: 'income', moneyType: 'digital', amountMinor: 10000,
    nature: 'forecast', cardId: null, projectId: null, accountId, flowKind,
    occurredOn: null, expectedOn: date, plannedSettlementOn: date, settledOn: null,
  });
  const excluded = [
    receipt('investment-income', '2026-10-26', undefined, 'investment'),
    receipt('ineligible-account-income', '2026-10-27', 'excluded-cash', 'external'),
  ];

  book.assets = [{ id: 'horizon-dividend-asset', name: 'Ativo de teste', marketUnitPriceMinor: 1000,
    valuedOn: '2026-10-20', estimatedDividendPerUnitMinor: 500, dividendPeriodMonths: 1, nextDividendOn: '2026-10-26' }];
  book.trades = [{ id: 'horizon-dividend-buy', assetId: 'horizon-dividend-asset', kind: 'buy', quantity: 2_000_000,
    amountMinor: 2000, costBasisMinor: 0, accountId: 'investment', occurredOn: '2026-10-20' }];
  const dividendForecasts = bookMovements(book, '2026-12-31').filter((entry) => entry.flowKind === 'investment-dividend');

  assert.equal(forecastHorizon(book, [...excluded, receipt('eligible-income', '2026-11-03', 'bank', 'external')], '2026-10-25'), '2026-11-03');
  assert.equal(forecastHorizon(book, excluded, '2026-10-25'), null);
  assert.equal(forecastHorizon(book, dividendForecasts, '2026-10-25'), null);
  assert.equal(eligibleMovements(book, dividendForecasts).length, 0);
  assert.equal(forecastHorizon(book, [receipt('accountless-income', '2026-11-01')], '2026-10-25'), '2026-11-01');
});

test('known historical months show settled cash and retroactive corrections propagate into them', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('past', { amountMinor: 25000, initialPaidMinor: 25000, settledOn: '2026-10-20' }) });
  assert.equal(historicalMonthSummary(book, '2026-10')!.closingBalanceMinor, 475000);
  assert.equal(historicalMonthSummary(book, '2026-11')!.openingBalanceMinor, 475000);
  book = applyFinanceCommand(book, { kind: 'correct-settlement', settlement: { ...book.settlements[0], amountMinor: 20000 } }, { ...context('history-correction'), reason: 'Valor digitado incorretamente' });
  assert.equal(historicalMonthSummary(book, '2026-10')!.closingBalanceMinor, 480000);
  assert.equal(historicalMonthSummary(book, '2026-11')!.openingBalanceMinor, 480000);
  assert.equal(historicalMonthSummary(book, '2026-09'), null);
});

test('withdrawing a pending refund removes only the expectation, preserving the original paid purchase', () => {
  let book = apply(initial(), { kind: 'create-operation', operation: operation('purchase', { amountMinor: 16900, initialPaidMinor: 16900, settledOn: '2026-10-20' }) });
  const refund = { id: 'pending', operationId: 'purchase', amountMinor: 6000, status: 'pending' as const, plannedOn: '2026-10-25' as const,
    receivedOn: null, destination: 'account' as const, accountId: 'bank', cardId: null, reason: '' };
  book = apply(book, { kind: 'request-refund', refund });
  book = apply(book, { kind: 'cancel-refund', refundId: 'pending' });
  assert.equal(book.refunds[0].status, 'cancelled');
  assert.equal(accountBalance(book, 'bank', '2026-10-25'), 483100);
  assert.equal(bookMovements(book, '2026-11-30').filter((entry) => entry.flowKind === 'refund').length, 0);
  book = apply(book, { kind: 'request-refund', refund: { ...refund, id: 'complete', amountMinor: 16900, status: 'received', receivedOn: '2026-10-25' } });
  assert.throws(() => apply(book, { kind: 'cancel-refund', refundId: 'complete' }));
});

test('monthly repetition preserves accountless history, distinct dates, short months and idempotency', () => {
  const book = emptyBook('2026-10');
  const movement = { id: 'simple-sale', title: 'Venda', currency: 'BRL' as const, direction: 'income' as const,
    moneyType: 'digital' as const, paymentMethod: 'pix' as const, amountMinor: 10000, nature: 'realized' as const,
    cardId: null, projectId: null, occurredOn: '2026-10-31' as const, expectedOn: null,
    settledOn: '2026-11-05' as const, plannedSettlementOn: null };
  const command = { kind: 'save-movement-series' as const, movement, months: 4, ruleId: 'sale-series' };
  const created = applyFinanceCommand(book, command, context('simple-series'));
  assert.equal(created.movements.length, 1);
  assert.equal(created.recurrenceRules.length, 1);
  assert.strictEqual(applyFinanceCommand(created, command, context('simple-series')), created);
  const repeatedRule = apply(created, { kind: 'save-recurrence', rule: created.recurrenceRules[0]! }, 'simple-series-rule-replay');
  assert.deepEqual(repeatedRule.recurrenceRules, created.recurrenceRules);
  assert.deepEqual(repeatedRule.audit.at(-1)?.changes, []);
  const orphanedRule: FinanceBook = { ...created, recurrenceRules: [] };
  validateBook(orphanedRule);
  const reattachedRule = apply(orphanedRule, { kind: 'save-recurrence', rule: created.recurrenceRules[0]! }, 'simple-series-rule-reattach');
  assert.deepEqual(reattachedRule.recurrenceRules, created.recurrenceRules);
  assert.deepEqual(reattachedRule.audit.at(-1)?.changes.map((change) => [change.table, change.id]), [['recurrenceRules', 'sale-series']]);
  const projections = bookMovements(created, '2027-02-28');
  assert.equal(projections.length, 4);
  assert.deepEqual(projections.map((entry) => entry.occurredOn ?? entry.expectedOn), ['2026-10-31', '2026-11-30', '2026-12-31', '2027-01-31']);
  assert.deepEqual(projections.map((entry) => entry.settledOn ?? entry.plannedSettlementOn), ['2026-11-05', '2026-12-05', '2027-01-05', '2027-02-05']);
  assert.deepEqual(projections.map((entry) => entry.nature), ['realized', 'forecast', 'forecast', 'forecast']);
  assert.equal(projections[1].paymentMethod, 'pix');
  const modified = apply(created, { kind: 'recurrence-exception', exception: { id: 'skip-one', ruleId: 'sale-series', position: 1,
    action: 'skip', date: null, amountMinor: null } }, 'skip-simple');
  assert.deepEqual(bookMovements(modified, '2027-02-28').map((entry) => entry.occurredOn ?? entry.expectedOn), ['2026-10-31', '2026-12-31', '2027-01-31']);
  assert.throws(() => applyFinanceCommand(book, { ...command, months: 37 }, context('invalid-series')), /36/);
  assert.equal(book.movements.length, 0);
});

test('editing one virtual occurrence stores it once and leaves other months intact', () => {
  const movement = { id: 'simple-expense', title: 'Conta', currency: 'BRL' as const, direction: 'expense' as const,
    moneyType: 'digital' as const, amountMinor: 5000, nature: 'realized' as const, cardId: null, projectId: null,
    occurredOn: '2026-10-15' as const, expectedOn: null, settledOn: '2026-10-15' as const, plannedSettlementOn: null };
  let book = apply(emptyBook('2026-10'), { kind: 'save-movement-series', movement, months: 3, ruleId: 'expense-series' }, 'create-simple');
  const virtual = bookMovements(book, '2026-12-31').find((entry) => entry.recurrenceKey === 'expense-series:1')!;
  book = apply(book, { kind: 'save-movement', movement: { ...virtual, amountMinor: 6000 } }, 'edit-one');
  const occurrences = bookMovements(book, '2026-12-31');
  assert.equal(occurrences.length, 3);
  assert.equal(occurrences.find((entry) => entry.recurrenceKey === 'expense-series:1')!.amountMinor, 6000);
  assert.equal(occurrences.find((entry) => entry.recurrenceKey === 'expense-series:2')!.amountMinor, 5000);
  assert.throws(() => apply(book, { kind: 'save-movement', movement: { ...virtual, id: 'duplicate' } }, 'duplicate-cycle'), /já registrada/);
});

test('canceling future simple recurrences preserves and permits correcting the paid original', () => {
  const movement = { id: 'paid-original', title: 'Conta', currency: 'BRL' as const, direction: 'expense' as const,
    moneyType: 'digital' as const, amountMinor: 5000, nature: 'realized' as const, cardId: null, projectId: null,
    occurredOn: '2026-10-15' as const, expectedOn: null, settledOn: '2026-10-15' as const, plannedSettlementOn: null };
  let book = apply(emptyBook('2026-10'), { kind: 'save-movement-series', movement, months: 3, ruleId: 'series-cancel' }, 'create-cancel');
  book = apply(book, { kind: 'cancel-recurrence', ruleId: 'series-cancel', from: '2026-11-15', position: 1, scope: 'future', legalReleaseConfirmed: false }, 'cancel-future');
  assert.deepEqual(bookMovements(book, '2026-12-31').map((entry) => entry.id), ['paid-original']);
  book = apply(book, { kind: 'save-movement', movement: { ...book.movements[0], amountMinor: 5100 } }, 'correct-paid');
  assert.equal(bookMovements(book, '2026-12-31')[0].amountMinor, 5100);
  assert.equal(book.movements[0].settledOn, '2026-10-15');
});

test('monthly card forecasts retain card and separate cash dates without creating payments', () => {
  const movement = { id: 'card-recurring', title: 'Serviço', currency: 'BRL' as const, direction: 'expense' as const,
    moneyType: 'digital' as const, paymentMethod: 'credit-card' as const, amountMinor: 2500, nature: 'commitment' as const,
    cardId: 'card', projectId: null, occurredOn: null, expectedOn: '2026-10-20' as const,
    settledOn: null, plannedSettlementOn: '2026-11-05' as const };
  const book = apply(initial(), { kind: 'save-movement-series', movement, months: 2, ruleId: 'card-series' }, 'create-card-series');
  const entries = bookMovements(book, '2026-12-31').filter((entry) => entry.recurrenceKey?.startsWith('card-series:'));
  assert.equal(entries.length, 2);
  assert.equal(entries[1].expectedOn, '2026-11-20');
  assert.equal(entries[1].plannedSettlementOn, '2026-12-05');
  assert.equal(entries[1].cardId, 'card');
  assert.equal(entries[1].nature, 'forecast');
  assert.equal(entries[1].settledOn, null);
  assert.equal(book.settlements.length, 0);
});
