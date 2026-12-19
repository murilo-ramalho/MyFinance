import { readFileSync, writeFileSync } from 'node:fs';
import { categoriesWithDefaults, emptyBook } from '../../mobile/src/domain/book.ts';
import { applyFinanceCommand } from '../../mobile/src/domain/bookCommands.ts';

const outputPath = process.argv[2];
if (!outputPath) throw new Error('Usage: node generate-fixture.mjs <output-path>');

const canonicalAcceptanceExamples = JSON.parse(readFileSync(new URL('../../docs/18-cenarios-de-aceite.json', import.meta.url), 'utf8')).examples;
function acceptanceExample(id) {
  const example = canonicalAcceptanceExamples.find((entry) => entry.id === id);
  if (!example) throw new Error(`Missing canonical acceptance example ${id}.`);
  return example;
}

let book = emptyBook('2026-10');
book.categories = categoriesWithDefaults(book.categories);
const steps = [];

function run(command, reason) {
  const index = steps.length + 1;
  const context = {
    requestId: `command-parity-${String(index).padStart(2, '0')}`,
    recordedAt: new Date(Date.UTC(2026, 11, 13, 10, 0, index)).toISOString(),
    today: '2026-12-31',
    ...(reason ? { reason } : {}),
  };
  // Reload after every command, matching the persisted JSON/SQLCipher boundary and dropping
  // transient JavaScript `undefined` properties before the next audited mutation.
  book = JSON.parse(JSON.stringify(applyFinanceCommand(book, command, context)));
  const expectedRequestContent = book.requests.find((request) => request.id === context.requestId)?.content;
  if (typeof expectedRequestContent !== 'string') throw new Error(`Missing TypeScript request content for ${command.kind}.`);
  const expectedBook = JSON.parse(JSON.stringify(book));
  // Keep the expected request payload separately so Kotlin can compare its persisted command
  // semantics, while the book snapshot comparison can still isolate financial/audit differences.
  expectedBook.requests.forEach((request) => { request.content = '<normalized-request-content>'; });
  steps.push({ label: command.kind, command, context, expectedRequestContent, expectedBook });
}

const digitalAccount = {
  id: 'parity-digital', name: 'Conta digital de paridade', currency: 'BRL', kind: 'cash',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 50000, eligible: true,
};
const physicalAccount = {
  id: 'parity-physical', name: 'Dinheiro de paridade', currency: 'BRL', kind: 'cash',
  moneyType: 'physical', openingOn: '2026-10-01', openingMinor: 5000, eligible: true,
};
const investmentAccount = {
  id: 'parity-investment', name: 'Investimento de paridade', currency: 'BRL', kind: 'investment',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: false,
};
const project = {
  id: 'parity-project', name: 'Projeto de paridade', description: 'Fixture sintética',
  effectiveFrom: '2026-10-01', closedOn: null,
};

run({ kind: 'save-account', account: digitalAccount });
run({ kind: 'save-account', account: physicalAccount });
run({ kind: 'save-account', account: investmentAccount });
run({ kind: 'set-preferences', timeZone: 'America/Sao_Paulo', horizon: '30-days' });
run({ kind: 'save-reserve', reserve: {
  id: 'parity-general-reserve', name: 'Reserva geral de paridade', amountMinor: 10000,
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-reserve-transfer', fromAccountId: digitalAccount.id, toAccountId: physicalAccount.id,
  amountMinor: 20000, occurredOn: '2026-10-21',
} });
run({ kind: 'save-category', category: { id: 'parity-food', name: 'Alimentação de paridade', type: 'recurring' } });
run({ kind: 'save-project', project });
run({ kind: 'save-card', card: { id: 'parity-card', name: 'Cartão de paridade' } });

function movement(id, amountMinor, occurredOn, settledOn) {
  return {
    id, title: `Movimento ${id}`, currency: 'BRL', direction: 'expense', moneyType: 'digital',
    paymentMethod: 'pix', amountMinor, nature: 'realized', cardId: null, projectId: project.id,
    occurredOn, expectedOn: null, plannedSettlementOn: null, settledOn,
    occurredTime: null, settledTime: null, flowKind: 'external', accountId: digitalAccount.id,
    categoryId: 'parity-food', recurrenceKey: null,
  };
}

run({ kind: 'save-movement', movement: movement('parity-retro-expense', 1250, '2026-10-20', '2026-10-22') });
run({ kind: 'transfer', transfer: {
  id: 'parity-transfer', fromAccountId: digitalAccount.id, toAccountId: physicalAccount.id,
  amountMinor: 2500, occurredOn: '2026-10-23',
} });
run({ kind: 'save-reserve', reserve: {
  id: 'parity-reserve', name: 'Reserva de paridade', accountId: digitalAccount.id, amountMinor: 3000,
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-linked-reserve-transfer', fromAccountId: digitalAccount.id, toAccountId: physicalAccount.id,
  amountMinor: 3500, occurredOn: '2026-10-22',
} });

