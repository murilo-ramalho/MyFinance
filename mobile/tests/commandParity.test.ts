import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import type { CommandContext, FinanceBook, FinanceCommand } from '../src/domain/book.ts';
import { applyFinanceCommand } from '../src/domain/bookCommands.ts';

const fixturePath = resolve(dirname(fileURLToPath(import.meta.url)), '../../android-kotlin/app/src/debug/assets/command-parity-fixture.json');
const fixture = JSON.parse(readFileSync(fixturePath, 'utf8')) as {
  seedBook: FinanceBook;
  steps: { label: string; command: FinanceCommand; context: CommandContext; expectedBook: FinanceBook }[];
  negativeCases: { label: string; command: FinanceCommand; context: CommandContext }[];
};

function persisted(book: FinanceBook): FinanceBook {
  const result = JSON.parse(JSON.stringify(book)) as FinanceBook;
  result.requests.forEach((request) => { request.content = '<normalized-request-content>'; });
  return result;
}

test('SQLCipher command fixture matches TypeScript for each persisted transition', () => {
  assert.equal(fixture.steps.length, 53);
  let book = fixture.seedBook;
  for (const step of fixture.steps) {
    book = JSON.parse(JSON.stringify(applyFinanceCommand(book, step.command, step.context))) as FinanceBook;
    assert.deepEqual(persisted(book), step.expectedBook, step.label);
  }
  assert.equal(new Set(fixture.steps.map((step) => step.command.kind)).size, 43);
});

test('each finance command rejects its negative case without changing the TypeScript book', () => {
  assert.equal(fixture.steps.length, 53);
  let book = fixture.seedBook;
  for (const step of fixture.steps) {
    book = JSON.parse(JSON.stringify(applyFinanceCommand(book, step.command, step.context))) as FinanceBook;
  }

  const commandKinds = new Set(fixture.steps.map((step) => step.command.kind));
  const rejectedKinds = new Set(fixture.negativeCases.map((entry) => entry.command.kind));
  assert.equal(fixture.negativeCases.length, 43);
  assert.deepEqual(rejectedKinds, commandKinds);

  for (const entry of fixture.negativeCases) {
    const before = JSON.stringify(book);
    let error: unknown;
    try { applyFinanceCommand(book, entry.command, entry.context); } catch (caught) { error = caught; }
    assert.ok(error instanceof Error, `${entry.label} should be rejected`);
    assert.equal(JSON.stringify(book), before, `${entry.label} must leave the source book unchanged`);
    assert.equal(book.requests.some((request) => request.id === entry.context.requestId), false, `${entry.label} must not persist a request`);
    assert.equal(book.audit.some((record) => record.requestId === entry.context.requestId), false, `${entry.label} must not append audit`);
  }
});
