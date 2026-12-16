import { useRef, useState } from 'react';
import { Modal, Platform, Pressable, ScrollView, StyleSheet, Text as NativeText, View, type TextProps } from 'react-native';
import { CATEGORY_TYPE_LABELS, type AcquisitionPlan, type CategoryType, type CommandContext, type FinanceBook, type FinanceCommand, type Obligation, type Operation, type OperationInput, type ProductionCost } from '../domain/book';
import { accountBalance, assetPosition, bookMovements, budgetSummary, invoiceSummary, monthEnd, operationPaidMinor, paidMinor,
  productionSummary, protectedMinor, remainingMinor, stockPosition, toolCostPerUse, financialPosition, dailyCashForecast, recurrenceCancellationPreview, obligationStatus, acquisitionSimulationPreview, reserveAvailability } from '../domain/bookSelectors';
import { brlInputFromMinor, formatBrl, parseBrlToMinor } from '../domain/money';
import { formatBrazilianDate, parseBrazilianDate } from '../domain/dates';
import { formatQuantity, parseQuantity } from '../domain/exact';
import { isMovementPaymentMethod, monthAtOffset, monthOf, moneyTypeForPaymentMethod, paymentMethodForMovement, paymentMethodLabel, type CivilDate, type MovementPaymentMethod } from '../domain/movements';
import { addDays, expandRecurrence, type RecurrenceRule } from '../domain/recurrences';
import { RecordEditor, type EditorDefinition, type EditorField } from './RecordEditor';
import { getActiveThemeMode, paletteFor, type ThemeMode } from './theme';
import { exportMovementsCsv, previewMovementsCsv, type CsvPreview } from '../application/movementCsv';
import { deviceToday } from '../platform/deviceDate';

type Panel = 'operations' | 'accounts' | 'plans' | 'series' | 'budgets' | 'inventory' | 'production' | 'investments' | 'tools' | 'categories' | 'audit' | 'files' | 'cash';
const PANELS: { key: Panel; label: string }[] = [
  { key: 'operations', label: 'Compras e pagamentos' }, { key: 'accounts', label: 'Contas e reservas' },
  { key: 'plans', label: 'Aquisições' }, { key: 'series', label: 'Recorrências' }, { key: 'budgets', label: 'Orçamentos' },
  { key: 'inventory', label: 'Estoque' }, { key: 'production', label: 'Custos e resultados' },
  { key: 'investments', label: 'Investimentos' }, { key: 'tools', label: 'Ferramentas' },
  { key: 'categories', label: 'Categorias' }, { key: 'audit', label: 'Histórico' },
  { key: 'files', label: 'Importar e exportar' },
  { key: 'cash', label: 'Caixa diário' },
];
const optional = { value: '', label: 'Nenhum' };
const historyLabels: Record<string, string> = {
  movements: 'Movimentação', accounts: 'Conta', categories: 'Categoria', projects: 'Projeto', cards: 'Cartão',
  preferences: 'Preferências', operations: 'Operação', obligations: 'Parcela', settlements: 'Liquidação', refunds: 'Reembolso',
  transfers: 'Transferência', reserves: 'Reserva', plans: 'Aquisição', budgets: 'Orçamento', recurrenceRules: 'Recorrência',
  recurrenceExceptions: 'Exceção da recorrência', stockItems: 'Material', stockLots: 'Compra de material', stockUses: 'Consumo de material',
  productionCosts: 'Custo informado', assets: 'Ativo', trades: 'Investimento', investmentDividends: 'Provento recebido', tools: 'Ferramenta', settings: 'Margem de segurança',
};
function historyValue(value: unknown): string {
  if (value === null) return 'Ausente';
  if (typeof value === 'number') return formatBrl(value);
  if (typeof value !== 'object') return 'Registrado';
  const record = value as Record<string, unknown>;
  const title = typeof record.title === 'string' ? record.title : typeof record.name === 'string' ? record.name : '';
  const money = typeof record.amountMinor === 'number' ? formatBrl(record.amountMinor) : '';
  const date = [record.settledOn, record.plannedOn, record.occurredOn].find((entry) => typeof entry === 'string');
  return [title, money, typeof date === 'string' ? formatBrazilianDate(date as CivilDate) : ''].filter(Boolean).join(' · ') || 'Registrado';
}
function inputMoney(value: number | null | undefined): string { return value == null ? '' : value === 0 ? '0,00' : `${value < 0 ? '-' : ''}${brlInputFromMinor(Math.abs(value))}`; }
function amount(text: string, zero = false, negative = false): number {
  const trimmed = text.trim();
  if (zero && /^(?:0|0,0{1,2})$/.test(trimmed)) return 0;
  const sign = negative && trimmed.startsWith('-') ? -1 : 1;
  const result = parseBrlToMinor(sign < 0 ? trimmed.slice(1) : trimmed);
  if (result === null) throw new Error('Informe um valor válido em reais, por exemplo 25,90.');
  return result * sign;
}
function date(text: string, required = true): CivilDate | null {
  if (!required && !text.trim()) return null;
  const result = parseBrazilianDate(text);
  if (!result) throw new Error('Confira a data no formato DD/MM/AAAA.');
  return result;
}
function positiveInteger(text: string): number {
  if (!/^\d+$/.test(text) || !Number.isSafeInteger(Number(text)) || Number(text) < 1) throw new Error('Informe uma quantidade inteira positiva.');
  return Number(text);
}
function quantity(text: string): number {
  const value = parseQuantity(text);
  if (value === null) throw new Error('Informe uma quantidade positiva com até seis casas decimais.');
  return value;
}
function Action({ label, onPress, testID }: { label: string; onPress(): void; testID?: string }) {
  return <Pressable accessibilityRole="button" accessibilityLabel={label} testID={testID} onPress={onPress} style={ws.action}><Text style={ws.actionText}>{label}</Text></Pressable>;
}

function Text({ style, ...props }: TextProps) {
  return <NativeText {...props} style={[{ color: paletteFor(getActiveThemeMode()).ink }, style]} />;
}
function Card({ title, children }: { title: string; children: React.ReactNode }) {
  return <View style={ws.card}><Text style={ws.cardTitle}>{title}</Text>{children}</View>;
}
export interface WorkspaceProps {
  book: FinanceBook; today: CivilDate;
  onCommand(command: FinanceCommand, context: CommandContext): void;
  selectedOperationId?: string | null;
  onSelectOperation(id: string | null): void;
}