const reserveDestinationOperation = {
  id: 'parity-reserve-destination-payment', title: 'Pagamento manual após transferência', direction: 'expense',
  amountMinor: 1000, nature: 'commitment', occurredOn: '2026-10-23', expectedOn: null,
  accountId: physicalAccount.id, categoryId: null, projectId: null, cardId: null, paymentMethod: 'physical-cash',
  dueOn: '2026-10-31', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: 0,
};
run({ kind: 'create-operation', operation: reserveDestinationOperation });
run({ kind: 'settle', settlement: {
  id: 'parity-reserve-destination-settlement', obligationId: `${reserveDestinationOperation.id}:installment:1`,
  amountMinor: 1000, settledOn: '2026-10-24', accountId: physicalAccount.id, method: 'cash',
  creditRefundId: null, paymentMethod: 'physical-cash', settledTime: null,
} });

const mainOperation = {
  id: 'parity-operation', title: 'Compra parcelada de paridade', direction: 'expense', amountMinor: 6000,
  nature: 'commitment', occurredOn: '2026-10-24', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: project.id, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-10', installmentCount: 3, shortMonthPolicy: 'last-day', initialPaidMinor: 800,
  settledOn: '2026-10-25', occurredTime: null, settledTime: null,
};
run({ kind: 'create-operation', operation: mainOperation });
run({ kind: 'settle', settlement: {
  id: 'parity-partial-settlement', obligationId: `${mainOperation.id}:installment:1`, amountMinor: 500,
  settledOn: '2026-10-28', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
} });

const refund = {
  id: 'parity-refund', operationId: mainOperation.id, amountMinor: 250, status: 'pending',
  plannedOn: '2026-11-01', receivedOn: null, destination: 'account', accountId: digitalAccount.id,
  cardId: null, reason: 'Devolução sintética',
};
run({ kind: 'request-refund', refund });
run({ kind: 'receive-refund', refundId: refund.id, receivedOn: '2026-11-05' });

run({ kind: 'revise-operation', operationId: mainOperation.id, title: 'Compra revisada de paridade', amountMinor: 7500,
  occurredOn: '2026-10-24', expectedOn: null, accountId: digitalAccount.id, categoryId: 'parity-food',
  projectId: project.id, occurredTime: null, paymentMethod: 'pix' });
run({ kind: 'correct-settlement', settlement: {
  id: 'parity-partial-settlement', obligationId: `${mainOperation.id}:installment:1`, amountMinor: 450,
  settledOn: '2026-10-28', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
} }, 'Correção sintética do pagamento parcial');
run({ kind: 'reschedule', obligationId: `${mainOperation.id}:installment:2`, plannedOn: '2026-12-18' });
run({ kind: 'edit-operation', operationId: mainOperation.id, title: 'Compra com descrição editada',
  categoryId: 'parity-food', projectId: project.id, occurredOn: '2026-10-24' });
run({ kind: 'waive', obligationIds: [`${mainOperation.id}:installment:3`], legalReleaseConfirmed: true });

const forecastOperation = {
  id: 'parity-forecast', title: 'Previsão a confirmar', direction: 'income', amountMinor: 1200,
  nature: 'forecast', occurredOn: null, expectedOn: '2027-01-06', accountId: digitalAccount.id,
  categoryId: null, projectId: null, cardId: null, dueOn: '2027-01-06', installmentCount: 1,
  shortMonthPolicy: 'last-day', occurredTime: null,
};
run({ kind: 'create-operation', operation: forecastOperation });
run({ kind: 'confirm-operation', operationId: forecastOperation.id, amountMinor: 1300, occurredOn: '2026-12-12' });

const promotable = {
  id: 'parity-promotable', title: 'Movimento promovido', currency: 'BRL', direction: 'expense',
  moneyType: 'digital', paymentMethod: 'pix', amountMinor: 900, nature: 'commitment', cardId: null,
  projectId: null, occurredOn: null, expectedOn: '2027-01-12', plannedSettlementOn: '2027-01-12', settledOn: null,
  occurredTime: null, settledTime: null, flowKind: 'external', accountId: digitalAccount.id,
  categoryId: 'parity-food', recurrenceKey: null,
};
run({ kind: 'save-movement', movement: promotable });
run({ kind: 'promote-movement', movementId: promotable.id });

run({ kind: 'import-movements', movements: [
  movement('parity-import-sale-a', 2100, '2026-12-21', '2026-12-21'),
  movement('parity-import-sale-b', 2100, '2026-12-21', '2026-12-21'),
] });

const cancelledRefund = {
  id: 'parity-cancelled-refund', operationId: mainOperation.id, amountMinor: 100, status: 'pending',
  plannedOn: '2026-12-15', receivedOn: null, destination: 'account', accountId: digitalAccount.id,
  cardId: null, reason: 'Reembolso pendente para cancelamento sintético',
};
run({ kind: 'request-refund', refund: cancelledRefund });
run({ kind: 'cancel-refund', refundId: cancelledRefund.id });

