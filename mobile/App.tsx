import { KeyboardAwareScrollView } from './src/ui/KeyboardAwareScrollView';
import { DateCalendar } from './src/ui/DateCalendar';
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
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
  Text as NativeText,
  type TextProps,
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
import { getThemePalette, paletteFor, setActiveThemeMode, type ThemeMode } from './src/ui/theme';

type Screen = 'home' | 'movements' | 'views' | 'workspace' | 'profile';
type PortfolioView = 'cards' | 'projects' | 'money';
type NatureFilter = 'all' | MovementNature;
type DirectionFilter = 'all' | MovementDirection;
type SortOrder = 'newest' | 'oldest';
type MovementFilters = { nature: NatureFilter; direction: DirectionFilter; sortOrder: SortOrder; searchText: string };
type AppSymbolName = 'home' | 'movements' | 'views' | 'organize' | 'profile' | 'add' | 'filter' | 'moon' | 'sun';

const DEFAULT_MOVEMENT_FILTERS: MovementFilters = { nature: 'all', direction: 'all', sortOrder: 'newest', searchText: '' };

const APP_SYMBOLS = {
  home: { ios: 'house.fill', android: 'home', web: 'home' },
  movements: { ios: 'list.bullet.rectangle', android: 'receipt_long', web: 'receipt_long' },
  views: { ios: 'chart.bar.xaxis', android: 'insights', web: 'insights' },
  organize: { ios: 'square.grid.2x2', android: 'grid_view', web: 'grid_view' },
  profile: { ios: 'person.crop.circle', android: 'account_circle', web: 'account_circle' },
  add: { ios: 'plus', android: 'add', web: 'add' },
  filter: { ios: 'line.3.horizontal.decrease', android: 'filter_list', web: 'filter_list' },
  moon: { ios: 'moon.fill', android: 'dark_mode', web: 'dark_mode' },
  sun: { ios: 'sun.max.fill', android: 'light_mode', web: 'light_mode' },
} as const;

const COLORS = {
  get background() { return getThemePalette().canvas; },
  get card() { return getThemePalette().surface; },
  get ink() { return getThemePalette().ink; },
  get inkStrong() { return getThemePalette().inkStrong; },
  get muted() { return getThemePalette().muted; },
  get line() { return getThemePalette().line; },
  get green() { return getThemePalette().primary; },
  get greenSoft() { return getThemePalette().primarySoft; },
  get lime() { return getThemePalette().highlight; },
  get red() { return getThemePalette().danger; },
  get navigationText() { return getThemePalette().navigationText; },
};

function Text({ style, ...props }: TextProps) {
  return <NativeText {...props} style={[{ color: COLORS.ink }, style]} />;
}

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

function projectIsEffectiveOn(project: BookProject, date: NonNullable<Movement['occurredOn']>): boolean {
  return (project.effectiveFrom == null || project.effectiveFrom <= date)
    && (project.closedOn == null || date <= project.closedOn);
}

function projectStatusLabel(project: BookProject, today: NonNullable<Movement['occurredOn']>): string {
  if (project.closedOn != null) {
    return `Encerrado em ${formatBrazilianDate(project.closedOn)}${project.effectiveFrom ? ` · vigente desde ${formatBrazilianDate(project.effectiveFrom)}` : ''}`;
  }
  if (project.effectiveFrom != null && project.effectiveFrom > today) return `Começa em ${formatBrazilianDate(project.effectiveFrom)}`;
  return project.effectiveFrom ? `Vigente desde ${formatBrazilianDate(project.effectiveFrom)}` : 'Vigência inicial não registrada';
}

function movementPaymentLabel(movement: Movement, cards: readonly CreditCard[]): string {
  const method = paymentMethodForMovement(movement);
  if (method === 'credit-card' && movement.cardId !== null) {
    return `Crédito · ${movementLabel(movement.cardId, cards) ?? 'Cartão'}`;
  }
  return paymentMethodLabel(method);
}