export function FinanceWorkspace({ book, today, onCommand, selectedOperationId, onSelectOperation }: WorkspaceProps) {
  ws = WORKSPACE_STYLES[getActiveThemeMode()];
  const [panel, setPanel] = useState<Panel>('operations');
  const [panelPickerOpen, setPanelPickerOpen] = useState(false);
  const [editor, setEditor] = useState<EditorDefinition | null>(null);
  const [notice, setNotice] = useState('');
  const [csvPreview, setCsvPreview] = useState<CsvPreview | null>(null);
  const sequence = useRef(book.audit.length + 1);
  const id = (prefix: string) => `${prefix}-${Date.now()}-${sequence.current++}`;
  const execute = (command: FinanceCommand, requestId: string, reason = '') => onCommand(command,
    { requestId, today, recordedAt: new Date().toISOString(), reason });
  const open = (definition: Omit<EditorDefinition, 'id'>) => { setNotice(''); setEditor({ id: id('form'), ...definition }); };
  const choices = (records: readonly { id: string; name: string }[], none = false) => [ ...(none ? [optional] : []), ...records.map((entry) => ({ value: entry.id, label: entry.name })) ];
  const accounts = book.accounts.filter((entry) => entry.kind === 'cash');
  const accountField = (key = 'account', value?: string): EditorField => ({ key, label: key === 'from' ? 'Conta de origem' : key === 'to' ? 'Conta de destino' : 'Conta', value: value ?? accounts[0]?.id ?? '', choices: choices(key === 'from' || key === 'to' ? book.accounts : accounts) });
  const projectField = (value?: string | null): EditorField => ({ key: 'project', label: 'Projeto', value: value ?? '', choices: choices(book.projects, true) });
  const categoryChoiceLabel = (category: FinanceBook['categories'][number]) => {
    const type = category.type ?? 'custom';
    return category.name === CATEGORY_TYPE_LABELS[type] || type === 'custom' ? category.name : `${category.name} · ${CATEGORY_TYPE_LABELS[type]}`;
  };
  const categoryField = (value?: string | null): EditorField => ({ key: 'category', label: 'Categoria', value: value ?? '', choices: [optional, ...book.categories.map((category) => ({ value: category.id, label: categoryChoiceLabel(category) }))] });
  const paymentOptions: { value: MovementPaymentMethod; label: string }[] = [
    { value: 'debit', label: 'Débito' }, { value: 'pix', label: 'Pix' }, { value: 'transfer', label: 'Transferência' },
    { value: 'physical-cash', label: 'Dinheiro físico' }, { value: 'digital-other', label: 'Outro digital' },
  ];
  const operationMethod = (operation: Operation): MovementPaymentMethod => operation.paymentMethod
    ?? (operation.cardId ? 'credit-card' : book.accounts.find((entry) => entry.id === operation.accountId)?.moneyType === 'physical'
      ? 'physical-cash' : operation.direction === 'expense' ? 'debit' : 'digital-other');
  const todayText = formatBrazilianDate(today);
  const operationFields = (existing?: Operation, plan?: AcquisitionPlan): EditorField[] => [
    { key: 'title', label: 'Descrição do registro', value: existing?.title ?? plan?.title ?? '' },
    { key: 'direction', label: 'Tipo', value: existing?.direction ?? 'expense', readOnly: !!existing,
      choices: [{ value: 'expense', label: 'Despesa' }, { value: 'income', label: 'Receita' }] },
    { key: 'amount', label: 'Valor total em reais', value: inputMoney(existing?.amountMinor ?? plan?.estimatedMinor) },
    { key: 'nature', label: 'Natureza', value: existing?.nature ?? 'commitment', readOnly: !!existing,
      choices: [{ value: 'commitment', label: 'Compromisso confirmado' }, { value: 'forecast', label: 'Previsão' }] },
    { key: 'occurred', label: 'Data do fato, se aconteceu', value: existing?.occurredOn ? formatBrazilianDate(existing.occurredOn) : '', hint: 'Deixe vazia se a compra ou venda ainda não aconteceu.' },
    { key: 'occurredTime', label: 'Hora conhecida do fato, opcional', value: existing?.occurredTime ?? '', hint: 'HH:MM. Deixe vazia quando não souber.' },
    { key: 'expected', label: 'Data prevista do evento', value: existing?.expectedOn ? formatBrazilianDate(existing.expectedOn) : '' },
    accountField('account', existing?.accountId), categoryField(existing?.categoryId), projectField(existing?.projectId ?? plan?.projectId),
    { key: 'paymentMethod', label: existing?.direction === 'income' ? 'Forma de recebimento' : 'Forma de pagamento',
      value: existing ? operationMethod(existing) : 'debit',
      hint: 'Dinheiro físico entra no total e fica separado do digital. Para crédito, selecione um cartão cadastrado.',
      choices: existing?.cardId ? [{ value: 'credit-card', label: `Crédito · ${book.cards.find((card) => card.id === existing.cardId)?.name ?? 'Cartão'}` }]
        : paymentOptions },
    { key: 'card', label: 'Cartão de crédito', value: existing?.cardId ?? '', choices: choices(book.cards, true), readOnly: !!existing },
    ...(!existing ? [
      { key: 'due', label: 'Primeiro vencimento', value: todayText },
      { key: 'count', label: 'Número de parcelas', value: '1' },
      { key: 'paid', label: 'Valor já pago ou recebido', value: '', hint: 'Opcional. Não preencha para compra no cartão; use o pagamento da fatura.' },
      { key: 'settled', label: 'Data efetiva do valor já pago', value: todayText },
      { key: 'settledTime', label: 'Hora do valor já pago, opcional', hint: 'HH:MM, somente quando houver pagamento informado.' },
    ] : []),
  ];
  const operationInput = (values: Record<string, string>, operationId: string): OperationInput => ({
    id: operationId, title: values.title.trim(), direction: values.direction as 'income' | 'expense', amountMinor: amount(values.amount),
    nature: values.nature as 'forecast' | 'commitment', occurredOn: date(values.occurred, false), expectedOn: date(values.expected, false),
    accountId: values.account, categoryId: values.category || null, projectId: values.project || null, cardId: values.card || null,
    paymentMethod: values.card ? 'credit-card' : values.paymentMethod as MovementPaymentMethod,
    dueOn: date(values.due)!, installmentCount: positiveInteger(values.count), shortMonthPolicy: 'last-day',
    initialPaidMinor: values.paid.trim() ? amount(values.paid) : 0, settledOn: values.paid.trim() ? date(values.settled) : null,
    occurredTime: values.occurredTime.trim() || null, settledTime: values.settledTime.trim() || null,
  });
  const openOperation = (existing?: Operation, plan?: AcquisitionPlan) => {
    const request = id('save-operation'); const operationId = existing?.id ?? id('operation');
    open({ title: existing ? 'Editar registro' : plan ? 'Converter aquisição em registro' : 'Novo registro com parcelas',
      note: 'Registro manual: informar um pagamento aqui não movimenta sua conta bancária.', fields: operationFields(existing, plan),
      submit: (values) => {
        if (existing) execute({ kind: 'revise-operation', operationId, title: values.title.trim(), amountMinor: amount(values.amount),
          occurredOn: date(values.occurred, false), expectedOn: date(values.expected, false), accountId: values.account,
          categoryId: values.category || null, projectId: values.project || null, occurredTime: values.occurredTime.trim() || null,
          paymentMethod: values.card ? 'credit-card' : values.paymentMethod as MovementPaymentMethod }, request);
        // Existing payment dates/times are edited only through their payment record.
        else execute(plan ? { kind: 'convert-plan', planId: plan.id, operation: operationInput(values, operationId) }
          : { kind: 'create-operation', operation: operationInput(values, operationId) }, request);
        onSelectOperation(operationId);
      } });
  };
  const recordPayment = (obligation: Obligation) => {
    const request = id('payment');
    const operation = book.operations.find((entry) => entry.id === obligation.operationId)!;
    const suggestedAccount = book.accounts.find((entry) => entry.id === operation.accountId);
    const paymentMethods = operation.direction === 'expense'
      ? paymentOptions.filter((entry) => entry.value !== 'digital-other')
      : paymentOptions.filter((entry) => entry.value !== 'debit');
    const suggestedMethod = suggestedAccount?.moneyType === 'physical' ? 'physical-cash' : operation.direction === 'expense' ? 'debit' : 'transfer';
    open({ title: 'Registrar pagamento ou recebimento', note: `Em aberto: ${formatBrl(remainingMinor(book, obligation))}. O vencimento original será preservado.`,
      fields: [{ key: 'amount', label: 'Valor efetivo', value: inputMoney(remainingMinor(book, obligation)) },
        { key: 'date', label: 'Data efetiva', value: todayText }, { key: 'time', label: 'Hora efetiva, opcional', value: '' },
        { key: 'paymentMethod', label: operation.direction === 'expense' ? 'Forma de pagamento' : 'Forma de recebimento', value: suggestedMethod, choices: paymentMethods },
        accountField('account', operation.accountId)],
      submit: (values) => {
        const paymentMethod = values.paymentMethod as MovementPaymentMethod;
        const selectedAccount = book.accounts.find((entry) => entry.id === values.account && entry.kind === 'cash');
        if (!isMovementPaymentMethod(paymentMethod) || !selectedAccount || moneyTypeForPaymentMethod(paymentMethod) !== selectedAccount.moneyType) {
          throw new Error('Escolha uma forma de movimentação que corresponda à conta.');
        }
        execute({ kind: 'settle', settlement: { id: request, obligationId: obligation.id,
          amountMinor: amount(values.amount), settledOn: date(values.date)!, settledTime: values.time.trim() || null, accountId: values.account,
          method: 'cash', creditRefundId: null, paymentMethod } }, request);
      } });
  };
  const refund = (operation: Operation) => {
    const request = id('refund');
    open({ title: operation.direction === 'expense' ? 'Registrar reembolso' : 'Registrar devolução ao comprador',
      note: 'A compra ou venda e seus pagamentos continuam no histórico. Um reembolso pendente só aumenta o caixa ao ser recebido.',
      fields: [{ key: 'amount', label: 'Valor do reembolso' }, { key: 'status', label: 'Situação do reembolso', value: 'pending', choices: [{ value: 'pending', label: 'A receber' }, { value: 'received', label: 'Já recebido ou devolvido' }] },
        { key: 'date', label: 'Data prevista ou efetiva', value: todayText },
        { key: 'destination', label: 'Destino', value: 'account', choices: [{ value: 'account', label: 'Dinheiro em conta' }, ...(operation.cardId ? [{ value: 'card', label: 'Crédito no cartão' }] : [])] },
        accountField(), { key: 'reason', label: 'Motivo', multiline: true }],
      submit: (values) => execute({ kind: 'request-refund', refund: { id: request, operationId: operation.id, amountMinor: amount(values.amount),
        status: values.status as 'pending' | 'received', plannedOn: date(values.date)!, receivedOn: values.status === 'received' ? date(values.date) : null,
        destination: values.destination as 'account' | 'card', accountId: values.destination === 'account' ? values.account : null,
        cardId: values.destination === 'card' ? operation.cardId : null, reason: values.reason } }, request) });
  };
  const waive = (obligations: Obligation[]) => {
    const request = id('waive');
    const pending = obligations.filter((entry) => remainingMinor(book, entry) > 0);
    const paid = obligations.filter((entry) => paidMinor(book, entry.id) > 0).length;
    const forecasts = pending.filter((entry) => book.operations.find((operation) => operation.id === entry.operationId)?.nature === 'forecast').length;
    open({ title: 'Confirmar cancelamento ou dispensa', note: `${forecasts} previsões e ${pending.length - forecasts} obrigações confirmadas atingidas; ${paid} parcelas têm pagamentos históricos preservados. Nenhum reembolso será criado.`,
      fields: [{ key: 'confirmed', label: 'A obrigação deixou de existir?', value: 'no', choices: [{ value: 'no', label: 'Não confirmado' }, { value: 'yes', label: 'Sim, houve dispensa ou cancelamento real' }] },
        { key: 'reason', label: 'Motivo da dispensa', multiline: true }], submitLabel: 'Confirmar efeito nos registros',
      submit: (values) => execute({ kind: 'waive', obligationIds: pending.map((entry) => entry.id), legalReleaseConfirmed: values.confirmed === 'yes' }, request, values.reason) });
  };
  const planEditor = (plan?: AcquisitionPlan) => {
    const request = id('save-plan'); const planId = plan?.id ?? id('plan');
    open({ title: plan ? 'Editar aquisição' : 'Aquisição sem data', note: 'Esta intenção não entra no saldo, na fatura ou nas previsões até você convertê-la em registro.',
      fields: [{ key: 'title', label: 'Compra desejada', value: plan?.title }, { key: 'estimate', label: 'Preço estimado, opcional', value: inputMoney(plan?.estimatedMinor) },
        { key: 'target', label: 'Preço-alvo, opcional', value: inputMoney(plan?.targetMinor) }, projectField(plan?.projectId), { key: 'notes', label: 'Notas', value: plan?.notes, multiline: true }],
      submit: (values) => execute({ kind: 'save-plan', plan: { id: planId, title: values.title.trim(), currency: 'BRL',
        estimatedMinor: values.estimate.trim() ? amount(values.estimate) : null, targetMinor: values.target.trim() ? amount(values.target) : null,
        notes: values.notes, projectId: values.project || null, convertedOperationId: plan?.convertedOperationId ?? null } }, request) });
  };
  const selected = book.operations.find((entry) => entry.id === selectedOperationId);
  const costEditor = (cost?: ProductionCost) => {
    const request = id('cost-revision'); const costId = cost?.id ?? id('production-cost');
    open({ title: cost ? 'Editar custo informado' : 'Custo informado de produção', fields: [
      { key: 'title', label: 'Descrição do custo', value: cost?.title }, projectField(cost?.projectId),
      { key: 'sale', label: 'Venda relacionada, opcional', choices: [optional, ...book.operations.filter((entry) => entry.direction === 'income').map((entry) => ({ value: entry.id, label: entry.title }))], value: cost?.saleOperationId ?? '' },
      { key: 'amount', label: 'Custo total tido', value: inputMoney(cost?.amountMinor) },
      { key: 'date', label: 'Data do custo', value: cost ? formatBrazilianDate(cost.occurredOn) : todayText },
    ], submit: (values) => execute({ kind: 'save-production-cost', cost: { id: costId, title: values.title.trim(), projectId: values.project,
      saleOperationId: values.sale || null, amountMinor: amount(values.amount, true), occurredOn: date(values.date)! } }, request) });
  };
  const openToolEditor = () => {
    const request = id('tool');
    open({ title: 'Ferramenta', note: 'Selecione a compra original. O cadastro não gera outro pagamento.', fields: [{ key: 'name', label: 'Nome da ferramenta' },
      { key: 'purchase', label: 'Compra de origem', choices: book.operations.filter((entry) => entry.direction === 'expense').map((entry) => ({ value: entry.id, label: entry.title })) },
      { key: 'extra', label: 'Outros custos atribuídos', value: '0,00' }, { key: 'residual', label: 'Valor residual estimado', value: '0,00' }],
      submit: (values) => execute({ kind: 'save-tool', tool: { id: request, name: values.name.trim(), operationId: values.purchase,
        attributedMinor: amount(values.extra, true), residualMinor: amount(values.residual, true), uses: 0 } }, request) });
  };
  const position = financialPosition(book, today);
  const selectedPanel = PANELS.find((entry) => entry.key === panel)!;
  return <>
    <Text style={ws.title}>Organizar seus registros</Text>
    <Text style={ws.note}>Tudo é informado por você e calculado localmente.</Text>
    <Pressable accessibilityRole="button" accessibilityLabel={`Seção atual: ${selectedPanel.label}. Abrir seções.`}
      accessibilityState={{ expanded: panelPickerOpen }} testID="workspace-panel-picker"
      onPress={() => setPanelPickerOpen(true)} style={ws.panelPicker}>
      <View style={ws.panelPickerCopy}>
        <Text style={ws.panelPickerCaption}>SEÇÃO</Text>
        <Text style={ws.panelPickerValue}>{selectedPanel.label}</Text>
      </View>
      <Text style={ws.panelPickerChevron}>⌄</Text>
    </Pressable>
    <Modal visible={panelPickerOpen} transparent animationType="slide" onRequestClose={() => setPanelPickerOpen(false)}
      statusBarTranslucent testID="workspace-panel-picker-modal">
      <View style={ws.panelPickerBackdrop}>
        <Pressable style={ws.panelPickerDismiss} onPress={() => setPanelPickerOpen(false)} accessibilityLabel="Fechar seções" />
        <View style={ws.panelPickerSheet}>
          <View style={ws.panelPickerHandle} />
          <View style={ws.panelPickerSheetHeader}>
            <View>
              <Text style={ws.panelPickerCaption}>ORGANIZAR</Text>
              <Text style={ws.panelPickerSheetTitle}>Escolha uma seção</Text>
            </View>
            <Pressable accessibilityRole="button" accessibilityLabel="Fechar seções" testID="workspace-panel-picker-close"
              onPress={() => setPanelPickerOpen(false)} style={ws.panelPickerClose}>
              <Text style={ws.panelPickerCloseText}>×</Text>
            </Pressable>
          </View>
          <ScrollView showsVerticalScrollIndicator={false} contentContainerStyle={ws.panelPickerList}>
            {PANELS.map((entry) => <Pressable accessibilityRole="button" key={entry.key} testID={`workspace-${entry.key}`}
              accessibilityState={{ selected: panel === entry.key }} onPress={() => { setPanel(entry.key); setNotice(''); setPanelPickerOpen(false); }}
              style={[ws.panelPickerOption, panel === entry.key && ws.panelPickerOptionSelected]}>
              <Text style={[ws.panelPickerOptionText, panel === entry.key && ws.panelPickerOptionTextSelected]}>{entry.label}</Text>
              {panel === entry.key ? <Text style={ws.panelPickerCheck}>✓</Text> : null}
            </Pressable>)}
          </ScrollView>
        </View>
      </View>
    </Modal>
    {notice ? <Text style={ws.note} testID="workspace-notice">{notice}</Text> : null}
    {panel === 'operations' ? <>
      <Action label="Novo registro com parcelas" testID="workspace-new-operation" onPress={() => openOperation()} />
      <Action label="Cadastrar cartão" onPress={() => { const request = id('card'); open({ title: 'Cartão de crédito', fields: [{ key: 'name', label: 'Nome do cartão' }], submit: (values) => execute({ kind: 'save-card', card: { id: request, name: values.name.trim() } }, request) }); }} />
      {book.operations.map((operation) => <Card key={operation.id} title={operation.title}>
        <Text style={ws.note}>{formatBrl(operation.amountMinor)} · liquidado {formatBrl(operationPaidMinor(book, operation.id))}</Text>
        <Action label={`Abrir ${operation.title}`} onPress={() => onSelectOperation(operation.id)} />
      </Card>)}
      {book.cards.map((card) => {
        const month = monthOf(today); const invoice = invoiceSummary(book, card.id, month);
        const digitalAccounts = accounts.filter((account) => account.moneyType === 'digital');
        return <Card key={card.id} title={`${card.name} · fatura de ${month}`}>
          <Text>Em aberto {formatBrl(invoice.remainingMinor)} · créditos {formatBrl(invoice.creditMinor)}</Text>
          <Action label={`Registrar pagamento da fatura de ${card.name}`} onPress={() => {
            const request = id('invoice'); open({ title: 'Registrar pagamento de fatura', note: 'O aplicativo só registra o pagamento que você informar.',
              fields: [{ key: 'month', label: 'Mês da fatura (AAAA-MM)', value: month }, { key: 'amount', label: 'Valor pago em dinheiro', value: inputMoney(invoice.payableMinor) },
                { key: 'date', label: 'Data do pagamento', value: todayText },
                { key: 'paymentMethod', label: 'Forma de pagamento', value: 'transfer', choices: paymentOptions.filter((entry) => ['debit', 'pix', 'transfer'].includes(entry.value)) },
                { key: 'account', label: 'Conta digital', value: digitalAccounts[0]?.id ?? '', choices: choices(digitalAccounts) }],
              submit: (values) => execute({ kind: 'pay-invoice', cardId: card.id, month: values.month as `${number}-${number}`, amountMinor: amount(values.amount, true),
                accountId: values.account, settledOn: date(values.date)!, paymentMethod: values.paymentMethod as MovementPaymentMethod }, request) });
          }} />
        </Card>;
      })}
    </> : null}
    {panel === 'accounts' ? <>
      <Action label="Nova conta" onPress={() => {
        const request = id('account'); open({ title: 'Conta local', fields: [{ key: 'name', label: 'Nome da conta' },
          { key: 'kind', label: 'Tipo de conta', value: 'cash', choices: [{ value: 'cash', label: 'Caixa para pagamentos' }, { value: 'investment', label: 'Dinheiro em corretora' }] },
          { key: 'medium', label: 'Meio', value: 'digital', choices: [{ value: 'digital', label: 'Digital' }, { value: 'physical', label: 'Físico' }] },
          { key: 'eligible', label: 'Usar no disponível para gastar', value: 'yes', choices: [{ value: 'yes', label: 'Sim' }, { value: 'no', label: 'Não' }] }],
          submit: (values) => execute({ kind: 'save-account', account: { id: request, name: values.name.trim(), currency: 'BRL', kind: values.kind as 'cash' | 'investment', moneyType: values.medium as 'digital' | 'physical',
            openingOn: `${book.openingMonth}-01`, openingMinor: 0, eligible: values.kind === 'cash' && values.eligible === 'yes' } }, request) });
      }} />
      <Action label="Registrar transferência" onPress={() => {
        const request = id('transfer'); open({ title: 'Transferência entre suas contas', note: 'Apenas registra uma transferência já feita. Não é receita nem despesa.',
          fields: [accountField('from'), accountField('to', book.accounts[1]?.id), { key: 'amount', label: 'Valor da transferência' }, { key: 'date', label: 'Data da transferência', value: todayText }],
          submit: (values) => execute({ kind: 'transfer', transfer: { id: request, fromAccountId: values.from, toAccountId: values.to, amountMinor: amount(values.amount), occurredOn: date(values.date)! } }, request) });
      }} />
      <Action label="Nova reserva" onPress={() => {
        const request = id('reserve'); open({ title: 'Destinar dinheiro à reserva', note: 'A reserva protege parte do caixa sem criar pagamento. Você pode guardar no caixa geral ou vinculá-la a uma conta.',
          fields: [{ key: 'name', label: 'Nome da reserva' }, { key: 'account', label: 'Conta individual (opcional)', value: 'general', choices: [
            { value: 'general', label: 'Caixa geral' }, ...accounts.map((account) => ({ value: account.id, label: account.name }))] }, { key: 'amount', label: 'Valor reservado' }],
          submit: (values) => execute({ kind: 'save-reserve', reserve: { id: request, name: values.name.trim(), accountId: values.account === 'general' ? undefined : values.account, amountMinor: amount(values.amount, true) } }, request) });
      }} />
      {book.accounts.map((account) => <Card key={account.id} title={account.name}>
        <Text>Saldo registrado: {formatBrl(accountBalance(book, account.id, today))}</Text>
        <Text style={ws.note}>{account.kind === 'investment' ? 'Fora do caixa para gastar' : account.eligible ? 'Incluída no disponível' : 'Fora do disponível para gastar'}</Text>
        {reserveAvailability(book, account.id, today).insufficient ? <Text style={ws.note}>O saldo registrado não cobre as reservas destinadas a esta conta.</Text> : null}
        <Action label={`Editar conta ${account.name}`} onPress={() => { const request = id('edit-account'); open({ title: 'Editar conta', fields: [{ key: 'name', label: 'Nome da conta', value: account.name },
          { key: 'eligible', label: 'Usar no disponível', value: account.eligible ? 'yes' : 'no', choices: [{ value: 'yes', label: 'Sim' }, { value: 'no', label: 'Não' }] }],
          submit: (values) => execute({ kind: 'save-account', account: { ...account, name: values.name.trim(), eligible: account.kind === 'cash' && values.eligible === 'yes' } }, request) }); }} />
      </Card>)}
      {book.reserves.map((reserve) => <Card key={reserve.id} title={reserve.name}><Text>{formatBrl(reserve.amountMinor)} protegidos {reserve.accountId ? `na conta ${book.accounts.find((account) => account.id === reserve.accountId)?.name ?? ''}` : 'no caixa geral'}</Text>
        <Action label={`Ajustar reserva ${reserve.name}`} onPress={() => { const request = id('edit-reserve'); open({ title: 'Ajustar reserva', fields: [{ key: 'amount', label: 'Novo valor reservado', value: inputMoney(reserve.amountMinor), hint: 'Use zero para liberar toda a reserva.' }], submit: (values) => execute({ kind: 'save-reserve', reserve: { ...reserve, amountMinor: amount(values.amount, true) } }, request) }); }} />
      </Card>)}
      <Text style={ws.note}>Total protegido: {formatBrl(protectedMinor(book))}</Text>
      <Action label="Ajustar margem de segurança" onPress={() => { const request = id('cushion'); open({ title: 'Margem de segurança', fields: [{ key: 'amount', label: 'Margem protegida', value: inputMoney(book.cushionMinor) }], submit: (values) => execute({ kind: 'set-cushion', amountMinor: amount(values.amount, true) }, request) }); }} />
      <Action label="Configurar horizonte e fuso" onPress={() => { const request = id('preferences'); open({ title: 'Previsão e calendário', note: 'O fuso interpreta hoje e a virada do mês. Datas e horários já registrados não serão reescritos.', fields: [
        { key: 'horizon', label: 'Horizonte do disponível', value: book.preferences.find((entry) => entry.id === 'safe-horizon')?.value ?? 'next-income', choices: [{ value: 'next-income', label: 'Até a próxima entrada prevista' }, { value: '30-days', label: 'Próximos 30 dias' }, { value: '90-days', label: 'Próximos 90 dias' }] },
        { key: 'zone', label: 'Fuso de planejamento', value: book.preferences.find((entry) => entry.id === 'time-zone')?.value ?? 'device', hint: 'Use device para seguir o aparelho, ou um nome como America/Sao_Paulo.' },
      ], submit: (values) => onCommand({ kind: 'set-preferences', timeZone: values.zone.trim(), horizon: values.horizon as 'next-income' | '30-days' | '90-days' },
        { requestId: request, recordedAt: new Date().toISOString(), today: deviceToday(values.zone.trim()) }) }); }} />
    </> : null}
    {panel === 'plans' ? <>
      <Action label="Nova aquisição sem data" testID="workspace-new-plan" onPress={() => planEditor()} />
      {book.plans.map((plan) => <Card key={plan.id} title={plan.title}>
        <Text style={ws.note}>{plan.convertedOperationId ? 'Convertida em registro' : 'Intenção sem data · não afeta o saldo'}</Text>
        <Text>{plan.estimatedMinor ? `Estimado ${formatBrl(plan.estimatedMinor)}` : 'Preço não informado'}</Text>
        <Action label={`Editar aquisição ${plan.title}`} onPress={() => planEditor(plan)} />
        {!plan.convertedOperationId ? <>
          <Action label={`Converter ${plan.title} em registro`} onPress={() => openOperation(undefined, plan)} />
          <Action label={`Simular ${plan.title}`} onPress={() => open({ title: 'Simulação isolada', fields: [{ key: 'date', label: 'Data hipotética', value: todayText }, accountField()], submit: (values) => {
            const simulated = acquisitionSimulationPreview(book, plan.id, date(values.date)!, values.account, today);
            setNotice(`Simulação em ${simulated.month}: fechamento-base ${formatBrl(simulated.baselineClosingMinor)}, com a compra ${formatBrl(simulated.scenarioClosingMinor)}; impacto ${formatBrl(simulated.impactMinor)}. Nenhum registro foi criado.`);
          } })} />
        </> : null}
      </Card>)}
    </> : null}
    {panel === 'series' ? <>
      <Action label="Nova recorrência" onPress={() => {
        const request = id('series'); open({ title: 'Recorrência', note: 'Meses curtos usam o último dia. Nenhuma ocorrência vira pagamento automaticamente.', fields: [
          { key: 'title', label: 'Nome da série' }, { key: 'amount', label: 'Valor por ocorrência' },
          { key: 'kind', label: 'Repetição', value: 'monthly', choices: [{ value: 'monthly', label: 'Mensal' }, { value: 'interval', label: 'Intervalo em dias' }, { value: 'after-completion', label: 'Meses após execução' }, { value: 'condition', label: 'Sugestão por condição' }] },
          { key: 'direction', label: 'Tipo da série', value: 'expense', choices: [{ value: 'expense', label: 'Despesa' }, { value: 'income', label: 'Receita' }] },
          { key: 'anchor', label: 'Data inicial', value: todayText }, { key: 'interval', label: 'Intervalo', value: '1' },
          { key: 'end', label: 'Data final, opcional' }, { key: 'count', label: 'Quantidade de ciclos, opcional' },
          { key: 'contract', label: 'Existe obrigação contratada?', value: 'no', choices: [{ value: 'no', label: 'Compra voluntária' }, { value: 'yes', label: 'Obrigação contratada' }] },
          accountField(), categoryField(), projectField(), { key: 'condition', label: 'Condição, se aplicável', multiline: true }],
          submit: (values) => execute({ kind: 'save-recurrence', rule: { id: request, title: values.title.trim(), amountMinor: amount(values.amount),
            direction: values.direction as 'income' | 'expense', version: 1, kind: values.kind as RecurrenceRule['kind'], anchorOn: date(values.anchor)!,
            interval: positiveInteger(values.interval), endOn: date(values.end, false), count: values.count.trim() ? positiveInteger(values.count) : null,
            shortMonthPolicy: 'last-day', canceledFrom: null, contractual: values.contract === 'yes', accountId: values.account,
            categoryId: values.category || null, projectId: values.project || null, lastCompletedOn: null, completedCount: 0, conditionNote: values.condition.trim() || null } }, request) });
      }} />
      {book.recurrenceRules.map((rule) => {
        const through = monthEnd(monthAtOffset(monthOf(today), 2));
        const occurrences = expandRecurrence(rule, book.recurrenceExceptions, `${book.openingMonth}-01`, through);
        return <Card key={rule.id} title={rule.title}>
          <Text style={ws.note}>{rule.contractual ? 'Obrigação contratada' : 'Compra voluntária'} · {rule.endOn ? `até ${formatBrazilianDate(rule.endOn)}` : 'Sem data final'}</Text>
          {rule.kind === 'condition' ? <Text>Condição a acompanhar: {rule.conditionNote}. Nenhum registro foi gerado. Confirme manualmente quando acontecer.</Text> : null}
          {occurrences.map((occurrence) => <View key={occurrence.key} style={ws.part}>
            <Text>{formatBrazilianDate(occurrence.date)} · {formatBrl(occurrence.amountMinor)}</Text>
            <Action label={`Abrir ocorrência ${formatBrazilianDate(occurrence.date)}`} onPress={() => {
              try {
                const request = id('materialize'); execute({ kind: 'materialize-occurrence', ruleId: rule.id, position: occurrence.position, through }, request);
                onSelectOperation(`occurrence:${occurrence.key}`);
              } catch (failure) { setNotice(failure instanceof Error ? failure.message : 'Não foi possível abrir a ocorrência.'); }
            }} />
            <Action label={`Alterar ocorrência ${formatBrazilianDate(occurrence.date)}`} onPress={() => {
              const request = id('exception'); open({ title: 'Alterar ocorrência', fields: [{ key: 'scope', label: 'Alcance', value: 'this', choices: [{ value: 'this', label: 'Somente esta' }, { value: 'future', label: 'Esta e próximas' }] },
                { key: 'title', label: 'Título', value: rule.title }, { key: 'amount', label: 'Novo valor', value: inputMoney(occurrence.amountMinor) }, { key: 'date', label: 'Nova data, apenas nesta', value: formatBrazilianDate(occurrence.date) }],
                submit: (values) => execute(values.scope === 'this' ? { kind: 'recurrence-exception', exception: { id: `${rule.id}:exception:${occurrence.position}`, ruleId: rule.id,
                  position: occurrence.position, action: 'override', title: values.title.trim(), date: date(values.date), amountMinor: amount(values.amount) } }
                  : { kind: 'revise-recurrence', ruleId: rule.id, fromPosition: occurrence.position, amountMinor: amount(values.amount), title: values.title.trim() }, request) });
            }} />
            <Action label={`Cancelar a partir de ${formatBrazilianDate(occurrence.date)}`} onPress={() => {
              const request = id('cancel-series'); open({ title: 'Alcance do cancelamento', note: 'Pagamentos históricos serão preservados. Esta ação registra uma decisão; não cancela contratos com instituições.', fields: [
                { key: 'scope', label: 'Alcance', value: 'this', choices: [{ value: 'this', label: 'Somente esta' }, { value: 'future', label: 'Esta e próximas' }, { value: 'pending', label: 'Todas as pendentes' }, { value: 'rule', label: 'Regra inteira' }] },
                { key: 'confirmed', label: 'Obrigação dispensada?', value: 'no', choices: [{ value: 'no', label: 'Sem obrigação ou não confirmado' }, { value: 'yes', label: 'Dispensa real confirmada' }] }],
                preview: (values) => { const impact = recurrenceCancellationPreview(book, rule.id, occurrence.position, values.scope, through);
                  return `${impact.virtualCount} ocorrências projetadas na janela até ${formatBrazilianDate(through)}, ${impact.openCount} pendências materializadas e ${impact.paidCount} parcelas com pagamentos históricos preservados. ${values.scope === 'this' ? 'Outras ocorrências continuam.' : 'A geração posterior ao alcance também será interrompida.'}`; },
                submit: (values) => execute({ kind: 'cancel-recurrence', ruleId: rule.id, from: occurrence.date, position: occurrence.position,
                  scope: values.scope as 'this' | 'future' | 'pending' | 'rule', legalReleaseConfirmed: values.confirmed === 'yes' }, request) });
            }} />
          </View>)}
          {rule.kind === 'after-completion' ? <Action label={`Registrar execução de ${rule.title}`} onPress={() => { const request = id('execution'); open({ title: 'Data real de execução', fields: [{ key: 'date', label: 'Data da execução', value: todayText }], submit: (values) => execute({ kind: 'complete-recurrence', ruleId: rule.id, completedOn: date(values.date)! }, request) }); }} /> : null}
        </Card>;
      })}
    </> : null}
    {panel === 'budgets' ? <>
      <Action label="Novo orçamento mensal" onPress={() => { const request = id('budget'); open({ title: 'Orçamento mensal', note: 'Orçamento não cria pagamento. O gasto é comparado pela data da compra.', fields: [categoryField(), { key: 'month', label: 'Mês (AAAA-MM)', value: monthOf(today) }, { key: 'amount', label: 'Valor planejado' }],
        submit: (values) => execute({ kind: 'save-budget', budget: { id: request, categoryId: values.category, month: values.month as `${number}-${number}`, amountMinor: amount(values.amount, true), baselineMinor: amount(values.amount, true) } }, request) }); }} />
      {book.budgets.map((budget) => { const summary = budgetSummary(book, budget.id); return <Card key={budget.id} title={`${book.categories.find((entry) => entry.id === budget.categoryId)?.name} · ${budget.month}`}>
        <Text>Planejado {formatBrl(summary.plannedMinor)} · gasto {formatBrl(summary.spentMinor)}</Text>
        <Text>Diferença {formatBrl(summary.deviationMinor)}</Text>
        <Action label="Revisar orçamento" onPress={() => { const request = id('edit-budget'); open({ title: 'Revisar orçamento', fields: [{ key: 'amount', label: 'Novo orçamento', value: inputMoney(budget.amountMinor) }], submit: (values) => execute({ kind: 'save-budget', budget: { ...budget, amountMinor: amount(values.amount, true) } }, request) }); }} />
      </Card>; })}
    </> : null}
    {panel === 'inventory' ? <>
      <Action label="Novo item de estoque" onPress={() => { const request = id('item'); open({ title: 'Item de estoque', fields: [{ key: 'name', label: 'Nome do material' }, { key: 'unit', label: 'Unidade', value: 'un', choices: ['un', 'kg', 'g', 'L', 'mL', 'm'].map((value) => ({ value, label: value })) }], submit: (values) => execute({ kind: 'save-stock-item', item: { id: request, name: values.name.trim(), unit: values.unit as 'kg' | 'g' | 'un' | 'L' | 'mL' | 'm' } }, request) }); }} />
      {book.stockItems.map((item) => <Card key={item.id} title={item.name}>
        <Text>Disponível: {formatQuantity(stockPosition(book, item.id).quantity)} {item.unit}</Text>
        <Action label={`Registrar compra de ${item.name}`} onPress={() => { const request = id('stock-purchase'); const operationId = id('stock-operation'); open({ title: 'Compra e entrada em estoque', fields: [{ key: 'quantity', label: `Quantidade em ${item.unit}` }, ...operationFields()], submit: (values) => {
          const input = operationInput(values, operationId);
          execute({ kind: 'purchase-stock', operation: { ...input, direction: 'expense' }, lot: { id: request, itemId: item.id, operationId,
            quantity: quantity(values.quantity), costMinor: input.amountMinor, acquiredOn: input.occurredOn ?? today } }, request);
        } }); }} />
        <Action label={`Registrar consumo de ${item.name}`} onPress={() => { const request = id('stock-use'); open({ title: 'Consumo ou perda de material', note: 'Não gera outro pagamento. Informe os custos de produção separadamente.', fields: [{ key: 'quantity', label: `Quantidade consumida em ${item.unit}` }, { key: 'date', label: 'Data do consumo', value: todayText }, projectField(), { key: 'kind', label: 'Motivo', value: 'consumption', choices: [{ value: 'consumption', label: 'Consumo' }, { value: 'loss', label: 'Perda' }] }], submit: (values) => execute({ kind: 'consume-stock', id: request, itemId: item.id, quantity: quantity(values.quantity), occurredOn: date(values.date)!, projectId: values.project || null, loss: values.kind === 'loss' }, request) }); }} />
      </Card>)}
    </> : null}
    {panel === 'production' ? <>
      <Text style={ws.note}>Você informa o custo tido. O app não calcula custo por lote nem cria um novo pagamento por ele.</Text>
      <Action label="Informar custo de produção" testID="workspace-production-cost" onPress={() => costEditor()} />
      {book.projects.map((project) => { const report = productionSummary(book, project.id); return <Card key={project.id} title={project.name}>
        <Text>Vendas registradas {formatBrl(report.salesMinor)}</Text><Text>Custos informados {formatBrl(report.informedCostMinor)}</Text>
        {report.refundedSalesMinor > 0 ? <Text>Devoluções efetivadas {formatBrl(report.refundedSalesMinor)}</Text> : null}
        <Text>Resultado dos valores informados {formatBrl(report.grossResultMinor)}</Text>
        <Text style={ws.note}>Este resultado não garante dinheiro recebido. Não subtrai novamente compras de material já incluídas no custo informado.</Text>
      </Card>; })}
      {book.productionCosts.map((cost) => <Card key={cost.id} title={cost.title}><Text>{formatBrl(cost.amountMinor)} · {formatBrazilianDate(cost.occurredOn)}</Text><Action label={`Editar custo ${cost.title}`} onPress={() => costEditor(cost)} /></Card>)}
    </> : null}
    {panel === 'investments' ? <>
      <Card title="Patrimônio financeiro registrado"><Text>Caixa {formatBrl(position.cashMinor)} · investimentos {formatBrl(position.investmentMinor)}</Text>
        <Text>Obrigações {formatBrl(position.debtMinor)} · recebíveis de fatos registrados {formatBrl(position.receivableMinor)}</Text>
        <Text>Patrimônio líquido financeiro {formatBrl(position.netMinor)}</Text><Text style={ws.note}>Não soma reservas novamente. Não inclui avaliação de estoque ou ferramentas sem valor patrimonial informado.</Text>
      </Card>
      <Action label="Cadastrar ativo" onPress={() => { const request = id('asset'); open({ title: 'Ativo e hipótese de proventos', note: 'A hipótese é opcional e não representa pagamento garantido. Um provento só entra no caixa quando você registra o recebimento.', fields: [
        { key: 'name', label: 'Nome do ativo' }, { key: 'price', label: 'Preço de mercado por unidade' }, { key: 'date', label: 'Data da avaliação', value: todayText },
        { key: 'estimateEnabled', label: 'Projeção de proventos', value: 'no', choices: [{ value: 'no', label: 'Sem projeção' }, { value: 'yes', label: 'Informar hipótese' }] },
        { key: 'dividendEstimate', label: 'Provento estimado por unidade (R$)' }, { key: 'dividendPeriod', label: 'Periodicidade em meses' },
        { key: 'nextDividend', label: 'Data do próximo pagamento estimado', value: todayText },
      ], submit: (values) => {
        const enabled = values.estimateEnabled === 'yes';
        const estimate = enabled ? amount(values.dividendEstimate) : null;
        const period = enabled ? Number(values.dividendPeriod) : null;
        if (enabled && (!Number.isSafeInteger(period) || period! < 1 || period! > 1200)) throw new RangeError('Informe uma periodicidade de 1 a 1200 meses.');
        execute({ kind: 'save-asset', asset: { id: request, name: values.name.trim(), marketUnitPriceMinor: amount(values.price, true), valuedOn: date(values.date)!,
          estimatedDividendPerUnitMinor: estimate, dividendPeriodMonths: period, nextDividendOn: enabled ? date(values.nextDividend)! : null } }, request);
      } }); }} />
      {book.assets.map((asset) => { const position = assetPosition(book, asset.id); return <Card key={asset.id} title={asset.name}>
        <Text>{formatQuantity(position.quantity)} unidades · custo {formatBrl(position.costMinor)}</Text>
        <Text>Mercado {formatBrl(position.marketMinor)} · resultado realizado {formatBrl(position.realizedGainMinor)}</Text>
        <Text style={ws.note}>Variação ainda não realizada {formatBrl(position.unrealizedGainMinor)} · avaliação {formatBrazilianDate(asset.valuedOn)}</Text>
        {asset.estimatedDividendPerUnitMinor != null && asset.dividendPeriodMonths != null && asset.nextDividendOn ?
          <Text style={ws.note}>Hipótese: {formatBrl(asset.estimatedDividendPerUnitMinor)} por unidade a cada {asset.dividendPeriodMonths} mês(es), a partir de {formatBrazilianDate(asset.nextDividendOn)}. Não é pagamento garantido.</Text> : null}
        {book.investmentDividends.filter((entry) => entry.assetId === asset.id).map((entry) => <Text key={entry.id}>Provento recebido {formatBrl(entry.amountMinor)} · {formatBrazilianDate(entry.receivedOn)}</Text>)}
        <Action label={`Registrar provento recebido de ${asset.name}`} onPress={() => { const request = id('investment-dividend'); open({ title: `Provento recebido · ${asset.name}`, note: 'O caixa só muda na data efetiva. O registro não altera quantidade, custo ou venda do ativo.', fields: [
          { key: 'amount', label: 'Valor efetivamente recebido' }, { key: 'receivedOn', label: 'Data do recebimento', value: todayText },
          { key: 'linkExpected', label: 'Vincular previsão', value: asset.nextDividendOn ? 'yes' : 'no', choices: [{ value: 'yes', label: 'Sim' }, { value: 'no', label: 'Não' }] },
          { key: 'expectedOn', label: 'Data esperada do pagamento', value: asset.nextDividendOn ? formatBrazilianDate(asset.nextDividendOn) : todayText }, accountField(),
        ], submit: (values) => execute({ kind: 'save-investment-dividend', dividend: { id: request, assetId: asset.id,
          amountMinor: amount(values.amount), receivedOn: date(values.receivedOn)!,
          expectedOn: values.linkExpected === 'yes' ? date(values.expectedOn)! : null, accountId: values.account } }, request) }); }} />
        <Action label={`Registrar aporte ou resgate de ${asset.name}`} onPress={() => { const request = id('trade'); open({ title: 'Aporte ou resgate já realizado', fields: [{ key: 'kind', label: 'Movimentação', value: 'buy', choices: [{ value: 'buy', label: 'Aporte / compra' }, { value: 'sell', label: 'Resgate / venda' }] },
          { key: 'quantity', label: 'Quantidade de unidades' }, { key: 'amount', label: 'Valor total em dinheiro, com taxas' },
          { key: 'cost', label: 'Custo de aquisição baixado no resgate', value: '0,00', hint: 'Informe o custo da parte vendida. Não é o valor de venda.' }, accountField(), { key: 'date', label: 'Data efetiva do investimento', value: todayText }],
          submit: (values) => execute({ kind: 'trade', trade: { id: request, assetId: asset.id, kind: values.kind as 'buy' | 'sell', quantity: quantity(values.quantity), amountMinor: amount(values.amount),
            costBasisMinor: amount(values.cost, true), accountId: values.account, occurredOn: date(values.date)! } }, request) }); }} />
        <Action label={`Atualizar ativo e previsão de ${asset.name}`} onPress={() => { const request = id('valuation'); open({ title: 'Atualizar ativo e hipótese', note: 'A projeção é opcional e nunca confirma recebimento automaticamente.', fields: [
          { key: 'name', label: 'Nome do ativo', value: asset.name }, { key: 'price', label: 'Preço de mercado por unidade', value: inputMoney(asset.marketUnitPriceMinor) },
          { key: 'date', label: 'Data da avaliação', value: todayText },
          { key: 'estimateEnabled', label: 'Projeção de proventos', value: asset.estimatedDividendPerUnitMinor != null ? 'yes' : 'no', choices: [{ value: 'no', label: 'Sem projeção' }, { value: 'yes', label: 'Informar hipótese' }] },
          { key: 'dividendEstimate', label: 'Provento estimado por unidade (R$)', value: asset.estimatedDividendPerUnitMinor != null ? inputMoney(asset.estimatedDividendPerUnitMinor) : '' },
          { key: 'dividendPeriod', label: 'Periodicidade em meses', value: asset.dividendPeriodMonths?.toString() ?? '' },
          { key: 'nextDividend', label: 'Data do próximo pagamento estimado', value: asset.nextDividendOn ? formatBrazilianDate(asset.nextDividendOn) : todayText },
        ], submit: (values) => {
          const enabled = values.estimateEnabled === 'yes';
          const estimate = enabled ? amount(values.dividendEstimate) : null;
          const period = enabled ? Number(values.dividendPeriod) : null;
          if (enabled && (!Number.isSafeInteger(period) || period! < 1 || period! > 1200)) throw new RangeError('Informe uma periodicidade de 1 a 1200 meses.');
          execute({ kind: 'save-asset', asset: { ...asset, name: values.name.trim(), marketUnitPriceMinor: amount(values.price, true), valuedOn: date(values.date)!,
            estimatedDividendPerUnitMinor: estimate, dividendPeriodMonths: period, nextDividendOn: enabled ? date(values.nextDividend)! : null } }, request);
        } }); }} />
      </Card>; })}
      <Text style={ws.note}>As previsões usam a quantidade registrada e ficam separadas do patrimônio investido. Proventos efetivos entram no caixa apenas ao registrar o recebimento.</Text>
    </> : null}
    {panel === 'tools' ? <>
      {book.tools.length === 0 ? (
        <View style={ws.emptyTools} testID="workspace-tools-empty">
          <View style={ws.emptyToolsIcon}><Text style={ws.emptyToolsGlyph}>⚒</Text></View>
          <Text style={ws.emptyToolsTitle}>Acompanhe o custo por uso</Text>
          <Text style={ws.emptyToolsDescription}>Vincule a ferramenta à compra original e informe custos adicionais ou valor residual. Depois, registre os usos para calcular o custo por uso.</Text>
          <Text style={ws.emptyToolsNote}>O cadastro não gera outro pagamento. O custo por uso fica indefinido até registrar ao menos um uso.</Text>
          <Action label="Cadastrar ferramenta" onPress={openToolEditor} />
        </View>
      ) : <>
        <Text style={ws.note}>Vincule cada ferramenta à compra original. Registrar usos atualiza o custo por uso sem criar novos pagamentos.</Text>
        <Action label="Cadastrar ferramenta" onPress={openToolEditor} />
        {book.tools.map((tool) => <Card key={tool.id} title={tool.name}><Text>{tool.uses} usos · {toolCostPerUse(book, tool.id) === null ? 'Custo por uso ainda indefinido' : `${formatBrl(toolCostPerUse(book, tool.id)!)} por uso`}</Text>
          <Action label={`Registrar uso de ${tool.name}`} onPress={() => { const request = id('tool-use'); open({ title: 'Registrar usos', fields: [{ key: 'count', label: 'Quantidade de novos usos', value: '1' }], submit: (values) => execute({ kind: 'tool-use', toolId: tool.id, count: positiveInteger(values.count) }, request) }); }} />
        </Card>)}
      </>}
    </> : null}
    {panel === 'categories' ? <>
      <Text style={ws.note}>Categoria classifica o tipo do registro. Projeto específico continua como vínculo separado; mudar categoria não altera saldo.</Text>
      <Action label="Nova categoria" onPress={() => { const request = id('category'); open({ title: 'Categoria', fields: [
        { key: 'name', label: 'Nome da categoria' },
        { key: 'type', label: 'Tipo de categoria', value: 'custom', choices: Object.entries(CATEGORY_TYPE_LABELS).map(([value, label]) => ({ value, label })) },
      ], submit: (values) => execute({ kind: 'save-category', category: { id: request, name: values.name.trim(), type: values.type as CategoryType } }, request) }); }} />
      {book.categories.map((category) => { const type = category.type ?? 'custom'; return <Card key={category.id} title={category.name}>
        <Text style={ws.note}>Tipo: {CATEGORY_TYPE_LABELS[type]}</Text>
        <Action label={`Editar ${category.name}`} onPress={() => { const request = id('rename-category'); open({ title: 'Editar categoria', fields: [
          { key: 'name', label: 'Nome da categoria', value: category.name },
          { key: 'type', label: 'Tipo de categoria', value: type, choices: Object.entries(CATEGORY_TYPE_LABELS).map(([value, label]) => ({ value, label })) },
        ], submit: (values) => execute({ kind: 'save-category', category: { ...category, name: values.name.trim(), type: values.type as CategoryType } }, request) }); }} />
      </Card>; })}
    </> : null}
    {panel === 'audit' ? <>
      <Text style={ws.note}>Cada alteração conserva seus registros anteriores. O histórico é salvo no livro local protegido.</Text>
      {book.audit.slice().reverse().map((entry) => <Card key={entry.requestId} title={`Alteração registrada · ${entry.recordedAt}`}>
        <Text style={ws.note}>{entry.reason || 'Sem motivo adicional'} · {entry.changes.length} registros alterados</Text>
        {entry.changes.map((change) => <Text style={ws.note} key={`${change.table}:${change.id}`}>{historyLabels[change.table] ?? 'Registro'}: {historyValue(change.before)} → {historyValue(change.after)}</Text>)}
      </Card>)}
    </> : null}
    {panel === 'files' ? <>
      <Text style={ws.note}>CSV é um relatório sem cifra. Não contém o livro completo, as relações de parcelas ou a auditoria. Para recuperar tudo em outro aparelho, use o backup cifrado no modo local protegido.</Text>
      <Action label="Exportar relatório CSV sem cifra" onPress={() => open({ title: 'Confirmar exportação sem cifra', note: 'O arquivo pode revelar descrições e valores a quem tiver acesso a ele. Escolha conscientemente onde salvá-lo.',
        fields: [{ key: 'confirm', label: 'Exportar dados legíveis?', value: 'no', choices: [{ value: 'no', label: 'Não confirmado' }, { value: 'yes', label: 'Sim, exportar sem cifra' }] }], submit: async (values) => {
          if (values.confirm !== 'yes') throw new Error('Confirme a exportação sem cifra.');
          await (await import('../platform/reportFiles')).shareCsvFile(exportMovementsCsv(bookMovements(book, monthEnd(monthAtOffset(monthOf(today), 1)))));
        } })} />
      <Action label="Revisar CSV para importação" onPress={() => open({ title: 'Prévia de importação CSV', note: 'Cole o conteúdo no formato do relatório exportado. O arquivo não será executado.',
        fields: [{ key: 'csv', label: 'Conteúdo CSV', multiline: true, maxLength: 2 * 1024 * 1024 }], submitLabel: 'Validar e revisar', submit: (values) => setCsvPreview(previewMovementsCsv(values.csv, book, today)) })} />
      {Platform.OS === 'web' ? <Action label="Selecionar arquivo CSV" onPress={() => { void (async () => {
        try { const text = await (await import('../platform/reportFiles')).readCsvFile(); if (text !== null) setCsvPreview(previewMovementsCsv(text, book, today)); }
        catch (failure) { setNotice(failure instanceof Error ? failure.message : 'Não foi possível ler o CSV.'); }
      })(); }} /> : <Text style={ws.note}>No modo protegido, arquivos CSV também podem ser selecionados em Segurança e backup, com nova confirmação de senha.</Text>}
      {csvPreview ? <Card title={`Prévia: ${csvPreview.records.length} movimentos`}>
        <Text>{csvPreview.duplicateIds.length} identificadores já existem. Valores ou dias iguais não serão mesclados.</Text>
        {csvPreview.warnings.map((warning, index) => <Text key={index} style={ws.note}>{warning}</Text>)}
        {csvPreview.records.slice(0, 20).map((record) => <Text key={record.id}>{record.title} · {formatBrl(record.amountMinor)}</Text>)}
        <Action label="Confirmar importação revisada" onPress={() => { const request = id('import'); open({ title: 'Confirmar importação', fields: [
          { key: 'duplicates', label: 'Identificadores existentes', value: 'skip', choices: [{ value: 'skip', label: 'Ignorar os IDs já existentes' }, { value: 'new', label: 'São registros distintos: gerar novos IDs' }] },
          { key: 'confirm', label: 'Conferiu se esses gastos já estão registrados?', value: 'no', choices: [{ value: 'no', label: 'Ainda não conferi' }, { value: 'yes', label: 'Conferi e quero importar' }] }],
          submit: (values) => {
            if (values.confirm !== 'yes') throw new Error('Revise possíveis duplicidades antes de importar.');
            const duplicates = new Set(csvPreview.duplicateIds);
            const records = csvPreview.records.filter((record) => values.duplicates === 'new' || !duplicates.has(record.id))
              .map((record) => ({ ...record, id: duplicates.has(record.id) ? id('imported') : record.id }));
            execute({ kind: 'import-movements', movements: records }, request);
            setCsvPreview(null); setNotice(`${records.length} movimentos importados em uma única operação.`);
          } }); }} />
        <Action label="Descartar prévia" onPress={() => setCsvPreview(null)} />
      </Card> : null}
    </> : null}
    {panel === 'cash' ? <>
      <Text style={ws.note}>Projeção conservadora de fim do dia nos próximos 30 dias, com pendências e receitas confirmadas. Receitas ainda previstas ficam fora deste cenário. Sem horários conhecidos, entradas e saídas do mesmo dia são agregadas.</Text>
      {dailyCashForecast(book, today, addDays(today, 29), true).map((row) => <Card key={row.date} title={formatBrazilianDate(row.date)}>
        <Text>Caixa projetado {formatBrl(row.projectedCashMinor)}</Text><Text>Após reservas e margem {formatBrl(row.freeMinor)}</Text>
      </Card>)}
    </> : null}
    {selected ? <Modal visible={editor === null} transparent animationType="slide" onRequestClose={() => onSelectOperation(null)} testID="operation-details">
      <View style={ws.backdrop}><View style={ws.detailSheet}><ScrollView contentContainerStyle={ws.detailContent} keyboardShouldPersistTaps="handled">
        <View style={ws.detailHeader}>
          <Text style={ws.title}>{selected.title}</Text>
          <Pressable accessibilityRole="button" accessibilityLabel="Fechar detalhes" testID="operation-details-dismiss"
            onPress={() => onSelectOperation(null)} style={ws.panelPickerClose}>
            <Text style={ws.panelPickerCloseText}>×</Text>
          </Pressable>
        </View>
        <Text>Total {formatBrl(selected.amountMinor)} · previsão-base {formatBrl(selected.baselineAmountMinor)}</Text>
        <Text style={ws.note}>{selected.occurredOn ? `Fato em ${formatBrazilianDate(selected.occurredOn)}` : 'Data do fato ainda não informada'}</Text>
        <Action label="Editar registro" onPress={() => openOperation(selected)} />
        {selected.nature === 'forecast' ? <Action label="Confirmar compra ou compromisso" onPress={() => { const request = id('confirm-operation'); open({ title: 'Confirmar previsão', note: 'A confirmação cria o compromisso, sem presumir pagamento. A previsão-base permanece no histórico.',
          fields: [{ key: 'amount', label: 'Total confirmado', value: inputMoney(selected.amountMinor) }, { key: 'date', label: 'Data do fato, se já aconteceu', value: selected.occurredOn ? formatBrazilianDate(selected.occurredOn) : '' }],
          submit: (values) => execute({ kind: 'confirm-operation', operationId: selected.id, amountMinor: amount(values.amount), occurredOn: date(values.date, false) }, request) }); }} /> : null}
        <Action label="Registrar reembolso ou devolução" onPress={() => refund(selected)} />
        <Action label="Cancelar ou dispensar pendências deste registro" onPress={() => waive(book.obligations.filter((entry) => entry.operationId === selected.id))} />
        {book.obligations.filter((entry) => entry.operationId === selected.id).map((obligation) => <Card key={obligation.id} title={`Parcela ${obligation.position}`}>
          <Text>{obligationStatus(book, obligation, today)}</Text>
          <Text>Vencimento original {formatBrazilianDate(obligation.dueOn)}</Text><Text>Previsão {formatBrazilianDate(obligation.plannedOn)}</Text>
          <Text>Liquidado {formatBrl(paidMinor(book, obligation.id))} · aberto {formatBrl(remainingMinor(book, obligation))}</Text>
          {remainingMinor(book, obligation) > 0 ? <>
            <Action label={`Registrar pagamento da parcela ${obligation.position}`} onPress={() => recordPayment(obligation)} />
            <Action label={`Reagendar parcela ${obligation.position}`} onPress={() => { const request = id('reschedule'); open({ title: 'Reagendar pagamento', note: 'O vencimento original será preservado.', fields: [{ key: 'date', label: 'Nova data prevista', value: formatBrazilianDate(obligation.plannedOn) }], submit: (values) => execute({ kind: 'reschedule', obligationId: obligation.id, plannedOn: date(values.date)! }, request) }); }} />
            <Action label={`Dispensar somente parcela ${obligation.position}`} onPress={() => waive([obligation])} />
          </> : null}
          {book.settlements.filter((entry) => entry.obligationId === obligation.id).map((payment) => <View key={payment.id} style={ws.part}>
            <Text>{formatBrl(payment.amountMinor)} em {formatBrazilianDate(payment.settledOn)}{payment.settledTime ? ` ${payment.settledTime}` : ''} · {payment.method === 'cash'
              ? paymentMethodLabel(payment.paymentMethod ?? paymentMethodForMovement({ direction: selected.direction,
                moneyType: book.accounts.find((entry) => entry.id === payment.accountId)?.moneyType ?? 'digital', cardId: null }))
              : 'Crédito aplicado na fatura'}</Text>
            {payment.method === 'cash' ? <Action label={`Corrigir pagamento de ${formatBrl(payment.amountMinor)}`} onPress={() => { const request = id('correct-payment'); open({ title: 'Corrigir erro no pagamento', note: 'Para dinheiro devolvido, registre reembolso. Correção é para erro de cadastro.', fields: [
              { key: 'amount', label: 'Valor correto', value: inputMoney(payment.amountMinor) }, { key: 'date', label: 'Data correta', value: formatBrazilianDate(payment.settledOn) },
              { key: 'time', label: 'Hora efetiva, opcional', value: payment.settledTime ?? '' },
              { key: 'paymentMethod', label: selected.direction === 'expense' ? 'Forma de pagamento' : 'Forma de recebimento',
                value: payment.paymentMethod ?? (book.accounts.find((entry) => entry.id === payment.accountId)?.moneyType === 'physical' ? 'physical-cash' : selected.direction === 'expense' ? 'debit' : 'digital-other'),
                choices: selected.direction === 'expense' ? paymentOptions.filter((entry) => entry.value !== 'digital-other') : paymentOptions.filter((entry) => entry.value !== 'debit') },
              accountField('account', payment.accountId!), { key: 'reason', label: 'Motivo da correção' }],
              submit: (values) => execute({ kind: 'correct-settlement', settlement: { ...payment, amountMinor: amount(values.amount), settledOn: date(values.date)!,
                settledTime: values.time.trim() || null, accountId: values.account, paymentMethod: values.paymentMethod as MovementPaymentMethod } }, request, values.reason) }); }} /> : null}
          </View>)}
        </Card>)}
        {book.refunds.filter((entry) => entry.operationId === selected.id).map((entry) => <Card key={entry.id} title={`Reembolso ${formatBrl(entry.amountMinor)}`}>
          <Text>{entry.status === 'received' ? 'Recebido' : entry.status === 'cancelled' ? 'Previsão retirada' : 'Pendente'} · {entry.destination === 'card' ? 'crédito no cartão' : 'dinheiro em conta'}</Text>
          {entry.status === 'pending' ? <Action label={`Confirmar recebimento de ${formatBrl(entry.amountMinor)}`} onPress={() => { const request = id('receive-refund'); open({ title: 'Confirmar valor recebido', fields: [{ key: 'date', label: 'Data do recebimento', value: todayText }], submit: (values) => execute({ kind: 'receive-refund', refundId: entry.id, receivedOn: date(values.date)! }, request) }); }} /> : null}
          {entry.status === 'pending' ? <Action label={`Retirar previsão de reembolso de ${formatBrl(entry.amountMinor)}`} onPress={() => { const request = id('cancel-refund'); open({ title: 'Retirar previsão de reembolso', note: 'O recebimento ainda não aconteceu. Retirar a previsão não movimenta dinheiro nem apaga a compra.', fields: [{ key: 'reason', label: 'Motivo, opcional' }], submit: (values) => execute({ kind: 'cancel-refund', refundId: entry.id }, request, values.reason) }); }} /> : null}
        </Card>)}
        <Action label="Fechar detalhes" testID="operation-details-close" onPress={() => onSelectOperation(null)} />
      </ScrollView></View></View>
    </Modal> : null}
    {editor ? <RecordEditor key={editor.id} definition={editor} onClose={() => setEditor(null)} /> : null}
  </>;
}

