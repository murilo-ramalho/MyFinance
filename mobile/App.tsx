import { useMemo, useRef, useState, type ReactNode } from 'react';
import { SymbolView } from 'expo-symbols';
import {
  KeyboardAvoidingView,
  Modal,
  Platform,
  Pressable,
  SafeAreaView,
  ScrollView,
  StatusBar,
  StyleSheet,
  Text,
  TextInput,
  View,
} from 'react-native';

import { formatBrazilianDate, parseBrazilianDate } from './src/domain/dates';
import { brlInputFromMinor, formatBrl, parseBrlToMinor } from './src/domain/money';
import {
  listMovementsForMonth,
  displayDateOf,
  displayTimeOf,
  monthAtOffset,
  monthOf,
  currentCashByType,
  estimateSafeToSpend,
  projectAnnualIncome,
  summarizeProjectFlow,
  summarizeMonth,
  type Movement,
  type MovementDirection,
  type MovementPaymentMethod,
  type MovementNature,
  moneyTypeForPaymentMethod,
  paymentMethodForMovement,
  paymentMethodLabel,
  type ProjectFlowSummary,
  type SafeSpendEstimate,
  type SafeSpendScenario,
  type YearMonth,
} from './src/domain/movements';
import { deviceToday } from './src/platform/deviceDate';
import { openingCashForMonth, projectCashMonths } from './src/domain/projections';
import { FinanceStore } from './src/application/financeStore';
import { bookMovements, bookOpeningCash, eligibleMovements, monthEnd, protectedMinor, financialPosition, eligibleOpeningBalance, forecastHorizon, bookTimeZone, historicalMonthSummary } from './src/domain/bookSelectors';
import { CATEGORY_TYPE_LABELS, type Account, type BookProject, type Category, type CommandContext, type CreditCard, type FinanceBook, type FinanceCommand } from './src/domain/book';
import { FinanceWorkspace } from './src/ui/FinanceWorkspace';
import { RecordEditor, type EditorDefinition } from './src/ui/RecordEditor';
import { palette } from './src/ui/theme';

type Screen = 'home' | 'movements' | 'views' | 'workspace' | 'profile';
type PortfolioView = 'cards' | 'projects' | 'money';
type NatureFilter = 'all' | MovementNature;
type DirectionFilter = 'all' | MovementDirection;
type SortOrder = 'newest' | 'oldest';
type AppSymbolName = 'home' | 'movements' | 'views' | 'organize' | 'profile' | 'add';

const APP_SYMBOLS = {
  home: { ios: 'house.fill', android: 'home', web: 'home' },
  movements: { ios: 'list.bullet.rectangle', android: 'receipt_long', web: 'receipt_long' },
  views: { ios: 'chart.bar.xaxis', android: 'insights', web: 'insights' },
  organize: { ios: 'square.grid.2x2', android: 'grid_view', web: 'grid_view' },
  profile: { ios: 'person.crop.circle', android: 'account_circle', web: 'account_circle' },
  add: { ios: 'plus', android: 'add', web: 'add' },
} as const;

const COLORS = {
  background: palette.canvas,
  card: palette.surface,
  ink: palette.ink,
  muted: palette.muted,
  line: palette.line,
  green: palette.primary,
  greenSoft: palette.primarySoft,
  lime: palette.highlight,
  red: palette.danger,
};

function monthLabel(month: YearMonth): string {
  const [year, monthNumber] = month.split('-').map(Number);
  const label = new Intl.DateTimeFormat('pt-BR', {
    month: 'long',
    year: 'numeric',
  }).format(new Date(year, monthNumber - 1, 1));
  return label.charAt(0).toUpperCase() + label.slice(1);
}

function natureLabel(nature: MovementNature): string {
  if (nature === 'realized') return 'Realizado';
  if (nature === 'commitment') return 'Compromisso';
  return 'Previsão';
}

function movementLabel(id: string | null, options: readonly { id: string; name: string }[]): string | null {
  return id === null ? null : options.find((option) => option.id === id)?.name ?? 'Etiqueta indisponível';
}

function movementPaymentLabel(movement: Movement, cards: readonly CreditCard[]): string {
  const method = paymentMethodForMovement(movement);
  if (method === 'credit-card' && movement.cardId !== null) {
    return `Crédito · ${movementLabel(movement.cardId, cards) ?? 'Cartão'}`;
  }
  return paymentMethodLabel(method);
}

function MovementRow({ movement, projects, cards, onPress }: { movement: Movement; projects: readonly BookProject[]; cards: readonly CreditCard[]; onPress?: () => void }) {
  const displayDate = displayDateOf(movement);
  const displayTime = displayTimeOf(movement);
  const cashDate = movement.settledOn ?? movement.plannedSettlementOn;
  const amount = movement.direction === 'expense'
    ? -movement.amountMinor
    : movement.amountMinor;
  const isForecast = movement.nature !== 'realized';

  const content = (
    <View style={styles.movementRow}>
      <View style={styles.movementIcon}>
        <Text style={styles.movementIconText}>{movement.direction === 'income' ? '↗' : '↘'}</Text>
      </View>
      <View style={styles.movementCopy}>
        <Text style={styles.movementTitle} numberOfLines={1}>{movement.title}</Text>
        <Text style={styles.movementMeta}>
          {natureLabel(movement.nature)} · {displayDate ? formatBrazilianDate(displayDate) : 'sem data'}
          {displayTime ? ` ${displayTime}` : null}
        </Text>
        {cashDate && displayDate && (cashDate !== displayDate || (movement.settledTime && movement.settledTime !== displayTime)) ? (
          <Text style={styles.movementMeta}>
            Caixa {isForecast ? 'previsto' : 'efetivo'}: {formatBrazilianDate(cashDate)}
            {movement.settledTime ? ` ${movement.settledTime}` : null}
          </Text>
        ) : null}
        <Text style={styles.movementMeta}>
          {[
            movementPaymentLabel(movement, cards),
            movementLabel(movement.projectId, projects) ? `Projeto: ${movementLabel(movement.projectId, projects)}` : null,
          ].filter(Boolean).join(' · ')}
        </Text>
      </View>
      <Text style={[styles.movementAmount, amount < 0 && styles.expenseAmount]}>
        {amount > 0 ? '+' : '−'}{formatBrl(Math.abs(amount))}
      </Text>
    </View>
  );

  if (!onPress) return content;
  return (
    <Pressable
      onPress={onPress}
      accessibilityRole="button"
      accessibilityLabel={`Editar ${movement.title}, ${natureLabel(movement.nature)}`}
      testID={`movement-row-${movement.id}`}
    >
      {content}
    </Pressable>
  );
}

function ProjectFlowOverview({ projectId, summary }: { projectId: string; summary: ProjectFlowSummary }) {
  const rows = [
    { key: 'realized', label: 'Realizado', flow: summary.realized },
    { key: 'commitment', label: 'Compromissos', flow: summary.commitment },
    { key: 'forecast', label: 'Previsões', flow: summary.forecast },
  ];

  return (
    <View style={styles.projectFlowSummary} testID={`project-flow-${projectId}`}>
      <Text style={styles.projectFlowHeading}>Fluxo de caixa acumulado</Text>
      {rows.map(({ key, label, flow }) => (
        <View key={key} style={styles.projectFlowLine} testID={`project-flow-${key}-${projectId}`}>
          <View style={styles.projectFlowCopy}>
            <Text style={styles.projectFlowLabel}>{label}</Text>
            <Text style={styles.projectFlowDetail}>
              Entradas {formatBrl(flow.inflowMinor)} · Saídas {formatBrl(flow.outflowMinor)}
            </Text>
          </View>
          <Text
            style={[styles.projectFlowNet, flow.netMinor < 0 && styles.projectFlowNegative]}
            testID={`project-flow-net-${key}-${projectId}`}
          >
            {formatBrl(flow.netMinor)}
          </Text>
        </View>
      ))}
      <View style={styles.projectFlowTotal}>
        <Text style={styles.projectFlowTotalLabel}>Saldo projetado acumulado</Text>
        <Text
          style={[styles.projectFlowTotalValue, summary.projectedNetMinor < 0 && styles.projectFlowNegative]}
          testID={`project-flow-net-projected-${projectId}`}
        >
          {formatBrl(summary.projectedNetMinor)}
        </Text>
      </View>
    </View>
  );
}

function MonthCard({ summary, isCurrent }: { summary: ReturnType<typeof summarizeMonth>; isCurrent: boolean }) {
  const isNegative = summary.closingBalanceMinor < 0;

  return (
    <View style={[styles.monthCard, isCurrent ? styles.currentMonthCard : styles.nextMonthCard]} testID={`month-summary-${summary.month}`}>
      <View style={styles.monthCardHeader}>
        <Text style={styles.monthCalendarIcon} accessibilityElementsHidden>▦</Text>
        <View style={styles.monthHeadingCopy}>
          <Text style={styles.monthTitle}>{isCurrent ? monthLabel(summary.month) : 'Próximo mês'}</Text>
          {!isCurrent ? <Text style={styles.monthSubtitle}>{monthLabel(summary.month)}</Text> : null}
        </View>
      </View>

      {isCurrent ? (
        <View style={styles.openingMetric}>
          <View style={styles.openingMetricIcon}><Text style={styles.walletGlyph}>▱</Text></View>
          <View style={styles.openingMetricCopy}>
            <Text style={styles.openingMetricLabel}>Saldo mês anterior</Text>
            <Text style={[styles.openingMetricAmount, summary.openingBalanceMinor < 0 && styles.negativeBalance]}>
              {formatBrl(summary.openingBalanceMinor)}
            </Text>
          </View>
        </View>
      ) : null}

      <View style={styles.monthMetricsColumn}>
        <FlowMetric
          label="Receita"
          amountMinor={summary.inflowMinor}
          realizedMinor={summary.realizedInflowMinor}
          committedMinor={summary.committedInflowMinor}
          forecastMinor={summary.forecastInflowMinor}
          direction="income"
          month={summary.month}
        />
        <FlowMetric
          label="Despesa"
          amountMinor={summary.outflowMinor}
          realizedMinor={summary.realizedOutflowMinor}
          committedMinor={summary.committedOutflowMinor}
          forecastMinor={summary.forecastOutflowMinor}
          direction="expense"
          month={summary.month}
        />
      </View>

      <View style={styles.closingBalanceBlock}>
        <Text style={styles.closingCaption}>{isCurrent ? 'Saldo do mês' : 'Saldo próximo mês'}</Text>
        <Text
          testID={`closing-balance-${summary.month}`}
          style={[styles.closingValue, isNegative && styles.negativeBalance]}
        >
          {formatBrl(summary.closingBalanceMinor)}
        </Text>
      </View>

    </View>
  );
}