const refundCorrectionOperation = {
  id: 'parity-refund-correction-operation', title: 'Compra para correção de reembolso', direction: 'expense', amountMinor: 10000,
  nature: 'commitment', occurredOn: '2026-10-20', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: null, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-10', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: 0,
};
run({ kind: 'create-operation', operation: refundCorrectionOperation });
const refundCorrectionPayment = {
  id: 'parity-refund-correction-payment', obligationId: `${refundCorrectionOperation.id}:installment:1`,
  amountMinor: 10000, settledOn: '2026-10-28', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
};
run({ kind: 'settle', settlement: refundCorrectionPayment });
const receivedRefundBeforeCorrection = {
  id: 'parity-refund-correction-received', operationId: refundCorrectionOperation.id, amountMinor: 4000,
  status: 'pending', plannedOn: '2026-10-31', receivedOn: null, destination: 'account',
  accountId: digitalAccount.id, cardId: null, reason: 'Devolução parcial sintética',
};
run({ kind: 'request-refund', refund: receivedRefundBeforeCorrection });
run({ kind: 'receive-refund', refundId: receivedRefundBeforeCorrection.id, receivedOn: '2026-10-31' });
const pendingRefundBeforeCorrection = {
  ...receivedRefundBeforeCorrection, id: 'parity-refund-correction-pending', amountMinor: 5000,
};
run({ kind: 'request-refund', refund: pendingRefundBeforeCorrection });
run({ kind: 'cancel-refund', refundId: pendingRefundBeforeCorrection.id });
run({ kind: 'correct-settlement', settlement: { ...refundCorrectionPayment, amountMinor: 8000 } },
  'Correção sintética do pagamento após cancelar previsão de reembolso');
const replacementRefundAfterCorrection = {
  ...receivedRefundBeforeCorrection, id: 'parity-refund-correction-replacement', amountMinor: 4000,
};
run({ kind: 'request-refund', refund: replacementRefundAfterCorrection });
run({ kind: 'receive-refund', refundId: replacementRefundAfterCorrection.id, receivedOn: '2026-11-10' });

const receivedAndPendingRefundOperation = {
  id: 'parity-active-pending-refund-operation', title: 'Compra com reembolso pendente de paridade', direction: 'expense', amountMinor: 10000,
  nature: 'commitment', occurredOn: '2026-10-20', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: null, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-10', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: 0,
};
run({ kind: 'create-operation', operation: receivedAndPendingRefundOperation });
const receivedAndPendingPayment = {
  id: 'parity-active-pending-refund-payment', obligationId: `${receivedAndPendingRefundOperation.id}:installment:1`,
  amountMinor: 10000, settledOn: '2026-10-28', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
};
run({ kind: 'settle', settlement: receivedAndPendingPayment });
const alreadyReceivedBeforePending = {
  id: 'parity-refund-active-received', operationId: receivedAndPendingRefundOperation.id, amountMinor: 4000,
  status: 'pending', plannedOn: '2026-10-31', receivedOn: null, destination: 'account',
  accountId: digitalAccount.id, cardId: null, reason: 'Devolução parcial sintética',
};
run({ kind: 'request-refund', refund: alreadyReceivedBeforePending });
run({ kind: 'receive-refund', refundId: alreadyReceivedBeforePending.id, receivedOn: '2026-10-31' });
run({ kind: 'request-refund', refund: {
  ...alreadyReceivedBeforePending, id: 'parity-refund-active-pending', amountMinor: 5000,
} });

const cardOperation = {
  id: 'parity-card-operation', title: 'Compra no cartão de paridade', direction: 'expense', amountMinor: 1200,
  nature: 'commitment', occurredOn: '2026-12-10', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: null, cardId: 'parity-card', paymentMethod: 'credit-card',
  dueOn: '2026-12-20', installmentCount: 1, shortMonthPolicy: 'last-day', occurredTime: null,
};
run({ kind: 'create-operation', operation: cardOperation });
run({ kind: 'pay-invoice', cardId: 'parity-card', month: '2026-12', amountMinor: 1200,
  accountId: digitalAccount.id, settledOn: '2026-12-20', paymentMethod: 'debit' });

run({ kind: 'save-asset', asset: {
  id: 'parity-asset', name: 'Ativo de paridade', marketUnitPriceMinor: 7000, valuedOn: '2026-12-01',
} });
run({ kind: 'trade', trade: {
  id: 'parity-trade-buy', assetId: 'parity-asset', kind: 'buy', quantity: 2, amountMinor: 10000,
  costBasisMinor: 0, accountId: investmentAccount.id, occurredOn: '2026-12-02',
} });
run({ kind: 'save-investment-dividend', dividend: {
  id: 'parity-dividend', assetId: 'parity-asset', amountMinor: 350, receivedOn: '2026-12-10',
  expectedOn: '2026-12-09', accountId: digitalAccount.id,
} });
run({ kind: 'trade', trade: {
  id: 'parity-trade-sell', assetId: 'parity-asset', kind: 'sell', quantity: 1, amountMinor: 6000,
  costBasisMinor: 5000, accountId: investmentAccount.id, occurredOn: '2026-12-03',
} });

const simpleSeriesMovement = movement('parity-series-template', 1100, '2026-12-15', '2026-12-15');
run({ kind: 'save-movement-series', movement: simpleSeriesMovement, months: 3, ruleId: 'parity-simple-series' });

