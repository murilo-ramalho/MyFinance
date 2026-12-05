import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { parseBrlToMinor, brlInputFromMinor, formatBrl } from '../../mobile/src/domain/money.ts';
import { parseQuantity, formatQuantity, amountForQuantity, roundRatio, allocateMinor } from '../../mobile/src/domain/exact.ts';
import { parseBrazilianDate } from '../../mobile/src/domain/dates.ts';
import { monthAtOffset, summarizeMonth, currentCashByType, estimateSafeToSpend, projectAnnualIncome } from '../../mobile/src/domain/movements.ts';
import { projectCashMonths } from '../../mobile/src/domain/projections.ts';
import { addDays, addMonths, expandRecurrence } from '../../mobile/src/domain/recurrences.ts';

function planningScenario(name) {
  const income = { id: 'in', title: 'Receita', direction: 'income', moneyType: 'digital', amountMinor: 800, nature: 'realized', settledOn: '2026-10-03', occurredOn: null, expectedOn: null, plannedSettlementOn: null, currency: 'BRL', cardId: null, projectId: null };
  const expense = { ...income, id: 'out', title: 'Despesa', direction: 'expense', moneyType: 'physical', amountMinor: 400, settledOn: '2026-10-04' };
  const overdue = { ...income, id: 'late', title: 'Atraso', direction: 'expense', amountMinor: 700, nature: 'commitment', settledOn: null, plannedSettlementOn: '2026-09-10' };
  const forecast = { ...overdue, id: 'next', title: 'Previsão', direction: 'income', amountMinor: 1000, nature: 'forecast', plannedSettlementOn: '2026-10-20' };
  const later = { ...overdue, id: 'later', title: 'Obrigação', amountMinor: 600, plannedSettlementOn: '2026-10-25' };
  const transfer = { ...income, id: 'transfer', amountMinor: 300, flowKind: 'transfer' };
  const records = [income, expense, overdue, forecast, later, transfer];
  if (name.startsWith('cash')) { const c = currentCashByType(records, name === 'cash' ? '2026-10' : '2026-09', '2026-10-15', { digital: 100, physical: 200 }); return `${c.digital},${c.physical}`; }
  if (name.startsWith('annual')) return projectAnnualIncome(records, name === 'annual' ? 2026 : 2025, '2026-10-15');
  const s = estimateSafeToSpend(records, { openingBalanceMinor: 1000, asOf: '2026-10-15', horizonDate: name === 'invalid-horizon' ? '2026-10-01' : '2026-10-31', protectedMinor: name === 'overflow' ? Number.MAX_SAFE_INTEGER : 500, cushionMinor: 200, scenario: name === 'expected' ? 'expected' : 'conservative' });
  return `${s.currentCashMinor},${s.lowestProjectedBalanceMinor},${s.lowestBalanceOn},${s.firstInsufficientOn ?? 'null'},${s.spendableMinor}`;
}

function recurrenceScenario(name) {
  const original = { id: 'series', title: 'Conta', version: 1, kind: 'monthly', anchorOn: '2026-01-31', interval: 1, endOn: null, count: 4, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 100, direction: 'expense', accountId: 'bank', categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null };
  const changes = { 'skip-month': { shortMonthPolicy: 'skip' }, 'next-month': { shortMonthPolicy: 'next-month' }, end: { endOn: '2026-03-31' }, cancel: { canceledFrom: '2026-03-31' }, contract: { contractual: true }, interval: { kind: 'interval', interval: 15 }, completion: { kind: 'after-completion', lastCompletedOn: '2026-02-28', completedCount: 1 }, condition: { kind: 'condition', conditionNote: 'Quando necessário' }, revision: { revisions: [{ fromPosition: 2, amountMinor: 250, title: 'Novo' }] } };
  const rule = { ...original, ...changes[name] };
  const exception = { id: 'e', ruleId: 'series', position: 1, action: 'skip', date: null, amountMinor: null };
  const exceptions = name === 'skip' || name === 'contract' ? [exception] : name === 'duplicate' ? [exception, exception] : name === 'override' ? [{ ...exception, action: 'override', date: '2026-04-01', amountMinor: 300, title: 'Mudou' }] : name === 'move-earlier' ? [{ ...exception, position: 3, action: 'override', date: '2026-02-01' }] : [];
  return expandRecurrence(rule, exceptions, '2026-01-01', '2026-06-30').map(o => `${o.key},${o.date},${o.amountMinor},${o.title}`).join(';') || 'empty';
}