function FlowMetric({
  label, amountMinor, realizedMinor, committedMinor, forecastMinor, direction, month,
}: {
  label: string;
  amountMinor: number;
  realizedMinor: number;
  committedMinor: number;
  forecastMinor: number;
  direction: 'income' | 'expense';
  month: YearMonth;
}) {
  const isIncome = direction === 'income';
  const id = isIncome ? 'inflow' : 'outflow';
  return (
    <View
      style={[styles.flowMetric, isIncome ? styles.incomeMetric : styles.expenseMetric]}
      testID={`flow-card-${id}-${month}`}
    >
      <View style={styles.flowMetricHeader}>
        <View style={[styles.flowIcon, isIncome ? styles.incomeIcon : styles.expenseIcon]}>
          <Text style={[styles.flowGlyph, isIncome ? styles.incomeGlyph : styles.expenseGlyph]}>{isIncome ? '↑' : '↓'}</Text>
        </View>
        <Text style={styles.flowLabel}>{label}</Text>
        <Text style={styles.flowAmount} testID={`flow-total-${id}-${month}`}>
          {formatBrl(amountMinor)}
        </Text>
      </View>
      <View style={styles.flowBreakdown}>
        <SummaryLine label="Realizadas" value={realizedMinor} testID={`realized-${id}-${month}`} />
        <SummaryLine label="Compromissos" value={committedMinor} testID={`committed-${id}-${month}`} />
        <SummaryLine label="Previsões" value={forecastMinor} testID={`forecast-${id}-${month}`} />
      </View>
    </View>
  );
}

function SummaryLine({ label, value, testID }: { label: string; value: number; testID: string }) {
  return (
    <View style={styles.summaryBreakdown}>
      <Text style={styles.summaryBreakdownLabel}>{label}</Text>
      <Text accessibilityLabel={`${label} ${formatBrl(value)}`} style={styles.summaryBreakdownValue} testID={testID}>
        {formatBrl(value)}
      </Text>
    </View>
  );
}

function AnnualIncomeCard({ amountMinor }: { amountMinor: number }) {
  return (
    <View style={styles.annualIncomeCard} accessibilityRole="summary">
      <View style={styles.annualIncomeTopRow}>
        <View style={styles.annualIncomeIcon}><Text style={styles.annualIncomeGlyph}>▥</Text></View>
        <View style={styles.annualIncomeCopy}>
          <Text style={styles.annualIncomeLabel}>Receita projetada no ano</Text>
          <Text style={styles.annualIncomeHint}>Recebida + compromissos + previsões</Text>
        </View>
      </View>
      <Text style={styles.annualIncomeValue} testID="annual-income-projection">{formatBrl(amountMinor)}</Text>
    </View>
  );
}

function SafeSpendCard({
  estimate,
  onScenarioChange,
}: {
  estimate: SafeSpendEstimate | null;
  onScenarioChange: (scenario: SafeSpendScenario) => void;
}) {
  if (!estimate) {
    return (
      <View style={styles.safeSpendCard} testID="safe-spend-unavailable">
        <Text style={styles.safeSpendEyebrow}>DISPONÍVEL SEGURO</Text>
        <Text style={styles.safeSpendUnavailableTitle}>Sem entrada futura para definir o horizonte</Text>
        <Text style={styles.safeSpendFootnote}>Inclua uma receita prevista para calcular esta estimativa.</Text>
      </View>
    );
  }

  return (
    <View style={styles.safeSpendCard} accessibilityRole="summary">
      <View style={styles.safeSpendHeader}>
        <Text style={styles.safeSpendEyebrow}>DISPONÍVEL SEGURO · ESTIMATIVA</Text>
        <Text style={styles.safeSpendHorizon}>Até {formatBrazilianDate(estimate.horizonDate)}</Text>
      </View>
      <Text
        testID="safe-spend-amount"
        style={[styles.safeSpendAmount, estimate.spendableMinor < 0 && styles.safeSpendNegative]}
      >
        {formatBrl(estimate.spendableMinor)}
      </Text>
      <View style={styles.safeScenarioRow}>
        <FilterChip
          label="Conservador"
          selected={estimate.scenario === 'conservative'}
          testID="safe-scenario-conservative"
          onPress={() => onScenarioChange('conservative')}
        />
        <FilterChip
          label="Esperado"
          selected={estimate.scenario === 'expected'}
          testID="safe-scenario-expected"
          onPress={() => onScenarioChange('expected')}
        />
      </View>
      <Text style={styles.safeSpendDetails}>
        Saldo atual {formatBrl(estimate.currentCashMinor)} · menor saldo projetado {formatBrl(estimate.lowestProjectedBalanceMinor)} em {formatBrazilianDate(estimate.lowestBalanceOn)}
      </Text>
      {estimate.firstInsufficientOn !== null ? (
        <Text style={styles.safeSpendWarning} accessibilityRole="alert">
          Atenção: a projeção fica abaixo da reserva e da margem em {formatBrazilianDate(estimate.firstInsufficientOn)}.
        </Text>
      ) : null}
      <Text style={styles.safeSpendFootnote}>
        Baseada nos registros informados. Exclui {formatBrl(estimate.protectedMinor)} protegidos e margem de {formatBrl(estimate.cushionMinor)}.
        {estimate.scenario === 'conservative' ? ' Ignora receitas previstas incertas.' : ' Inclui receitas previstas.'}
      </Text>
    </View>
  );
}