const rule = {
  id: 'parity-monthly-rule', title: 'Série de paridade', version: 1, kind: 'monthly',
  anchorOn: '2027-01-05', interval: 1, endOn: null, count: 4, shortMonthPolicy: 'last-day',
  canceledFrom: null, contractual: false, amountMinor: 700, direction: 'expense',
  accountId: digitalAccount.id, categoryId: 'parity-food', projectId: null,
  lastCompletedOn: null, completedCount: 0, conditionNote: null, revisions: [],
};
run({ kind: 'save-recurrence', rule });
run({ kind: 'materialize-occurrence', ruleId: rule.id, position: 1, through: '2027-02-05' });
run({ kind: 'materialize-occurrence', ruleId: rule.id, position: 2, through: '2027-03-05' });
run({ kind: 'revise-recurrence', ruleId: rule.id, fromPosition: 1, amountMinor: 800, title: 'Série revisada' });
run({ kind: 'recurrence-exception', exception: {
  id: `${rule.id}:exception:2`, ruleId: rule.id, position: 2, action: 'override',
  date: '2027-03-10', amountMinor: 900, title: 'Ocorrência excepcional',
} });
run({ kind: 'cancel-recurrence', ruleId: rule.id, from: '2027-04-05', scope: 'future', position: 3, legalReleaseConfirmed: false });

run({ kind: 'save-recurrence', rule: {
  id: 'parity-completion-rule', title: 'Série após execução', version: 1, kind: 'after-completion',
  anchorOn: '2026-12-02', interval: 1, endOn: null, count: 3, shortMonthPolicy: 'last-day',
  canceledFrom: null, contractual: false, amountMinor: 300, direction: 'income',
  accountId: digitalAccount.id, categoryId: null, projectId: null,
  lastCompletedOn: null, completedCount: 0, conditionNote: null, revisions: [],
} });
run({ kind: 'complete-recurrence', ruleId: 'parity-completion-rule', completedOn: '2026-12-20' });

const plan = {
  id: 'parity-plan', title: 'Compra planejada de paridade', currency: 'BRL', estimatedMinor: 1800,
  targetMinor: 2000, notes: 'Plano sintético', projectId: project.id, convertedOperationId: null,
};
run({ kind: 'save-plan', plan });
run({ kind: 'convert-plan', planId: plan.id, operation: {
  id: 'parity-plan-operation', title: plan.title, direction: 'expense', amountMinor: 2000,
  nature: 'commitment', occurredOn: '2026-11-10', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: project.id, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-20', installmentCount: 1, shortMonthPolicy: 'last-day',
  occurredTime: null, settledTime: null,
} });
run({ kind: 'save-tool', tool: {
  id: 'parity-tool', name: 'Ferramenta de paridade', operationId: 'parity-plan-operation',
  attributedMinor: 400, residualMinor: 100, uses: 0,
} });
run({ kind: 'tool-use', toolId: 'parity-tool', count: 2 });

run({ kind: 'save-stock-item', item: { id: 'parity-filament', name: 'Filamento de paridade', unit: 'g' } });
run({ kind: 'purchase-stock', operation: {
  id: 'parity-stock-operation', title: 'Compra de filamento sintética', direction: 'expense', amountMinor: 2000,
  nature: 'commitment', occurredOn: '2026-11-18', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: project.id, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-20', installmentCount: 1, shortMonthPolicy: 'last-day',
  initialPaidMinor: 800, settledOn: '2026-11-20', occurredTime: null, settledTime: null,
}, lot: {
  id: 'parity-stock-lot', itemId: 'parity-filament', operationId: 'parity-stock-operation',
  quantity: 1000, costMinor: 2000, acquiredOn: '2026-11-20',
} });
run({ kind: 'settle', settlement: {
  id: 'parity-stock-settlement', obligationId: 'parity-stock-operation:installment:1', amountMinor: 1200,
  settledOn: '2026-11-26', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
} });
run({ kind: 'consume-stock', id: 'parity-stock-use', itemId: 'parity-filament', quantity: 250,
  occurredOn: '2026-12-01', projectId: project.id, loss: false });
run({ kind: 'save-production-cost', cost: {
  id: 'parity-production-cost', title: 'Custo produtivo sintético', projectId: project.id,
  saleOperationId: null, amountMinor: 400, occurredOn: '2026-12-02',
} });

run({ kind: 'save-budget', budget: {
  id: 'parity-budget', categoryId: 'parity-food', month: '2026-12', amountMinor: 10000, baselineMinor: 0,
} });
run({ kind: 'set-cushion', amountMinor: 2000 });
run({ kind: 'set-profile-name', name: 'Perfil de paridade' });
run({ kind: 'set-preferences', timeZone: 'America/Sao_Paulo', horizon: '30-days' });
run({ kind: 'close-project', projectId: project.id, closedOn: '2026-12-20' });

// A paid materialized recurrence is a durable boundary: later exceptions must not rewrite it.
const paidOccurrence = book.operations.find((entry) => entry.recurrenceKey === `${rule.id}:1`);
const paidObligation = book.obligations.find((entry) => entry.operationId === paidOccurrence?.id);
if (!paidOccurrence || !paidObligation) throw new Error('Expected a materialized recurrence occurrence for the negative proof.');
run({ kind: 'settle', settlement: {
  id: 'parity-paid-occurrence-settlement', obligationId: paidObligation.id, amountMinor: paidObligation.amountMinor,
  settledOn: '2026-12-31', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  settledTime: null,
} });