function simpleForecastScenario(sameDate) {
  const rule = { id: 'simple', title: 'Venda', version: 1, kind: 'monthly', anchorOn: '2026-01-31', interval: 1, endOn: null, count: 4, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 500, direction: 'income', accountId: null, categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null };
  const m = { id: 'first', title: 'Venda', direction: 'income', moneyType: 'digital', amountMinor: 500, nature: 'realized', currency: 'BRL', occurredOn: '2026-01-31', expectedOn: null, settledOn: sameDate === 'same' ? '2026-01-31' : '2026-02-05', plannedSettlementOn: null, cardId: null, projectId: null };
  rule.simpleTemplate = m;
  const exception = { id: 'change', ruleId: 'simple', position: 1, action: 'override', date: '2026-02-25', amountMinor: 600 };
  return expandRecurrence(rule, [exception], rule.anchorOn, '2026-04-30').filter(o => o.position !== 0 && o.position !== 2).map(o => `recurrence:${o.key},${o.date},${m.settledOn === rule.anchorOn ? o.date : addMonths(m.settledOn, o.position, 'last-day')},${o.amountMinor},FORECAST`).join(';');
}

function projectionScenario(name) {
  const income = { id: 'income', title: 'Receita', currency: 'BRL', direction: 'income', moneyType: 'digital', amountMinor: 1000, nature: 'realized', cardId: null, projectId: null, occurredOn: '2026-09-01', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-10-02', settledTime: '12:00' };
  const expense = { ...income, id: 'expense', title: 'Despesa', direction: 'expense', moneyType: 'physical', amountMinor: 1200, occurredOn: '2026-09-03', settledTime: '08:00' };
  const pending = { ...income, id: 'pending', title: 'Pendente', direction: 'expense', amountMinor: 500, nature: 'commitment', settledOn: null, settledTime: null, plannedSettlementOn: '2026-09-15' };
  const forecast = { ...pending, id: 'forecast', title: 'Previsto', direction: 'income', amountMinor: 200, nature: 'forecast', occurredOn: null, expectedOn: '2026-11-30', plannedSettlementOn: '2026-11-30' };
  const transferOut = { ...income, id: 'transfer-out', title: 'Transferência', direction: 'expense', amountMinor: 50, occurredOn: null, settledOn: '2026-10-03', settledTime: null, flowKind: 'transfer' };
  const transferIn = { ...transferOut, id: 'transfer-in', direction: 'income', moneyType: 'physical' };
  const old = { ...expense, id: 'old', amountMinor: 100, settledOn: '2026-09-01', settledTime: null };
  const edited = { ...old, amountMinor: Number(name.split('-')[1]) || 300 };
  const invalid = { 'invalid-date': { ...income, settledOn: '2026-02-30' }, 'invalid-state': { ...pending, settledOn: '2026-10-02' }, 'invalid-card': { ...income, cardId: 'card' }, 'invalid-time': { ...income, settledTime: '24:00' } };
  const records = name === 'timed' ? [income, expense] : name === 'untimed' ? [income, { ...expense, settledTime: null }] : name === 'overflow' ? [{ ...income, amountMinor: Number.MAX_SAFE_INTEGER }] : invalid[name] ? [invalid[name]] : [income, expense, pending, forecast, transferOut, transferIn, edited];
  const results = name.startsWith('retroactive') ? projectCashMonths(records, [old], { month: '2026-10', cash: { digital: 800, physical: 100 } }, '2026-10-15', '2026-11') : [summarizeMonth(records, '2026-10', name === 'overflow' ? 1 : 900)];
  return results.map(s => [s.openingBalanceMinor, s.inflowMinor, s.outflowMinor, s.realizedInflowMinor, s.committedInflowMinor, s.forecastInflowMinor, s.realizedOutflowMinor, s.committedOutflowMinor, s.forecastOutflowMinor, s.closingBalanceMinor, s.lowestBalanceMinor, s.lowestBalanceOn, s.lowestBalanceTime ?? 'null'].join(',')).join(';');
}

{
  const cases = [];
  const add = (operation, values, reference) => {
    for (const args of values) {
      let expected;
      try { expected = reference(...args); } catch { expected = 'error'; }
      cases.push({ input: [operation, ...args].join('\t'), expected: expected == null ? 'null' : String(expected) });
    }
  };
    add('money', ['1.234,56', '25', '0,05', ' 1.234.567,8 ', '1,234.56', '12,345', '1.23', '-3,00', '0', '1.00,00', '90071992547409,91', '90071992547409,92', ''].map(x => [x]), parseBrlToMinor);
    const numbers = [0, 1, 5, 50, 123456, -50, Number.MAX_SAFE_INTEGER, -Number.MAX_SAFE_INTEGER];
    // Intl formats max-safe centavos through a binary floating-point division and
    // loses one cent. Kotlin deliberately displays the stored integer exactly.
    add('format', numbers.map(x => [x]), n => Math.abs(n) === Number.MAX_SAFE_INTEGER
      ? `${n < 0 ? '-' : ''}R$\u00a090.071.992.547.409,91` : formatBrl(n));
    add('input', numbers.map(x => [x]), brlInputFromMinor);
    add('quantity', ['0', '0,000001', '1', '123,450001', '1.1234567', '-1', '9007199254,740991', '9007199254,740992'].map(x => [x]), parseQuantity);
    add('formatQuantity', numbers.map(x => [x]), formatQuantity);
    add('amount', [[1, 1], [500000, 1], [1500000, 1], [2500000, 1], [1000000, Number.MAX_SAFE_INTEGER], [Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER], [0, 1]], amountForQuantity);
    add('round', [-7, -5, -3, -1, 0, 1, 3, 5, 7].map(x => [x, 2]), (n, d) => roundRatio(BigInt(n), BigInt(d)));
    add('allocate', [[10, 3], [4, 4], [1, 2], [1200, 1200], [1201, 1201], [0, 1]], allocateMinor);
    add('date', ['23/10/2026', '31/02/2026', '29/02/2024', '29/02/1900', '29/02/2000', '01/01/0001', '01/01/0000', ''].map(x => [x]), parseBrazilianDate);
    add('month', [['2026-12', 1], ['2024-01', -1], ['0001-01', -1], ['9999-12', 1], ['0000-01', 0], ['2026-13', 0]], monthAtOffset);
    add('projection', ['timed', 'untimed', 'retroactive', 'retroactive-1', 'retroactive-100', 'retroactive-1000', 'retroactive-1000000', 'overflow', 'invalid-date', 'invalid-state', 'invalid-card', 'invalid-time'].map(x => [x]), projectionScenario);
    add('planning', ['cash', 'cash-wrong-month', 'annual', 'annual-wrong-year', 'conservative', 'expected', 'invalid-horizon', 'overflow'].map(x => [x]), planningScenario);
    add('recurrence', ['monthly', 'skip-month', 'next-month', 'end', 'cancel', 'contract', 'interval', 'completion', 'condition', 'revision', 'skip', 'duplicate', 'override', 'move-earlier'].map(x => [x]), recurrenceScenario);
    add('addMonths', [['2024-01-31', 1, 'LAST_DAY'], ['2025-01-31', 1, 'SKIP'], ['2025-01-31', 1, 'NEXT_MONTH'], ['2026-03-31', -1, 'LAST_DAY'], ['9999-12-31', 1, 'LAST_DAY'] ], (date, offset, policy) => addMonths(date, offset, { LAST_DAY: 'last-day', SKIP: 'skip', NEXT_MONTH: 'next-month' }[policy]));
    add('addDays', [['2024-02-28', 1], ['2026-01-01', -1], ['0001-01-01', -1], ['9999-12-31', 1]], addDays);
    add('simpleForecast', [['same'], ['different']], simpleForecastScenario);
  if (process.argv[2] === 'generate') {
    writeFileSync(process.argv[3], cases.map(x => x.input).join('\n') + '\n');
  } else if (process.argv[2] === 'verify') {
    const output = readFileSync(process.argv[3], 'utf8').trimEnd().split('\n');
    assert.equal(output.length, cases.length);
    cases.forEach((entry, index) => assert.equal(output[index], entry.expected, entry.input));
    console.log(`${cases.length} Kotlin/TypeScript parity cases passed`);
  } else throw new Error('Use generate or verify followed by a file path');
}