export default function App({ store, username, onSettings, onLock }: {
  store: FinanceStore; username?: string; onSettings?: () => void; onLock?: () => void;
}) {
  const [screen, setScreen] = useState<Screen>('home');
  const [portfolioView, setPortfolioView] = useState<PortfolioView>('cards');
  const [monthOffset, setMonthOffset] = useState(0);
  const [natureFilter, setNatureFilter] = useState<NatureFilter>('all');
  const [directionFilter, setDirectionFilter] = useState<DirectionFilter>('all');
  const [sortOrder, setSortOrder] = useState<SortOrder>('newest');
  const [searchText, setSearchText] = useState('');
  const [safeSpendScenario, setSafeSpendScenario] = useState<SafeSpendScenario>('conservative');
  const [formOpen, setFormOpen] = useState(false);
  const [projectFormOpen, setProjectFormOpen] = useState(false);
  const [editingMovement, setEditingMovement] = useState<Movement | null>(null);
  const nextMovementId = useRef(1);
  const nextProjectId = useRef(1);
  const [ledger] = useState(() => ({ store }));
  const [book, setBook] = useState<FinanceBook>(() => ledger.store.snapshot());
  const [profileEditor, setProfileEditor] = useState<EditorDefinition | null>(null);
  const projects = book.projects;
  const nextRequestId = useRef(book.audit.length + 1);
  const [selectedOperationId, setSelectedOperationId] = useState<string | null>(null);
  const pendingSave = useRef<{ requestId: string; recordedAt: string; movementId: string } | null>(null);
  const profileDisplayName = book.preferences.find((entry) => entry.id === 'profile-name')?.value || username?.trim() || 'Meu perfil local';

  const today = deviceToday(bookTimeZone(book));
  const currentMonth = monthOf(today);
  const followingMonth = monthAtOffset(currentMonth, 1);
  const selectedMonth = monthAtOffset(currentMonth, monthOffset);
  const projectionThrough = selectedMonth > followingMonth ? selectedMonth : followingMonth;
  const movements = useMemo(() => bookMovements(book, monthEnd(projectionThrough)), [book, projectionThrough]);
  const opening = useMemo(() => ({ month: book.openingMonth, cash: bookOpeningCash(book) }), [book]);
  const monthSummaries = useMemo(
    () => projectCashMonths(movements, book.baselineMovements, opening, today, projectionThrough),
    [movements, book, opening, today, projectionThrough],
  );
  const currentSummary = monthSummaries[0];
  const followingSummary = monthSummaries[1];
  const annualIncomeProjectionMinor = useMemo(() => {
    const yearEnd = monthEnd(`${today.slice(0, 4)}-12` as YearMonth);
    return projectAnnualIncome(bookMovements(book, yearEnd), Number(today.slice(0, 4)), today);
  }, [book, today]);
  const openingCash = useMemo(
    () => openingCashForMonth(movements, book.baselineMovements, opening, currentMonth),
    [movements, book, opening, currentMonth],
  );
  const currentCash = useMemo(
    () => currentCashByType(movements, currentMonth, today, openingCash),
    [movements, currentMonth, today, openingCash],
  );
  const safeMovements = useMemo(() => eligibleMovements(book, movements), [book, movements]);
  const safeOpening = useMemo(() => eligibleOpeningBalance(book, movements, currentMonth), [book, currentMonth, movements]);
  const investmentBalance = useMemo(() => financialPosition(book, today).investmentMinor, [book, today]);
  const nextIncomeDate = useMemo(() => forecastHorizon(book, safeMovements, today), [book, safeMovements, today]);
  const safeSpendEstimate = useMemo(() => nextIncomeDate === null ? null : estimateSafeToSpend(safeMovements, {
    asOf: today,
    horizonDate: nextIncomeDate,
    openingBalanceMinor: safeOpening,
    protectedMinor: protectedMinor(book, true),
    cushionMinor: book.cushionMinor,
    scenario: safeSpendScenario,
  }), [safeMovements, nextIncomeDate, safeSpendScenario, today, book, safeOpening]);
  const selectedSummary = monthSummaries.find((summary) => summary.month === selectedMonth)
    ?? (selectedMonth < currentMonth ? historicalMonthSummary(book, selectedMonth) : null);
  const visibleMovements = listMovementsForMonth(movements, selectedMonth);
  const filteredMovements = useMemo(() => {
    const normalizedSearch = searchText.trim().toLocaleLowerCase('pt-BR');
    const filtered = visibleMovements.filter((movement) => {
      const matchesNature = natureFilter === 'all' || movement.nature === natureFilter;
      const matchesDirection = directionFilter === 'all' || movement.direction === directionFilter;
      const matchesSearch = normalizedSearch.length === 0
        || movement.title.toLocaleLowerCase('pt-BR').includes(normalizedSearch);
      return matchesNature && matchesDirection && matchesSearch;
    });

    if (sortOrder === 'oldest') filtered.reverse();
    return filtered;
  }, [directionFilter, natureFilter, searchText, sortOrder, visibleMovements]);
  const filtersAreActive = natureFilter !== 'all'
    || directionFilter !== 'all'
    || searchText.trim().length > 0
    || sortOrder !== 'newest';

  const openNewMovement = () => {
    pendingSave.current = null;
    setEditingMovement(null);
    setFormOpen(true);
  };

  const openEditMovement = (movement: Movement) => {
    if (movement.operationId) { setSelectedOperationId(movement.operationId); setScreen('workspace'); return; }
    if (movement.recurrenceKey || movement.flowKind === 'transfer' || movement.flowKind === 'investment') { setScreen('workspace'); return; }
    pendingSave.current = null;
    setEditingMovement(movement);
    setFormOpen(true);
  };

  const saveMovement = (input: {
    title: string;
    direction: MovementDirection;
    paymentMethod: MovementPaymentMethod;
    amountMinor: number;
    nature: MovementNature;
    cardId: string | null;
    projectId: string | null;
    accountId: string | undefined;
    categoryId: string | null;
    occurredTime: string | null;
    settledTime: string | null;
    eventDate: Movement['occurredOn'];
    cashDate: NonNullable<Movement['settledOn']>;
  }) => {
    const newMovementId = () => {
      let candidate: string;
      const usedIds = new Set([
        ...book.movements.map((entry) => entry.id),
        ...book.operations.map((entry) => entry.id),
        ...book.audit.flatMap((entry) => entry.changes.map((change) => change.id)),
      ]);
      do { candidate = `movement-${nextMovementId.current++}`; } while (usedIds.has(candidate));
      return candidate;
    };
    pendingSave.current ??= {
      requestId: `save-${Date.now()}-${nextRequestId.current++}`,
      recordedAt: new Date().toISOString(),
      movementId: editingMovement?.id ?? newMovementId(),
    };
    const isRealized = input.nature === 'realized';
    const moneyType = moneyTypeForPaymentMethod(input.paymentMethod);
    const nextMovement: Movement = {
      id: pendingSave.current.movementId,
      title: input.title,
      currency: 'BRL',
      direction: input.direction,
      moneyType,
      paymentMethod: input.paymentMethod,
      amountMinor: input.amountMinor,
      nature: input.nature,
      cardId: input.cardId,
      projectId: input.projectId,
      accountId: input.accountId,
      categoryId: input.categoryId,
      occurredTime: isRealized || editingMovement?.occurredOn ? input.occurredTime : null,
      settledTime: isRealized ? input.settledTime : null,
      occurredOn: isRealized || editingMovement?.occurredOn ? input.eventDate : null,
      expectedOn: isRealized || editingMovement?.occurredOn
        ? editingMovement?.expectedOn ?? null
        : input.eventDate,
      plannedSettlementOn: isRealized ? null : input.cashDate,
      settledOn: isRealized ? input.cashDate : null,
    };

    ledger.store.save({
      requestId: pendingSave.current.requestId,
      recordedAt: pendingSave.current.recordedAt,
      today,
      movement: nextMovement,
    });
    setBook(ledger.store.snapshot());
    setEditingMovement(null);
    setFormOpen(false);
    setScreen('movements');
    setMonthOffset(0);
    setNatureFilter('all');
    setDirectionFilter('all');
    setSortOrder('newest');
    setSearchText('');
  };

  const saveProject = (name: string, description: string) => {
    let projectId: string;
    const usedIds = new Set([
      ...book.projects.map((entry) => entry.id),
      ...book.audit.flatMap((entry) => entry.changes.map((change) => change.id)),
    ]);
    do { projectId = `project-${nextProjectId.current++}`; } while (usedIds.has(projectId));
    const project: BookProject = {
      id: projectId,
      name,
      description,
    };
    ledger.store.execute({ kind: 'save-project', project }, { requestId: `project-${Date.now()}-${nextRequestId.current++}`, recordedAt: new Date().toISOString(), today });
    setBook(ledger.store.snapshot());
    setPortfolioView('projects');
    setScreen('views');
    setProjectFormOpen(false);
  };

  const editProfile = () => setProfileEditor({
    id: `profile-name-${Date.now()}-${nextRequestId.current++}`,
    title: 'Editar perfil',
    note: 'O nome de exibição fica no livro cifrado. O usuário de acesso permanece igual e continua sendo usado para desbloquear o cofre.',
    fields: [{ key: 'name', label: 'Nome de exibição', value: book.preferences.find((entry) => entry.id === 'profile-name')?.value ?? username ?? '',
      hint: 'Deixe vazio para mostrar novamente o usuário de acesso.', maxLength: 50 }],
    submit: (values) => {
      ledger.store.execute({ kind: 'set-profile-name', name: values.name }, {
        requestId: `profile-name-${Date.now()}-${nextRequestId.current++}`, recordedAt: new Date().toISOString(), today,
      });
      setBook(ledger.store.snapshot());
    },
  });

  return (
    <SafeAreaView style={styles.safeArea}>
      <StatusBar barStyle="dark-content" />
      <View style={styles.appShell}>
        <View style={styles.topBar}>
          <View>
            <Text style={styles.brand}>myFinance</Text>
            <Text style={styles.brandSub}>FINANÇAS DO SEU JEITO</Text>
          </View>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="Adicionar movimentação"
            testID="add-movement-button"
            onPress={openNewMovement}
            style={styles.addButton}
          >
            <AppSymbol name="add" size={24} color={COLORS.ink} />
          </Pressable>
        </View>

        <ScrollView
          contentContainerStyle={styles.scrollContent}
          showsVerticalScrollIndicator={false}
          keyboardShouldPersistTaps="handled"
        >
          {screen === 'home' ? (
            <>
              {book.movements.length === 0 && book.accounts.length === 0 ? (
                <View style={styles.emptyCard}>
                  <Text style={styles.emptyTitle}>Seu histórico está vazio</Text>
                  <Text style={styles.emptyText}>Saldo atual: {formatBrl(0)}. Registre entradas e saídas para formar seu histórico; depois você pode separar valores em reservas sem cadastrar uma conta nem informar saldo de abertura.</Text>
                </View>
              ) : null}
              <Text style={styles.pageTitle}>Resumo</Text>
              <MonthCard summary={currentSummary} isCurrent />
              <MonthCard summary={followingSummary} isCurrent={false} />
              <AnnualIncomeCard amountMinor={annualIncomeProjectionMinor} />
              <SafeSpendCard estimate={safeSpendEstimate} onScenarioChange={setSafeSpendScenario} />
            </>
          ) : screen === 'movements' ? (
            <>
              <Text style={styles.eyebrow}>SEU CAIXA</Text>
              <Text style={styles.pageTitle}>Movimentações</Text>
              <Text style={styles.pageLead}>Fatos, compromissos e previsões em ordem de data.</Text>

              <View style={styles.monthNavigation}>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="Mostrar mês anterior"
                  testID="show-previous-month-button"
                  onPress={() => setMonthOffset((offset) => offset - 1)}
                  style={styles.monthNavigationButton}
                >
                  <Text style={styles.monthNavigationArrow}>‹</Text>
                </Pressable>
                <Text style={styles.monthNavigationLabel} testID="selected-month-label">{monthLabel(selectedMonth)}</Text>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="Mostrar próximo mês após o selecionado"
                  testID="show-following-month-button"
                  onPress={() => setMonthOffset((offset) => offset + 1)}
                  style={styles.monthNavigationButton}
                >
                  <Text style={styles.monthNavigationArrow}>›</Text>
                </Pressable>
              </View>

              <View style={styles.monthQuickPicker}>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="Mostrar mês atual"
                  testID="show-current-month-button"
                  onPress={() => setMonthOffset(0)}
                  style={[styles.monthPickerItem, monthOffset === 0 && styles.monthPickerItemActive]}
                >
                  <Text style={[styles.monthPickerText, monthOffset === 0 && styles.monthPickerTextActive]}>Mês atual</Text>
                </Pressable>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="Mostrar próximo mês"
                  testID="show-next-month-button"
                  onPress={() => setMonthOffset(1)}
                  style={[styles.monthPickerItem, monthOffset === 1 && styles.monthPickerItemActive]}
                >
                  <Text style={[styles.monthPickerText, monthOffset === 1 && styles.monthPickerTextActive]}>Próximo</Text>
                </Pressable>
              </View>

              {selectedSummary ? (
                <View style={styles.compactBalance}>
                  <Text style={styles.compactBalanceLabel}>{selectedMonth < currentMonth ? 'Fechamento registrado · somente liquidações' : 'Saldo previsto no fechamento'}</Text>
                  <Text
                    testID={`movement-closing-balance-${selectedMonth}`}
                    style={[styles.compactBalanceValue, selectedSummary.closingBalanceMinor < 0 && styles.negativeBalance]}
                  >
                    {formatBrl(selectedSummary.closingBalanceMinor)}
                  </Text>
                  <View style={styles.compactBreakdown}>
                    <Text style={styles.compactBalanceFoot}>Abertura {formatBrl(selectedSummary.openingBalanceMinor)}</Text>
                    <Text style={styles.compactBalanceFoot} testID={`movement-summary-inflow-${selectedMonth}`}>
                      Entradas: realizadas {formatBrl(selectedSummary.realizedInflowMinor)} · compromissos {formatBrl(selectedSummary.committedInflowMinor)} · previsões {formatBrl(selectedSummary.forecastInflowMinor)}
                    </Text>
                    <Text style={styles.compactBalanceFoot} testID={`movement-summary-outflow-${selectedMonth}`}>
                      Saídas: realizadas {formatBrl(selectedSummary.realizedOutflowMinor)} · compromissos {formatBrl(selectedSummary.committedOutflowMinor)} · previsões {formatBrl(selectedSummary.forecastOutflowMinor)}
                    </Text>
                    <Text
                      style={[styles.compactBalanceFoot, styles.compactBalanceMinimum, selectedSummary.lowestBalanceMinor < 0 && styles.negativeBalance]}
                      testID={`movement-minimum-balance-${selectedMonth}`}
                    >
                      Menor saldo diário: {formatBrl(selectedSummary.lowestBalanceMinor)} · {formatBrazilianDate(selectedSummary.lowestBalanceOn)}
                      {selectedSummary.lowestBalanceTime ? ` ${selectedSummary.lowestBalanceTime}` : ''}
                    </Text>
                  </View>
                </View>
              ) : (
                <View style={styles.emptyCard} testID="historical-balance-unavailable">
                  <Text style={styles.emptyTitle}>Saldo histórico indisponível</Text>
                  <Text style={styles.emptyText}>
                    Esta amostra não tem saldo de abertura para {monthLabel(selectedMonth)}. Correções retroativas atualizam o caixa atual e as projeções, mas não permitem reconstruir um saldo histórico desconhecido.
                  </Text>
                </View>
              )}

              <View style={styles.movementFilters}>
                <Text style={styles.filterLabel}>Situação</Text>
                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.filterChipRow}>
                  <FilterChip label="Todas" selected={natureFilter === 'all'} testID="filter-nature-all" onPress={() => setNatureFilter('all')} />
                  <FilterChip label="Realizado" selected={natureFilter === 'realized'} testID="filter-nature-realized" onPress={() => setNatureFilter('realized')} />
                  <FilterChip label="Compromisso" selected={natureFilter === 'commitment'} testID="filter-nature-commitment" onPress={() => setNatureFilter('commitment')} />
                  <FilterChip label="Previsão" selected={natureFilter === 'forecast'} testID="filter-nature-forecast" onPress={() => setNatureFilter('forecast')} />
                </ScrollView>

                <Text style={styles.filterLabel}>Tipo de movimento</Text>
                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.filterChipRow}>
                  <FilterChip label="Entradas e saídas" selected={directionFilter === 'all'} testID="filter-direction-all" onPress={() => setDirectionFilter('all')} />
                  <FilterChip label="Entradas" selected={directionFilter === 'income'} testID="filter-direction-income" onPress={() => setDirectionFilter('income')} />
                  <FilterChip label="Saídas" selected={directionFilter === 'expense'} testID="filter-direction-expense" onPress={() => setDirectionFilter('expense')} />
                </ScrollView>

                <View style={styles.searchAndSort}>
                  <TextInput
                    accessibilityLabel="Buscar movimentações"
                    testID="movement-search-input"
                    value={searchText}
                    onChangeText={setSearchText}
                    placeholder="Buscar descrição"
                    placeholderTextColor="#758198"
                    autoCapitalize="none"
                    style={[styles.input, styles.searchInput]}
                    maxLength={80}
                  />
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel="Alternar ordem cronológica"
                    testID="movement-sort-button"
                    onPress={() => setSortOrder((order) => order === 'newest' ? 'oldest' : 'newest')}
                    style={styles.sortButton}
                  >
                    <Text style={styles.sortButtonText}>{sortOrder === 'newest' ? 'Recentes ↓' : 'Antigas ↑'}</Text>
                  </Pressable>
                </View>
                {filtersAreActive ? (
                  <Pressable
                    accessibilityRole="button"
                    testID="reset-movement-filters-button"
                    onPress={() => {
                      setNatureFilter('all');
                      setDirectionFilter('all');
                      setSearchText('');
                      setSortOrder('newest');
                    }}
                    style={styles.resetFiltersButton}
                  >
                    <Text style={styles.resetFiltersText}>Restaurar padrão</Text>
                  </Pressable>
                ) : null}
              </View>

              <SectionHeader
                title={`${filteredMovements.length} movimentações`}
                action="＋ Nova"
                onPress={openNewMovement}
              />
              {filteredMovements.length > 0 ? (
                <View style={styles.listCard}>
                  {filteredMovements.map((movement) => (
                    <MovementRow key={movement.id} movement={movement} projects={projects} cards={book.cards} onPress={() => openEditMovement(movement)} />
                  ))}
                </View>
              ) : (
                <View style={styles.emptyCard}>
                  <Text style={styles.emptyTitle}>{visibleMovements.length === 0 ? 'Nada por aqui ainda' : 'Nenhum resultado'}</Text>
                  <Text style={styles.emptyText}>
                    {visibleMovements.length === 0
                      ? 'Seus registros aparecerão aqui quando você começar.'
                      : 'Ajuste a busca ou os filtros para ver outras movimentações.'}
                  </Text>
                </View>
              )}
              {filteredMovements.length > 0 ? (
              <Text style={styles.editHint}>Toque em uma linha para editar o lançamento.</Text>
              ) : null}
              <Pressable style={styles.primaryButton} onPress={openNewMovement} accessibilityRole="button" accessibilityLabel="Registrar movimentação">
                <Text style={styles.primaryButtonText}>＋  Registrar movimentação</Text>
              </Pressable>
            </>
          ) : screen === 'workspace' ? (
            <FinanceWorkspace book={book} today={today} selectedOperationId={selectedOperationId} onSelectOperation={setSelectedOperationId}
              onCommand={(command: FinanceCommand, context: CommandContext) => { ledger.store.execute(command, context); setBook(ledger.store.snapshot()); }} />
          ) : screen === 'views' ? (
            <>
              <Text style={styles.eyebrow}>SUAS VISÕES</Text>
              <Text style={styles.pageTitle}>Cartões, projetos e dinheiro.</Text>
              <Text style={styles.pageLead}>Organize os mesmos lançamentos por contexto. Os valores vêm dos seus registros.</Text>

              <View style={styles.portfolioTabs}>
                <FilterChip label="Cartões" selected={portfolioView === 'cards'} testID="view-cards" onPress={() => setPortfolioView('cards')} />
                <FilterChip label="Projetos" selected={portfolioView === 'projects'} testID="view-projects" onPress={() => setPortfolioView('projects')} />
                <FilterChip label="Dinheiro" selected={portfolioView === 'money'} testID="view-money" onPress={() => setPortfolioView('money')} />
              </View>

              {portfolioView === 'cards' ? (
                <>
                  <View style={styles.portfolioCard}>
                    <Text style={styles.sectionTitle}>Cartões de crédito</Text>
                    <Text style={styles.portfolioDescription}>Compras previstas e a data em que o caixa seria afetado.</Text>
                    {book.cards.map((card) => {
                      const cardMovements = movements.filter((movement) => movement.cardId === card.id);
                      return (
                        <View key={card.id} style={styles.portfolioGroup}>
                          <Text style={styles.portfolioGroupTitle}>{card.name}</Text>
                          {cardMovements.length ? (
                            <View style={styles.listCard}>
                              {cardMovements.map((movement) => (
                                <MovementRow key={movement.id} movement={movement} projects={projects} cards={book.cards} onPress={() => openEditMovement(movement)} />
                              ))}
                            </View>
                          ) : (
                            <Text style={styles.portfolioDescription}>Nenhuma compra marcada neste cartão.</Text>
                          )}
                        </View>
                      );
                    })}
                  </View>
                  <Text style={styles.portfolioFootnote}>Registre faturas, parcelas, pagamentos e créditos na aba Organizar. Compra e pagamento não duplicam o efeito de caixa.</Text>
                </>
              ) : null}

              {portfolioView === 'projects' ? (
                <>
                  <Text style={styles.sectionTitle}>Seus projetos</Text>
                  <Text style={styles.portfolioDescription}>
                    Crie projetos com nome e descrição. Depois, selecione um ao registrar ou editar uma entrada ou saída. A classificação organiza os lançamentos sem criar outro fluxo de caixa.
                  </Text>
                  <Pressable
                    style={styles.primaryButton}
                    onPress={() => setProjectFormOpen(true)}
                    accessibilityRole="button"
                    testID="create-project-button"
                  >
                    <Text style={styles.primaryButtonText}>＋  Criar projeto</Text>
                  </Pressable>
                  {projects.map((project) => {
                    const projectMovements = movements
                      .filter((movement) => movement.projectId === project.id)
                      .slice()
                      .sort((a, b) => (displayDateOf(b) ?? '').localeCompare(displayDateOf(a) ?? ''));
                    const projectFlow = summarizeProjectFlow(movements, project.id);
                    return (
                      <View key={project.id} style={styles.portfolioCard} testID={`project-card-${project.id}`}>
                        <Text style={styles.portfolioGroupTitle}>{project.name}</Text>
                        <Text style={styles.portfolioDescription} testID={`project-description-${project.id}`}>{project.description}</Text>
                        <ProjectFlowOverview projectId={project.id} summary={projectFlow} />
                        {projectMovements.length ? (
                          <View style={styles.listCard}>
                            {projectMovements.map((movement) => (
                              <MovementRow key={movement.id} movement={movement} projects={projects} cards={book.cards} onPress={() => openEditMovement(movement)} />
                            ))}
                          </View>
                        ) : (
                          <Text style={styles.portfolioDescription}>Nenhum lançamento vinculado.</Text>
                        )}
                      </View>
                    );
                  })}
                  <Text style={styles.portfolioFootnote}>Este resumo mostra fluxo de caixa. Custos de produção informados manualmente e resultados das vendas ficam em Organizar, separados dos pagamentos.</Text>
                </>
              ) : null}

              {portfolioView === 'money' ? (
                <>
                  <View style={styles.moneyCard} testID="money-type-digital">
                    <Text style={styles.moneyTypeTitle}>Dinheiro digital</Text>
                    <Text style={styles.moneyTypeValue}>{formatBrl(currentCash.digital)}</Text>
                    <Text style={styles.portfolioDescription}>Soma das contas digitais cadastradas.</Text>
                    <Text style={styles.portfolioFootnote}>A reserva de {formatBrl(protectedMinor(book))} já está dentro do caixa e não é somada de novo.</Text>
                  </View>
                  <View style={styles.moneyCard} testID="money-type-physical">
                    <Text style={styles.moneyTypeTitle}>Dinheiro físico</Text>
                    <Text style={styles.moneyTypeValue}>{formatBrl(currentCash.physical)}</Text>
                    <Text style={styles.portfolioDescription}>Soma das contas físicas cadastradas.</Text>
                  </View>
                  <View style={styles.moneyCard} testID="money-type-investments">
                    <Text style={styles.moneyTypeTitle}>Investimentos</Text>
                    <Text style={styles.moneyTypeValue}>{formatBrl(investmentBalance)}</Text>
                    <Text style={styles.portfolioDescription}>Patrimônio investido informado manualmente, separado do caixa e do gasto seguro.</Text>
                  </View>
                  <Text style={styles.portfolioFootnote}>Registre aportes, resgates e avaliações em Organizar. Investimentos ficam separados do caixa disponível e valorização não é dinheiro recebido.</Text>
                </>
              ) : null}
            </>
          ) : (
            <ProfileScreen displayName={profileDisplayName} username={username} onEdit={editProfile} onSettings={onSettings} onLock={onLock} />
          )}
        </ScrollView>

        <View style={styles.bottomBar}>
          <TabButton label="Início" icon="home" active={screen === 'home'} onPress={() => setScreen('home')} />
          <TabButton label="Movimentações" icon="movements" active={screen === 'movements'} onPress={() => setScreen('movements')} />
          <TabButton label="Visões" icon="views" active={screen === 'views'} onPress={() => setScreen('views')} />
          <TabButton label="Organizar" icon="organize" active={screen === 'workspace'} onPress={() => setScreen('workspace')} />
          <TabButton label="Perfil" icon="profile" active={screen === 'profile'} onPress={() => setScreen('profile')} />
        </View>
      </View>

      <MovementForm
        visible={formOpen}
        today={today}
        movement={editingMovement}
        projects={projects}
        accounts={book.accounts}
        categories={book.categories}
        cards={book.cards}
        onActions={editingMovement ? () => {
          const movementId = editingMovement.id;
          ledger.store.execute({ kind: 'promote-movement', movementId }, { requestId: `promote-${Date.now()}-${nextRequestId.current++}`, recordedAt: new Date().toISOString(), today });
          setBook(ledger.store.snapshot()); setFormOpen(false); setEditingMovement(null); setSelectedOperationId(movementId); setScreen('workspace');
        } : undefined}
        onClose={() => {
          setFormOpen(false);
          setEditingMovement(null);
        }}
        onSave={saveMovement}
      />
      <ProjectForm
        visible={projectFormOpen}
        projects={projects}
        onClose={() => setProjectFormOpen(false)}
        onSave={saveProject}
      />
      {profileEditor ? <RecordEditor definition={profileEditor} onClose={() => setProfileEditor(null)} /> : null}
    </SafeAreaView>
  );
}

