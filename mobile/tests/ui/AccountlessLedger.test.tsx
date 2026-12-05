import { fireEvent, render, screen } from '@testing-library/react-native';
import App from '../../App';
import { FinanceStore } from '../../src/application/financeStore';
import { emptyBook } from '../../src/domain/book';
import { formatBrl } from '../../src/domain/money';

jest.mock('../../src/platform/deviceDate', () => ({ deviceToday: () => '2026-10-25' }));

test('a new local ledger accepts income and expense movements without a financial account', async () => {
  const store = new FinanceStore(emptyBook('2026-10'));
  await render(<App store={store} />);
  expect(screen.getByText('Seu histórico está vazio')).toBeTruthy();
  expect(screen.getByTestId('closing-balance-2026-10').props.children).toBe(formatBrl(0));

  await fireEvent.press(screen.getByTestId('add-movement-button'));
  await fireEvent(screen.getByTestId('movement-form-modal'), 'show');
  await fireEvent.press(screen.getByTestId('movement-details-toggle'));
  expect(screen.queryByLabelText('Conta individual (opcional)')).toBeNull();
  await fireEvent.changeText(screen.getByLabelText('Descrição'), 'Entrada manual');
  await fireEvent.changeText(screen.getByLabelText('Valor em reais'), '120,00');
  await fireEvent.press(screen.getByTestId('movement-option-entrada'));
  await fireEvent.press(screen.getByTestId('movement-save-button'));

  expect(store.snapshot().accounts).toEqual([]);
  expect(store.snapshot().movements[0].accountId).toBeUndefined();
  await fireEvent.press(screen.getByTestId('tab-home'));
  expect(screen.getByTestId('closing-balance-2026-10').props.children).toBe(formatBrl(12000));

  await fireEvent.press(screen.getByTestId('add-movement-button'));
  await fireEvent(screen.getByTestId('movement-form-modal'), 'show');
  await fireEvent.changeText(screen.getByLabelText('Descrição'), 'Saída manual');
  await fireEvent.changeText(screen.getByLabelText('Valor em reais'), '35,50');
  await fireEvent.press(screen.getByTestId('movement-save-button'));

  expect(store.snapshot().accounts).toEqual([]);
  expect(store.snapshot().movements.every((entry) => entry.accountId === undefined)).toBe(true);
  await fireEvent.press(screen.getByTestId('tab-home'));
  expect(screen.getByTestId('closing-balance-2026-10').props.children).toBe(formatBrl(8450));

  await fireEvent.press(screen.getByTestId('tab-workspace'));
  await fireEvent.press(screen.getByTestId('workspace-panel-picker'));
  await fireEvent.press(screen.getByTestId('workspace-accounts'));
  await fireEvent.press(screen.getByLabelText('Nova reserva'));
  expect(screen.getByLabelText('Conta individual (opcional): Caixa geral')).toBeTruthy();
  await fireEvent.changeText(screen.getByLabelText('Nome da reserva'), 'Guardar');
  await fireEvent.changeText(screen.getByLabelText('Valor reservado'), '20,00');
  await fireEvent.press(screen.getByTestId('record-editor-save'));

  expect(store.snapshot().accounts).toEqual([]);
  expect(store.snapshot().reserves[0].accountId).toBeUndefined();
  expect(screen.getByText('R$ 20,00 protegidos no caixa geral')).toBeTruthy();
});

test('a monthly series can end in the selected month without creating an account', async () => {
  const store = new FinanceStore(emptyBook('2026-10'));
  await render(<App store={store} />);
  await fireEvent.press(screen.getByTestId('add-movement-button'));
  await fireEvent(screen.getByTestId('movement-form-modal'), 'show');
  await fireEvent.changeText(screen.getByLabelText('Descrição'), 'Mensalidade');
  await fireEvent.changeText(screen.getByLabelText('Valor em reais'), '10,00');
  await fireEvent.press(screen.getByTestId('movement-option-até-um-mês'));
  await fireEvent.press(screen.getByTestId('movement-option-+12'));
  await fireEvent.press(screen.getByTestId('movement-option-+12'));
  await fireEvent.press(screen.getByTestId('movement-option-+12'));
  expect(screen.getByLabelText('Mês final da repetição').props.children.join('')).toContain('36 meses');
  await fireEvent.press(screen.getByTestId('movement-save-button'));
  expect(store.snapshot().accounts).toHaveLength(0);
  expect(store.snapshot().movements).toHaveLength(1);
  expect(store.snapshot().recurrenceRules[0].count).toBe(36);
  expect(store.list('2029-12-31')).toHaveLength(36);
  expect(store.list('2029-12-31').filter((entry) => entry.nature === 'realized')).toHaveLength(1);
});

test('next-month repetition opens and edits only that projected occurrence', async () => {
  const store = new FinanceStore(emptyBook('2026-10'));
  await render(<App store={store} />);
  await fireEvent.press(screen.getByTestId('add-movement-button'));
  await fireEvent(screen.getByTestId('movement-form-modal'), 'show');
  await fireEvent.changeText(screen.getByLabelText('Descrição'), 'Conta mensal');
  await fireEvent.changeText(screen.getByLabelText('Valor em reais'), '10,00');
  await fireEvent.press(screen.getByTestId('movement-option-próximo-mês'));
  await fireEvent.press(screen.getByTestId('movement-save-button'));
  expect(store.list('2026-12-31')).toHaveLength(2);
  await fireEvent.press(screen.getByTestId('show-next-month-button'));
  await fireEvent.press(screen.getByTestId('movement-row-recurrence:movement-1:series:1'));
  await fireEvent(screen.getByTestId('movement-form-modal'), 'show');
  await fireEvent.changeText(screen.getByLabelText('Valor em reais'), '12,00');
  await fireEvent.press(screen.getByTestId('movement-save-button'));
  const records = store.list('2026-12-31');
  expect(records).toHaveLength(2);
  expect(records.find((entry) => entry.recurrenceKey?.endsWith(':0'))?.amountMinor).toBe(1000);
  expect(records.find((entry) => entry.recurrenceKey?.endsWith(':1'))?.amountMinor).toBe(1200);
  expect(records.find((entry) => entry.recurrenceKey?.endsWith(':1'))?.nature).toBe('forecast');
});