// Keep a late, rescheduled remainder distinct from an earlier partial payment and refund.
const rescheduledRefundOperation = {
  id: 'parity-rescheduled-refund-operation', title: 'Pagamento parcial reagendado', direction: 'expense', amountMinor: 10000,
  nature: 'commitment', occurredOn: '2026-10-10', expectedOn: null, accountId: digitalAccount.id,
  categoryId: 'parity-food', projectId: null, cardId: null, paymentMethod: 'pix',
  dueOn: '2026-11-10', installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: 0,
};
run({ kind: 'create-operation', operation: rescheduledRefundOperation });
const rescheduledRefundObligation = book.obligations.find((entry) => entry.operationId === rescheduledRefundOperation.id);
if (!rescheduledRefundObligation) throw new Error('Expected an obligation for the rescheduled refund fixture.');
run({ kind: 'settle', settlement: {
  id: 'parity-rescheduled-refund-partial-payment', obligationId: rescheduledRefundObligation.id, amountMinor: 4000,
  settledOn: '2026-10-28', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
} });
run({ kind: 'reschedule', obligationId: rescheduledRefundObligation.id, plannedOn: '2026-12-02' });
const rescheduledPartialRefund = {
  id: 'parity-rescheduled-partial-refund', operationId: rescheduledRefundOperation.id, amountMinor: 1500,
  status: 'pending', plannedOn: '2026-11-15', receivedOn: null, destination: 'account',
  accountId: digitalAccount.id, cardId: null, reason: 'Devolução parcial sintética',
};
run({ kind: 'request-refund', refund: rescheduledPartialRefund });
run({ kind: 'receive-refund', refundId: rescheduledPartialRefund.id, receivedOn: '2026-11-20' });
run({ kind: 'settle', settlement: {
  id: 'parity-rescheduled-refund-late-remainder', obligationId: rescheduledRefundObligation.id, amountMinor: 6000,
  settledOn: '2026-12-02', accountId: digitalAccount.id, method: 'cash', creditRefundId: null,
  paymentMethod: 'pix', settledTime: null,
} });

run({ kind: 'transfer', transfer: {
  id: 'parity-cash-investment-transfer', fromAccountId: digitalAccount.id, toAccountId: investmentAccount.id,
  amountMinor: 5000, occurredOn: '2026-12-03',
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-investment-cash-transfer', fromAccountId: investmentAccount.id, toAccountId: digitalAccount.id,
  amountMinor: 2000, occurredOn: '2026-12-04',
} });

const acceptanceCashAccount = {
  id: 'acceptance-cash', name: 'Conta sintética de aceite', currency: 'BRL', kind: 'cash',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 100000, eligible: true,
};
const acceptanceCategory = { id: 'acceptance-food', name: 'Alimentação de aceite', type: 'custom' };
const acceptanceProject = {
  id: 'acceptance-print', name: 'Impressão de aceite', description: 'Cenário sintético docs/18',
  effectiveFrom: '2026-10-01', closedOn: null,
};
run({ kind: 'save-account', account: acceptanceCashAccount });
run({ kind: 'save-category', category: acceptanceCategory });
run({ kind: 'save-project', project: acceptanceProject });

const foodAcceptance = acceptanceExample('FOOD-01');
const printOneAcceptance = acceptanceExample('PRINT-01');
const printTwoAcceptance = acceptanceExample('PRINT-02');
const refundAcceptance = acceptanceExample('REFUND-01');
const octoberCashAcceptance = acceptanceExample('OCT-01');
const novemberCashAcceptance = acceptanceExample('NOV-01');
if (foodAcceptance.actual - foodAcceptance.planned !== foodAcceptance.expectedDifference
  || printOneAcceptance.sale - printOneAcceptance.productionCost !== printOneAcceptance.expectedGrossProfit
  || printTwoAcceptance.sale - printTwoAcceptance.productionCost !== printTwoAcceptance.expectedGrossProfit
  || refundAcceptance.purchaseMinor + refundAcceptance.refundMinor !== refundAcceptance.expectedNetMinor
  || octoberCashAcceptance.opening + octoberCashAcceptance.inflow - octoberCashAcceptance.outflow !== octoberCashAcceptance.expectedClosing
  || novemberCashAcceptance.opening + novemberCashAcceptance.inflow - novemberCashAcceptance.outflow !== novemberCashAcceptance.expectedClosing
  || novemberCashAcceptance.opening !== octoberCashAcceptance.expectedClosing) {
  throw new Error('Canonical acceptance examples contain inconsistent amounts.');
}

run({ kind: 'save-budget', budget: {
  id: 'acceptance-food-budget', categoryId: acceptanceCategory.id, month: '2026-10',
  amountMinor: foodAcceptance.planned, baselineMinor: foodAcceptance.planned,
} });
run({ kind: 'create-operation', operation: {
  id: 'acceptance-food-actual', title: 'Despesa FOOD-01', direction: 'expense', amountMinor: foodAcceptance.actual,
  nature: 'commitment', occurredOn: '2026-10-21', expectedOn: null, accountId: acceptanceCashAccount.id,
  categoryId: acceptanceCategory.id, projectId: null, cardId: null, paymentMethod: 'pix', dueOn: '2026-10-21',
  installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: foodAcceptance.actual, settledOn: '2026-10-21',
} });

