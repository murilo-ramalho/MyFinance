import { createDemoBook } from '../../src/demo/demoData.ts';
import { applyFinanceCommand, validateBook } from '../../src/domain/bookCommands.ts';
import { monthAtOffset, type CivilDate, type YearMonth } from '../../src/domain/movements.ts';
import type { CommandContext, FinanceBook, FinanceCommand, OperationInput } from '../../src/domain/book.ts';

/** Synthetic migration source with a valid relationship in every persisted collection. */
export function createCompleteMigrationBook(month: YearMonth, today: CivilDate): FinanceBook {
  const book = createDemoBook(month, today);
  const eventDate = `${month}-01` as CivilDate;
  const nextMonth = monthAtOffset(month, 1);
  let sequence = 0;
  const apply = (command: FinanceCommand): void => {
    sequence += 1;
    const context: CommandContext = {
      requestId: `migration-fixture-${String(sequence).padStart(3, '0')}`,
      recordedAt: `${today}T12:00:00.000Z`,
      today,
    };
    Object.assign(book, applyFinanceCommand(book, command, context));
  };
  const operation = (id: string, amountMinor: number, overrides: Partial<OperationInput> = {}): OperationInput => ({
    id,
    title: `Registro sintético ${id}`,
    direction: 'expense',
    amountMinor,
    nature: 'commitment',
    occurredOn: eventDate,
    expectedOn: eventDate,
    accountId: 'digital',
    categoryId: 'housing',
    projectId: null,
    cardId: null,
    dueOn: eventDate,
    installmentCount: 1,
    shortMonthPolicy: 'last-day',
    ...overrides,
  });

  apply({ kind: 'save-project', project: {
    id: 'migration-closed-project', name: 'Projeto sintético encerrado', description: 'Preserva o ciclo do projeto.',
    effectiveFrom: eventDate, closedOn: null,
  } });
  apply({ kind: 'close-project', projectId: 'migration-closed-project', closedOn: today });
  apply({ kind: 'set-profile-name', name: 'Perfil sintético de migração' });
  apply({ kind: 'set-preferences', timeZone: 'America/Sao_Paulo', horizon: '90-days' });

  apply({ kind: 'save-movement', movement: {
    id: 'migration-two-dates', title: 'Fato e pagamento em datas distintas', currency: 'BRL', direction: 'expense',
    moneyType: 'digital', paymentMethod: 'pix', amountMinor: 345, nature: 'realized', cardId: null,
    projectId: 'printer-3d', accountId: 'digital', categoryId: 'housing', occurredOn: eventDate,
    expectedOn: null, plannedSettlementOn: null, settledOn: today, occurredTime: '09:15', settledTime: '14:20',
  } });
  apply({ kind: 'create-operation', operation: operation('migration-obligation', 2400, { dueOn: `${nextMonth}-05` as CivilDate }) });
  apply({ kind: 'create-operation', operation: operation('migration-refund-source', 2000, {
    initialPaidMinor: 2000,
    settledOn: eventDate,
    paymentMethod: 'pix',
    occurredTime: '09:05',
    settledTime: '10:20',
  }) });
  apply({ kind: 'request-refund', refund: {
    id: 'migration-refund-pending', operationId: 'migration-refund-source', amountMinor: 400,
    status: 'pending', plannedOn: eventDate, receivedOn: null, destination: 'account',
    accountId: 'digital', cardId: null, reason: 'Reembolso sintético pendente',
  } });
  apply({ kind: 'request-refund', refund: {
    id: 'migration-refund-received', operationId: 'migration-refund-source', amountMinor: 600,
    status: 'received', plannedOn: eventDate, receivedOn: eventDate, destination: 'account',
    accountId: 'digital', cardId: null, reason: 'Reembolso sintético recebido',
  } });
  apply({ kind: 'request-refund', refund: {
    id: 'migration-refund-cancelled', operationId: 'migration-refund-source', amountMinor: 100,
    status: 'pending', plannedOn: eventDate, receivedOn: null, destination: 'account',
    accountId: 'digital', cardId: null, reason: 'Reembolso sintético cancelado',
  } });
  apply({ kind: 'cancel-refund', refundId: 'migration-refund-cancelled' });
  apply({ kind: 'transfer', transfer: {
    id: 'migration-transfer', fromAccountId: 'digital', toAccountId: 'physical', amountMinor: 500, occurredOn: eventDate,
  } });
  apply({ kind: 'save-plan', plan: {
    id: 'migration-plan', title: 'Aquisição sintética', currency: 'BRL', estimatedMinor: 8000,
    targetMinor: 7500, notes: 'Plano incluído na prova de migração.', projectId: 'printer-3d', convertedOperationId: null,
  } });
  apply({ kind: 'save-budget', budget: {
    id: 'migration-budget', categoryId: 'housing', month, amountMinor: 25000, baselineMinor: 25000,
  } });
  apply({ kind: 'save-budget', budget: {
    id: 'migration-budget', categoryId: 'housing', month, amountMinor: 26000, baselineMinor: 1,
  } });
  apply({ kind: 'save-recurrence', rule: {
    id: 'migration-monthly-rule', title: 'Despesa recorrente sintética', version: 1, kind: 'monthly',
    anchorOn: eventDate, interval: 1, endOn: `${nextMonth}-01` as CivilDate, count: null,
    shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 1700,
    direction: 'expense', accountId: 'digital', categoryId: 'housing', projectId: 'food',
    lastCompletedOn: null, completedCount: 0, conditionNote: null,
  } });
  apply({ kind: 'recurrence-exception', exception: {
    id: 'migration-monthly-override', ruleId: 'migration-monthly-rule', position: 0,
    action: 'override', date: today, amountMinor: 1800, title: 'Ocorrência sintética alterada',
  } });
  apply({ kind: 'recurrence-exception', exception: {
    id: 'migration-monthly-skip', ruleId: 'migration-monthly-rule', position: 1,
    action: 'skip', date: null, amountMinor: null,
  } });
  apply({ kind: 'save-stock-item', item: { id: 'migration-filament', name: 'Filamento sintético', unit: 'kg' } });
  apply({ kind: 'purchase-stock', operation: operation('migration-stock-purchase', 1050, {
    initialPaidMinor: 1050,
    settledOn: eventDate,
    projectId: 'printer-3d',
  }), lot: {
    id: 'migration-stock-lot', itemId: 'migration-filament', operationId: 'migration-stock-purchase',
    quantity: 3000000, costMinor: 1050, acquiredOn: eventDate,
  } });
  apply({ kind: 'consume-stock', id: 'migration-stock-use', itemId: 'migration-filament', quantity: 200000,
    occurredOn: eventDate, projectId: 'printer-3d', loss: false });
  apply({ kind: 'consume-stock', id: 'migration-stock-loss', itemId: 'migration-filament', quantity: 100000,
    occurredOn: eventDate, projectId: null, loss: true });
  apply({ kind: 'create-operation', operation: operation('migration-sale', 2300, {
    title: 'Venda sintética', direction: 'income', projectId: 'printer-3d', categoryId: 'income',
    initialPaidMinor: 2300, settledOn: eventDate,
  }) });
  apply({ kind: 'save-production-cost', cost: {
    id: 'migration-production-cost', title: 'Custo manual sintético', projectId: 'printer-3d',
    saleOperationId: 'migration-sale', amountMinor: 700, occurredOn: eventDate,
  } });
  apply({ kind: 'save-asset', asset: {
    id: 'migration-asset', name: 'Ativo sintético', marketUnitPriceMinor: 1200, valuedOn: eventDate,
    estimatedDividendPerUnitMinor: 45, dividendPeriodMonths: 3, nextDividendOn: '2027-03-10',
  } });
  apply({ kind: 'trade', trade: {
    id: 'migration-investment-trade', assetId: 'migration-asset', kind: 'buy', quantity: 2000000,
    amountMinor: 1000, costBasisMinor: 0, accountId: 'digital', occurredOn: eventDate,
  } });
  apply({ kind: 'trade', trade: {
    id: 'migration-investment-sale', assetId: 'migration-asset', kind: 'sell', quantity: 500000,
    amountMinor: 600, costBasisMinor: 250, accountId: 'digital', occurredOn: today,
  } });
  apply({ kind: 'save-investment-dividend', dividend: {
    id: 'migration-dividend-received', assetId: 'migration-asset', amountMinor: 375,
    receivedOn: today, expectedOn: eventDate, accountId: 'digital',
  } });
  apply({ kind: 'create-operation', operation: operation('migration-tool-purchase', 3000, {
    projectId: 'printer-3d',
  }) });
  apply({ kind: 'save-tool', tool: {
    id: 'migration-tool', name: 'Ferramenta sintética', operationId: 'migration-tool-purchase',
    attributedMinor: 3000, residualMinor: 500, uses: 0,
  } });
  apply({ kind: 'tool-use', toolId: 'migration-tool', count: 3 });

  validateBook(book);
  return book;
}