function createWorkspaceStyles(mode: ThemeMode) {
  const themePalette = paletteFor(mode);
  return StyleSheet.create({
    title: { fontSize: 25, fontWeight: '900', color: themePalette.ink, marginBottom: 5, letterSpacing: -0.5 }, note: { color: themePalette.muted, fontSize: 13, lineHeight: 20, marginVertical: 5 },
    panelPicker: { minHeight: 54, borderRadius: 12, backgroundColor: themePalette.primarySoft, borderWidth: 1, borderColor: themePalette.primaryBorder, paddingHorizontal: 13, paddingVertical: 8, marginTop: 7, marginBottom: 8, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
    panelPickerCopy: { gap: 2 }, panelPickerCaption: { color: themePalette.muted, fontSize: 9, fontWeight: '800', letterSpacing: 1 },
    panelPickerValue: { color: themePalette.ink, fontSize: 14, fontWeight: '800' }, panelPickerChevron: { color: themePalette.primary, fontSize: 22, fontWeight: '700', paddingHorizontal: 4 },
    panelPickerBackdrop: { flex: 1, justifyContent: 'flex-end', backgroundColor: themePalette.overlay }, panelPickerDismiss: { flex: 1 },
    panelPickerSheet: { maxHeight: '82%', backgroundColor: themePalette.canvas, borderTopLeftRadius: 22, borderTopRightRadius: 22, paddingHorizontal: 18, paddingTop: 10, paddingBottom: 18 },
    panelPickerHandle: { alignSelf: 'center', width: 36, height: 4, borderRadius: 3, backgroundColor: themePalette.line, marginBottom: 14 },
    panelPickerSheetHeader: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', paddingBottom: 12 },
    panelPickerSheetTitle: { color: themePalette.ink, fontSize: 20, fontWeight: '900', marginTop: 3 },
    panelPickerClose: { width: 36, height: 36, borderRadius: 18, backgroundColor: themePalette.surface, alignItems: 'center', justifyContent: 'center' },
    panelPickerCloseText: { color: themePalette.muted, fontSize: 23, lineHeight: 25 }, panelPickerList: { gap: 5, paddingBottom: 8 },
    panelPickerOption: { minHeight: 46, borderRadius: 11, backgroundColor: themePalette.surface, borderWidth: 1, borderColor: themePalette.line, paddingHorizontal: 13, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
    panelPickerOptionSelected: { backgroundColor: themePalette.highlightSoft, borderColor: themePalette.highlight }, panelPickerOptionText: { color: themePalette.muted, fontSize: 13, fontWeight: '700' },
    panelPickerOptionTextSelected: { color: themePalette.ink, fontWeight: '900' }, panelPickerCheck: { color: themePalette.primary, fontSize: 16, fontWeight: '900' },
    detailHeader: { flexDirection: 'row', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 },
    emptyTools: { borderRadius: 17, backgroundColor: themePalette.surface, borderWidth: 1, borderColor: themePalette.line, padding: 17, marginTop: 7, gap: 9 },
    emptyToolsIcon: { width: 46, height: 46, borderRadius: 14, backgroundColor: themePalette.highlightSoft, alignItems: 'center', justifyContent: 'center' },
    emptyToolsGlyph: { color: themePalette.ink, fontSize: 25 }, emptyToolsTitle: { color: themePalette.ink, fontSize: 17, fontWeight: '900', marginTop: 2 },
    emptyToolsDescription: { color: themePalette.muted, fontSize: 13, lineHeight: 19 }, emptyToolsNote: { color: themePalette.muted, fontSize: 11, lineHeight: 16 },
    card: { borderRadius: 15, backgroundColor: themePalette.surface, borderWidth: 1, borderColor: themePalette.line, padding: 15, marginVertical: 7, gap: 7 }, cardTitle: { color: themePalette.ink, fontSize: 17, fontWeight: '800' },
    action: { borderRadius: 10, paddingHorizontal: 14, paddingVertical: 12, backgroundColor: themePalette.primarySoft, borderWidth: 1, borderColor: themePalette.primaryBorder, marginVertical: 4 }, actionText: { color: themePalette.primary, fontWeight: '800' },
    part: { borderTopWidth: 1, borderColor: themePalette.line, paddingTop: 10, marginTop: 5, gap: 5 },
    backdrop: { flex: 1, backgroundColor: themePalette.overlay, justifyContent: 'flex-end' }, detailSheet: { maxHeight: '94%', backgroundColor: themePalette.canvas, borderTopLeftRadius: 24, borderTopRightRadius: 24 },
    detailContent: { padding: 20, paddingBottom: 40 },
  });
}

const WORKSPACE_STYLES = { light: createWorkspaceStyles('light'), dark: createWorkspaceStyles('dark') };
let ws = WORKSPACE_STYLES.light;