for (const [fixture, id] of [[printOneAcceptance, 'PRINT-01'], [printTwoAcceptance, 'PRINT-02']]) {
  const operationId = `acceptance-sale-${id}`;
  run({ kind: 'create-operation', operation: {
    id: operationId, title: `Venda ${id}`, direction: 'income', amountMinor: fixture.sale,
    nature: 'commitment', occurredOn: '2026-10-22', expectedOn: null, accountId: acceptanceCashAccount.id,
    categoryId: null, projectId: acceptanceProject.id, cardId: null, paymentMethod: 'pix', dueOn: '2026-10-22',
    installmentCount: 1, shortMonthPolicy: 'last-day',
  } });
  run({ kind: 'save-production-cost', cost: {
    id: `acceptance-cost-${id}`, title: `Custo ${id}`, projectId: acceptanceProject.id, saleOperationId: operationId,
    amountMinor: fixture.productionCost, occurredOn: '2026-10-22',
  } });
}

const refundPurchaseAmount = -refundAcceptance.purchaseMinor;
run({ kind: 'create-operation', operation: {
  id: 'acceptance-refund-purchase', title: 'Compra REFUND-01', direction: 'expense', amountMinor: refundPurchaseAmount,
  nature: 'commitment', occurredOn: '2026-10-24', expectedOn: null, accountId: acceptanceCashAccount.id,
  categoryId: null, projectId: null, cardId: null, paymentMethod: 'pix', dueOn: '2026-10-24',
  installmentCount: 1, shortMonthPolicy: 'last-day', initialPaidMinor: refundPurchaseAmount, settledOn: '2026-10-24',
} });
const acceptanceRefund = {
  id: 'acceptance-refund', operationId: 'acceptance-refund-purchase', amountMinor: refundAcceptance.refundMinor,
  status: 'pending', plannedOn: '2026-10-25', receivedOn: null, destination: 'account',
  accountId: acceptanceCashAccount.id, cardId: null, reason: 'Cenário sintético REFUND-01',
};
run({ kind: 'request-refund', refund: acceptanceRefund });
run({ kind: 'receive-refund', refundId: acceptanceRefund.id, receivedOn: '2026-10-25' });

const acceptanceProjectionCashAccount = {
  id: 'acceptance-projection-cash', name: 'Caixa mensal de aceite', currency: 'BRL', kind: 'cash',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: octoberCashAcceptance.opening, eligible: true,
};
run({ kind: 'save-account', account: acceptanceProjectionCashAccount });

function projectionMovement(id, direction, amountMinor, date) {
  return {
    id, title: `Movimento ${id}`, currency: 'BRL', direction, moneyType: 'digital',
    paymentMethod: 'pix', amountMinor, nature: 'realized', cardId: null, projectId: null,
    occurredOn: date, expectedOn: null, plannedSettlementOn: null, settledOn: date,
    occurredTime: null, settledTime: null, flowKind: 'external', accountId: acceptanceProjectionCashAccount.id,
    categoryId: null, recurrenceKey: null,
  };
}

run({ kind: 'save-movement', movement: projectionMovement('acceptance-oct-income', 'income', octoberCashAcceptance.inflow, '2026-10-15') });
run({ kind: 'save-movement', movement: projectionMovement('acceptance-oct-expense', 'expense', octoberCashAcceptance.outflow, '2026-10-20') });
run({ kind: 'save-movement', movement: projectionMovement('acceptance-nov-income', 'income', novemberCashAcceptance.inflow, '2026-11-15') });
run({ kind: 'save-movement', movement: projectionMovement('acceptance-nov-expense', 'expense', novemberCashAcceptance.outflow, '2026-11-20') });

const linkedReserveComboCash = {
  id: 'parity-linked-reserve-combo-cash', name: 'Caixa com reserva da combinação', currency: 'BRL', kind: 'cash',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 50000, eligible: true,
};
const linkedReserveComboDestination = {
  id: 'parity-linked-reserve-combo-destination', name: 'Outro caixa da combinação', currency: 'BRL', kind: 'cash',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: true,
};
const linkedReserveComboInvestment = {
  id: 'parity-linked-reserve-combo-investment', name: 'Investimento da combinação', currency: 'BRL', kind: 'investment',
  moneyType: 'digital', openingOn: '2026-10-01', openingMinor: 0, eligible: false,
};
run({ kind: 'save-account', account: linkedReserveComboCash });
run({ kind: 'save-account', account: linkedReserveComboDestination });
run({ kind: 'save-account', account: linkedReserveComboInvestment });
run({ kind: 'save-reserve', reserve: {
  id: 'parity-linked-reserve-combo-reserve', name: 'Reserva vinculada da combinação',
  accountId: linkedReserveComboCash.id, amountMinor: 30000,
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-linked-reserve-combo-to-investment', fromAccountId: linkedReserveComboCash.id,
  toAccountId: linkedReserveComboInvestment.id, amountMinor: 35000, occurredOn: '2026-12-31',
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-linked-reserve-combo-to-cash', fromAccountId: linkedReserveComboCash.id,
  toAccountId: linkedReserveComboDestination.id, amountMinor: 20000, occurredOn: '2026-12-31',
} });
run({ kind: 'transfer', transfer: {
  id: 'parity-linked-reserve-combo-one-cent', fromAccountId: linkedReserveComboCash.id,
  toAccountId: linkedReserveComboDestination.id, amountMinor: 1, occurredOn: '2026-12-31',
} });