function MovementRow({ movement, projects, categories, cards, onPress }: {
  movement: Movement; projects: readonly BookProject[]; categories: readonly Category[]; cards: readonly CreditCard[]; onPress?: () => void;
}) {
  const displayDate = displayDateOf(movement);
  const displayTime = displayTimeOf(movement);
  const cashDate = movement.settledOn ?? movement.plannedSettlementOn;
  const amount = movement.direction === 'expense'
    ? -movement.amountMinor
    : movement.amountMinor;
  const isForecast = movement.nature !== 'realized';
  const categoryName = movementLabel(movement.categoryId ?? null, categories);
  const projectName = movementLabel(movement.projectId, projects);
  const category = categories.find((entry) => entry.id === movement.categoryId);
  const projectIsCategory = category?.type === 'project' || !categoryName || categoryName === projectName;
  const displayedCategoryName = projectName && projectIsCategory ? projectName : categoryName;
  const movementLabels = [
    movementPaymentLabel(movement, cards),
    displayedCategoryName ? `Categoria: ${displayedCategoryName}` : null,
    projectName && !projectIsCategory ? `Projeto: ${projectName}` : null,
  ].filter(Boolean).join(' · ');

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
        <Text style={styles.movementMeta}>{movementLabels}</Text>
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

export default function App({ store, username, onSettings, onLock, themeMode: initialThemeMode = 'light', onThemeModeChange }: {
  store: FinanceStore; username?: string; onSettings?: () => void; onLock?: () => void;
  themeMode?: ThemeMode; onThemeModeChange?: (mode: ThemeMode) => void;
}) {
  const [themeMode, setThemeMode] = useState<ThemeMode>(initialThemeMode);
  useEffect(() => {
    setThemeMode(initialThemeMode);
    setActiveThemeMode(initialThemeMode);
  }, [initialThemeMode]);
  setActiveThemeMode(themeMode);
  styles = APP_STYLES[themeMode];
  const toggleTheme = () => {
    const nextTheme = themeMode === 'light' ? 'dark' : 'light';
    setActiveThemeMode(nextTheme);
    setThemeMode(nextTheme);
    onThemeModeChange?.(nextTheme);
  };
  const [screen, setScreen] = useState<Screen>('home');
  const [portfolioView, setPortfolioView] = useState<PortfolioView>('cards');
  const [monthOffset, setMonthOffset] = useState(0);
  const [movementFilters, setMovementFilters] = useState<MovementFilters>(DEFAULT_MOVEMENT_FILTERS);
  const [filterDraft, setFilterDraft] = useState<MovementFilters>(DEFAULT_MOVEMENT_FILTERS);
  const [filterModalOpen, setFilterModalOpen] = useState(false);
  const [safeSpendScenario, setSafeSpendScenario] = useState<SafeSpendScenario>('conservative');
  const [formOpen, setFormOpen] = useState(false);
  const [projectFormOpen, setProjectFormOpen] = useState(false);
  const [closingProjectId, setClosingProjectId] = useState<string | null>(null);
  const [editingMovement, setEditingMovement] = useState<Movement | null>(null);
  const nextMovementId = useRef(1);
  const nextProjectId = useRef(1);
  const [ledger] = useState(() => ({ store }));
  const [book, setBook] = useState<FinanceBook>(() => ledger.store.snapshot());
  const [profileEditor, setProfileEditor] = useState<EditorDefinition | null>(null);
  const projects = book.projects;
  const closingProject = projects.find((project) => project.id === closingProjectId) ?? null;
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
    const normalizedSearch = movementFilters.searchText.trim().toLocaleLowerCase('pt-BR');
    const filtered = visibleMovements.filter((movement) => {
      const matchesNature = movementFilters.nature === 'all' || movement.nature === movementFilters.nature;
      const matchesDirection = movementFilters.direction === 'all' || movement.direction === movementFilters.direction;
      const matchesSearch = normalizedSearch.length === 0
        || movement.title.toLocaleLowerCase('pt-BR').includes(normalizedSearch);
      return matchesNature && matchesDirection && matchesSearch;
    });

    if (movementFilters.sortOrder === 'oldest') filtered.reverse();
    return filtered;
  }, [movementFilters, visibleMovements]);
  const filtersAreActive = movementFilters.nature !== 'all'
    || movementFilters.direction !== 'all'
    || movementFilters.searchText.trim().length > 0
    || movementFilters.sortOrder !== 'newest';
  const activeFilterCount = [
    movementFilters.nature !== 'all',
    movementFilters.direction !== 'all',
    movementFilters.searchText.trim().length > 0,
    movementFilters.sortOrder !== 'newest',
  ].filter(Boolean).length;

  const openMovementFilters = () => {
    setFilterDraft({ ...movementFilters });
    setFilterModalOpen(true);
  };

  const applyMovementFilters = () => {
    setMovementFilters({ ...filterDraft });
    setFilterModalOpen(false);
  };

  const openNewMovement = () => {
    pendingSave.current = null;
    setEditingMovement(null);
    setFormOpen(true);
  };

  const openEditMovement = (movement: Movement) => {
    if (movement.operationId) { setSelectedOperationId(movement.operationId); setScreen('workspace'); return; }
    if ((movement.recurrenceKey && !book.recurrenceRules.find((rule) => movement.recurrenceKey?.startsWith(`${rule.id}:`) && rule.simpleTemplate)) || movement.flowKind === 'transfer' || movement.flowKind === 'investment') { setScreen('workspace'); return; }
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
    repeatMonths: number;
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
      ...(editingMovement?.recurrenceKey ? { recurrenceKey: editingMovement.recurrenceKey } : {}),
      occurredTime: isRealized || editingMovement?.occurredOn ? input.occurredTime : null,
      settledTime: isRealized ? input.settledTime : null,
      occurredOn: isRealized || editingMovement?.occurredOn ? input.eventDate : null,
      expectedOn: isRealized || editingMovement?.occurredOn
        ? editingMovement?.expectedOn ?? null
        : input.eventDate,
      plannedSettlementOn: isRealized ? null : input.cashDate,
      settledOn: isRealized ? input.cashDate : null,
    };

    const context = { requestId: pendingSave.current.requestId, recordedAt: pendingSave.current.recordedAt, today };
    if (input.repeatMonths > 1 && !editingMovement) {
      ledger.store.execute({ kind: 'save-movement-series', movement: nextMovement, months: input.repeatMonths,
        ruleId: `${nextMovement.id}:series` }, context);
    } else {
      ledger.store.save({ ...context, movement: nextMovement });
    }
    setBook(ledger.store.snapshot());
    setEditingMovement(null);
    setFormOpen(false);
    setScreen('movements');
    setMonthOffset(0);
    setMovementFilters({ ...DEFAULT_MOVEMENT_FILTERS });
  };

  const saveProject = (name: string, description: string, effectiveFrom: NonNullable<Movement['occurredOn']>) => {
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
      effectiveFrom,
      closedOn: null,
    };
    ledger.store.execute({ kind: 'save-project', project }, { requestId: `project-${Date.now()}-${nextRequestId.current++}`, recordedAt: new Date().toISOString(), today });
    setBook(ledger.store.snapshot());
    setPortfolioView('projects');
    setScreen('views');
    setProjectFormOpen(false);
  };

  const closeProject = (closedOn: NonNullable<Movement['occurredOn']>) => {
    if (!closingProjectId) return;
    ledger.store.execute({ kind: 'close-project', projectId: closingProjectId, closedOn }, {
      requestId: `close-project-${Date.now()}-${nextRequestId.current++}`,
      recordedAt: new Date().toISOString(), today,
    });
    setBook(ledger.store.snapshot());
    setClosingProjectId(null);
  };

  const saveCardFromMovement = (name: string): string => {
    const existing = book.cards.find((card) => card.name.trim().toLocaleLowerCase('pt-BR') === name.trim().toLocaleLowerCase('pt-BR'));
    if (existing) return existing.id;
    const requestId = `card-${Date.now()}-${nextRequestId.current++}`;
    const card: CreditCard = { id: requestId, name: name.trim() };
    ledger.store.execute({ kind: 'save-card', card }, { requestId, recordedAt: new Date().toISOString(), today });
    setBook(ledger.store.snapshot());
    return card.id;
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
    <SafeAreaView style={styles.safeArea} testID="safe-area">
      <StatusBar barStyle={themeMode === 'dark' ? 'light-content' : 'dark-content'} />
      <View style={styles.appShell}>
        <View style={styles.topBar}>
          <View>
            <Text style={styles.brand}>myFinance</Text>
            <Text style={styles.brandSub}>FINANÇAS DO SEU JEITO</Text>
          </View>
          <View style={styles.topActions}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={themeMode === 'light' ? 'Ativar tema escuro' : 'Ativar tema claro'}
              testID="theme-toggle-button"
              onPress={toggleTheme}
              style={styles.themeButton}
            >
              <AppSymbol name={themeMode === 'light' ? 'moon' : 'sun'} size={20} color={COLORS.ink} />
            </Pressable>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="Adicionar movimentação"
              testID="add-movement-button"
              onPress={openNewMovement}
              style={styles.addButton}
            >
              <AppSymbol name="add" size={24} color={COLORS.inkStrong} />
            </Pressable>
          </View>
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
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={filtersAreActive ? `Abrir filtros de movimentações, ${activeFilterCount} ativos` : 'Abrir filtros de movimentações'}
                  testID="movement-filter-open-button"
                  onPress={openMovementFilters}
                  style={styles.filterOpenButton}
                >
                  <AppSymbol name="filter" size={18} color={COLORS.green} />
                  <Text style={styles.filterOpenButtonText}>Filtrar</Text>
                  {filtersAreActive ? (
                    <View style={styles.filterCountBadge}>
                      <Text style={styles.filterCountText}>{activeFilterCount}</Text>
                    </View>
                  ) : null}
                </Pressable>
              </View>

              <SectionHeader
                title={`${filteredMovements.length} movimentações`}
                action="＋ Nova"
                onPress={openNewMovement}
              />
              {filteredMovements.length > 0 ? (
                <View style={styles.listCard}>
                  {filteredMovements.map((movement) => (
                    <MovementRow key={movement.id} movement={movement} projects={projects} categories={book.categories} cards={book.cards} onPress={() => openEditMovement(movement)} />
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
                                <MovementRow key={movement.id} movement={movement} projects={projects} categories={book.categories} cards={book.cards} onPress={() => openEditMovement(movement)} />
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
                    Cada projeto é uma categoria do tipo Projeto. Informe quando começa a valer; ao encerrá-lo, ele deixa de classificar novas movimentações e o histórico continua preservado.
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
                        <Text style={styles.projectStatus} testID={`project-status-${project.id}`}>{projectStatusLabel(project, today)}</Text>
                        <ProjectFlowOverview projectId={project.id} summary={projectFlow} />
                        {projectMovements.length ? (
                          <View style={styles.listCard}>
                            {projectMovements.map((movement) => (
                              <MovementRow key={movement.id} movement={movement} projects={projects} categories={book.categories} cards={book.cards} onPress={() => openEditMovement(movement)} />
                            ))}
                          </View>
                        ) : (
                          <Text style={styles.portfolioDescription}>Nenhum lançamento vinculado.</Text>
                        )}
                        {project.closedOn == null && (project.effectiveFrom == null || project.effectiveFrom <= today) ? (
                          <Pressable accessibilityRole="button" testID={`close-project-${project.id}`} onPress={() => setClosingProjectId(project.id)} style={styles.closeProjectButton}>
                            <Text style={styles.closeProjectButtonText}>Encerrar projeto</Text>
                          </Pressable>
                        ) : null}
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
        onCreateCard={saveCardFromMovement}
        onActions={editingMovement && !editingMovement.recurrenceKey ? () => {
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
        today={today}
        projects={projects}
        onClose={() => setProjectFormOpen(false)}
        onSave={saveProject}
      />
      <ProjectCloseModal
        visible={closingProject !== null}
        project={closingProject}
        closedOn={today}
        onClose={() => setClosingProjectId(null)}
        onConfirm={closeProject}
      />
      <MovementFiltersModal
        visible={filterModalOpen}
        filters={filterDraft}
        onChange={setFilterDraft}
        onClose={() => setFilterModalOpen(false)}
        onReset={() => setFilterDraft({ ...DEFAULT_MOVEMENT_FILTERS })}
        onApply={applyMovementFilters}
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
    <View style={styles.profileHero} testID="profile-hero">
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

function MovementFiltersModal({ visible, filters, onChange, onClose, onReset, onApply }: {
  visible: boolean;
  filters: MovementFilters;
  onChange(filters: MovementFilters): void;
  onClose(): void;
  onReset(): void;
  onApply(): void;
}) {
  const update = (changes: Partial<MovementFilters>) => onChange({ ...filters, ...changes });

  return (
    <Modal
      visible={visible}
      transparent
      animationType="slide"
      onRequestClose={onClose}
      statusBarTranslucent
      testID="movement-filters-modal"
    >
      <KeyboardAvoidingView style={styles.modalBackdrop} behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
        <Pressable style={styles.modalDismissArea} onPress={onClose} accessibilityLabel="Fechar filtros" />
        <View style={styles.filterSheet}>
          <View style={styles.formHandle} />
          <View style={styles.formHeader}>
            <View>
              <Text style={styles.formEyebrow}>SUA LISTA</Text>
              <Text style={styles.filterTitle}>Filtrar movimentações</Text>
            </View>
            <Pressable onPress={onClose} accessibilityRole="button" accessibilityLabel="Fechar filtros" testID="close-movement-filters-button">
              <Text style={styles.closeButton}>×</Text>
            </Pressable>
          </View>

          <KeyboardAwareScrollView style={styles.formBody} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false} contentContainerStyle={styles.filterContent}>
            <View style={styles.filterSection}>
              <Text style={styles.filterSectionTitle}>Situação</Text>
              <View style={styles.formChipRow}>
                <FilterChip label="Todas" selected={filters.nature === 'all'} testID="filter-nature-all" onPress={() => update({ nature: 'all' })} />
                <FilterChip label="Realizado" selected={filters.nature === 'realized'} testID="filter-nature-realized" onPress={() => update({ nature: 'realized' })} />
                <FilterChip label="Compromisso" selected={filters.nature === 'commitment'} testID="filter-nature-commitment" onPress={() => update({ nature: 'commitment' })} />
                <FilterChip label="Previsão" selected={filters.nature === 'forecast'} testID="filter-nature-forecast" onPress={() => update({ nature: 'forecast' })} />
              </View>
            </View>

            <View style={styles.filterSection}>
              <Text style={styles.filterSectionTitle}>Tipo de movimento</Text>
              <View style={styles.formChipRow}>
                <FilterChip label="Entradas e saídas" selected={filters.direction === 'all'} testID="filter-direction-all" onPress={() => update({ direction: 'all' })} />
                <FilterChip label="Entradas" selected={filters.direction === 'income'} testID="filter-direction-income" onPress={() => update({ direction: 'income' })} />
                <FilterChip label="Saídas" selected={filters.direction === 'expense'} testID="filter-direction-expense" onPress={() => update({ direction: 'expense' })} />
              </View>
            </View>

            <View style={styles.filterSection}>
              <Text style={styles.filterSectionTitle}>Descrição</Text>
              <TextInput
                accessibilityLabel="Buscar movimentações"
                testID="movement-search-input"
                value={filters.searchText}
                onChangeText={(searchText) => update({ searchText })}
                placeholder="Buscar descrição"
                placeholderTextColor={COLORS.muted}
                autoCapitalize="none"
                style={[styles.input, styles.filterSearchInput]}
                maxLength={80}
              />
            </View>

            <View style={styles.filterSection}>
              <Text style={styles.filterSectionTitle}>Ordenação</Text>
              <View style={styles.formChipRow}>
                <FilterChip label="Recentes primeiro" selected={filters.sortOrder === 'newest'} testID="filter-sort-newest" onPress={() => update({ sortOrder: 'newest' })} />
                <FilterChip label="Antigas primeiro" selected={filters.sortOrder === 'oldest'} testID="filter-sort-oldest" onPress={() => update({ sortOrder: 'oldest' })} />
              </View>
            </View>
          </KeyboardAwareScrollView>

          <View style={styles.filterFooter}>
            <Pressable accessibilityRole="button" testID="reset-movement-filters-button" onPress={onReset} style={styles.filterResetButton}>
              <Text style={styles.filterResetText}>Limpar</Text>
            </Pressable>
            <Pressable accessibilityRole="button" testID="apply-movement-filters-button" onPress={onApply} style={styles.filterApplyButton}>
              <Text style={styles.filterApplyText}>Aplicar filtros</Text>
            </Pressable>
          </View>
        </View>
      </KeyboardAvoidingView>
    </Modal>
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
      <AppSymbol name={icon} size={22} color={active ? COLORS.inkStrong : COLORS.navigationText} />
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
  onCreateCard,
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
  onCreateCard: (name: string) => string;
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
    repeatMonths: number;
  }) => void;
}) {
  const [title, setTitle] = useState('');
  const [amountText, setAmountText] = useState('');
  const [eventDateText, setEventDateText] = useState('');
  const [cashDateText, setCashDateText] = useState('');
  const [cashDateFollowsEvent, setCashDateFollowsEvent] = useState(true);
  const [repeatMode, setRepeatMode] = useState<'none' | 'next' | 'until'>('none');
  const [repeatMonths, setRepeatMonths] = useState(2);
  const [direction, setDirection] = useState<MovementDirection>('expense');
  const [paymentMethod, setPaymentMethod] = useState<MovementPaymentMethod>('debit');
  const [nature, setNature] = useState<MovementNature>('realized');
  const [cardId, setCardId] = useState<string | null>(null);
  const [newCardName, setNewCardName] = useState('');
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
      setCashDateFollowsEvent(eventDate === cashDate);
      setDirection(movement.direction);
      setPaymentMethod(paymentMethodForMovement(movement));
      setNature(movement.nature);
      setCardId(movement.cardId);
      setNewCardName('');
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
      setCashDateFollowsEvent(true);
      setDirection('expense');
      setPaymentMethod('debit');
      setNature('realized');
      setCardId(null);
      setNewCardName('');
      setProjectId(null);
      setAccountId(accounts.find((account) => account.kind === 'cash' && account.moneyType === 'digital')?.id);
      setCategoryId(null);
      setOccurredTime(''); setSettledTime('');
      setDetailsExpanded(false);
    }
    setRepeatMode('none'); setRepeatMonths(2);
    setError(null);
  };

  const changeEventDate = (value: string) => {
    setEventDateText(value);
    if (cashDateFollowsEvent && parseBrazilianDate(value)) setCashDateText(value);
  };
  const changeCashDate = (value: string) => {
    setCashDateText(value);
    setCashDateFollowsEvent(value === eventDateText);
  };

  const selectPaymentMethod = (method: MovementPaymentMethod) => {
    setPaymentMethod(method);
    if (method === 'credit-card') {
      setCardId(cards.length === 1 ? cards[0]!.id : null);
      setNature('commitment');
      setAccountId(undefined);
      return;
    }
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
    setAccountId(undefined);
  };

  const moneyType = moneyTypeForPaymentMethod(paymentMethod);
  const paymentOptions: readonly { method: MovementPaymentMethod; label: string }[] = direction === 'expense'
    ? [
      { method: 'debit', label: 'Débito' }, { method: 'pix', label: 'Pix' }, { method: 'transfer', label: 'Transferência' },
      { method: 'physical-cash', label: 'Dinheiro físico' }, { method: 'credit-card', label: 'Crédito' },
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
    if (repeatMode !== 'none' && !eventDate) {
      setError('Escolha a data do fato para repetir o registro.');
      return;
    }
    if (repeatMode !== 'none' && eventDate) {
      try { monthAtOffset(monthOf(eventDate), (repeatMode === 'next' ? 2 : repeatMonths) - 1); }
      catch { setError('O mês final está fora do calendário disponível.'); return; }
    }
    if (!cashDate || (eventDateText.trim() !== '' && !eventDate)) {
      setError('Confira as datas no formato DD/MM/AAAA.');
      return;
    }
    if (nature === 'realized' && cashDate > today) {
      setError('Pagamento futuro deve ficar como compromisso ou previsão.');
      return;
    }
    if (paymentMethod === 'credit-card' && cardId === null) {
      setError('Selecione ou cadastre o cartão de crédito.');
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
      repeatMonths: repeatMode === 'none' ? 1 : repeatMode === 'next' ? 2 : repeatMonths,
    }); } catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível salvar o registro.'); }
  };

  let repeatEndLabel = 'Escolha a data do fato';
  const eventForRepeat = parseBrazilianDate(eventDateText);
  if (eventForRepeat) {
    try { repeatEndLabel = monthLabel(monthAtOffset(monthOf(eventForRepeat), repeatMonths - 1)); }
    catch { repeatEndLabel = 'Mês final fora do calendário'; }
  }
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
  const projectCategoryId = categories.find((category) => category.type === 'project')?.id ?? null;
  const projectEventDate = parseBrazilianDate(eventDateText) ?? today;
  const projectsForEvent = projects.filter((project) => projectIsEffectiveOn(project, projectEventDate));
  const selectedProjectIsCategory = selectedProject !== undefined
    && (selectedCategory?.type === 'project' || selectedCategory === undefined || selectedCategory.name === selectedProject.name);
  const detailsSummary = [
    selectedCard ? `Crédito · ${selectedCard.name}` : paymentMethodLabel(paymentMethod),
    selectedAccount ? `Conta: ${selectedAccount.name}` : null,
    selectedProject ? `${selectedProjectIsCategory ? 'Categoria' : 'Projeto'}: ${selectedProject.name}` : null,
    selectedCategory && !selectedProjectIsCategory ? `Categoria: ${selectedCategory.name}` : null,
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

          <KeyboardAwareScrollView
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

            <Field label={eventFieldLabel} hint="Toque para escolher no calendário.">
              <DateCalendar label={eventFieldLabel} value={eventDateText} onChange={changeEventDate} allowClear />
            </Field>

            <Field label="Valor" hint="Em reais (R$)">
              <TextInput
                accessibilityLabel="Valor em reais"
                testID="movement-amount-input"
                value={amountText}
                onChangeText={setAmountText}
                placeholder="0,00"
                placeholderTextColor={COLORS.muted}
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
                placeholderTextColor={COLORS.muted}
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
              <DateCalendar label={cashFieldLabel} value={cashDateText} onChange={changeCashDate} />
            </Field>

            {!movement ? <Field label="Repetir registro" hint="As próximas ocorrências serão previsões, sem pagamento automático.">
              <View style={styles.segmentRow}>
                <SegmentButton label="Não repetir" active={repeatMode === 'none'} onPress={() => setRepeatMode('none')} />
                <SegmentButton label="Próximo mês" active={repeatMode === 'next'} onPress={() => setRepeatMode('next')} />
                <SegmentButton label="Até um mês" active={repeatMode === 'until'} onPress={() => setRepeatMode('until')} />
              </View>
              {repeatMode === 'until' ? <>
                <Text accessibilityLabel="Mês final da repetição" style={styles.formFootnote}>{repeatEndLabel} · {repeatMonths} meses</Text>
                <View style={styles.segmentRow}>
                  <SegmentButton label="−12" active={false} onPress={() => setRepeatMonths((n) => Math.max(2, n - 12))} />
                  <SegmentButton label="−" active={false} onPress={() => setRepeatMonths((n) => Math.max(2, n - 1))} />
                  <SegmentButton label="+" active={false} onPress={() => setRepeatMonths((n) => Math.min(36, n + 1))} />
                  <SegmentButton label="+12" active={false} onPress={() => setRepeatMonths((n) => Math.min(36, n + 12))} />
                </View>
              </> : null}
            </Field> : null}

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
                    </View>
                    <Text style={styles.formFootnote}>
                      Pix, débito e transferência usam o caixa digital. Dinheiro físico integra o total e fica separado.
                      {paymentMethod === 'credit-card' ? ' Crédito fica vinculado ao cartão e à fatura.' : ''}
                      {cardId !== null ? ' A data da compra e a data prevista para pagar a fatura ficam separadas.' : ''}
                    </Text>
                  </Field>

                  {direction === 'expense' && paymentMethod === 'credit-card' ? <Field label="Cartão de crédito">
                    {cards.length ? <View style={styles.formChipRow}>
                      {cards.map((card) => <FilterChip key={card.id} label={card.name} selected={cardId === card.id}
                        testID={`movement-card-${card.id}`} onPress={() => selectCard(card.id)} />)}
                    </View> : <View style={styles.cardCreatePanel}>
                      <Text style={styles.formFootnote}>Cadastre o cartão para vincular a compra e acompanhar a fatura.</Text>
                      <TextInput accessibilityLabel="Nome do cartão" testID="movement-card-name-input" value={newCardName}
                        onChangeText={setNewCardName} placeholder="Ex.: Cartão principal" placeholderTextColor={COLORS.muted}
                        maxLength={50} style={styles.input} />
                      <Pressable accessibilityRole="button" testID="movement-create-card" style={styles.cardCreateAction} onPress={() => {
                        const name = newCardName.trim();
                        if (!name) { setError('Informe o nome do cartão.'); return; }
                        try {
                          const existing = cards.find((card) => card.name.trim().toLocaleLowerCase('pt-BR') === name.toLocaleLowerCase('pt-BR'));
                          const createdId = existing?.id ?? onCreateCard(name);
                          setNewCardName('');
                          setError(null);
                          selectCard(createdId);
                        } catch (failure) {
                          setError(failure instanceof Error ? failure.message : 'Não foi possível cadastrar o cartão.');
                        }
                      }}>
                        <Text style={styles.cardCreateActionText}>Cadastrar e usar crédito</Text>
                      </Pressable>
                    </View>}
                  </Field> : null}

                  {paymentMethod !== 'credit-card' && accounts.some((account) => account.kind === 'cash' && account.moneyType === moneyType) ? <Field label="Conta individual (opcional)">
                    <View style={styles.formChipRow}>
                      <FilterChip label="Caixa geral" selected={!accountId} testID="movement-account-none" onPress={() => setAccountId(undefined)} />
                      {accounts.filter((account) => account.kind === 'cash' && account.moneyType === moneyType).map((account) => (
                        <FilterChip key={account.id} label={account.name} selected={accountId === account.id} testID={`movement-account-${account.id}`} onPress={() => setAccountId(account.id)} />
                      ))}
                    </View>
                  </Field> : null}

                  <Field label="Categoria">
                    <View style={styles.formChipRow}>
                      <FilterChip label="Sem categoria" selected={categoryId === null && projectId === null} testID="movement-category-none" onPress={() => { setCategoryId(null); setProjectId(null); }} />
                      {categories.map((category) => {
                        const type = category.type ?? 'custom';
                        const categoryName = category.name.trim().toLocaleLowerCase('pt-BR');
                        const typeName = CATEGORY_TYPE_LABELS[type].toLocaleLowerCase('pt-BR');
                        const label = type === 'custom' || categoryName === typeName || categoryName.startsWith(`${typeName} `)
                          ? category.name : `${category.name} · ${CATEGORY_TYPE_LABELS[type]}`;
                        return <FilterChip key={category.id} label={label} selected={categoryId === category.id && (type !== 'project' || projectId === null)} testID={`movement-category-${category.id}`} onPress={() => { setCategoryId(category.id); setProjectId(null); }} />;
                      })}
                      {projectCategoryId !== null ? projectsForEvent.map((project) => (
                        <FilterChip key={project.id} label={project.name} selected={projectId === project.id}
                          testID={`movement-category-project-${project.id}`} onPress={() => { setCategoryId(projectCategoryId); setProjectId(project.id); }} />
                      )) : null}
                      {selectedProject && !projectsForEvent.some((project) => project.id === selectedProject.id) ? (
                        <FilterChip label={`${selectedProject.name} · fora da vigência`} selected testID={`movement-category-project-${selectedProject.id}`} onPress={() => {}} />
                      ) : null}
                    </View>
                    {projects.length ? <Text style={styles.formFootnote}>Projetos aparecem como categorias durante sua vigência.</Text> : null}
                  </Field>
                </View>
              ) : null}
            </View>

            {onActions ? <Pressable accessibilityRole="button" testID="movement-actions" onPress={() => { try { onActions(); } catch (failure) { setError(failure instanceof Error ? failure.message : 'Não foi possível abrir as ações.'); } }} style={styles.formActionsButton}><Text>Pagamentos, parcelas e reembolsos</Text></Pressable> : null}
          </KeyboardAwareScrollView>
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
  today,
  projects,
  onClose,
  onSave,
}: {
  visible: boolean;
  today: NonNullable<Movement['occurredOn']>;
  projects: readonly BookProject[];
  onClose: () => void;
  onSave: (name: string, description: string, effectiveFrom: NonNullable<Movement['occurredOn']>) => void;
}) {
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [effectiveFromText, setEffectiveFromText] = useState('');
  const [error, setError] = useState<string | null>(null);

  const resetForm = () => {
    setName('');
    setDescription('');
    setEffectiveFromText(formatBrazilianDate(today));
    setError(null);
  };

  const save = () => {
    const normalizedName = name.trim();
    const normalizedDescription = description.trim();
    const effectiveFrom = parseBrazilianDate(effectiveFromText);

    if (!normalizedName) {
      setError('Informe o nome do projeto.');
      return;
    }
    if (!normalizedDescription) {
      setError('Informe uma descrição para o projeto.');
      return;
    }
    if (!effectiveFrom) {
      setError('Informe o início da vigência no formato DD/MM/AAAA.');
      return;
    }
    if (projects.some((project) => project.name.toLocaleLowerCase('pt-BR') === normalizedName.toLocaleLowerCase('pt-BR'))) {
      setError('Já existe um projeto com esse nome.');
      return;
    }

    try { onSave(normalizedName, normalizedDescription, effectiveFrom); }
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

          <KeyboardAwareScrollView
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
                placeholderTextColor={COLORS.muted}
                style={styles.input}
                maxLength={60}
                returnKeyType="next"
              />
            </Field>

            <Field label="Início da vigência" hint="DD/MM/AAAA">
              <TextInput
                accessibilityLabel="Início da vigência"
                testID="project-effective-from-input"
                value={effectiveFromText}
                onChangeText={setEffectiveFromText}
                placeholder="DD/MM/AAAA"
                placeholderTextColor={COLORS.muted}
                style={styles.input}
                maxLength={10}
              />
              <DateCalendar value={effectiveFromText} onChange={setEffectiveFromText} />
            </Field>

            <Field label="Descrição">
              <TextInput
                accessibilityLabel="Descrição do projeto"
                testID="project-description-input"
                value={description}
                onChangeText={setDescription}
                placeholder="Para que você quer acompanhar este projeto?"
                placeholderTextColor={COLORS.muted}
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
              O projeto também é uma categoria. Ele só aparece para classificar eventos dentro da vigência; encerrar não apaga lançamentos nem custos anteriores.
            </Text>
          </KeyboardAwareScrollView>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

function ProjectCloseModal({ visible, project, closedOn, onClose, onConfirm }: {
  visible: boolean;
  project: BookProject | null;
  closedOn: NonNullable<Movement['occurredOn']>;
  onClose(): void;
  onConfirm(closedOn: NonNullable<Movement['occurredOn']>): void;
}) {
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onClose} statusBarTranslucent testID="project-close-modal">
      <View style={styles.projectCloseBackdrop}>
        <View style={styles.projectCloseCard}>
          <View style={styles.formHeader}>
            <View>
              <Text style={styles.formEyebrow}>CATEGORIA DE PROJETO</Text>
              <Text style={styles.formTitle}>Encerrar projeto?</Text>
            </View>
            <Pressable onPress={onClose} accessibilityRole="button" accessibilityLabel="Fechar" testID="close-project-confirmation">
              <Text style={styles.closeButton}>×</Text>
            </Pressable>
          </View>
          <Text style={styles.projectCloseCopy}>
            {project?.name ?? 'Este projeto'} ficará encerrado em {formatBrazilianDate(closedOn)} e deixará de aparecer para classificar eventos posteriores.
          </Text>
          <Text style={styles.projectCloseNote}>
            Lançamentos, custos, resultados e vínculos anteriores permanecem no histórico. Este ato não altera o caixa.
          </Text>
          <View style={styles.projectCloseActions}>
            <Pressable accessibilityRole="button" testID="cancel-close-project" onPress={onClose} style={styles.projectCloseCancel}>
              <Text style={styles.projectCloseCancelText}>Manter aberto</Text>
            </Pressable>
            <Pressable accessibilityRole="button" testID="confirm-close-project" onPress={() => onConfirm(closedOn)} style={styles.projectCloseConfirm}>
              <Text style={styles.projectCloseConfirmText}>Encerrar projeto</Text>
            </Pressable>
          </View>
        </View>
      </View>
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

function createAppStyles(mode: ThemeMode) {
  const themePalette = paletteFor(mode);
  const COLORS = {
    background: themePalette.canvas, card: themePalette.surface, ink: themePalette.ink,
    muted: themePalette.muted, line: themePalette.line, green: themePalette.primary,
    greenSoft: themePalette.primarySoft, lime: themePalette.highlight, red: themePalette.danger,
  };
  return StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: COLORS.background, paddingTop: Platform.OS === 'android' ? StatusBar.currentHeight ?? 0 : 0 },
  appShell: { flex: 1 },
  topBar: {
    minHeight: 68,
    marginTop: Platform.OS === 'android' ? 14 : 0,
    paddingHorizontal: 18,
    paddingTop: 6,
    paddingBottom: 8,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  brand: { color: COLORS.ink, fontSize: 20, fontWeight: '900', letterSpacing: 0.1 },
  brandSub: { color: COLORS.muted, fontSize: 9, fontWeight: '700', letterSpacing: 1.3, marginTop: 2 },
  topActions: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  themeButton: { width: 44, height: 44, borderRadius: 16, backgroundColor: themePalette.surface, borderWidth: 1, borderColor: themePalette.line, alignItems: 'center', justifyContent: 'center' },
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
  nextMonthCard: { backgroundColor: COLORS.card, borderColor: themePalette.primaryBorder },
  monthCardHeader: { minHeight: 39, flexDirection: 'row', alignItems: 'center', marginBottom: 10 },
  monthCalendarIcon: { width: 35, color: COLORS.green, fontSize: 28, lineHeight: 34, marginRight: 10, textAlign: 'center' },
  monthHeadingCopy: { flex: 1, minWidth: 0 },
  monthTitle: { color: COLORS.ink, fontSize: 18, lineHeight: 22, fontWeight: '900', letterSpacing: -0.3 },
  monthSubtitle: { color: COLORS.muted, fontSize: 12, fontWeight: '700', marginTop: 1 },
  monthMetricsColumn: { gap: 10 },
  openingMetric: { minHeight: 43, flexDirection: 'row', alignItems: 'center', backgroundColor: themePalette.surfaceRaised, borderRadius: 12, paddingHorizontal: 9, paddingVertical: 6, marginBottom: 10 },
  openingMetricIcon: { width: 31, height: 31, borderRadius: 10, backgroundColor: themePalette.primarySoft, alignItems: 'center', justifyContent: 'center', marginRight: 9 },
  openingMetricCopy: { flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: 8 },
  openingMetricLabel: { color: COLORS.muted, fontSize: 11, lineHeight: 14, fontWeight: '700' },
  openingMetricAmount: { color: COLORS.ink, fontSize: 15, lineHeight: 19, fontWeight: '900', flexShrink: 1, textAlign: 'right' },
  walletGlyph: { color: COLORS.ink, fontSize: 23, lineHeight: 26, fontWeight: '900', marginTop: -4 },
  flowMetric: { gap: 5, backgroundColor: themePalette.surface, borderWidth: 1.5, borderRadius: 12, padding: 8 },
  incomeMetric: { borderColor: themePalette.positive },
  expenseMetric: { borderColor: themePalette.dangerStrong },
  flowMetricHeader: { minHeight: 33, flexDirection: 'row', alignItems: 'center', gap: 8 },
  flowIcon: { width: 29, height: 29, borderRadius: 10, alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  incomeIcon: { backgroundColor: themePalette.positiveSoft },
  expenseIcon: { backgroundColor: themePalette.dangerSoft },
  flowGlyph: { fontSize: 21, lineHeight: 25, fontWeight: '900' },
  incomeGlyph: { color: themePalette.positiveStrong },
  expenseGlyph: { color: themePalette.dangerStrong },
  flowLabel: { color: COLORS.ink, fontSize: 13, fontWeight: '700', flex: 1 },
  flowAmount: { color: COLORS.ink, fontSize: 16, lineHeight: 21, fontWeight: '900', letterSpacing: -0.25, textAlign: 'right' },
  flowBreakdown: { flexDirection: 'row', gap: 5 },
  closingBalanceBlock: { borderTopWidth: 1, borderTopColor: COLORS.line, marginTop: 10, paddingTop: 8, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'baseline', gap: 8 },
  closingCaption: { color: COLORS.muted, fontSize: 12, lineHeight: 16, fontWeight: '700' },
  closingValue: { color: COLORS.ink, fontSize: 24, lineHeight: 30, fontWeight: '900', letterSpacing: -0.6, flexShrink: 1, textAlign: 'right' },
  negativeBalance: { color: COLORS.red },
  summaryBreakdown: { flex: 1, minWidth: 0, backgroundColor: themePalette.surfaceRaised, borderRadius: 9, paddingHorizontal: 6, paddingVertical: 3 },
  summaryBreakdownLabel: { color: COLORS.ink, fontSize: 10, lineHeight: 13, fontWeight: '600' },
  summaryBreakdownValue: { color: COLORS.ink, fontSize: 10, lineHeight: 14, fontWeight: '800', marginTop: 1 },
  annualIncomeCard: { backgroundColor: themePalette.highlightSoft, borderRadius: 18, paddingHorizontal: 13, paddingVertical: 12, marginBottom: 13 },
  annualIncomeTopRow: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  annualIncomeIcon: { width: 39, height: 39, borderRadius: 13, backgroundColor: COLORS.lime, alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  annualIncomeGlyph: { color: themePalette.inkStrong, fontSize: 22, fontWeight: '900' },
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
  primaryButtonText: { color: themePalette.inkStrong, fontSize: 13, fontWeight: '800' },
  monthNavigation: { minHeight: 48, flexDirection: 'row', alignItems: 'center', backgroundColor: themePalette.surfaceRaised, borderRadius: 13, padding: 4, marginBottom: 8 },
  monthNavigationButton: { width: 40, height: 39, borderRadius: 11, alignItems: 'center', justifyContent: 'center' },
  monthNavigationArrow: { color: COLORS.green, fontSize: 26, lineHeight: 30, fontWeight: '600' },
  monthNavigationLabel: { flex: 1, color: COLORS.ink, fontSize: 13, fontWeight: '800', textAlign: 'center' },
  monthQuickPicker: { flexDirection: 'row', backgroundColor: themePalette.surfaceRaised, borderRadius: 13, padding: 4, marginBottom: 13 },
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
  projectStatus: { color: COLORS.green, fontSize: 10, lineHeight: 15, fontWeight: '800', marginTop: 7 },
  closeProjectButton: { minHeight: 40, alignItems: 'center', justifyContent: 'center', borderRadius: 11, borderWidth: 1, borderColor: themePalette.primaryBorder, backgroundColor: themePalette.primarySoft, marginTop: 12, paddingHorizontal: 12 },
  closeProjectButtonText: { color: COLORS.green, fontSize: 11, fontWeight: '800' },
  projectFlowSummary: { backgroundColor: themePalette.surfaceRaised, borderRadius: 14, padding: 12, marginTop: 12, marginBottom: 12 },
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
  profileHero: { backgroundColor: themePalette.surface, borderColor: themePalette.line, borderWidth: 1, borderRadius: 22, padding: 18, marginBottom: 13 },
  profileIdentityRow: { flexDirection: 'row', alignItems: 'center', gap: 13 },
  profileAvatar: { width: 54, height: 54, borderRadius: 19, backgroundColor: themePalette.highlight, alignItems: 'center', justifyContent: 'center' },
  profileInitials: { color: themePalette.ink, fontSize: 20, fontWeight: '900' },
  profileIdentityCopy: { flex: 1, minWidth: 0 },
  profileName: { color: themePalette.ink, fontSize: 21, lineHeight: 25, fontWeight: '900' },
  profileLocalBadge: { alignSelf: 'flex-start', backgroundColor: themePalette.primarySoft, borderRadius: 999, paddingHorizontal: 9, paddingVertical: 4, marginTop: 6 },
  profileLocalBadgeText: { color: themePalette.primary, fontSize: 9, fontWeight: '900', letterSpacing: 1.1 },
  profileHeroNote: { color: themePalette.muted, fontSize: 12, lineHeight: 18, marginTop: 16 },
  profilePanel: { backgroundColor: themePalette.surface, borderRadius: 18, borderWidth: 1, borderColor: themePalette.line, padding: 15, marginBottom: 11, gap: 12 },
  profilePanelHeading: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  profileSectionMark: { width: 35, height: 35, borderRadius: 12, backgroundColor: themePalette.primarySoft, alignItems: 'center', justifyContent: 'center' },
  profilePanelTitle: { color: COLORS.ink, fontSize: 15, lineHeight: 20, fontWeight: '900' },
  profileInfoRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: themePalette.line, paddingTop: 10 },
  profileInfoLabel: { color: COLORS.muted, fontSize: 11, lineHeight: 16 },
  profileInfoValue: { color: COLORS.ink, fontSize: 12, fontWeight: '800', textAlign: 'right', flexShrink: 1 },
  profileHint: { color: COLORS.muted, fontSize: 11, lineHeight: 16 },
  profilePrimaryAction: { minHeight: 45, alignItems: 'center', justifyContent: 'center', backgroundColor: themePalette.highlight, borderRadius: 12, paddingHorizontal: 14 },
  profilePrimaryActionText: { color: themePalette.inkStrong, fontSize: 12, fontWeight: '900' },
  profileSecurityMark: { width: 35, height: 35, borderRadius: 12, backgroundColor: themePalette.positiveSoft, alignItems: 'center', justifyContent: 'center' },
  profileSecurityGlyph: { color: themePalette.positive, fontSize: 19, fontWeight: '900' },
  profileSecurityCopy: { flex: 1, minWidth: 0, gap: 2 },
  profileSecondaryAction: { minHeight: 46, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', borderWidth: 1, borderColor: themePalette.primaryBorder, borderRadius: 12, backgroundColor: themePalette.primarySoft, paddingHorizontal: 13 },
  profileSecondaryActionText: { color: themePalette.primary, fontSize: 12, fontWeight: '900' },
  profileActionArrow: { color: themePalette.primary, fontSize: 23, lineHeight: 28 },
  profileLockAction: { minHeight: 44, borderRadius: 12, borderWidth: 1, borderColor: themePalette.line, backgroundColor: themePalette.surface, alignItems: 'center', justifyContent: 'center', marginBottom: 14 },
  profileLockActionText: { color: themePalette.muted, fontSize: 12, fontWeight: '800' },
  movementFilters: { marginTop: 14 },
  formActionsButton: { minHeight: 43, paddingHorizontal: 11, marginLeft: 8, borderRadius: 12, backgroundColor: COLORS.greenSoft, alignItems: 'center', justifyContent: 'center' },
  filterOpenButton: { minHeight: 43, alignSelf: 'flex-start', flexDirection: 'row', alignItems: 'center', gap: 8, borderRadius: 12, borderWidth: 1, borderColor: themePalette.primaryBorder, backgroundColor: COLORS.card, paddingHorizontal: 13 },
  filterOpenButtonText: { color: COLORS.green, fontSize: 12, fontWeight: '800' },
  filterCountBadge: { minWidth: 21, height: 21, borderRadius: 11, backgroundColor: COLORS.greenSoft, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 5 },
  filterCountText: { color: COLORS.green, fontSize: 10, fontWeight: '900' },
  filterChip: { minHeight: 40, borderRadius: 11, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, paddingHorizontal: 11, marginRight: 7, alignItems: 'center', justifyContent: 'center' },
  filterChipActive: { backgroundColor: COLORS.greenSoft, borderColor: themePalette.primaryBorder },
  filterChipText: { color: COLORS.muted, fontSize: 10, fontWeight: '700' },
  filterChipTextActive: { color: COLORS.green, fontWeight: '800' },
  filterSheet: { maxHeight: '88%', backgroundColor: COLORS.background, borderTopLeftRadius: 25, borderTopRightRadius: 25, paddingTop: 9, paddingHorizontal: 18 },
  filterTitle: { color: COLORS.ink, fontSize: 20, fontWeight: '800', marginTop: 3 },
  filterContent: { paddingTop: 2, paddingBottom: 14 },
  filterSection: { marginBottom: 13 },
  filterSectionTitle: { color: COLORS.ink, fontSize: 12, fontWeight: '800', marginBottom: 7 },
  filterSearchInput: { width: '100%' },
  filterFooter: { flexDirection: 'row', alignItems: 'center', gap: 9, paddingTop: 10, paddingBottom: Platform.OS === 'ios' ? 16 : 12, borderTopWidth: 1, borderTopColor: COLORS.line, backgroundColor: COLORS.background },
  filterResetButton: { minHeight: 48, minWidth: 84, borderRadius: 13, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 13 },
  filterResetText: { color: COLORS.muted, fontSize: 12, fontWeight: '800' },
  filterApplyButton: { minHeight: 48, flex: 1, borderRadius: 13, backgroundColor: COLORS.green, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 14 },
  filterApplyText: { color: themePalette.onPrimary, fontSize: 12, fontWeight: '800' },
  emptyCard: { padding: 17, borderRadius: 17, backgroundColor: COLORS.card, borderWidth: 1, borderColor: COLORS.line, alignItems: 'center' },
  emptyTitle: { color: COLORS.ink, fontWeight: '800', fontSize: 15 },
  emptyText: { color: COLORS.muted, fontSize: 12, lineHeight: 18, textAlign: 'center', marginTop: 5 },
  bottomBar: { minHeight: 74, backgroundColor: themePalette.navigationBackground, borderTopColor: themePalette.navigationBackground, borderTopWidth: 1, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-around', paddingHorizontal: 4, paddingBottom: Platform.OS === 'android' ? 2 : 0 },
  tabButton: { flex: 1, minWidth: 0, minHeight: 56, marginHorizontal: 2, borderRadius: 13, alignItems: 'center', justifyContent: 'center' },
  tabButtonActive: { backgroundColor: COLORS.lime },
  tabLabel: { color: themePalette.navigationText, fontSize: 9, fontWeight: '600', marginTop: 2 },
  tabLabelActive: { color: themePalette.inkStrong, fontWeight: '900' },
  modalBackdrop: { flex: 1, backgroundColor: themePalette.overlay, justifyContent: 'flex-end' },
  projectCloseBackdrop: { flex: 1, backgroundColor: themePalette.overlay, justifyContent: 'center', paddingHorizontal: 22 },
  projectCloseCard: { backgroundColor: COLORS.background, borderRadius: 22, padding: 18 },
  projectCloseCopy: { color: COLORS.ink, fontSize: 14, lineHeight: 21, fontWeight: '700', marginTop: 2 },
  projectCloseNote: { color: COLORS.muted, fontSize: 11, lineHeight: 17, marginTop: 10 },
  projectCloseActions: { flexDirection: 'row', gap: 9, marginTop: 20 },
  projectCloseCancel: { minHeight: 46, flex: 1, alignItems: 'center', justifyContent: 'center', borderRadius: 12, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, paddingHorizontal: 8 },
  projectCloseCancelText: { color: COLORS.muted, fontSize: 11, fontWeight: '800' },
  projectCloseConfirm: { minHeight: 46, flex: 1, alignItems: 'center', justifyContent: 'center', borderRadius: 12, backgroundColor: COLORS.green, paddingHorizontal: 8 },
  projectCloseConfirmText: { color: themePalette.onPrimary, fontSize: 11, fontWeight: '800' },
  modalDismissArea: { flex: 1 },
  formSheet: { maxHeight: '94%', backgroundColor: COLORS.background, borderTopLeftRadius: 25, borderTopRightRadius: 25, paddingTop: 9, paddingHorizontal: 18 },
  formHandle: { alignSelf: 'center', width: 37, height: 4, borderRadius: 2, backgroundColor: themePalette.line, marginBottom: 12 },
  formHeader: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 },
  formEyebrow: { color: COLORS.green, fontSize: 9, fontWeight: '900', letterSpacing: 1.2 },
  formTitle: { color: COLORS.ink, fontSize: 22, fontWeight: '800', marginTop: 3 },
  closeButton: { color: COLORS.muted, fontSize: 28, paddingHorizontal: 5 },
  formBody: { flexShrink: 1 },
  formScroll: { paddingBottom: 14 },
  formFooter: { paddingTop: 10, paddingBottom: Platform.OS === 'ios' ? 16 : 12, borderTopWidth: 1, borderTopColor: COLORS.line, backgroundColor: COLORS.background },
  detailsCard: { marginTop: 14, borderRadius: 14, backgroundColor: themePalette.surfaceRaised, borderWidth: 1, borderColor: COLORS.line, overflow: 'hidden' },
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
  segmentTextActive: { color: themePalette.onPrimary },
  formChipRow: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', paddingVertical: 2 },
  cardCreatePanel: { gap: 8 },
  cardCreateAction: { minHeight: 42, borderRadius: 11, backgroundColor: themePalette.primarySoft, borderWidth: 1, borderColor: themePalette.primaryBorder, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 12 },
  cardCreateActionText: { color: themePalette.primary, fontSize: 11, fontWeight: '900' },
  field: { marginTop: 11 },
  fieldHeader: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 6 },
  fieldLabel: { color: COLORS.ink, fontSize: 12, fontWeight: '800' },
  fieldHint: { color: COLORS.muted, fontSize: 10 },
  input: { minHeight: 45, borderRadius: 12, borderWidth: 1, borderColor: COLORS.line, backgroundColor: COLORS.card, paddingHorizontal: 12, color: COLORS.ink, fontSize: 14 },
  projectDescriptionInput: { minHeight: 92, paddingTop: 11 },
  formError: { color: COLORS.red, fontSize: 12, marginBottom: 8 },
  saveButton: { minHeight: 52, borderRadius: 15, backgroundColor: COLORS.green, alignItems: 'center', justifyContent: 'center', marginTop: 0 },
  saveButtonText: { color: themePalette.onPrimary, fontSize: 13, fontWeight: '800' },
  formFootnote: { color: COLORS.muted, fontSize: 10, lineHeight: 15, textAlign: 'center', marginTop: 7, marginBottom: 0 },
});
}

const APP_STYLES = { light: createAppStyles('light'), dark: createAppStyles('dark') };
let styles = APP_STYLES.light;
