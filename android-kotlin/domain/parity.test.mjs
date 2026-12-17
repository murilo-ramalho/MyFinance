import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { parseBrlToMinor, brlInputFromMinor, formatBrl } from '../../mobile/src/domain/money.ts';
import { parseQuantity, formatQuantity, amountForQuantity, roundRatio, allocateMinor } from '../../mobile/src/domain/exact.ts';
import { daysInMonth, parseBrazilianDate } from '../../mobile/src/domain/dates.ts';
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
  const receivedDividend = { ...income, id: 'received-dividend', amountMinor: 275, flowKind: 'investment-dividend' };
  const forecastDividend = { ...forecast, id: 'forecast-dividend', amountMinor: 125, flowKind: 'investment-dividend' };
  const records = [income, expense, overdue, forecast, later, transfer, receivedDividend, forecastDividend];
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

function recurrenceBoundaryScenario() {
  const anchorOn = '9999-12-31';
  const rules = [
    { id: 'boundary-monthly', title: 'Mensal', version: 1, kind: 'monthly', anchorOn, interval: 1, endOn: null, count: null, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 1, direction: 'income', accountId: 'boundary-account', categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null },
    { id: 'boundary-interval', title: 'Intervalo', version: 1, kind: 'interval', anchorOn, interval: 1, endOn: null, count: null, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 1, direction: 'income', accountId: 'boundary-account', categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null },
  ];
  const calendarEndResults = rules.map(rule => {
    const occurrences = expandRecurrence(rule, [], anchorOn, anchorOn);
    const first = occurrences[0] ?? null;
    const excluded = occurrences.find(item => item.key !== `${rule.id}:0`) ?? null;
    const impossibleOverride = { id: `${rule.id}-out-of-range`, ruleId: rule.id, position: 1, action: 'override', date: anchorOn, amountMinor: null, title: null };
    const withImpossibleOverride = expandRecurrence(rule, [impossibleOverride], anchorOn, anchorOn)
      .find(item => item.key !== `${rule.id}:0`) ?? null;
    return `${first?.date ?? 'null'},${excluded?.date ?? 'null'},${withImpossibleOverride?.date ?? 'null'}`;
  }).join(';');

  const longRule = { id: 'boundary-long-monthly', title: 'Mensal longo', version: 1, kind: 'monthly', anchorOn: '0001-01-01', interval: 1, endOn: null, count: null, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 1, direction: 'income', accountId: 'boundary-account', categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null };
  const lastSupportedDate = '9999-12-01';
  const lastCycleKey = `${longRule.id}:119987`;
  const reference = expandRecurrence(longRule, [], lastSupportedDate, '9999-12-31');
  const lastOccurrence = reference[0] ?? null;
  if (lastOccurrence?.position !== 119987 || lastOccurrence.date !== lastSupportedDate) {
    throw new Error(`Long monthly reference did not reach the last civil month: ${JSON.stringify(lastOccurrence)}`);
  }
  const afterLastReference = expandRecurrence(longRule, [], '9999-12-02', '9999-12-31')[0] ?? null;
  const afterSkipReference = reference.find(item => item.key !== lastCycleKey) ?? null;
  const impossibleOverride = { id: `${longRule.id}-out-of-range`, ruleId: longRule.id, position: 119988, action: 'override', date: lastSupportedDate, amountMinor: null, title: null };
  const overrideReference = expandRecurrence(longRule, [impossibleOverride], lastSupportedDate, '9999-12-31')[0] ?? null;
  return `${calendarEndResults};${lastOccurrence.date},${afterLastReference?.date ?? 'null'},${afterSkipReference?.date ?? 'null'},${overrideReference?.date ?? 'null'}`;
}