function ProfileScreen({ displayName, username, onEdit, onSettings, onLock }: {
  displayName: string; username?: string; onEdit(): void; onSettings?: () => void; onLock?: () => void;
}) {
  const initials = displayName.trim().split(/\s+/).filter(Boolean).slice(0, 2)
    .map((part) => Array.from(part)[0]?.toLocaleUpperCase('pt-BR') ?? '').join('') || 'MF';
  return <>
    <Text style={styles.eyebrow}>SEU ESPAÇO</Text>
    <Text style={styles.pageTitle}>Perfil</Text>
    <View style={styles.profileHero}>
      <View style={styles.profileIdentityRow}>
        <View style={styles.profileAvatar}><Text style={styles.profileInitials}>{initials}</Text></View>
        <View style={styles.profileIdentityCopy}>
          <Text style={styles.profileName}>{displayName}</Text>
          <View style={styles.profileLocalBadge}><Text style={styles.profileLocalBadgeText}>PERFIL LOCAL</Text></View>
        </View>
      </View>
      <Text style={styles.profileHeroNote}>Seus registros ficam cifrados neste aparelho e não são enviados para um servidor.</Text>
    </View>

    <View style={styles.profilePanel}>
      <View style={styles.profilePanelHeading}>
        <View style={styles.profileSectionMark}><AppSymbol name="profile" size={18} color={COLORS.green} /></View>
        <Text style={styles.profilePanelTitle}>Dados do perfil</Text>
      </View>
      <View style={styles.profileInfoRow}>
        <Text style={styles.profileInfoLabel}>Nome de exibição</Text>
        <Text style={styles.profileInfoValue}>{displayName}</Text>
      </View>
      <View style={styles.profileInfoRow}>
        <Text style={styles.profileInfoLabel}>Usuário de acesso</Text>
        <Text style={styles.profileInfoValue}>{username?.trim() || 'Demonstração local'}</Text>
      </View>
      <Text style={styles.profileHint}>Alterar o nome de exibição não muda a senha nem o usuário usado para desbloquear.</Text>
      <Pressable accessibilityRole="button" accessibilityLabel="Editar perfil" testID="profile-edit-name" onPress={onEdit} style={styles.profilePrimaryAction}>
        <Text style={styles.profilePrimaryActionText}>Editar nome do perfil</Text>
      </Pressable>
    </View>

    <View style={styles.profilePanel}>
      <View style={styles.profilePanelHeading}>
        <View style={styles.profileSecurityMark}><Text style={styles.profileSecurityGlyph}>✓</Text></View>
        <View style={styles.profileSecurityCopy}>
          <Text style={styles.profilePanelTitle}>Segurança e backup</Text>
          <Text style={styles.profileInfoLabel}>Senha local · biometria opcional · backup cifrado</Text>
        </View>
      </View>
      {onSettings ? <Pressable accessibilityRole="button" accessibilityLabel="Abrir segurança e backup" testID="profile-security-settings"
        onPress={onSettings} style={styles.profileSecondaryAction}>
        <Text style={styles.profileSecondaryActionText}>Gerenciar segurança e backup</Text>
        <Text style={styles.profileActionArrow}>›</Text>
      </Pressable> : <Text style={styles.profileHint}>Disponível no perfil protegido do aplicativo.</Text>}
    </View>
    {onLock ? <Pressable accessibilityRole="button" accessibilityLabel="Sair e bloquear o perfil" testID="profile-lock" onPress={onLock} style={styles.profileLockAction}>
      <Text style={styles.profileLockActionText}>Sair e bloquear este perfil</Text>
    </Pressable> : null}
  </>;
}