function operationInput(id, overrides = {}) {
  return {
    id, title: `Operação ${id}`, direction: 'expense', amountMinor: 1000, nature: 'commitment',
    occurredOn: '2026-12-01', expectedOn: null, accountId: digitalAccount.id,
    categoryId: 'parity-food', projectId: null, cardId: null, paymentMethod: 'pix',
    dueOn: '2026-12-10', installmentCount: 1, shortMonthPolicy: 'last-day', ...overrides,
  };
}

const negativeCases = [];
function reject(label, command, reason) {
  const index = negativeCases.length + 1;
  const context = {
    requestId: `command-negative-${String(index).padStart(2, '0')}`,
    recordedAt: `2026-12-13T10:${String(index).padStart(2, '0')}:00.000Z`,
    today: '2026-12-31',
    ...(reason ? { reason } : {}),
  };
  let rejection;
  try { applyFinanceCommand(book, command, context); } catch (error) { rejection = error; }
  if (!(rejection instanceof TypeError || rejection instanceof RangeError) || !rejection.message.trim()) {
    throw new Error(`TypeScript did not reject negative parity case ${label} through domain validation.`);
  }
  negativeCases.push({ label, command, context });
}

reject('save-movement-operation-source', { kind: 'save-movement', movement: movement('parity-operation', 100, '2026-12-01', '2026-12-01') });
reject('save-movement-series-minimum', { kind: 'save-movement-series', movement: movement('negative-series', 100, '2026-12-01', '2026-12-01'), months: 1, ruleId: 'negative-series-rule' });
reject('import-movements-existing-id', { kind: 'import-movements', movements: [movement('parity-import-sale-a', 100, '2026-12-01', '2026-12-01')] });
reject('save-account-kind-rewrite', { kind: 'save-account', account: { ...digitalAccount, kind: 'investment', eligible: false } });
reject('save-category-invalid-type', { kind: 'save-category', category: { id: 'negative-category', name: 'Categoria inválida', type: 'unknown' } });
reject('save-project-duplicate-id', { kind: 'save-project', project: { ...project, name: 'Outro projeto' } });
reject('close-project-already-closed', { kind: 'close-project', projectId: project.id, closedOn: '2026-12-20' });
reject('save-card-blank-name', { kind: 'save-card', card: { id: 'negative-card', name: '  ' } });
reject('create-operation-zero-amount', { kind: 'create-operation', operation: operationInput('negative-zero-operation', { amountMinor: 0 }) });
reject('edit-operation-missing', { kind: 'edit-operation', operationId: 'missing-operation', title: 'Edição inválida', categoryId: null, projectId: null, occurredOn: null });
reject('revise-operation-below-paid', { kind: 'revise-operation', operationId: 'parity-operation', title: 'Total inválido', amountMinor: 1,
  occurredOn: '2026-10-24', expectedOn: null, accountId: digitalAccount.id, categoryId: 'parity-food', projectId: project.id });
reject('confirm-operation-zero-amount', { kind: 'confirm-operation', operationId: 'parity-forecast', amountMinor: 0, occurredOn: '2026-12-12' });
reject('correct-settlement-over-received-and-pending-refunds', { kind: 'correct-settlement', settlement: {
  ...book.settlements.find((entry) => entry.id === receivedAndPendingPayment.id), amountMinor: 8000,
} }, 'Correção abaixo do total de reembolsos recebidos e pendentes');
reject('promote-movement-operation-source', { kind: 'promote-movement', movementId: 'parity-operation' });
reject('settle-exceeds-safe-remaining', { kind: 'settle', settlement: { id: 'negative-excess-payment', obligationId: 'parity-stock-operation:installment:1',
  amountMinor: Number.MAX_SAFE_INTEGER, settledOn: '2026-12-31', accountId: digitalAccount.id, method: 'cash', creditRefundId: null } });
reject('pay-invoice-exceeds-payable', { kind: 'pay-invoice', cardId: 'parity-card', month: '2026-12', amountMinor: 1,
  accountId: digitalAccount.id, settledOn: '2026-12-31', paymentMethod: 'debit' });
reject('reschedule-invalid-civil-date', { kind: 'reschedule', obligationId: 'parity-stock-operation:installment:1', plannedOn: '2026-02-30' });
reject('waive-without-legal-release', { kind: 'waive', obligationIds: ['parity-plan-operation:installment:1'], legalReleaseConfirmed: false });
reject('request-refund-over-paid-eligible', { kind: 'request-refund', refund: { id: 'negative-excess-refund', operationId: 'parity-operation', amountMinor: 7500,
  status: 'pending', plannedOn: '2026-12-31', receivedOn: null, destination: 'account', accountId: digitalAccount.id, cardId: null, reason: 'Excesso sintético' } });
reject('receive-refund-already-received', { kind: 'receive-refund', refundId: 'parity-refund', receivedOn: '2026-12-31' });
reject('cancel-refund-already-received', { kind: 'cancel-refund', refundId: 'parity-refund' });
reject('transfer-future-effective-date', { kind: 'transfer', transfer: { id: 'negative-future-transfer', fromAccountId: digitalAccount.id,
  toAccountId: physicalAccount.id, amountMinor: 100, occurredOn: '2027-01-01' } });