function recurrenceCompletionBoundaryScenario() {
  const anchorOn = '9999-12-31';
  const base = { title: 'Depois da última data', version: 1, kind: 'after-completion', anchorOn, interval: 1, endOn: null, count: null, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 1, direction: 'income', accountId: 'boundary-account', categoryId: null, projectId: null, completedCount: 1, conditionNote: null };
  const exhausted = { ...base, id: 'completion-exhausted', lastCompletedOn: anchorOn };
  const exhaustedExpansion = expandRecurrence(exhausted, [], anchorOn, anchorOn);
  if (exhaustedExpansion.length !== 0) throw new Error(`Exhausted completion series emitted: ${JSON.stringify(exhaustedExpansion)}`);
  const pending = { ...base, id: 'completion-pending-at-boundary', lastCompletedOn: null, completedCount: 0 };
  const pendingExpansion = expandRecurrence(pending, [], anchorOn, anchorOn)[0] ?? null;
  if (pendingExpansion?.date !== anchorOn) throw new Error(`Valid completion anchor was lost: ${JSON.stringify(pendingExpansion)}`);
  return `empty,null,${pendingExpansion.date},${pendingExpansion.date}`;
}

function recurrenceCompletionPropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const year = 9997 + next(3);
    const month = 1 + next(12);
    const anchorOn = dateText(year, month, 1 + next(daysInMonth(year, month)));
    const interval = 1 + next(36);
    const count = next(3) === 0 ? null : 2 + next(35);
    const completedCount = count === null ? 1 + next(5) : 1 + next(count + 1);
    const id = `completion-property-${seed}-${iteration}`;
    const rule = {
      id, title: `Conclusão ${iteration}`, version: 1, kind: 'after-completion',
      anchorOn, interval, endOn: next(4) === 0 ? anchorOn : null, count,
      shortMonthPolicy: ['last-day', 'skip', 'next-month'][next(3)],
      canceledFrom: next(5) === 0 ? anchorOn : null,
      contractual: false, amountMinor: 1 + next(1_000_000), direction: next(2) === 0 ? 'income' : 'expense',
      accountId: 'completion-property-account', categoryId: null, projectId: null,
      lastCompletedOn: anchorOn, completedCount, conditionNote: null,
    };
    const exceptions = [];
    if (next(3) === 0) {
      const action = next(2) === 0 ? 'skip' : 'override';
      exceptions.push({
        id: `${id}-exception`, ruleId: id, position: completedCount, action,
        date: action === 'override' && next(2) === 0 ? anchorOn : null,
        amountMinor: action === 'override' && next(2) === 0 ? 1 + next(1_000_000) : null,
        title: action === 'override' && next(2) === 0 ? `Exceção ${iteration}` : null,
      });
    }
    const occurrences = expandRecurrence(rule, exceptions, '0001-01-01', '9999-12-31');
    assert.ok(occurrences.length <= 1, `after-completion recurrence emitted multiple cycles ${seed}/${iteration}`);
    const signature = occurrences.map(item => `${item.key},${item.date},${item.amountMinor},${item.title}`).join(';') || 'empty';
    digest.update(`${signature}\n`);
  }
  return digest.digest('hex');
}

function simpleForecastScenario(sameDate) {
  const rule = { id: 'simple', title: 'Venda', version: 1, kind: 'monthly', anchorOn: '2026-01-31', interval: 1, endOn: null, count: 4, shortMonthPolicy: 'last-day', canceledFrom: null, contractual: false, amountMinor: 500, direction: 'income', accountId: null, categoryId: null, projectId: null, lastCompletedOn: null, completedCount: 0, conditionNote: null };
  const m = { id: 'first', title: 'Venda', direction: 'income', moneyType: 'digital', amountMinor: 500, nature: 'realized', currency: 'BRL', occurredOn: '2026-01-31', expectedOn: null, settledOn: sameDate === 'same' ? '2026-01-31' : '2026-02-05', plannedSettlementOn: null, cardId: null, projectId: null };
  rule.simpleTemplate = m;
  const exception = { id: 'change', ruleId: 'simple', position: 1, action: 'override', date: '2026-02-25', amountMinor: 600 };
  return expandRecurrence(rule, [exception], rule.anchorOn, '2026-04-30').filter(o => o.position !== 0 && o.position !== 2).map(o => `recurrence:${o.key},${o.date},${m.settledOn === rule.anchorOn ? o.date : addMonths(m.settledOn, o.position, 'last-day')},${o.amountMinor},FORECAST`).join(';');
}

function propertyRandom(seed) {
  let state = seed >>> 0;
  return (bound) => {
    state = (Math.imul(state, 1664525) + 1013904223) >>> 0;
    return state % bound;
  };
}