function SectionHeader({
  title,
  action,
  onPress,
}: {
  title: string;
  action: string;
  onPress: () => void;
}) {
  return (
    <View style={styles.sectionHeader}>
      <Text style={styles.sectionTitle}>{title}</Text>
      <Pressable onPress={onPress} accessibilityRole="button">
        <Text style={styles.sectionAction}>{action}</Text>
      </Pressable>
    </View>
  );
}

function FilterChip({
  label,
  selected,
  testID,
  onPress,
}: {
  label: string;
  selected: boolean;
  testID: string;
  onPress: () => void;
}) {
  return (
    <Pressable
      onPress={onPress}
      accessibilityRole="button"
      accessibilityState={{ selected }}
      testID={testID}
      style={[styles.filterChip, selected && styles.filterChipActive]}
    >
      <Text style={[styles.filterChipText, selected && styles.filterChipTextActive]}>{label}</Text>
    </Pressable>
  );
}

function AppSymbol({ name, size, color }: { name: AppSymbolName; size: number; color: string }) {
  return <View
    accessibilityElementsHidden
    importantForAccessibility="no-hide-descendants"
    style={{ width: size, height: size }}
  >
    <SymbolView name={APP_SYMBOLS[name]} size={size} tintColor={color} />
  </View>;
}

function TabButton({ label, icon, active, onPress }: {
  label: string;
  icon: AppSymbolName;
  active: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      onPress={onPress}
      accessibilityRole="tab"
      testID={`tab-${label === 'Início' ? 'home' : label === 'Movimentações' ? 'movements' : label === 'Organizar' ? 'workspace' : label === 'Perfil' ? 'profile' : 'views'}`}
      accessibilityState={{ selected: active }}
      style={[styles.tabButton, active && styles.tabButtonActive]}
    >
      <AppSymbol name={icon} size={22} color={active ? COLORS.ink : palette.navigationText} />
      <Text numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.82} style={[styles.tabLabel, active && styles.tabLabelActive]}>{label}</Text>
    </Pressable>
  );
}