reject('save-reserve-exceeds-cash', { kind: 'save-reserve', reserve: { id: 'negative-reserve', name: 'Reserva impossível', accountId: digitalAccount.id, amountMinor: Number.MAX_SAFE_INTEGER } });
reject('save-plan-removes-conversion-link', { kind: 'save-plan', plan: { ...book.plans.find((entry) => entry.id === 'parity-plan'), convertedOperationId: null } });
reject('convert-plan-already-converted', { kind: 'convert-plan', planId: 'parity-plan', operation: operationInput('negative-second-conversion') });
reject('save-budget-negative-amount', { kind: 'save-budget', budget: { id: 'negative-budget', categoryId: 'parity-food', month: '2026-12', amountMinor: -1, baselineMinor: 0 } });
reject('save-recurrence-content-rewrite', { kind: 'save-recurrence', rule: { ...book.recurrenceRules.find((entry) => entry.id === 'parity-monthly-rule'), amountMinor: 701 } });
reject('revise-recurrence-negative-amount', { kind: 'revise-recurrence', ruleId: 'parity-monthly-rule', fromPosition: 1, amountMinor: -1, title: 'Valor inválido' });
reject('recurrence-exception-paid-history', { kind: 'recurrence-exception', exception: { id: 'parity-monthly-rule:exception:1', ruleId: 'parity-monthly-rule',
  position: 1, action: 'override', date: '2027-02-06', amountMinor: 800, title: 'Não sobrescrever pagamento' } });
reject('materialize-simple-rule-directly', { kind: 'materialize-occurrence', ruleId: 'parity-simple-series', position: 1, through: '2027-02-15' });
reject('cancel-recurrence-missing-rule', { kind: 'cancel-recurrence', ruleId: 'missing-rule', from: '2026-12-31', scope: 'rule', position: 0, legalReleaseConfirmed: false });
reject('complete-recurrence-wrong-kind', { kind: 'complete-recurrence', ruleId: 'parity-monthly-rule', completedOn: '2026-12-31' });
reject('save-stock-item-unit-after-purchase', { kind: 'save-stock-item', item: { id: 'parity-filament', name: 'Filamento de paridade', unit: 'kg' } });
reject('purchase-stock-mismatched-operation-link', { kind: 'purchase-stock', operation: operationInput('negative-stock-operation'), lot: {
  id: 'negative-stock-lot', itemId: 'parity-filament', operationId: 'different-operation', quantity: 100, costMinor: 1000, acquiredOn: '2026-12-10' } });
reject('consume-stock-over-acquired-history', { kind: 'consume-stock', id: 'negative-stock-overuse', itemId: 'parity-filament', quantity: 1001,
  occurredOn: '2026-12-15', projectId: project.id, loss: false });
reject('save-production-cost-future-date', { kind: 'save-production-cost', cost: { id: 'negative-future-cost', title: 'Custo futuro', projectId: project.id,
  saleOperationId: null, amountMinor: 100, occurredOn: '2027-01-01' } });
reject('save-asset-negative-price', { kind: 'save-asset', asset: { id: 'negative-asset', name: 'Ativo inválido', marketUnitPriceMinor: -1, valuedOn: '2026-12-01' } });
reject('trade-over-current-position', { kind: 'trade', trade: { id: 'negative-over-sale', assetId: 'parity-asset', kind: 'sell', quantity: 2,
  amountMinor: 1000, costBasisMinor: 5000, accountId: investmentAccount.id, occurredOn: '2026-12-15' } });
reject('investment-dividend-needs-cash-account', { kind: 'save-investment-dividend', dividend: { id: 'negative-dividend',
  assetId: 'parity-asset', amountMinor: 100, receivedOn: '2026-12-15', expectedOn: null, accountId: investmentAccount.id } });
reject('save-tool-missing-operation', { kind: 'save-tool', tool: { id: 'negative-tool', name: 'Ferramenta inválida', operationId: 'missing-operation',
  attributedMinor: 0, residualMinor: 0, uses: 0 } });
reject('tool-use-zero-count', { kind: 'tool-use', toolId: 'parity-tool', count: 0 });
reject('set-cushion-negative', { kind: 'set-cushion', amountMinor: -1 });
reject('set-profile-name-over-limit', { kind: 'set-profile-name', name: 'x'.repeat(51) });
reject('set-preferences-invalid-time-zone', { kind: 'set-preferences', timeZone: 'Not/A_Real_Zone', horizon: '30-days' });

const commandKinds = new Set(steps.map((step) => step.command.kind));
const rejectedKinds = new Set(negativeCases.map((entry) => entry.command.kind));
if (steps.length !== 107 || negativeCases.length !== 44 || commandKinds.size !== 44 || rejectedKinds.size !== 44
  || [...commandKinds].some((kind) => !rejectedKinds.has(kind))) {
  throw new Error(`Expected one negative case per command kind; received ${negativeCases.length} cases for ${rejectedKinds.size} kinds.`);
}

const fixture = {
  version: 1,
  seedBook: (() => {
    const seed = emptyBook('2026-10');
    seed.categories = categoriesWithDefaults(seed.categories);
    return seed;
  })(),
  canonicalAcceptanceExamples,
  steps,
  negativeCases,
};
writeFileSync(outputPath, `${JSON.stringify(fixture, null, 2)}\n`);
console.log(`Generated ${steps.length} TypeScript command parity steps and ${negativeCases.length} rejected command cases.`);