function dateText(year, month, day) {
  return `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

function recurrencePropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const year = 2024 + next(5);
    const month = 1 + next(12);
    const anchorOn = dateText(year, month, 1 + next(daysInMonth(year, month)));
    const id = `property-${seed}-${iteration}`;
    const count = 1 + next(12);
    const rule = {
      id, title: `Série ${iteration}`, version: 1,
      kind: next(2) === 0 ? 'monthly' : 'interval', anchorOn,
      interval: 1 + next(3), endOn: next(4) === 0 ? addDays(anchorOn, next(500)) : null,
      count, shortMonthPolicy: ['last-day', 'skip', 'next-month'][next(3)],
      canceledFrom: next(5) === 0 ? addDays(anchorOn, next(500)) : null,
      contractual: false, amountMinor: 1 + next(1_000_000), direction: next(2) === 0 ? 'income' : 'expense',
      accountId: 'property-account', categoryId: null, projectId: null,
      lastCompletedOn: null, completedCount: 0, conditionNote: null,
    };
    const revisions = [];
    const revisedPositions = new Set();
    const revisionCount = next(3);
    for (let index = 0; index < revisionCount; index += 1) {
      const position = next(count);
      if (revisedPositions.has(position)) continue;
      revisedPositions.add(position);
      revisions.push({ fromPosition: position, amountMinor: 1 + next(1_000_000), title: `Revisão ${position}` });
    }
    rule.revisions = revisions;

    const exceptions = [];
    const exceptionPositions = new Set();
    const exceptionCount = next(Math.min(count, 5) + 1);
    for (let index = 0; index < exceptionCount; index += 1) {
      const position = next(count + 2);
      if (exceptionPositions.has(position)) continue;
      exceptionPositions.add(position);
      const action = next(3) === 0 ? 'skip' : 'override';
      exceptions.push({
        id: `${id}-exception-${index}`, ruleId: id, position, action,
        date: action === 'override' && next(3) === 0 ? addDays(anchorOn, next(901) - 450) : null,
        amountMinor: action === 'override' && next(2) === 0 ? 1 + next(1_000_000) : null,
        title: action === 'override' && next(2) === 0 ? `Exceção ${position}` : null,
      });
    }
    // Repeated exceptions must fail closed instead of picking one arbitrarily.
    const duplicateInput = iteration % 19 === 0;
    if (duplicateInput) {
      const duplicate = exceptions[0] ?? {
        id: `${id}-exception-first`, ruleId: id, position: 0, action: 'skip', date: null, amountMinor: null,
      };
      if (exceptions.length === 0) exceptions.push(duplicate);
      exceptions.push({ ...duplicate, id: `${id}-exception-duplicate` });
    }
    // Exceptions belonging to another series must not affect this one.
    exceptions.push({ id: `${id}-unrelated`, ruleId: `${id}-other`, position: 0, action: 'skip', date: null, amountMinor: null });

    let occurrences = null;
    try {
      occurrences = expandRecurrence(rule, exceptions, addDays(anchorOn, -60), addDays(anchorOn, 900));
    } catch {
      assert.equal(duplicateInput, true, `unexpected invalid generated series ${id}`);
    }
    assert.equal(occurrences === null, duplicateInput, `duplicate exception behavior ${id}`);
    const signature = occurrences === null ? 'error' : (() => {
      assert.equal(new Set(occurrences.map(item => item.key)).size, occurrences.length, `duplicate key ${id}`);
      assert.equal(new Set(occurrences.map(item => item.position)).size, occurrences.length, `duplicate position ${id}`);
      assert.ok(occurrences.every(item => item.date >= addDays(anchorOn, -60) && item.date <= addDays(anchorOn, 900)));
      assert.ok(occurrences.every(item => item.amountMinor > 0 && item.title.trim().length > 0));
      assert.ok(occurrences.every((item, index) => index === 0
        || occurrences[index - 1].date < item.date
        || (occurrences[index - 1].date === item.date && occurrences[index - 1].position <= item.position)));
      for (const exception of exceptions.filter(item => item.ruleId === id && item.action === 'skip')) {
        assert.ok(!occurrences.some(item => item.position === exception.position), `skipped position emitted ${id}:${exception.position}`);
      }
      return occurrences.map(item => `${item.key},${item.date},${item.amountMinor},${item.title}`).join(';') || 'empty';
    })();
    digest.update(`${signature}\n`);
  }
  return digest.digest('hex');
}

function makePropertyMovement(id, direction, nature, moneyType, amountMinor, cashDate, flowKind = null) {
  return {
    id, title: id, direction, nature, moneyType, amountMinor, currency: 'BRL',
    occurredOn: nature === 'forecast' ? null : cashDate,
    expectedOn: nature === 'forecast' ? cashDate : null,
    plannedSettlementOn: nature === 'realized' ? null : cashDate,
    settledOn: nature === 'realized' ? cashDate : null,
    occurredTime: null, settledTime: null, cardId: null, projectId: null, flowKind,
  };
}

function cashPropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  const asOf = '2026-10-01';
  const openingMonth = '2026-09';
  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const opening = { month: openingMonth, cash: { digital: next(2_000_001) - 1_000_000, physical: next(2_000_001) - 1_000_000 } };
    const baseline = [];
    const movements = [];
    const baselineCount = 1 + next(5);
    for (let index = 0; index < baselineCount; index += 1) {
      const date = dateText(2026, 8, 1 + next(28));
      const original = makePropertyMovement(`base-${iteration}-${index}`, next(2) ? 'income' : 'expense', 'realized', next(2) ? 'digital' : 'physical', 1 + next(1_000_000), date);
      baseline.push(original);
      movements.push({ ...original, amountMinor: 1 + next(1_000_000) });
    }
    const movementCount = 4 + next(15);
    for (let index = 0; index < movementCount; index += 1) {
      const type = next(10);
      const yearMonth = ['2026-08', '2026-09', '2026-10', '2026-11'][next(4)];
      const date = `${yearMonth}-${String(1 + next(28)).padStart(2, '0')}`;
      const amount = 1 + next(1_000_000);
      if (type === 0) {
        const flowDate = ['2026-10', '2026-11'][next(2)] + `-${String(1 + next(28)).padStart(2, '0')}`;
        const expense = makePropertyMovement(`transfer-out-${iteration}-${index}`, 'expense', 'realized', 'digital', amount, flowDate, 'transfer');
        const income = makePropertyMovement(`transfer-in-${iteration}-${index}`, 'income', 'realized', 'physical', amount, flowDate, 'transfer');
        movements.push(expense, income);
        continue;
      }
      const nature = ['realized', 'commitment', 'forecast'][next(3)];
      movements.push(makePropertyMovement(
        `flow-${iteration}-${index}`, next(2) ? 'income' : 'expense', nature,
        next(2) ? 'digital' : 'physical', amount, date,
      ));
    }

    const summaries = projectCashMonths(movements, baseline, opening, asOf, '2026-11');
    assert.equal(summaries.length, 2);
    let expectedOpening = opening.cash.digital + opening.cash.physical;
    for (const movement of movements) {
      if (movement.nature !== 'realized' || movement.settledOn >= asOf) continue;
      expectedOpening += movement.amountMinor * (movement.direction === 'income' ? 1 : -1);
    }
    for (const movement of baseline) {
      if (movement.nature !== 'realized' || movement.settledOn >= openingMonth) continue;
      expectedOpening -= movement.amountMinor * (movement.direction === 'income' ? 1 : -1);
    }
    for (const [monthIndex, summary] of summaries.entries()) {
      const month = monthIndex === 0 ? '2026-10' : '2026-11';
      assert.equal(summary.openingBalanceMinor, expectedOpening, `month opening ${seed}/${iteration}/${month}`);
      let monthNet = 0;
      let inflow = 0;
      let outflow = 0;
      const bucketTotals = new Map();
      const dailyNet = new Map();
      for (const movement of movements) {
        let cashDate = movement.settledOn ?? movement.plannedSettlementOn;
        if (movement.nature !== 'realized' && cashDate < asOf) cashDate = asOf;
        if (!cashDate.startsWith(`${month}-`)) continue;
        const signed = movement.amountMinor * (movement.direction === 'income' ? 1 : -1);
        monthNet += signed;
        dailyNet.set(cashDate, (dailyNet.get(cashDate) ?? 0) + signed);
        if (movement.flowKind !== 'transfer') {
          if (movement.direction === 'income') inflow += movement.amountMinor;
          else outflow += movement.amountMinor;
          const bucket = `${movement.direction}:${movement.nature}`;
          bucketTotals.set(bucket, (bucketTotals.get(bucket) ?? 0) + movement.amountMinor);
        }
      }
      assert.equal(summary.inflowMinor, inflow);
      assert.equal(summary.outflowMinor, outflow);
      for (const [key, field] of [
        ['income:realized', 'realizedInflowMinor'], ['income:commitment', 'committedInflowMinor'],
        ['income:forecast', 'forecastInflowMinor'], ['expense:realized', 'realizedOutflowMinor'],
        ['expense:commitment', 'committedOutflowMinor'], ['expense:forecast', 'forecastOutflowMinor'],
      ]) assert.equal(summary[field], bucketTotals.get(key) ?? 0, `${field} ${seed}/${iteration}/${month}`);
      expectedOpening += monthNet;
      assert.equal(summary.closingBalanceMinor, expectedOpening, `month close ${seed}/${iteration}/${month}`);
      let running = summary.openingBalanceMinor;
      let lowest = running;
      let lowestOn = `${month}-01`;
      for (const [date, flow] of [...dailyNet.entries()].sort(([a], [b]) => a.localeCompare(b))) {
        running += flow;
        if (running < lowest) { lowest = running; lowestOn = date; }
      }
      assert.equal(summary.lowestBalanceMinor, lowest, `daily low ${seed}/${iteration}/${month}`);
      assert.equal(summary.lowestBalanceOn, lowestOn, `daily low date ${seed}/${iteration}/${month}`);
      assert.equal(summary.lowestBalanceTime, null);
      digest.update(`${[summary.month, summary.openingBalanceMinor, summary.inflowMinor, summary.outflowMinor,
        summary.realizedInflowMinor, summary.committedInflowMinor, summary.forecastInflowMinor,
        summary.realizedOutflowMinor, summary.committedOutflowMinor, summary.forecastOutflowMinor,
        summary.closingBalanceMinor, summary.lowestBalanceMinor, summary.lowestBalanceOn].join(',')}\n`);
    }
  }
  return digest.digest('hex');
}

function allocationPropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const total = next(4) === 0
      ? Number.MAX_SAFE_INTEGER - next(1201)
      : 1 + next(1_000_000);
    const maxCount = Math.min(total, 1200);
    const count = [1, maxCount, 1 + next(maxCount)][next(3)];
    const parts = allocateMinor(total, count);
    assert.deepEqual(allocateMinor(total, count), parts, `allocation is deterministic ${seed}/${iteration}`);
    assert.equal(parts.length, count, `allocation count ${seed}/${iteration}`);
    assert.ok(parts.every(part => Number.isSafeInteger(part) && part > 0), `positive safe parts ${seed}/${iteration}`);

    const exactTotal = parts.reduce((sum, part) => sum + BigInt(part), 0n);
    assert.equal(exactTotal, BigInt(total), `allocation sum ${seed}/${iteration}`);
    const quotient = BigInt(total) / BigInt(count);
    const remainder = BigInt(total) % BigInt(count);
    parts.forEach((part, index) => {
      const expected = quotient + (BigInt(index) < remainder ? 1n : 0n);
      assert.equal(BigInt(part), expected, `allocation remainder order ${seed}/${iteration}/${index}`);
    });
    digest.update(`${total},${count},${parts.join(',')}\n`);
  }
  return digest.digest('hex');
}

function exactPropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  const maxSafe = BigInt(Number.MAX_SAFE_INTEGER);
  const randomSafe = () => BigInt(next(2 ** 26)) * (1n << 27n) + BigInt(next(2 ** 27));
  const roundedEven = (numerator, denominator) => {
    const negative = numerator < 0n;
    const absolute = negative ? -numerator : numerator;
    let quotient = absolute / denominator;
    const remainder = absolute % denominator;
    if (2n * remainder > denominator || (2n * remainder === denominator && quotient % 2n !== 0n)) quotient += 1n;
    return negative ? -quotient : quotient;
  };

  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const minor = randomSafe() % maxSafe + 1n;
    const moneyInput = brlInputFromMinor(Number(minor));
    assert.equal(parseBrlToMinor(moneyInput), Number(minor), `money round-trip ${seed}/${iteration}`);

    const randomDisplayMinor = iteration % 2 === 0 ? Number(minor) : -Number(minor);
    const randomDisplay = formatBrl(randomDisplayMinor);
    const boundaryMinor = Number(maxSafe - BigInt(iteration % 1000));
    const boundaryDisplayMinor = iteration % 2 === 0 ? boundaryMinor : -boundaryMinor;
    const boundaryDisplay = formatBrl(boundaryDisplayMinor);

    const quantity = randomSafe() % maxSafe + 1n;
    const quantityInput = formatQuantity(Number(quantity));
    assert.equal(parseQuantity(quantityInput), Number(quantity), `quantity round-trip ${seed}/${iteration}`);

    const scaledQuantity = 1 + next(1_000_000);
    const unitPrice = randomSafe() % maxSafe + 1n;
    const exactProduct = BigInt(scaledQuantity) * unitPrice;
    const quotient = exactProduct / 1_000_000n;
    const remainder = exactProduct % 1_000_000n;
    const expectedAmount = quotient + (2n * remainder > 1_000_000n
      || (2n * remainder === 1_000_000n && quotient % 2n !== 0n) ? 1n : 0n);
    const amount = amountForQuantity(scaledQuantity, Number(unitPrice));
    assert.equal(BigInt(amount), expectedAmount, `quantity amount ${seed}/${iteration}`);

    const denominator = iteration % 4 === 0 ? 2 * (1 + next(500_000)) : 1 + next(1_000_000);
    const divisor = BigInt(denominator);
    const quotientLimit = maxSafe / divisor;
    const ratioQuotient = randomSafe() % (quotientLimit / 2n) * 2n + (iteration % 8 === 4 ? 1n : 0n);
    const ratioRemainder = iteration % 4 === 0 ? divisor / 2n : BigInt(next(denominator));
    const unsignedNumerator = ratioQuotient * divisor + ratioRemainder;
    const numerator = next(2) === 0 ? -unsignedNumerator : unsignedNumerator;
    const rounded = roundRatio(numerator, divisor);
    assert.equal(BigInt(rounded), roundedEven(numerator, divisor), `ties-to-even ${seed}/${iteration}`);
    assert.equal(roundRatio(-numerator, divisor), -rounded, `rounding symmetry ${seed}/${iteration}`);

    digest.update(`${minor},${moneyInput},${randomDisplayMinor},${randomDisplay},${boundaryDisplayMinor},${boundaryDisplay},${quantity},${quantityInput},${scaledQuantity},${unitPrice},${amount},${numerator},${denominator},${rounded}\n`);
  }
  return digest.digest('hex');
}

function expectedDaysInMonth(year, month) {
  if (month === 2) return year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0) ? 29 : 28;
  return [4, 6, 9, 11].includes(month) ? 30 : 31;
}

function shiftCivilDate(date, delta) {
  let [year, month, day] = date.split('-').map(Number);
  const direction = delta < 0 ? -1 : 1;
  for (let remaining = Math.abs(delta); remaining > 0; remaining -= 1) {
    day += direction;
    if (direction > 0 && day > expectedDaysInMonth(year, month)) {
      day = 1;
      month += 1;
      if (month > 12) { month = 1; year += 1; }
    } else if (direction < 0 && day < 1) {
      month -= 1;
      if (month < 1) { month = 12; year -= 1; }
      day = expectedDaysInMonth(year, month);
    }
  }
  return dateText(year, month, day);
}

function calendarPropertyScenario(seed, iterations) {
  const next = propertyRandom(seed);
  const digest = createHash('sha256');
  const policies = ['last-day', 'skip', 'next-month'];
  for (let iteration = 0; iteration < iterations; iteration += 1) {
    const year = iteration === 0 ? 1 : iteration === 1 ? 9999 : 2 + next(9997);
    const month = 1 + next(12);
    const day = 1 + next(expectedDaysInMonth(year, month));
    const date = dateText(year, month, day);
    const monthText = date.slice(0, 7);
    const brazilian = `${String(day).padStart(2, '0')}/${String(month).padStart(2, '0')}/${String(year).padStart(4, '0')}`;
    assert.equal(daysInMonth(year, month), expectedDaysInMonth(year, month), `month length ${seed}/${iteration}`);
    assert.equal(parseBrazilianDate(brazilian), date, `civil date parse ${seed}/${iteration}`);

    const sourceMonthIndex = (year - 1) * 12 + month - 1;
    const targetMonthIndex = next(119_987);
    const offset = targetMonthIndex - sourceMonthIndex;
    const targetYear = Math.floor(targetMonthIndex / 12) + 1;
    const targetMonth = targetMonthIndex % 12 + 1;
    const expectedMonth = dateText(targetYear, targetMonth, 1).slice(0, 7);
    assert.equal(monthAtOffset(monthText, offset), expectedMonth, `month offset ${seed}/${iteration}`);

    const policy = policies[next(policies.length)];
    const targetLastDay = expectedDaysInMonth(targetYear, targetMonth);
    const expectedMonthlyDate = day <= targetLastDay ? dateText(targetYear, targetMonth, day)
      : policy === 'skip' ? null
        : policy === 'last-day' ? dateText(targetYear, targetMonth, targetLastDay)
          : dateText(Math.floor((targetMonthIndex + 1) / 12) + 1, (targetMonthIndex + 1) % 12 + 1, 1);
    assert.equal(addMonths(date, offset, policy), expectedMonthlyDate, `monthly date ${seed}/${iteration}`);

    let delta = next(721) - 360;
    if (year === 1) delta = Math.abs(delta);
    if (year === 9999) delta = -Math.abs(delta);
    const expectedShift = shiftCivilDate(date, delta);
    assert.equal(addDays(date, delta), expectedShift, `daily date ${seed}/${iteration}`);
    digest.update(`${date},${brazilian},${expectedMonth},${offset},${policy},${expectedMonthlyDate ?? 'null'},${delta},${expectedShift}\n`);
  }
  return digest.digest('hex');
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
  const recurrencePropertySeeds = [1, 42, 24301];
  const recurrencePropertyIterations = 200;
  const recurrenceCompletionPropertyIterations = 100;
  const cashPropertySeeds = [1, 42, 24301];
  const cashPropertyIterations = 100;
  const allocationPropertySeeds = [1, 42, 24301];
  const allocationPropertyIterations = 200;
  const exactPropertySeeds = [1, 42, 24301];
  const exactPropertyIterations = 1000;
  const calendarPropertySeeds = [1, 42, 24301];
  const calendarPropertyIterations = 1000;
  const add = (operation, values, reference, allowError = true) => {
    for (const args of values) {
      let expected;
      if (allowError) {
        try { expected = reference(...args); } catch { expected = 'error'; }
      } else expected = reference(...args);
      cases.push({ input: [operation, ...args].join('\t'), expected: expected == null ? 'null' : String(expected) });
    }
  };
    add('money', ['1.234,56', '25', '0,05', ' 1.234.567,8 ', '1,234.56', '12,345', '1.23', '-3,00', '0', '1.00,00', '90071992547409,91', '90071992547409,92', ''].map(x => [x]), parseBrlToMinor);
    const numbers = [0, 1, 5, 50, 123456, -50, Number.MAX_SAFE_INTEGER, -Number.MAX_SAFE_INTEGER];
    add('format', numbers.map(x => [x]), formatBrl);
    add('input', numbers.map(x => [x]), brlInputFromMinor);
    add('quantity', ['0', '0,000001', '1', '123,450001', '1.1234567', '-1', '9007199254,740991', '9007199254,740992'].map(x => [x]), parseQuantity);
    add('formatQuantity', numbers.map(x => [x]), formatQuantity);
    add('amount', [[1, 1], [500000, 1], [1500000, 1], [2500000, 1], [1000000, Number.MAX_SAFE_INTEGER], [Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER], [0, 1]], amountForQuantity);
    add('round', [...[-7, -5, -3, -1, 0, 1, 3, 5, 7].map(x => [x, 2]), [1, 0], [1, -1], [BigInt(Number.MAX_SAFE_INTEGER + 1) * 2n, 2]], (n, d) => roundRatio(BigInt(n), BigInt(d)));
    add('allocate', [[10, 3], [4, 4], [1, 2], [1200, 1200], [1201, 1201], [0, 1], [-1, 1], [1, 0], [1, -1], [2000, 1201], [Number.MAX_SAFE_INTEGER + 1, 1]], allocateMinor);
    add('date', ['23/10/2026', '31/02/2026', '29/02/2024', '29/02/1900', '29/02/2000', '01/01/0001', '01/01/0000', ''].map(x => [x]), parseBrazilianDate);
    add('month', [['2026-12', 1], ['2024-01', -1], ['0001-01', -1], ['9999-12', 1], ['0000-01', 0], ['2026-13', 0]], monthAtOffset);
    add('projection', ['timed', 'untimed', 'retroactive', 'retroactive-1', 'retroactive-100', 'retroactive-1000', 'retroactive-1000000', 'overflow', 'invalid-date', 'invalid-state', 'invalid-card', 'invalid-time'].map(x => [x]), projectionScenario);
    add('planning', ['cash', 'cash-wrong-month', 'annual', 'annual-wrong-year', 'conservative', 'expected', 'invalid-horizon', 'overflow'].map(x => [x]), planningScenario);
    add('recurrence', ['monthly', 'skip-month', 'next-month', 'end', 'cancel', 'contract', 'interval', 'completion', 'condition', 'revision', 'skip', 'duplicate', 'override', 'move-earlier'].map(x => [x]), recurrenceScenario);
    add('recurrence-next-boundary', [[]], recurrenceBoundaryScenario);
    add('recurrence-completion-boundary', [[]], recurrenceCompletionBoundaryScenario);
    add('addMonths', [['2024-01-31', 1, 'LAST_DAY'], ['2025-01-31', 1, 'SKIP'], ['2025-01-31', 1, 'NEXT_MONTH'], ['2026-03-31', -1, 'LAST_DAY'], ['9999-12-31', 1, 'LAST_DAY'] ], (date, offset, policy) => addMonths(date, offset, { LAST_DAY: 'last-day', SKIP: 'skip', NEXT_MONTH: 'next-month' }[policy]));
    add('addDays', [['2024-02-28', 1], ['2026-01-01', -1], ['0001-01-01', -1], ['9999-12-31', 1]], addDays);
    add('simpleForecast', [['same'], ['different']], simpleForecastScenario);
    add('recurrence-property', recurrencePropertySeeds.map(seed => [seed, recurrencePropertyIterations]), recurrencePropertyScenario, false);
    add('recurrence-completion-property', recurrencePropertySeeds.map(seed => [seed, recurrenceCompletionPropertyIterations]), recurrenceCompletionPropertyScenario, false);
    add('cash-property', cashPropertySeeds.map(seed => [seed, cashPropertyIterations]), cashPropertyScenario, false);
    add('allocate-property', allocationPropertySeeds.map(seed => [seed, allocationPropertyIterations]), allocationPropertyScenario, false);
    add('exact-property', exactPropertySeeds.map(seed => [seed, exactPropertyIterations]), exactPropertyScenario, false);
    add('calendar-property', calendarPropertySeeds.map(seed => [seed, calendarPropertyIterations]), calendarPropertyScenario, false);
  if (process.argv[2] === 'generate') {
    writeFileSync(process.argv[3], cases.map(x => x.input).join('\n') + '\n');
  } else if (process.argv[2] === 'verify') {
    const output = readFileSync(process.argv[3], 'utf8').trimEnd().split('\n');
    assert.equal(output.length, cases.length);
    cases.forEach((entry, index) => assert.equal(output[index], entry.expected, entry.input));
    console.log(`${cases.length} Kotlin/TypeScript parity cases passed (${exactPropertySeeds.length * exactPropertyIterations} generated money/formatting/quantity/rounding cases, ${calendarPropertySeeds.length * calendarPropertyIterations} generated calendar cases, ${allocationPropertySeeds.length * allocationPropertyIterations} generated installment allocations, ${recurrencePropertySeeds.length * recurrencePropertyIterations} generated series, ${recurrencePropertySeeds.length * recurrenceCompletionPropertyIterations} after-completion rules and ${recurrencePropertySeeds.length * recurrencePropertyIterations * 3 + recurrencePropertySeeds.length * recurrenceCompletionPropertyIterations * 3} next-occurrence comparisons and ${cashPropertySeeds.length * cashPropertyIterations} generated cash ledgers)`);
  } else throw new Error('Use generate or verify followed by a file path');
}