function MovementForm({
  visible,
  today,
  movement,
  projects,
  accounts,
  categories,
  cards,
  onActions,
  onClose,
  onSave,
}: {
  visible: boolean;
  today: NonNullable<Movement['occurredOn']>;
  movement: Movement | null;
  projects: readonly BookProject[];
  accounts: readonly Account[];
  categories: readonly Category[];
  cards: readonly CreditCard[];
  onActions?: () => void;
  onClose: () => void;
  onSave: (input: {
    title: string;
    direction: MovementDirection;
    paymentMethod: MovementPaymentMethod;
    amountMinor: number;
    nature: MovementNature;
    cardId: string | null;
    projectId: string | null;
    accountId: string | undefined;
    categoryId: string | null;
    occurredTime: string | null;
    settledTime: string | null;
    eventDate: Movement['occurredOn'];
    cashDate: NonNullable<Movement['settledOn']>;
  }) => void;
}) {
  const [title, setTitle] = useState('');
  const [amountText, setAmountText] = useState('');
  const [eventDateText, setEventDateText] = useState('');
  const [cashDateText, setCashDateText] = useState('');
  const [direction, setDirection] = useState<MovementDirection>('expense');
  const [paymentMethod, setPaymentMethod] = useState<MovementPaymentMethod>('debit');
  const [nature, setNature] = useState<MovementNature>('realized');
  const [cardId, setCardId] = useState<string | null>(null);
  const [projectId, setProjectId] = useState<string | null>(null);
  const [accountId, setAccountId] = useState<string | undefined>();
  const [categoryId, setCategoryId] = useState<string | null>(null);
  const [occurredTime, setOccurredTime] = useState('');
  const [settledTime, setSettledTime] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [detailsExpanded, setDetailsExpanded] = useState(false);

  const loadFormValues = () => {
    if (movement) {
      const eventDate = movement.occurredOn ?? movement.expectedOn;
      const cashDate = movement.settledOn ?? movement.plannedSettlementOn;
      setTitle(movement.title);
      setAmountText(brlInputFromMinor(movement.amountMinor));
      setEventDateText(eventDate ? formatBrazilianDate(eventDate) : '');
      setCashDateText(cashDate ? formatBrazilianDate(cashDate) : '');
      setDirection(movement.direction);
      setPaymentMethod(paymentMethodForMovement(movement));
      setNature(movement.nature);
      setCardId(movement.cardId);
      setProjectId(movement.projectId);
      setAccountId(movement.accountId);
      setCategoryId(movement.categoryId ?? null);
      setOccurredTime(movement.occurredTime ?? ''); setSettledTime(movement.settledTime ?? '');
      setDetailsExpanded(true);
    } else {
      const todayText = formatBrazilianDate(today);
      setTitle('');
      setAmountText('');
      setEventDateText(todayText);
      setCashDateText(todayText);
      setDirection('expense');
      setPaymentMethod('debit');
      setNature('realized');
      setCardId(null);
      setProjectId(null);
      setAccountId(accounts.find((account) => account.kind === 'cash' && account.moneyType === 'digital')?.id);
      setCategoryId(null);
      setOccurredTime(''); setSettledTime('');
      setDetailsExpanded(false);
    }
    setError(null);
  };

  const selectPaymentMethod = (method: MovementPaymentMethod) => {
    setPaymentMethod(method);
    setCardId(null);
    const nextMoneyType = moneyTypeForPaymentMethod(method);
    setAccountId((current) => accounts.some((account) => account.id === current && account.kind === 'cash' && account.moneyType === nextMoneyType)
      ? current : accounts.find((account) => account.kind === 'cash' && account.moneyType === nextMoneyType)?.id);
  };

  const selectDirection = (next: MovementDirection) => {
    setDirection(next);
    if (next === 'income' && (paymentMethod === 'debit' || paymentMethod === 'credit-card')) selectPaymentMethod('transfer');
    else if (next === 'expense' && paymentMethod === 'digital-other') selectPaymentMethod('debit');
    else if (next === 'income') setCardId(null);
  };

  const selectCard = (id: string) => {
    setPaymentMethod('credit-card');
    setCardId(id);
    setNature('commitment');
    setAccountId((current) => accounts.some((account) => account.id === current && account.kind === 'cash' && account.moneyType === 'digital')
      ? current : accounts.find((account) => account.kind === 'cash' && account.moneyType === 'digital')?.id);
  };

  const moneyType = moneyTypeForPaymentMethod(paymentMethod);
  const paymentOptions: readonly { method: MovementPaymentMethod; label: string }[] = direction === 'expense'
    ? [
      { method: 'debit', label: 'Débito' }, { method: 'pix', label: 'Pix' }, { method: 'transfer', label: 'Transferência' },
      { method: 'physical-cash', label: 'Dinheiro físico' },
    ]
    : [
      { method: 'pix', label: 'Pix' }, { method: 'transfer', label: 'Transferência' }, { method: 'digital-other', label: 'Outro digital' },
      { method: 'physical-cash', label: 'Dinheiro físico' },
    ];

  const save = () => {
    const amountMinor = parseBrlToMinor(amountText);
    const eventDate = parseBrazilianDate(eventDateText);
    const cashDate = parseBrazilianDate(cashDateText);

    if (!title.trim()) {
      setError('Informe uma descrição.');
      return;
    }
    if (amountMinor === null) {
      setError('Digite um valor válido, por exemplo 25,90.');
      return;
    }
    if (!cashDate || (eventDateText.trim() !== '' && !eventDate)) {
      setError('Confira as datas no formato DD/MM/AAAA.');
      return;
    }
    if (nature === 'realized' && cashDate > today) {
      setError('Pagamento futuro deve ficar como compromisso ou previsão.');
      return;
    }
    if (cardId !== null && (direction !== 'expense' || nature === 'realized')) {
      setError('Uma compra prevista no cartão deve ser uma saída pendente.');
      return;
    }

    try { onSave({
      title: title.trim(),
      direction,
      paymentMethod,
      amountMinor,
      nature,
      cardId,
      projectId,
      accountId: accountId && accounts.find((account) => account.id === accountId && account.kind === 'cash' && account.moneyType === moneyType)
        ? accountId : undefined,
      categoryId,
      occurredTime: occurredTime.trim() || null,
      settledTime: settledTime.trim() || null,
      eventDate,
      cashDate,
    }); } catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível salvar o registro.'); }
  };

  const isRealized = nature === 'realized';
  const eventFieldLabel = movement?.occurredOn ? 'Data do fato' : cardId !== null
    ? 'Data prevista da compra'
    : isRealized ? 'Data do fato' : 'Data prevista do evento';
  const cashFieldLabel = cardId !== null
    ? 'Data prevista para pagar a fatura'
    : isRealized ? 'Data do pagamento/recebimento' : 'Data prevista para o caixa';
  const selectedAccount = accounts.find((account) => account.id === accountId);
  const selectedCard = cards.find((card) => card.id === cardId);
  const selectedProject = projects.find((project) => project.id === projectId);
  const selectedCategory = categories.find((category) => category.id === categoryId);
  const detailsSummary = [
    selectedCard ? `Crédito · ${selectedCard.name}` : paymentMethodLabel(paymentMethod),
    selectedAccount ? `Conta: ${selectedAccount.name}` : null,
    selectedProject ? `Projeto: ${selectedProject.name}` : null,
    selectedCategory ? `Categoria: ${selectedCategory.name}` : null,
  ].filter(Boolean).join(' · ');

  return (
    <Modal
      visible={visible}
      transparent
      animationType="slide"
      onShow={loadFormValues}
      onRequestClose={onClose}
      statusBarTranslucent
      testID="movement-form-modal"
    >
      <KeyboardAvoidingView
        style={styles.modalBackdrop}
        behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
      >
        <Pressable style={styles.modalDismissArea} onPress={onClose} accessibilityLabel="Fechar formulário" />
        <View style={styles.formSheet}>
          <View style={styles.formHandle} />
          <View style={styles.formHeader}>
            <View>
              <Text style={styles.formEyebrow}>{movement ? 'MOVIMENTAÇÃO' : 'REGISTRO MANUAL'}</Text>
              <Text style={styles.formTitle}>{movement ? 'Editar registro' : 'Novo registro'}</Text>
            </View>
            <Pressable onPress={onClose} accessibilityRole="button" accessibilityLabel="Fechar">
              <Text style={styles.closeButton}>×</Text>
            </Pressable>
          </View>

          <ScrollView
            style={styles.formBody}
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
            contentContainerStyle={styles.formScroll}
          >
            <Field label="Tipo de movimento">
              <View style={styles.segmentRow}>
                <SegmentButton label="Despesa" testID="movement-option-despesa" active={direction === 'expense'} onPress={() => selectDirection('expense')} />
                <SegmentButton label="Receita" testID="movement-option-entrada" active={direction === 'income'} onPress={() => selectDirection('income')} />
              </View>
            </Field>

            <Field label={eventFieldLabel} hint="Data do fato ou da expectativa · DD/MM/AAAA">
              <TextInput
                accessibilityLabel={eventFieldLabel}
                testID="movement-event-date-input"
                value={eventDateText}
                onChangeText={setEventDateText}
                placeholder="DD/MM/AAAA"
                placeholderTextColor="#758198"
                keyboardType="default"
                style={styles.input}
                maxLength={10}
              />
            </Field>

            <Field label="Valor" hint="Em reais (R$)">
              <TextInput
                accessibilityLabel="Valor em reais"
                testID="movement-amount-input"
                value={amountText}
                onChangeText={setAmountText}
                placeholder="0,00"
                placeholderTextColor="#758198"
                keyboardType="decimal-pad"
                style={styles.input}
                maxLength={18}
              />
            </Field>

            <Field label="Descrição">
              <TextInput
                accessibilityLabel="Descrição"
                testID="movement-title-input"
                value={title}
                onChangeText={setTitle}
                placeholder="Ex.: Mercado"
                placeholderTextColor="#758198"
                style={styles.input}
                maxLength={80}
                returnKeyType="next"
              />
            </Field>

            <Field label="Natureza do registro" hint="Fato, compromisso ou previsão">
              <View style={styles.segmentRow}>
                <SegmentButton label="Realizado" active={nature === 'realized'} onPress={() => setNature('realized')} />
                <SegmentButton label="Compromisso" active={nature === 'commitment'} onPress={() => setNature('commitment')} />
                <SegmentButton label="Previsão" active={nature === 'forecast'} onPress={() => setNature('forecast')} />
              </View>
            </Field>

            <Field label={cashFieldLabel} hint="Data do caixa, que pode diferir da data do fato.">
              <TextInput
                accessibilityLabel={cashFieldLabel}
                testID="movement-cash-date-input"
                value={cashDateText}
                onChangeText={setCashDateText}
                placeholder="DD/MM/AAAA"
                placeholderTextColor="#758198"
                keyboardType="default"
                style={styles.input}
                maxLength={10}
              />
            </Field>

            <View style={styles.detailsCard}>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={detailsExpanded ? 'Ocultar detalhes do registro' : 'Editar detalhes do registro'}
                accessibilityState={{ expanded: detailsExpanded }}
                testID="movement-details-toggle"
                onPress={() => setDetailsExpanded((expanded) => !expanded)}
                style={styles.detailsToggle}
              >
                <View style={styles.detailsCopy}>
                  <Text style={styles.detailsTitle}>{detailsExpanded ? 'Detalhes do registro' : 'Mais detalhes'}</Text>
                  {!detailsExpanded ? <Text style={styles.detailsSummary}>{detailsSummary}</Text> : null}
                </View>
                <Text style={styles.detailsToggleText}>{detailsExpanded ? 'Ocultar' : 'Editar'}</Text>
              </Pressable>

              {detailsExpanded ? (
                <View style={styles.detailsContent}>
                  {isRealized || movement?.occurredOn ? <Field label="Hora do fato, opcional" hint="HH:MM. Deixe vazia quando não souber.">
                    <TextInput accessibilityLabel="Hora do fato, opcional" value={occurredTime} onChangeText={setOccurredTime} maxLength={5} style={styles.input} />
                  </Field> : null}
                  {isRealized ? <Field label="Hora do pagamento, opcional" hint="Não é preenchida automaticamente.">
                    <TextInput accessibilityLabel="Hora do pagamento, opcional" value={settledTime} onChangeText={setSettledTime} maxLength={5} style={styles.input} />
                  </Field> : null}

                  <Field label={direction === 'expense' ? 'Forma de pagamento' : 'Forma de recebimento'}>
                    <View style={styles.formChipRow}>
                      {paymentOptions.map((option) => (
                        <FilterChip key={option.method} label={option.label} selected={paymentMethod === option.method}
                          testID={`movement-payment-${option.method}`} onPress={() => selectPaymentMethod(option.method)} />
                      ))}
                      {direction === 'expense' ? cards.map((card) => (
                        <FilterChip key={card.id} label={`Crédito · ${card.name}`} selected={cardId === card.id}
                          testID={`movement-card-${card.id}`} onPress={() => selectCard(card.id)} />
                      )) : null}
                    </View>
                    <Text style={styles.formFootnote}>
                      Dinheiro físico entra no saldo total e permanece separado do digital.
                      {direction === 'expense' && cards.length === 0 ? ' Para crédito, cadastre um cartão em Organizar → Cartões.' : ''}
                      {cardId !== null ? ' A data da compra e a data prevista para o caixa ficam separadas.' : ''}
                    </Text>
                  </Field>

                  {accounts.some((account) => account.kind === 'cash' && account.moneyType === moneyType) ? <Field label="Conta individual (opcional)">
                    <View style={styles.formChipRow}>
                      <FilterChip label="Caixa geral" selected={!accountId} testID="movement-account-none" onPress={() => setAccountId(undefined)} />
                      {accounts.filter((account) => account.kind === 'cash' && account.moneyType === moneyType).map((account) => (
                        <FilterChip key={account.id} label={account.name} selected={accountId === account.id} testID={`movement-account-${account.id}`} onPress={() => setAccountId(account.id)} />
                      ))}
                    </View>
                  </Field> : null}

                  <Field label="Projeto">
                    <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.formChipRow}>
                      <FilterChip label="Sem projeto" selected={projectId === null} testID="movement-project-none" onPress={() => setProjectId(null)} />
                      {projects.map((project) => (
                        <FilterChip key={project.id} label={project.name} selected={projectId === project.id} testID={`movement-project-${project.id}`} onPress={() => setProjectId(project.id)} />
                      ))}
                    </ScrollView>
                  </Field>

                  <Field label="Categoria">
                    <View style={styles.formChipRow}>
                      <FilterChip label="Sem categoria" selected={categoryId === null} testID="movement-category-none" onPress={() => setCategoryId(null)} />
                      {categories.map((category) => {
                        const type = category.type ?? 'custom';
                        const label = category.name === CATEGORY_TYPE_LABELS[type] || type === 'custom' ? category.name : `${category.name} · ${CATEGORY_TYPE_LABELS[type]}`;
                        return <FilterChip key={category.id} label={label} selected={categoryId === category.id} testID={`movement-category-${category.id}`} onPress={() => setCategoryId(category.id)} />;
                      })}
                    </View>
                  </Field>
                </View>
              ) : null}
            </View>

            {onActions ? <Pressable accessibilityRole="button" testID="movement-actions" onPress={() => { try { onActions(); } catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível abrir as ações.'); } }} style={styles.sortButton}><Text>Pagamentos, parcelas e reembolsos</Text></Pressable> : null}
          </ScrollView>
          <View style={styles.formFooter}>
            {error ? <Text style={styles.formError} accessibilityRole="alert">{error}</Text> : null}
            <Pressable style={styles.saveButton} onPress={save} accessibilityRole="button" testID="movement-save-button">
              <Text style={styles.saveButtonText}>{movement ? 'Salvar alteração' : 'Salvar registro'}</Text>
            </Pressable>
            <Text style={styles.formFootnote}>Este registro é salvo neste aparelho, protegido pela chave local.</Text>
          </View>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

function ProjectForm({
  visible,
  projects,
  onClose,
  onSave,
}: {
  visible: boolean;
  projects: readonly BookProject[];
  onClose: () => void;
  onSave: (name: string, description: string) => void;
}) {
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [error, setError] = useState<string | null>(null);

  const resetForm = () => {
    setName('');
    setDescription('');
    setError(null);
  };

  const save = () => {
    const normalizedName = name.trim();
    const normalizedDescription = description.trim();

    if (!normalizedName) {
      setError('Informe o nome do projeto.');
      return;
    }
    if (!normalizedDescription) {
      setError('Informe uma descrição para o projeto.');
      return;
    }
    if (projects.some((project) => project.name.toLocaleLowerCase('pt-BR') === normalizedName.toLocaleLowerCase('pt-BR'))) {
      setError('Já existe um projeto com esse nome.');
      return;
    }

    try { onSave(normalizedName, normalizedDescription); }
    catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível salvar o projeto.'); }
  };

  return (
    <Modal
      visible={visible}
      transparent
      animationType="slide"
      onShow={resetForm}
      onRequestClose={onClose}
      statusBarTranslucent
      testID="project-form-modal"
    >
      <KeyboardAvoidingView
        style={styles.modalBackdrop}
        behavior={Platform.OS === 'ios' ? 'padding' : undefined}
      >
        <Pressable style={styles.modalDismissArea} onPress={onClose} accessibilityLabel="Fechar formulário de projeto" />
        <View style={styles.formSheet}>
          <View style={styles.formHandle} />
          <View style={styles.formHeader}>
            <View>
              <Text style={styles.formEyebrow}>NOVO PROJETO</Text>
              <Text style={styles.formTitle}>Criar projeto</Text>
            </View>
            <Pressable onPress={onClose} accessibilityRole="button" accessibilityLabel="Fechar" testID="close-project-form-button">
              <Text style={styles.closeButton}>×</Text>
            </Pressable>
          </View>

          <ScrollView
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
            contentContainerStyle={styles.formScroll}
          >
            <Field label="Nome do projeto">
              <TextInput
                accessibilityLabel="Nome do projeto"
                testID="project-name-input"
                value={name}
                onChangeText={setName}
                placeholder="Ex.: Reforma da cozinha"
                placeholderTextColor="#758198"
                style={styles.input}
                maxLength={60}
                returnKeyType="next"
              />
            </Field>

            <Field label="Descrição">
              <TextInput
                accessibilityLabel="Descrição do projeto"
                testID="project-description-input"
                value={description}
                onChangeText={setDescription}
                placeholder="Para que você quer acompanhar este projeto?"
                placeholderTextColor="#8C9891"
                style={[styles.input, styles.projectDescriptionInput]}
                maxLength={180}
                multiline
                textAlignVertical="top"
              />
            </Field>

            {error ? <Text style={styles.formError} accessibilityRole="alert" testID="project-form-error">{error}</Text> : null}

            <Pressable style={styles.saveButton} onPress={save} accessibilityRole="button" testID="save-project-button">
              <Text style={styles.saveButtonText}>Salvar projeto</Text>
            </Pressable>
            <Text style={styles.formFootnote}>
              O projeto é uma classificação dos lançamentos; criar um projeto não altera o caixa.
            </Text>
          </ScrollView>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

function SegmentButton({
  label,
  testID,
  active,
  onPress,
}: {
  label: string;
  testID?: string;
  active: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      onPress={onPress}
      accessibilityRole="button"
      accessibilityState={{ selected: active }}
      testID={testID ?? `movement-option-${label.toLowerCase().replaceAll(' ', '-')}`}
      style={[styles.segmentButton, active && styles.segmentButtonActive]}
    >
      <Text style={[styles.segmentText, active && styles.segmentTextActive]}>{label}</Text>
    </Pressable>
  );
}

function Field({
  label,
  hint,
  children,
}: {
  label: string;
  hint?: string;
  children: ReactNode;
}) {
  return (
    <View style={styles.field}>
      <View style={styles.fieldHeader}>
        <Text style={styles.fieldLabel}>{label}</Text>
        {hint ? <Text style={styles.fieldHint}>{hint}</Text> : null}
      </View>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: COLORS.background },
  appShell: { flex: 1 },
  topBar: {
    minHeight: 68,
    paddingHorizontal: 18,
    paddingTop: 6,
    paddingBottom: 8,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  brand: { color: COLORS.ink, fontSize: 20, fontWeight: '900', letterSpacing: 0.1 },
  brandSub: { color: COLORS.muted, fontSize: 9, fontWeight: '700', letterSpacing: 1.3, marginTop: 2 },
  addButton: {
    width: 48,
    height: 48,
    borderRadius: 19,
    backgroundColor: COLORS.lime,
    alignItems: 'center',
    justifyContent: 'center',
  },
  sessionActions: { marginHorizontal: 18, marginBottom: 7, minHeight: 32, flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end' },
  scrollContent: { paddingHorizontal: 16, paddingTop: 9, paddingBottom: 18 },
  eyebrow: { color: COLORS.green, fontSize: 10, fontWeight: '900', letterSpacing: 1.7, marginBottom: 7 },
  pageTitle: { color: COLORS.ink, fontSize: 29, lineHeight: 35, fontWeight: '900', letterSpacing: -0.8, marginBottom: 11 },
  pageLead: { color: COLORS.muted, fontSize: 14, lineHeight: 20, marginTop: 5, marginBottom: 19 },
  safeSpendCard: { backgroundColor: COLORS.card, padding: 14, borderRadius: 18, marginBottom: 13, borderWidth: 1, borderColor: COLORS.line },
  safeSpendHeader: { alignItems: 'flex-start' },
  safeSpendEyebrow: { color: COLORS.muted, fontSize: 10, fontWeight: '900', letterSpacing: 0.6 },
  safeSpendHorizon: { color: COLORS.muted, fontSize: 11, fontWeight: '600', marginTop: 3 },
  safeSpendAmount: { color: COLORS.ink, fontSize: 25, lineHeight: 31, fontWeight: '900', letterSpacing: -0.6, marginTop: 4 },
  safeSpendNegative: { color: COLORS.red },
  safeScenarioRow: { flexDirection: 'row', marginTop: 7 },
  safeSpendDetails: { color: COLORS.muted, fontSize: 10, lineHeight: 14, fontWeight: '600', marginTop: 5 },
  safeSpendWarning: { color: COLORS.red, fontSize: 10, lineHeight: 14, fontWeight: '800', marginTop: 6 },
  safeSpendFootnote: { color: COLORS.muted, fontSize: 9, lineHeight: 13, marginTop: 5 },
  safeSpendUnavailableTitle: { color: COLORS.ink, fontSize: 13, fontWeight: '800', marginTop: 6 },
  monthCard: { backgroundColor: COLORS.card, padding: 14, borderRadius: 19, marginBottom: 11, borderWidth: 1 },
  currentMonthCard: { backgroundColor: COLORS.card, borderColor: COLORS.green, borderWidth: 2 },
  nextMonthCard: { backgroundColor: COLORS.card, borderColor: palette.primaryBorder },
  monthCardHeader: { minHeight: 39, flexDirection: 'row', alignItems: 'center', marginBottom: 10 },
  monthCalendarIcon: { width: 35, color: COLORS.green, fontSize: 28, lineHeight: 34, marginRight: 10, textAlign: 'center' },
  monthHeadingCopy: { flex: 1, minWidth: 0 },
  monthTitle: { color: COLORS.ink, fontSize: 18, lineHeight: 22, fontWeight: '900', letterSpacing: -0.3 },
  monthSubtitle: { color: COLORS.muted, fontSize: 12, fontWeight: '700', marginTop: 1 },
  monthMetricsColumn: { gap: 10 },
  openingMetric: { minHeight: 43, flexDirection: 'row', alignItems: 'center', backgroundColor: '#F5F6FA', borderRadius: 12, paddingHorizontal: 9, paddingVertical: 6, marginBottom: 10 },
  openingMetricIcon: { width: 31, height: 31, borderRadius: 10, backgroundColor: '#E8ECFF', alignItems: 'center', justifyContent: 'center', marginRight: 9 },
  openingMetricCopy: { flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: 8 },
  openingMetricLabel: { color: COLORS.muted, fontSize: 11, lineHeight: 14, fontWeight: '700' },
  openingMetricAmount: { color: COLORS.ink, fontSize: 15, lineHeight: 19, fontWeight: '900', flexShrink: 1, textAlign: 'right' },
  walletGlyph: { color: COLORS.ink, fontSize: 23, lineHeight: 26, fontWeight: '900', marginTop: -4 },
  flowMetric: { gap: 5, backgroundColor: '#FFFFFF', borderWidth: 1.5, borderRadius: 12, padding: 8 },
  incomeMetric: { borderColor: palette.positive },
  expenseMetric: { borderColor: palette.dangerStrong },
  flowMetricHeader: { minHeight: 33, flexDirection: 'row', alignItems: 'center', gap: 8 },
  flowIcon: { width: 29, height: 29, borderRadius: 10, alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  incomeIcon: { backgroundColor: palette.positiveSoft },
  expenseIcon: { backgroundColor: palette.dangerSoft },
  flowGlyph: { fontSize: 21, lineHeight: 25, fontWeight: '900' },
  incomeGlyph: { color: palette.positiveStrong },
  expenseGlyph: { color: palette.dangerStrong },
  flowLabel: { color: COLORS.ink, fontSize: 13, fontWeight: '700', flex: 1 },
  flowAmount: { color: COLORS.ink, fontSize: 16, lineHeight: 21, fontWeight: '900', letterSpacing: -0.25, textAlign: 'right' },
  flowBreakdown: { flexDirection: 'row', gap: 5 },
  closingBalanceBlock: { borderTopWidth: 1, borderTopColor: COLORS.line, marginTop: 10, paddingTop: 8, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'baseline', gap: 8 },
  closingCaption: { color: COLORS.muted, fontSize: 12, lineHeight: 16, fontWeight: '700' },
  closingValue: { color: COLORS.ink, fontSize: 24, lineHeight: 30, fontWeight: '900', letterSpacing: -0.6, flexShrink: 1, textAlign: 'right' },
  negativeBalance: { color: COLORS.red },
  summaryBreakdown: { flex: 1, minWidth: 0, backgroundColor: '#F5F6FA', borderRadius: 9, paddingHorizontal: 6, paddingVertical: 3 },
  summaryBreakdownLabel: { color: COLORS.ink, fontSize: 10, lineHeight: 13, fontWeight: '600' },
  summaryBreakdownValue: { color: COLORS.ink, fontSize: 10, lineHeight: 14, fontWeight: '800', marginTop: 1 },
  annualIncomeCard: { backgroundColor: palette.highlightSoft, borderRadius: 18, paddingHorizontal: 13, paddingVertical: 12, marginBottom: 13 },
  annualIncomeTopRow: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  annualIncomeIcon: { width: 39, height: 39, borderRadius: 13, backgroundColor: COLORS.lime, alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  annualIncomeGlyph: { color: COLORS.ink, fontSize: 22, fontWeight: '900' },
  annualIncomeCopy: { flex: 1, minWidth: 0 },
  annualIncomeLabel: { color: COLORS.ink, fontSize: 12, fontWeight: '900' },
  annualIncomeHint: { color: COLORS.muted, fontSize: 9, lineHeight: 12, marginTop: 2 },
  annualIncomeValue: { color: COLORS.ink, fontSize: 20, lineHeight: 26, fontWeight: '900', textAlign: 'right', marginTop: 8 },
  sectionHeader: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginTop: 14, marginBottom: 10 },
  sectionTitle: { color: COLORS.ink, fontSize: 16, fontWeight: '800' },
  sectionAction: { color: COLORS.green, fontSize: 12, fontWeight: '800', paddingVertical: 5, paddingLeft: 10 },
  editHint: { color: COLORS.muted, fontSize: 10, textAlign: 'center', marginTop: 8 },
  listCard: { backgroundColor: COLORS.card, borderRadius: 19, paddingHorizontal: 13, paddingVertical: 3, borderWidth: 1, borderColor: COLORS.line },
  movementRow: { minHeight: 73, paddingVertical: 11, flexDirection: 'row', alignItems: 'center', borderBottomColor: COLORS.line, borderBottomWidth: StyleSheet.hairlineWidth },
  movementIcon: { width: 39, height: 39, borderRadius: 14, backgroundColor: COLORS.background, alignItems: 'center', justifyContent: 'center', marginRight: 10 },
  movementIconText: { color: COLORS.green, fontSize: 20, fontWeight: '800' },
  movementCopy: { flex: 1, marginRight: 8 },
  movementTitle: { color: COLORS.ink, fontSize: 13, fontWeight: '700' },
  movementMeta: { color: COLORS.muted, fontSize: 10, marginTop: 3 },
  movementAmount: { color: COLORS.green, fontSize: 12, fontWeight: '800' },
  expenseAmount: { color: COLORS.ink },
  primaryButton: { minHeight: 52, borderRadius: 17, backgroundColor: COLORS.lime, marginTop: 14, alignItems: 'center', justifyContent: 'center' },
  primaryButtonText: { color: COLORS.ink, fontSize: 13, fontWeight: '800' },
  monthNavigation: { minHeight: 48, flexDirection: 'row', alignItems: 'center', backgroundColor: '#E8EBF5', borderRadius: 13, padding: 4, marginBottom: 8 },
  monthNavigationButton: { width: 40, height: 39, borderRadius: 11, alignItems: 'center', justifyContent: 'center' },
  monthNavigationArrow: { color: COLORS.green, fontSize: 26, lineHeight: 30, fontWeight: '600' },
  monthNavigationLabel: { flex: 1, color: COLORS.ink, fontSize: 13, fontWeight: '800', textAlign: 'center' },
  monthQuickPicker: { flexDirection: 'row', backgroundColor: '#E8EBF5', borderRadius: 13, padding: 4, marginBottom: 13 },
  monthPickerItem: { minHeight: 39, flex: 1, borderRadius: 11, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 5 },
  monthPickerItemActive: { backgroundColor: COLORS.card, shadowColor: '#18223A', shadowOpacity: 0.07, shadowRadius: 4, shadowOffset: { width: 0, height: 2 }, elevation: 1 },
  monthPickerText: { color: COLORS.muted, fontSize: 11, fontWeight: '700' },
  monthPickerTextActive: { color: COLORS.ink },
  compactBalance: { backgroundColor: COLORS.card, borderRadius: 18, borderWidth: 1, borderColor: COLORS.line, padding: 16 },
  compactBalanceLabel: { color: COLORS.muted, fontSize: 11, fontWeight: '600' },
  compactBalanceValue: { color: COLORS.green, fontSize: 26, fontWeight: '800', letterSpacing: -0.7, marginTop: 4 },
  compactBalanceFoot: { color: COLORS.muted, fontSize: 10, lineHeight: 16, marginTop: 7 },
  compactBalanceMinimum: { color: COLORS.ink, fontWeight: '800' },
  compactBreakdown: { marginTop: 3 },
  portfolioTabs: { flexDirection: 'row', flexWrap: 'wrap', marginTop: 4, marginBottom: 10 },
  portfolioCard: { backgroundColor: COLORS.card, borderRadius: 19, borderWidth: 1, borderColor: COLORS.line, padding: 15, marginBottom: 11 },
  portfolioGroup: { marginTop: 14 },
  portfolioGroupTitle: { color: COLORS.ink, fontSize: 14, fontWeight: '800', marginBottom: 6 },
  portfolioDescription: { color: COLORS.muted, fontSize: 11, lineHeight: 16, marginTop: 5 },
  projectFlowSummary: { backgroundColor: '#F2F4F9', borderRadius: 14, padding: 12, marginTop: 12, marginBottom: 12 },
  projectFlowHeading: { color: COLORS.ink, fontSize: 11, fontWeight: '800', marginBottom: 4 },
  projectFlowLine: { minHeight: 43, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: COLORS.line, paddingVertical: 6 },
  projectFlowCopy: { flex: 1, marginRight: 8 },
  projectFlowLabel: { color: COLORS.ink, fontSize: 10, fontWeight: '800' },
  projectFlowDetail: { color: COLORS.muted, fontSize: 9, lineHeight: 13, marginTop: 2 },
  projectFlowNet: { color: COLORS.green, fontSize: 11, fontWeight: '800' },
  projectFlowNegative: { color: COLORS.red },
  projectFlowTotal: { minHeight: 36, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', borderTopWidth: 1, borderTopColor: COLORS.line, marginTop: 2, paddingTop: 8 },
  projectFlowTotalLabel: { color: COLORS.ink, fontSize: 10, fontWeight: '800', flex: 1, marginRight: 8 },
  projectFlowTotalValue: { color: COLORS.green, fontSize: 12, fontWeight: '900' },
  portfolioFootnote: { color: COLORS.muted, fontSize: 10, lineHeight: 15, marginHorizontal: 3, marginBottom: 10 },
  moneyCard: { backgroundColor: COLORS.card, borderRadius: 19, borderWidth: 1, borderColor: COLORS.line, padding: 16, marginBottom: 10 },
  moneyTypeTitle: { color: COLORS.muted, fontSize: 11, fontWeight: '800' },
  moneyTypeValue: { color: COLORS.green, fontSize: 25, fontWeight: '800', marginTop: 5 },
  profileHero: { backgroundColor: palette.inkStrong, borderRadius: 22, padding: 18, marginBottom: 13 },
  profileIdentityRow: { flexDirection: 'row', alignItems: 'center', gap: 13 },
  profileAvatar: { width: 54, height: 54, borderRadius: 19, backgroundColor: palette.highlight, alignItems: 'center', justifyContent: 'center' },
  profileInitials: { color: palette.inkStrong, fontSize: 20, fontWeight: '900' },
  profileIdentityCopy: { flex: 1, minWidth: 0 },
  profileName: { color: palette.surface, fontSize: 21, lineHeight: 25, fontWeight: '900' },
  profileLocalBadge: { alignSelf: 'flex-start', backgroundColor: '#2B3C68', borderRadius: 999, paddingHorizontal: 9, paddingVertical: 4, marginTop: 6 },
  profileLocalBadgeText: { color: '#D6DEFF', fontSize: 9, fontWeight: '900', letterSpacing: 1.1 },
  profileHeroNote: { color: '#D7DEEF', fontSize: 12, lineHeight: 18, marginTop: 16 },
  profilePanel: { backgroundColor: palette.surface, borderRadius: 18, borderWidth: 1, borderColor: palette.line, padding: 15, marginBottom: 11, gap: 12 },
  profilePanelHeading: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  profileSectionMark: { width: 35, height: 35, borderRadius: 12, backgroundColor: palette.primarySoft, alignItems: 'center', justifyContent: 'center' },
  profilePanelTitle: { color: COLORS.ink, fontSize: 15, lineHeight: 20, fontWeight: '900' },
  profileInfoRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: palette.line, paddingTop: 10 },
  profileInfoLabel: { color: COLORS.muted, fontSize: 11, lineHeight: 16 },
  profileInfoValue: { color: COLORS.ink, fontSize: 12, fontWeight: '800', textAlign: 'right', flexShrink: 1 },
  profileHint: { color: COLORS.muted, fontSize: 11, lineHeight: 16 },
  profilePrimaryAction: { minHeight: 45, alignItems: 'center', justifyContent: 'center', backgroundColor: palette.highlight, borderRadius: 12, paddingHorizontal: 14 },
  profilePrimaryActionText: { color: palette.inkStrong, fontSize: 12, fontWeight: '900' },
  profileSecurityMark: { width: 35, height: 35, borderRadius: 12, backgroundColor: palette.positiveSoft, alignItems: 'center', justifyContent: 'center' },
  profileSecurityGlyph: { color: palette.positive, fontSize: 19, fontWeight: '900' },
  profileSecurityCopy: { flex: 1, minWidth: 0, gap: 2 },
  profileSecondaryAction: { minHeight: 46, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', borderWidth: 1, borderColor: palette.primaryBorder, borderRadius: 12, backgroundColor: palette.primarySoft, paddingHorizontal: 13 },
  profileSecondaryActionText: { color: palette.primary, fontSize: 12, fontWeight: '900' },
  profileActionArrow: { color: palette.primary, fontSize: 23, lineHeight: 28 },
  profileLockAction: { minHeight: 44, borderRadius: 12, borderWidth: 1, borderColor: palette.line, backgroundColor: palette.surface, alignItems: 'center', justifyContent: 'center', marginBottom: 14 },
  profileLockActionText: { color: palette.muted, fontSize: 12, fontWeight: '800' },
  movementFilters: { marginTop: 14 },
  filterLabel: { color: COLORS.muted, fontSize: 10, fontWeight: '800', marginBottom: 6 },
  filterChipRow: { paddingBottom: 8, paddingRight: 4 },
  filterChip: { minHeight: 40, borderRadius: 11, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, paddingHorizontal: 11, marginRight: 7, alignItems: 'center', justifyContent: 'center' },
  filterChipActive: { backgroundColor: COLORS.greenSoft, borderColor: '#AEBBFF' },
  filterChipText: { color: COLORS.muted, fontSize: 10, fontWeight: '700' },
  filterChipTextActive: { color: COLORS.green, fontWeight: '800' },
  searchAndSort: { flexDirection: 'row', alignItems: 'center', marginTop: 3 },
  searchInput: { flex: 1, minWidth: 0 },
  sortButton: { minHeight: 43, paddingHorizontal: 11, marginLeft: 8, borderRadius: 12, backgroundColor: COLORS.greenSoft, alignItems: 'center', justifyContent: 'center' },
  sortButtonText: { color: COLORS.green, fontSize: 10, fontWeight: '800' },
  resetFiltersButton: { alignSelf: 'flex-end', paddingVertical: 7, paddingLeft: 12 },
  resetFiltersText: { color: COLORS.green, fontSize: 10, fontWeight: '800' },
  emptyCard: { padding: 17, borderRadius: 17, backgroundColor: COLORS.card, borderWidth: 1, borderColor: COLORS.line, alignItems: 'center' },
  emptyTitle: { color: COLORS.ink, fontWeight: '800', fontSize: 15 },
  emptyText: { color: COLORS.muted, fontSize: 12, lineHeight: 18, textAlign: 'center', marginTop: 5 },
  bottomBar: { minHeight: 74, backgroundColor: palette.inkStrong, borderTopColor: palette.inkStrong, borderTopWidth: 1, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-around', paddingHorizontal: 4, paddingBottom: Platform.OS === 'android' ? 2 : 0 },
  tabButton: { flex: 1, minWidth: 0, minHeight: 56, marginHorizontal: 2, borderRadius: 13, alignItems: 'center', justifyContent: 'center' },
  tabButtonActive: { backgroundColor: COLORS.lime },
  tabLabel: { color: palette.navigationText, fontSize: 9, fontWeight: '600', marginTop: 2 },
  tabLabelActive: { color: palette.inkStrong, fontWeight: '900' },
  modalBackdrop: { flex: 1, backgroundColor: 'rgba(17, 27, 49, 0.58)', justifyContent: 'flex-end' },
  modalDismissArea: { flex: 1 },
  formSheet: { maxHeight: '94%', backgroundColor: COLORS.background, borderTopLeftRadius: 25, borderTopRightRadius: 25, paddingTop: 9, paddingHorizontal: 18 },
  formHandle: { alignSelf: 'center', width: 37, height: 4, borderRadius: 2, backgroundColor: '#C9CFDB', marginBottom: 12 },
  formHeader: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 },
  formEyebrow: { color: COLORS.green, fontSize: 9, fontWeight: '900', letterSpacing: 1.2 },
  formTitle: { color: COLORS.ink, fontSize: 22, fontWeight: '800', marginTop: 3 },
  closeButton: { color: COLORS.muted, fontSize: 28, paddingHorizontal: 5 },
  formBody: { flexShrink: 1 },
  formScroll: { paddingBottom: 14 },
  formFooter: { paddingTop: 10, paddingBottom: Platform.OS === 'ios' ? 16 : 12, borderTopWidth: 1, borderTopColor: COLORS.line, backgroundColor: COLORS.background },
  detailsCard: { marginTop: 14, borderRadius: 14, backgroundColor: '#EBEEF6', borderWidth: 1, borderColor: COLORS.line, overflow: 'hidden' },
  detailsToggle: { minHeight: 58, paddingHorizontal: 13, paddingVertical: 10, flexDirection: 'row', alignItems: 'center' },
  detailsCopy: { flex: 1, marginRight: 10 },
  detailsTitle: { color: COLORS.ink, fontSize: 13, fontWeight: '900' },
  detailsSummary: { color: COLORS.muted, fontSize: 11, lineHeight: 16, marginTop: 4 },
  detailsToggleText: { color: COLORS.green, fontSize: 10, fontWeight: '900' },
  detailsContent: { paddingHorizontal: 12, paddingBottom: 12, borderTopWidth: 1, borderTopColor: COLORS.line },
  segmentRow: { flexDirection: 'row', gap: 7 },
  segmentButton: { flex: 1, minHeight: 44, borderRadius: 12, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 5 },
  segmentButtonActive: { borderColor: COLORS.green, backgroundColor: COLORS.green },
  segmentText: { color: COLORS.muted, fontSize: 11, fontWeight: '700' },
  segmentTextActive: { color: '#FFFFFF' },
  formChipRow: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', paddingVertical: 2 },
  field: { marginTop: 11 },
  fieldHeader: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 6 },
  fieldLabel: { color: COLORS.ink, fontSize: 12, fontWeight: '800' },
  fieldHint: { color: COLORS.muted, fontSize: 10 },
  input: { minHeight: 45, borderRadius: 12, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, paddingHorizontal: 12, color: COLORS.ink, fontSize: 14 },
  projectDescriptionInput: { minHeight: 92, paddingTop: 11 },
  formError: { color: COLORS.red, fontSize: 12, marginBottom: 8 },
  saveButton: { minHeight: 52, borderRadius: 15, backgroundColor: COLORS.green, alignItems: 'center', justifyContent: 'center', marginTop: 0 },
  saveButtonText: { color: '#FFFFFF', fontSize: 13, fontWeight: '800' },
  formFootnote: { color: COLORS.muted, fontSize: 10, lineHeight: 15, textAlign: 'center', marginTop: 7, marginBottom: 0 },
});
