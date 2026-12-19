package br.com.myfinance.kotlin

import android.app.DatePickerDialog
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.remember
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import br.com.myfinance.kotlin.vault.BiometricKeyWrapper
import br.com.myfinance.kotlin.vault.VaultService
import br.com.myfinance.kotlin.compatibility.LegacyBookBackup
import br.com.myfinance.kotlin.compatibility.MovementCsv
import br.com.myfinance.kotlin.compatibility.MovementCsvPreview
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.CategoryInput
import br.com.myfinance.kotlin.commands.CardInput
import br.com.myfinance.kotlin.commands.AcquisitionPlanInput
import br.com.myfinance.kotlin.commands.ToolInput
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.OperationConfirmationInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.ProjectEditInput
import br.com.myfinance.kotlin.commands.BudgetInput
import br.com.myfinance.kotlin.commands.InvestmentAssetInput
import br.com.myfinance.kotlin.commands.InvestmentTradeInput
import br.com.myfinance.kotlin.commands.InvestmentDividendInput
import br.com.myfinance.kotlin.commands.InvestmentTradeKind
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.InvoicePaymentInput
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.SettlementMethod
import br.com.myfinance.kotlin.commands.RefundInput
import br.com.myfinance.kotlin.commands.RefundDestination
import br.com.myfinance.kotlin.commands.RefundStatus
import br.com.myfinance.kotlin.commands.RecurrenceScope
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.queries.MovementListQueries
import br.com.myfinance.kotlin.queries.MovementListFilter
import br.com.myfinance.kotlin.queries.MovementListClass
import br.com.myfinance.kotlin.queries.MovementListOrder
import br.com.myfinance.kotlin.queries.MovementListSelection
import br.com.myfinance.kotlin.queries.MovementListSource
import br.com.myfinance.kotlin.queries.MovementListRow
import br.com.myfinance.kotlin.queries.BookOperationQueries
import br.com.myfinance.kotlin.queries.BookRecurrenceQueries
import br.com.myfinance.kotlin.queries.RecurrenceCancellationScope
import br.com.myfinance.kotlin.queries.BookMovementQueries
import br.com.myfinance.kotlin.queries.OpenObligationRow
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookInvoiceQueries
import br.com.myfinance.kotlin.queries.BookProjectQueries
import br.com.myfinance.kotlin.queries.ProjectCashFlowSummary
import br.com.myfinance.kotlin.queries.BookProductionQueries
import br.com.myfinance.kotlin.queries.ProductionSummaryRow
import br.com.myfinance.kotlin.queries.BookBudgetQueries
import br.com.myfinance.kotlin.queries.BookSafeSpendQueries
import br.com.myfinance.kotlin.queries.BudgetSummaryRow
import br.com.myfinance.kotlin.queries.BookInvestmentQueries
import br.com.myfinance.kotlin.queries.InvestmentAssetPositionRow
import br.com.myfinance.kotlin.queries.FinancialPositionSummary
import br.com.myfinance.kotlin.queries.BookStockQueries
import br.com.myfinance.kotlin.queries.StockPositionRow
import br.com.myfinance.kotlin.queries.BookToolQueries
import br.com.myfinance.kotlin.queries.ToolCostRow
import br.com.myfinance.domain.Dates
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Money
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.MonthSummary
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.ExceptionAction
import br.com.myfinance.domain.SafeSpendEstimate
import br.com.myfinance.domain.SafeSpendScenario
import br.com.myfinance.domain.ShortMonthPolicy
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.YearMonth
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.UUID

internal data class CashAccountRow(val id: String, val name: String, val moneyType: String, val balanceMinor: Long)
internal data class ClassificationChoice(val label: String, val categoryId: String?, val projectId: String?) {
    val key: String get() = projectId?.let { "project:$it" } ?: categoryId?.let { "category:$it" } ?: "none"
}

/** Local-only entry and profile screen. Financial content stays behind the SQLCipher session. */
class MainActivity : FragmentActivity() {
    private val vault by lazy { VaultService(this) }
    private val biometric by lazy { BiometricKeyWrapper(this, vault) }

    internal var profileExists by mutableStateOf(false)
        private set
    internal var biometricEnabled by mutableStateOf(false)
        private set
    internal var biometricAvailable by mutableStateOf(false)
        private set
    internal var session by mutableStateOf<VaultService.VaultSession?>(null)
        private set
    internal var busy by mutableStateOf(false)
        private set
    internal var message by mutableStateOf("")
        private set
    internal var openingMonth by mutableStateOf(currentMonth())
        private set
    internal var movementCount by mutableIntStateOf(0)
        private set
    internal var accountCount by mutableIntStateOf(0)
    internal var bookSnapshot by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var movementMonth by mutableStateOf(currentMonth())
        private set
    internal var movementRows by mutableStateOf<List<MovementListRow>>(emptyList())
        private set
    internal var projectedMonths by mutableStateOf<List<MonthSummary>>(emptyList())
        private set
    internal var annualIncomeProjectionMinor by mutableLongStateOf(0L)
        private set
    internal var cashAccounts by mutableStateOf<List<CashAccountRow>>(emptyList())
        private set
    internal var openObligations by mutableStateOf<List<OpenObligationRow>>(emptyList())
        private set
    internal var projectCashFlows by mutableStateOf<Map<String, ProjectCashFlowSummary>>(emptyMap())
        private set
    internal var productionSummaries by mutableStateOf<Map<String, ProductionSummaryRow>>(emptyMap())
        private set
    internal var budgetSummaries by mutableStateOf<Map<String, BudgetSummaryRow>>(emptyMap())
        private set
    internal var investmentPositions by mutableStateOf<List<InvestmentAssetPositionRow>>(emptyList())
        private set
    internal var financialPosition by mutableStateOf<FinancialPositionSummary?>(null)
        private set
    internal var safeSpendScenario by mutableStateOf(SafeSpendScenario.CONSERVATIVE)
        private set
    internal var safeSpendEstimate by mutableStateOf<SafeSpendEstimate?>(null)
        private set
    internal var stockPositions by mutableStateOf<List<StockPositionRow>>(emptyList())
        private set
    internal var toolCostRows by mutableStateOf<List<ToolCostRow>>(emptyList())
        private set
    internal var csvPreview by mutableStateOf<MovementCsvPreview?>(null)
        private set
    internal var selectedTab by mutableStateOf("home")
        private set
    internal var invoiceMonth by mutableStateOf(currentMonth())
        private set
    internal var selectedInvoiceMonth by mutableStateOf(currentMonth())
        private set
    internal var movementEditorOpen by mutableStateOf(false)
        private set
    internal var accountEditorOpen by mutableStateOf(false)
        private set
    internal var categoryEditorOpen by mutableStateOf(false)
        private set
    internal var cardEditorOpen by mutableStateOf(false)
        private set
    internal var acquisitionPlanEditorOpen by mutableStateOf(false)
        private set
    internal var toolEditorOpen by mutableStateOf(false)
        private set
    internal var projectEditorOpen by mutableStateOf(false)
        private set
    internal var budgetEditorOpen by mutableStateOf(false)
        private set
    internal var investmentAssetEditorOpen by mutableStateOf(false)
        private set
    internal var investmentTradeEditorOpen by mutableStateOf(false)
        private set
    internal var investmentDividendEditorOpen by mutableStateOf(false)
        private set
    internal var stockItemEditorOpen by mutableStateOf(false)
        private set
    internal var stockPurchaseEditorOpen by mutableStateOf(false)
        private set
    internal var stockUseEditorOpen by mutableStateOf(false)
        private set
    internal var productionCostEditorOpen by mutableStateOf(false)
        private set
    internal var transferEditorOpen by mutableStateOf(false)
        private set
    internal var reserveEditorOpen by mutableStateOf(false)
        private set
    internal var invoicePaymentEditorOpen by mutableStateOf(false)
        private set
    internal var operationEditorOpen by mutableStateOf(false)
        private set
    internal var operationConfirmationEditorOpen by mutableStateOf(false)
        private set
    internal var settlementEditorOpen by mutableStateOf(false)
        private set
    internal var refundEditorOpen by mutableStateOf(false)
        private set
    internal var recurrenceRevisionEditorOpen by mutableStateOf(false)
        private set
    internal var recurrenceOverrideEditorOpen by mutableStateOf(false)
        private set
    internal var recurrenceEditorOpen by mutableStateOf(false)
        private set
    internal var selectedObligation by mutableStateOf<OpenObligationRow?>(null)
        private set
    internal var selectedOperation by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedPlan by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedCategory by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedCard by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedTool by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedSettlement by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedRefund by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedRecurrenceMovement by mutableStateOf<Movement?>(null)
        private set
    internal var selectedReserve by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedProject by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedBudget by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedInvestmentAsset by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedInvestmentAssetId by mutableStateOf<String?>(null)
        private set
    internal var selectedStockItem by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var selectedMovement by mutableStateOf<Movement?>(null)
        private set
    internal var selectedBackupEnvelope by mutableStateOf<String?>(null)
        private set
    internal var importedBackupBook by mutableStateOf<org.json.JSONObject?>(null)
        private set

    private var pendingEnrollmentPayload: ByteArray? = null
    private var pendingUnlock: BiometricKeyWrapper.PreparedUnlock? = null
    private var biometricPromptVisible = false
    private var openBackupPicker: ActivityResultLauncher<Array<String>>? = null
    private var createBackupPicker: ActivityResultLauncher<String>? = null
    private var openCsvPicker: ActivityResultLauncher<Array<String>>? = null
    private var createCsvPicker: ActivityResultLauncher<String>? = null
    private var pendingEncryptedBackup: String? = null
    private var pendingCsvExport: String? = null
    private var pendingCsvOmittedCount: Int = 0
    private var pendingCsvImportUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        openBackupPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readSelectedBackup(uri)
        }
        createBackupPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) {
                pendingEncryptedBackup = null
                message = "Exportação cancelada."
            } else {
                writeSelectedBackup(uri)
            }
        }
        openCsvPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) {
                if (session == null && profileExists) message = "Importação CSV cancelada. Desbloqueie o cofre para continuar."
            } else if (session == null) {
                pendingCsvImportUri = uri
                message = "Arquivo CSV selecionado. Desbloqueie o cofre para validar a prévia."
            } else {
                readSelectedCsv(uri)
            }
        }
        createCsvPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri == null) {
                pendingCsvExport = null
                message = "Exportação CSV cancelada."
            } else {
                writeSelectedCsv(uri)
            }
        }
        profileExists = vault.hasProfile()
        biometricEnabled = vault.hasBiometricEnvelope()
        biometricAvailable = biometric.isAvailable()
        setContent { FinanceEntry(this) }
    }

    override fun onStop() {
        super.onStop()
        if (!biometricPromptVisible) lockVault()
    }

    override fun onDestroy() {
        lockVault()
        super.onDestroy()
    }

    internal fun chooseOpeningMonth() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val selectedYear = openingMonth.substring(0, 4).toIntOrNull() ?: today.year
        val selectedMonth = openingMonth.substring(5, 7).toIntOrNull()?.minus(1) ?: today.monthValue - 1
        DatePickerDialog(this, { _, year, month, _ ->
            openingMonth = String.format(Locale.ROOT, "%04d-%02d", year, month + 1)
            message = ""
        }, selectedYear, selectedMonth, 1).apply {
            datePicker.maxDate = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            show()
        }
    }

    internal fun chooseDate(value: String, onDate: (String) -> Unit, maximum: String? = null, minimum: String? = null) {
        var initial = try { LocalDate.parse(value) } catch (_: Exception) { LocalDate.parse(planningToday()) }
        val minDate = minimum?.let(LocalDate::parse)
        val maxDate = maximum?.let(LocalDate::parse)
        if (minDate != null && initial < minDate) initial = minDate
        if (maxDate != null && initial > maxDate) initial = maxDate
        DatePickerDialog(this, { _, year, month, day ->
            onDate(String.format(Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day))
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
            minDate?.let { datePicker.minDate = it.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }
            maxDate?.let { datePicker.maxDate = it.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }
            show()
        }
    }

    internal fun chooseMonth(value: String, minimum: String, maximum: String, onMonth: (String) -> Unit) {
        val initial = try { LocalDate.parse("$value-01") } catch (_: Exception) { LocalDate.parse(planningToday()).withDayOfMonth(1) }
        DatePickerDialog(this, { _, year, month, _ ->
            onMonth(String.format(Locale.ROOT, "%04d-%02d", year, month + 1))
        }, initial.year, initial.monthValue - 1, 1).apply {
            datePicker.minDate = monthStart(minimum).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val max = monthStart(maximum).withDayOfMonth(monthStart(maximum).lengthOfMonth())
            datePicker.maxDate = max.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            show()
        }
    }

    internal fun openNewMovement() {
        selectedTab = "movements"
        selectedMovement = null
        movementEditorOpen = true
        message = ""
    }

    internal fun openMovement(movement: Movement) {
        if (movement.recurrenceKey != null) {
            message = "Use as ações da série para editar esta ocorrência sem alterar as demais."
            return
        }
        selectedMovement = movement
        selectedTab = "movements"
        movementEditorOpen = true
        message = ""
    }

    internal fun openMovementSource(row: MovementListRow) {
        val book = bookSnapshot ?: return
        val movement = row.movement
        val settlementId = movement.id.takeIf { it.startsWith("payment:") }?.removePrefix("payment:")
        val refundId = movement.id.takeIf { it.startsWith("refund:") }?.removePrefix("refund:")
        val settlement = settlementId?.let { findBookRow(book, "settlements", it) }
        val refund = refundId?.let { findBookRow(book, "refunds", it) }
        val obligation = row.obligationId?.let { id -> openObligations.firstOrNull { it.obligationId == id } }
        val operationId = row.operationId ?: row.obligationId
            ?.let { findBookRow(book, "obligations", it)?.optString("operationId") }
        val operation = operationId?.let { findBookRow(book, "operations", it) }
        val actions = mutableListOf<Pair<String, () -> Unit>>()

        if (operation != null) actions += "Revisar operação" to { openOperationEditor(operation) }
        if (settlement != null) actions += "Corrigir pagamento" to { openSettlementCorrection(settlement) }
        if (obligation != null && movement.nature != Nature.REALIZED) {
            actions += "Registrar pagamento" to { openSettlementEditor(obligation) }
        }
        if (refund != null && operation != null) actions += "Abrir reembolso" to { openRefundEditor(operation, refund) }

        if (actions.isEmpty()) {
            message = "Não foi possível localizar a origem deste registro no livro."
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Origem · ${operation?.optString("title") ?: movement.title}")
            .setItems(actions.map { it.first }.toTypedArray()) { dialog, index ->
                actions[index].second()
                dialog.dismiss()
            }
            .setNegativeButton("Voltar", null)
            .show()
    }

    internal fun confirmPromoteMovement(movement: Movement) {
        if (movement.recurrenceKey != null || movement.flowKind?.let { it != FlowKind.EXTERNAL } == true) return
        val afterConversion = if (movement.nature == Nature.REALIZED) {
            "o pagamento existente continua registrado e o caixa não muda."
        } else {
            "nenhum pagamento será criado e o caixa não muda."
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Gerenciar como operação")
            .setMessage("O identificador, as datas e o valor ficam preservados; $afterConversion")
            .setNegativeButton("Voltar", null)
            .setPositiveButton("Converter") { _, _ ->
                persistBookMutation("Movimentação convertida em operação.") { active, context ->
                    active.promoteMovement(movement.id, context)
                }
            }
            .show()
    }

    private fun findBookRow(book: org.json.JSONObject, table: String, id: String): org.json.JSONObject? {
        val rows = book.optJSONArray(table) ?: return null
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (row.optString("id") == id) return row
        }
        return null
    }

    internal fun closeMovementEditor() {
        movementEditorOpen = false
        selectedMovement = null
        message = ""
    }

    internal fun selectTab(tab: String) {
        selectedTab = tab
        movementEditorOpen = false
        selectedMovement = null
        closeManagementEditors()
        message = ""
    }

    internal fun openAccountEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        accountEditorOpen = true
        message = ""
    }

    internal fun openProjectEditor(project: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedProject = project?.let { org.json.JSONObject(it.toString()) }
        projectEditorOpen = true
        message = ""
    }

    internal fun openCategoryEditor(category: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedCategory = category?.let { org.json.JSONObject(it.toString()) }
        categoryEditorOpen = true
        message = ""
    }

    internal fun openCardEditor(card: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedCard = card?.let { org.json.JSONObject(it.toString()) }
        cardEditorOpen = true
        message = ""
    }

    internal fun selectInvoiceMonth(month: String) {
        invoiceMonth = Dates.monthAtOffset(month, 0)
    }

    internal fun openInvoicePaymentEditor(card: org.json.JSONObject, month: String) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedCard = org.json.JSONObject(card.toString())
        selectedInvoiceMonth = Dates.monthAtOffset(month, 0)
        invoicePaymentEditorOpen = true
        message = ""
    }

    internal fun openAcquisitionPlanEditor(plan: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedPlan = plan?.let { org.json.JSONObject(it.toString()) }
        acquisitionPlanEditorOpen = true
        message = ""
    }

    internal fun openToolEditor(tool: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedTool = tool?.let { org.json.JSONObject(it.toString()) }
        toolEditorOpen = true
        message = ""
    }

    internal fun openBudgetEditor(budget: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedBudget = budget?.let { org.json.JSONObject(it.toString()) }
        budgetEditorOpen = true
        message = ""
    }

    internal fun openInvestmentAssetEditor(asset: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedInvestmentAsset = asset?.let { org.json.JSONObject(it.toString()) }
        investmentAssetEditorOpen = true
        message = ""
    }

    internal fun openInvestmentTradeEditor(assetId: String) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedInvestmentAssetId = assetId
        investmentTradeEditorOpen = true
        message = ""
    }

    internal fun openInvestmentDividendEditor(assetId: String) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedInvestmentAssetId = assetId
        investmentDividendEditorOpen = true
        message = ""
    }

    internal fun openStockItemEditor(item: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedStockItem = item?.let { org.json.JSONObject(it.toString()) }
        stockItemEditorOpen = true
        message = ""
    }

    internal fun openStockPurchaseEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        stockPurchaseEditorOpen = true
        message = ""
    }

    internal fun openStockUseEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        stockUseEditorOpen = true
        message = ""
    }

    internal fun openProductionCostEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        productionCostEditorOpen = true
        message = ""
    }

    internal fun openTransferEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        transferEditorOpen = true
        message = ""
    }

    internal fun openReserveEditor(reserve: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedReserve = reserve?.let { org.json.JSONObject(it.toString()) }
        reserveEditorOpen = true
        message = ""
    }

    internal fun openOperationEditor(operation: org.json.JSONObject? = null, plan: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedOperation = operation?.let { org.json.JSONObject(it.toString()) }
        selectedPlan = plan?.let { org.json.JSONObject(it.toString()) }
        operationEditorOpen = true
        message = ""
    }

    internal fun openOperationConfirmationEditor(operation: org.json.JSONObject) {
        if (operation.optString("nature") != "forecast") return
        selectedTab = "organize"
        closeManagementEditors()
        selectedOperation = org.json.JSONObject(operation.toString())
        operationConfirmationEditorOpen = true
        message = ""
    }

    internal fun openPlanConversion(plan: org.json.JSONObject) {
        if (!plan.isNull("convertedOperationId")) return
        openOperationEditor(plan = plan)
    }

    internal fun requestToolUse(toolId: String) {
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Quantidade de usos"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Registrar uso da ferramenta")
            .setView(input)
            .setPositiveButton("Registrar") { _, _ ->
                val count = input.text.toString().trim().toLongOrNull()
                if (count == null || count <= 0) showFormMessage("Informe uma quantidade de usos maior que zero.")
                else recordToolUse(toolId, count)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    internal fun openSettlementEditor(obligation: OpenObligationRow) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedObligation = obligation
        settlementEditorOpen = true
        message = ""
    }

    internal fun openSettlementCorrection(settlement: org.json.JSONObject) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedSettlement = org.json.JSONObject(settlement.toString())
        settlementEditorOpen = true
        message = ""
    }

    internal fun openRefundEditor(operation: org.json.JSONObject, refund: org.json.JSONObject? = null) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedOperation = org.json.JSONObject(operation.toString())
        selectedRefund = refund?.let { org.json.JSONObject(it.toString()) }
        refundEditorOpen = true
        message = ""
    }

    internal fun openRecurrenceOverrideEditor(movement: Movement) {
        if (movement.recurrenceKey == null) return
        selectedTab = "movements"
        closeManagementEditors()
        selectedRecurrenceMovement = movement
        recurrenceOverrideEditorOpen = true
        message = ""
    }

    internal fun openRecurrenceRevisionEditor(movement: Movement) {
        if (movement.recurrenceKey == null || movement.nature == Nature.REALIZED) return
        selectedTab = "movements"
        closeManagementEditors()
        selectedRecurrenceMovement = movement
        recurrenceRevisionEditorOpen = true
        message = ""
    }

    internal fun openRecurrenceEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        recurrenceEditorOpen = true
        message = ""
    }

    internal fun closeManagementEditors() {
        accountEditorOpen = false
        categoryEditorOpen = false
        cardEditorOpen = false
        acquisitionPlanEditorOpen = false
        toolEditorOpen = false
        projectEditorOpen = false
        budgetEditorOpen = false
        investmentAssetEditorOpen = false
        investmentTradeEditorOpen = false
        investmentDividendEditorOpen = false
        stockItemEditorOpen = false
        stockPurchaseEditorOpen = false
        stockUseEditorOpen = false
        productionCostEditorOpen = false
        transferEditorOpen = false
        reserveEditorOpen = false
        invoicePaymentEditorOpen = false
        operationEditorOpen = false
        operationConfirmationEditorOpen = false
        settlementEditorOpen = false
        refundEditorOpen = false
        recurrenceRevisionEditorOpen = false
        recurrenceOverrideEditorOpen = false
        recurrenceEditorOpen = false
        selectedReserve = null
        selectedProject = null
        selectedBudget = null
        selectedInvestmentAsset = null
        selectedInvestmentAssetId = null
        selectedStockItem = null
        selectedObligation = null
        selectedOperation = null
        selectedPlan = null
        selectedCategory = null
        selectedCard = null
        selectedTool = null
        selectedSettlement = null
        selectedRefund = null
        selectedRecurrenceMovement = null
    }

    internal fun chooseAccount(
        title: String,
        options: List<Pair<String, String?>>,
        selectedId: String?,
        onSelected: (String?) -> Unit,
    ) {
        if (options.isEmpty()) return
        val selectedIndex = options.indexOfFirst { it.second == selectedId }.coerceAtLeast(0)
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.map { it.first }.toTypedArray(), selectedIndex) { dialog, which ->
                onSelected(options[which].second)
                dialog.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    internal fun classificationChoices(): List<ClassificationChoice> {
        val book = bookSnapshot ?: return listOf(ClassificationChoice("Sem categoria", null, null))
        val categories = book.getJSONArray("categories")
        val projectCategory = (0 until categories.length()).map { categories.getJSONObject(it) }
            .firstOrNull { it.optString("type") == "project" }
        val choices = mutableListOf(ClassificationChoice("Sem categoria", null, null))
        for (index in 0 until categories.length()) {
            val category = categories.getJSONObject(index)
            if (category.optString("type") == "project") {
                if (category.getString("id") == projectCategory?.optString("id")) {
                    choices += ClassificationChoice("Projeto (geral)", category.getString("id"), null)
                }
            } else {
                choices += ClassificationChoice(category.getString("name"), category.getString("id"), null)
            }
        }
        if (projectCategory != null) {
            val projects = book.getJSONArray("projects")
            for (index in 0 until projects.length()) {
                val project = projects.getJSONObject(index)
                choices += ClassificationChoice("Projeto · ${project.getString("name")}", projectCategory.getString("id"), project.getString("id"))
            }
        }
        return choices
    }

    internal fun chooseClassification(categoryId: String?, projectId: String?, onSelected: (ClassificationChoice) -> Unit) {
        val choices = classificationChoices()
        val selectedKey = choices.firstOrNull { it.categoryId == categoryId && it.projectId == projectId }?.key
        chooseAccount("Categoria", choices.map { it.label to it.key }, selectedKey) { key ->
            choices.firstOrNull { it.key == key }?.let(onSelected)
        }
    }

    internal fun saveAccount(input: AccountInput) = persistBookMutation("Conta salva.") { active, context ->
        active.saveAccount(input, context)
    }

    internal fun saveCategory(input: CategoryInput) = persistBookMutation("Categoria salva.") { active, context ->
        active.saveCategory(input, context)
    }

    internal fun saveCard(input: CardInput) = persistBookMutation("Cartão salvo.") { active, context ->
        active.saveCard(input, context)
    }

    internal fun saveAcquisitionPlan(input: AcquisitionPlanInput) = persistBookMutation("Aquisição salva; ela ainda não altera o caixa.") { active, context ->
        active.saveAcquisitionPlan(input, context)
    }

    internal fun convertAcquisitionPlan(planId: String, input: OperationInput) = persistBookMutation(
        "Aquisição convertida em operação; o histórico da intenção foi preservado.", input.dueOn,
    ) { active, context -> active.convertPlan(planId, input, context) }

    internal fun saveTool(input: ToolInput) = persistBookMutation("Ferramenta salva.") { active, context ->
        active.saveTool(input, context)
    }

    internal fun recordToolUse(toolId: String, count: Long) = persistBookMutation("Uso da ferramenta registrado.") { active, context ->
        active.recordToolUse(toolId, count, context)
    }

    internal fun discardCsvPreview() {
        csvPreview = null
        message = "Prévia descartada. Nenhum registro foi importado."
    }

    internal fun saveProject(input: ProjectInput) = persistBookMutation("Projeto salvo.") { active, context ->
        active.saveProject(input, context)
    }

    internal fun editProject(input: ProjectEditInput) = persistBookMutation("Projeto atualizado.") { active, context ->
        active.editProject(input, context)
    }

    internal fun saveBudget(input: BudgetInput) = persistBookMutation("Orçamento salvo.") { active, context ->
        active.saveBudget(input, context)
    }

    internal fun saveRecurrenceRule(input: RecurrenceRule) = persistBookMutation("Recorrência salva.", input.anchorOn) { active, context ->
        active.saveRecurrenceRule(input, context)
    }

    internal fun reviseRecurrence(movement: Movement, amountMinor: Long, title: String) {
        val key = movement.recurrenceKey ?: return
        val separator = key.lastIndexOf(':')
        val ruleId = key.takeIf { separator > 0 }?.substring(0, separator) ?: return
        val position = key.substringAfterLast(':').toLongOrNull() ?: return
        val focusDate = movement.expectedOn ?: movement.plannedSettlementOn ?: movement.displayOn
        persistBookMutation("Esta e as próximas ocorrências da série foram revisadas.", focusDate) { active, context ->
            active.reviseRecurrence(ruleId, position, amountMinor, title, context)
        }
    }

    internal fun completeRecurrence(ruleId: String, completedOn: String) = persistBookMutation(
        "Execução registrada. O próximo ciclo parte desta data.", completedOn,
    ) { active, context -> active.completeRecurrence(ruleId, completedOn, context) }

    internal fun materializeRecurrenceOccurrence(movement: Movement) {
        val key = movement.recurrenceKey ?: return
        val separator = key.lastIndexOf(':')
        val ruleId = key.takeIf { separator > 0 }?.substring(0, separator) ?: return
        val position = key.substringAfterLast(':').toLongOrNull() ?: return
        val through = movement.expectedOn ?: movement.plannedSettlementOn ?: movement.displayOn ?: return
        persistBookMutation("Ocorrência criada como ${natureLabel(movement.nature).lowercase(Locale.ROOT)}.", through) { active, context ->
            active.materializeRecurrenceOccurrence(ruleId, position, through, context)
        }
    }

    internal fun saveInvestmentAsset(input: InvestmentAssetInput) = persistBookMutation("Ativo e avaliação salvos.") { active, context ->
        active.saveInvestmentAsset(input, context)
    }

    internal fun recordInvestmentTrade(input: InvestmentTradeInput) = persistBookMutation(
        if (input.kind == InvestmentTradeKind.BUY) "Aporte registrado." else "Resgate registrado.", input.occurredOn,
    ) { active, context -> active.recordInvestmentTrade(input, context) }

    internal fun saveInvestmentDividend(input: InvestmentDividendInput) = persistBookMutation(
        "Provento recebido e registrado no caixa.", input.receivedOn,
    ) { active, context -> active.saveInvestmentDividend(input, context) }

    internal fun closeProject(projectId: String, closedOn: String) = persistBookMutation("Projeto encerrado.", closedOn) { active, context ->
        active.closeProject(projectId, closedOn, context)
    }

    internal fun saveStockItem(input: StockItemInput) = persistBookMutation("Item de estoque salvo.") { active, context ->
        active.saveStockItem(input, context)
    }

    internal fun purchaseStock(operation: OperationInput, lot: StockLotInput) = persistBookMutation("Compra e entrada no estoque registradas.", lot.acquiredOn) { active, context ->
        active.purchaseStock(operation, lot, context)
    }

    internal fun consumeStock(input: StockUseInput) = persistBookMutation(if (input.kind == "loss") "Perda de estoque registrada." else "Consumo de estoque registrado.", input.occurredOn) { active, context ->
        active.consumeStock(input, context)
    }

    internal fun saveProductionCost(input: ProductionCostInput) = persistBookMutation("Custo produtivo salvo.", input.occurredOn) { active, context ->
        active.saveProductionCost(input, context)
    }

    internal fun saveTransfer(input: TransferInput) = persistBookMutation("Transferência registrada.", input.occurredOn) { active, context ->
        active.recordTransfer(input, context)
    }

    internal fun saveReserve(input: ReserveInput) = persistBookMutation("Reserva salva.") { active, context ->
        active.saveReserve(input, context)
    }

    internal fun saveOperation(input: OperationInput) = persistBookMutation("Operação salva.", input.dueOn) { active, context ->
        active.createOperation(input, context)
    }

    internal fun reviseOperation(input: OperationInput) = persistBookMutation("Operação revisada.", input.occurredOn ?: input.expectedOn) { active, context ->
        active.reviseOperation(input, context)
    }

    internal fun confirmOperation(input: OperationConfirmationInput) = persistBookMutation(
        "Previsão confirmada como compromisso.", input.occurredOn,
    ) { active, context -> active.confirmOperation(input, context) }

    internal fun saveSettlement(input: SettlementInput) = persistBookMutation("Pagamento registrado.", input.settledOn) { active, context ->
        active.settlePayment(input, context)
    }

    internal fun saveInvoicePayment(input: InvoicePaymentInput) = persistBookMutation(
        "Pagamento da fatura registrado.", input.settledOn,
    ) { active, context -> active.payInvoice(input, context) }

    internal fun skipRecurrenceOccurrence(ruleId: String, position: Long) = persistBookMutation(
        "Somente esta previsão foi pulada.", reason = "Ocorrência mensal pulada pelo usuário",
    ) { active, context ->
        active.saveRecurrenceException(
            RecurrenceException("$ruleId:exception:$position", ruleId, position, ExceptionAction.SKIP), context,
        )
    }

    internal fun saveRecurrenceOverride(ruleId: String, position: Long, title: String, amountMinor: Long, date: String) = persistBookMutation(
        "Exceção desta ocorrência salva; a regra geral continua igual.", date,
        "Exceção individual de série revisada pelo usuário",
    ) { active, context ->
        active.saveRecurrenceException(
            RecurrenceException("$ruleId:exception:$position", ruleId, position, ExceptionAction.OVERRIDE, date, amountMinor, title), context,
        )
    }

    internal fun cancelRecurrenceFrom(
        ruleId: String,
        scope: RecurrenceScope,
        position: Long,
        occurrenceOn: String?,
        legalReleaseConfirmed: Boolean,
        simpleOccurrenceSkip: Boolean = false,
    ) = persistBookMutation(
        if (simpleOccurrenceSkip && scope == RecurrenceScope.THIS) "Somente esta previsão foi pulada." else when (scope) {
            RecurrenceScope.THIS -> "Somente a ocorrência selecionada foi cancelada; pagamentos históricos foram preservados."
            RecurrenceScope.FUTURE -> "A série foi encerrada a partir da ocorrência escolhida; o histórico foi preservado."
            RecurrenceScope.PENDING -> "Ocorrências pendentes conhecidas foram canceladas; a regra continua ativa."
            RecurrenceScope.RULE -> "A regra foi encerrada; ocorrências realizadas e pagamentos foram preservados."
        },
        occurrenceOn,
        when {
            legalReleaseConfirmed -> "Dispensa das obrigações da recorrência confirmada pelo usuário"
            simpleOccurrenceSkip && scope == RecurrenceScope.THIS -> "Ocorrência mensal pulada pelo usuário"
            scope == RecurrenceScope.PENDING -> "Ocorrências pendentes da recorrência canceladas pelo usuário"
            else -> "Ocorrências futuras da recorrência canceladas pelo usuário"
        },
    ) { active, context ->
        active.cancelRecurrence(ruleId, scope, position, occurrenceOn, legalReleaseConfirmed, context)
    }

    internal fun confirmRecurrenceActions(movement: Movement) {
        val recurrenceKey = movement.recurrenceKey ?: return
        val separator = recurrenceKey.lastIndexOf(':')
        val ruleId = recurrenceKey.takeIf { separator > 0 }?.substring(0, separator) ?: return
        val position = recurrenceKey.substringAfterLast(':').toLongOrNull() ?: return
        val book = bookSnapshot ?: return
        val rules = book.getJSONArray("recurrenceRules")
        val rule = (0 until rules.length()).map { rules.getJSONObject(it) }.firstOrNull { it.optString("id") == ruleId }
        if (rule == null) {
            showFormMessage("Esta regra de recorrência não está disponível.")
            return
        }
        val simple = rule.has("simpleTemplate") && !rule.isNull("simpleTemplate")
        if (simple && position == 0L) {
            showFormMessage("A primeira ocorrência permanece no histórico; selecione uma previsão futura.")
            return
        }
        val date = movement.expectedOn ?: movement.plannedSettlementOn ?: movement.displayOn
        val afterCompletion = rule.optString("kind").replace('-', '_').equals("after_completion", ignoreCase = true)
        val operations = book.getJSONArray("operations")
        val materialized = (0 until operations.length()).any { operations.getJSONObject(it).optString("recurrenceKey") == recurrenceKey }
        val primaryActionCount: Int
        val items = if (simple && position > 0) {
            val count = rule.optLong("count")
            val remaining = (count - position).coerceAtLeast(0)
            primaryActionCount = 2
            arrayOf(
                "Editar somente esta ocorrência",
                "Revisar esta e as próximas ocorrências",
                "Pular somente esta ocorrência",
                "Cancelar esta e as próximas ($remaining)",
                "Cancelar todas as pendentes conhecidas",
                "Encerrar a regra inteira ($count ocorrências)",
            )
        } else if (simple) {
            val count = rule.optLong("count")
            primaryActionCount = 1
            arrayOf(
                "Editar somente esta ocorrência",
                "Pular somente esta ocorrência",
                "Cancelar esta e as próximas (${(count - position).coerceAtLeast(0)})",
                "Cancelar todas as pendentes conhecidas",
                "Encerrar a regra inteira ($count ocorrências)",
            )
        } else if (materialized) {
            primaryActionCount = 1
            arrayOf(
                "Revisar esta e as próximas ocorrências",
                "Cancelar somente esta ocorrência",
                "Cancelar esta e as próximas",
                "Cancelar todas as pendentes conhecidas",
                "Encerrar a regra inteira",
            )
        } else {
            primaryActionCount = 2
            arrayOf(
                if (afterCompletion) "Registrar esta execução" else "Materializar somente esta previsão",
                "Revisar esta e as próximas ocorrências",
                "Cancelar somente esta ocorrência",
                "Cancelar esta e as próximas",
                "Cancelar todas as pendentes conhecidas",
                "Encerrar a regra inteira",
            )
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(if (simple) "Repetição mensal" else "Ações da recorrência")
            .setItems(items) { dialog, which ->
                when {
                    simple && which == 0 -> openRecurrenceOverrideEditor(movement)
                    simple && position > 0 && which == 1 -> openRecurrenceRevisionEditor(movement)
                    !simple && !materialized && afterCompletion && which == 0 -> {
                        val today = planningToday()
                        chooseDate(today, onDate = { completeRecurrence(ruleId, it) }, maximum = today)
                    }
                    !simple && !materialized && !afterCompletion && which == 0 -> materializeRecurrenceOccurrence(movement)
                    !simple && !materialized && which == 1 -> openRecurrenceRevisionEditor(movement)
                    !simple && materialized && which == 0 -> openRecurrenceRevisionEditor(movement)
                    else -> when (which - primaryActionCount) {
                        0 -> confirmCancelRecurrence(rule, ruleId, RecurrenceScope.THIS, position, date)
                        1 -> confirmCancelRecurrence(rule, ruleId, RecurrenceScope.FUTURE, position, date)
                        2 -> confirmCancelRecurrence(rule, ruleId, RecurrenceScope.PENDING, position, date)
                        3 -> confirmCancelRecurrence(rule, ruleId, RecurrenceScope.RULE, position, date)
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton("Voltar", null)
            .show()
    }

    private fun confirmCancelRecurrence(
        rule: org.json.JSONObject,
        ruleId: String,
        scope: RecurrenceScope,
        position: Long,
        occurrenceOn: String?,
    ) {
        val book = bookSnapshot ?: return
        val queryScope = when (scope) {
            RecurrenceScope.THIS -> RecurrenceCancellationScope.THIS
            RecurrenceScope.FUTURE -> RecurrenceCancellationScope.FUTURE
            RecurrenceScope.PENDING -> RecurrenceCancellationScope.PENDING
            RecurrenceScope.RULE -> RecurrenceCancellationScope.RULE
        }
        val preview = BookRecurrenceQueries.cancellationPreview(book, rule, queryScope, position)
        val forecastCount = preview.forecastCount
        val commitmentCount = preview.commitmentCount
        val fullyPaid = preview.fullyPaid
        val partiallyPaid = preview.partiallyPaid
        val virtualCountUnavailable = preview.virtualCountUnavailable
        val virtualSelected = preview.virtualSelected
        val simple = preview.simple
        if (scope == RecurrenceScope.PENDING && forecastCount + commitmentCount == 0) {
            showFormMessage("Não há ocorrências pendentes salvas ou exceções editadas para cancelar.")
            return
        }
        val simpleOccurrenceSkip = simple && scope == RecurrenceScope.THIS && virtualSelected && !preview.contractual
        val scopeDescription = when (scope) {
            RecurrenceScope.THIS -> if (simpleOccurrenceSkip) "Somente esta previsão mensal será pulada." else "Somente esta ocorrência será cancelada."
            RecurrenceScope.FUTURE -> "Esta ocorrência e as próximas serão canceladas; a regra será encerrada a partir daqui."
            RecurrenceScope.PENDING -> "As ocorrências pendentes conhecidas serão canceladas; a regra continua ativa."
            RecurrenceScope.RULE -> "A geração futura da regra será encerrada."
        }
        val detail = buildString {
            append(scopeDescription)
            append("\n\n")
            append("Ocorrências selecionadas: $forecastCount previsão(ões) e $commitmentCount compromisso(s). ")
            append("Parcelas preservadas: $fullyPaid totalmente pagas e $partiallyPaid parcialmente pagas.")
            if (virtualSelected) append(
                if (simpleOccurrenceSkip) "\nEsta previsão será marcada como pulada sem criar pagamento."
                else "\nEsta ocorrência ainda é uma previsão virtual e será marcada como exceção sem criar pagamento."
            )
            if (scope == RecurrenceScope.FUTURE || scope == RecurrenceScope.RULE) {
                append("\nPrevisões virtuais futuras também deixarão de ser geradas.")
            }
            if (scope == RecurrenceScope.PENDING && simple) {
                append("\nAs previsões simples já conhecidas serão ignoradas; a regra e seu histórico permanecem.")
            }
            if (virtualCountUnavailable) {
                append("\nA contagem das previsões virtuais não foi calculada; a ação ainda interrompe a geração futura da regra.")
            }
            if (preview.contractual || commitmentCount > 0) {
                append("\n\nSó confirme se o credor realmente dispensou as obrigações. O app não cancela o contrato externo.")
            }
        }
        val legalReleaseConfirmed = preview.contractual || commitmentCount > 0
        android.app.AlertDialog.Builder(this)
            .setTitle(when (scope) {
                RecurrenceScope.THIS -> if (simpleOccurrenceSkip) "Pular esta ocorrência?" else "Cancelar esta ocorrência?"
                RecurrenceScope.FUTURE -> "Cancelar esta e as próximas?"
                RecurrenceScope.PENDING -> "Cancelar pendências conhecidas?"
                RecurrenceScope.RULE -> "Encerrar a regra inteira?"
            })
            .setMessage(detail)
            .setNegativeButton("Voltar", null)
            .setPositiveButton(when {
                legalReleaseConfirmed -> "Confirmar dispensa"
                simpleOccurrenceSkip -> "Pular somente esta ocorrência"
                else -> "Confirmar cancelamento"
            }) { _, _ ->
                cancelRecurrenceFrom(ruleId, scope, position, occurrenceOn, legalReleaseConfirmed, simpleOccurrenceSkip)
            }
            .show()
    }

    internal fun recurrenceActionLabel(movement: Movement): String {
        val key = movement.recurrenceKey ?: return "Ações da recorrência"
        val ruleId = key.substringBeforeLast(':', "")
        val rules = bookSnapshot?.optJSONArray("recurrenceRules") ?: return "Ações da recorrência"
        val rule = (0 until rules.length()).map { rules.getJSONObject(it) }.firstOrNull { it.optString("id") == ruleId }
            ?: return "Ações da recorrência"
        if (rule.has("simpleTemplate") && !rule.isNull("simpleTemplate")) return "Ações da série"
        return "Ações da recorrência"
    }

    internal fun correctSettlement(input: SettlementInput, reason: String) = persistBookMutation(
        "Pagamento corrigido com auditoria.", input.settledOn, reason,
    ) { active, context -> active.correctSettlement(input, context) }

    internal fun requestRefund(input: RefundInput) = persistBookMutation("Reembolso previsto.", input.plannedOn) { active, context ->
        active.requestRefund(input, context)
    }

    internal fun receiveRefund(refundId: String, receivedOn: String) = persistBookMutation("Recebimento de reembolso registrado.", receivedOn) { active, context ->
        active.receiveRefund(refundId, receivedOn, context)
    }

    internal fun cancelRefund(refundId: String) = persistBookMutation("Previsão de reembolso cancelada.") { active, context ->
        active.cancelRefund(refundId, context)
    }

    internal fun rescheduleObligation(obligationId: String, plannedOn: String) = persistBookMutation(
        "Pagamento reagendado; o vencimento original foi preservado.", plannedOn,
    ) { active, context -> active.rescheduleObligation(obligationId, plannedOn, context) }

    internal fun waiveObligations(obligationIds: List<String>, legalReleaseConfirmed: Boolean, reason: String) = persistBookMutation(
        "Obrigações atualizadas sem apagar pagamentos históricos.", reason = reason,
    ) { active, context -> active.waiveObligations(obligationIds, legalReleaseConfirmed, context) }

    internal fun cancelOperation(operationId: String, legalReleaseConfirmed: Boolean, reason: String) = persistBookMutation(
        "Pendências da operação canceladas; pagamentos históricos foram preservados.", reason = reason,
    ) { active, context -> active.cancelOperation(operationId, legalReleaseConfirmed, context) }

    internal fun confirmCancelRefund(refundId: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Cancelar previsão de reembolso?")
            .setMessage("Isto retira somente a previsão pendente. Um recebimento real não pode ser removido.")
            .setNegativeButton("Voltar", null)
            .setPositiveButton("Confirmar cancelamento") { _, _ -> cancelRefund(refundId) }
            .show()
    }

    internal fun confirmWaiveObligation(row: OpenObligationRow) {
        val book = bookSnapshot ?: return
        val operation = (0 until book.getJSONArray("operations").length()).map { book.getJSONArray("operations").getJSONObject(it) }
            .firstOrNull { it.optString("id") == row.operationId } ?: return
        val commitment = operation.optString("nature") == "commitment"
        val incoming = row.direction == Direction.INCOME
        android.app.AlertDialog.Builder(this)
            .setTitle(when {
                !commitment && incoming -> "Cancelar expectativa de recebimento?"
                !commitment -> "Cancelar previsão?"
                incoming -> "Cancelar recebível pendente?"
                else -> "Confirmar dispensa da obrigação?"
            })
            .setMessage(when {
                !commitment && incoming -> "Apenas esta expectativa de recebimento será cancelada; nenhum pagamento ou reembolso será criado."
                commitment && incoming -> "Confirme que este recebimento não é mais devido. O fato e as liquidações já realizadas permanecem auditáveis. Se a operação cancelada teve valores recebidos, registre a devolução em uma ação separada; este cancelamento não cria pagamentos nem devoluções."
                commitment -> "Só confirme se o credor realmente dispensou esta parcela. O vencimento e pagamentos históricos permanecem auditáveis."
                else -> "Apenas esta previsão será cancelada; nenhum pagamento será criado ou removido."
            })
            .setNegativeButton("Voltar", null)
            .setPositiveButton(when {
                !commitment && incoming -> "Cancelar expectativa"
                !commitment -> "Cancelar previsão"
                incoming -> "Confirmar cancelamento"
                else -> "Confirmar dispensa"
            }) { _, _ ->
                waiveObligations(
                    listOf(row.obligationId), legalReleaseConfirmed = commitment,
                    reason = when {
                        !commitment && incoming -> "Expectativa de recebimento cancelada pelo usuário"
                        !commitment -> "Previsão cancelada pelo usuário"
                        incoming -> "Cancelamento do recebível confirmado pelo usuário"
                        else -> "Dispensa confirmada pelo usuário"
                    },
                )
            }
            .show()
    }

    internal fun confirmWaiveOperation(operation: org.json.JSONObject) {
        val operationId = operation.optString("id")
        val book = bookSnapshot ?: return
        val details = BookOperationQueries.operationDetails(book)[operationId] ?: return
        val rows = details.openObligations
        if (rows.isEmpty()) return
        val currentOperation = details.operation
        val commitment = currentOperation.optString("nature") == "commitment"
        val incoming = currentOperation.optString("direction") == "income"
        val remainingMinor = details.openRemainingMinor
        android.app.AlertDialog.Builder(this)
            .setTitle(when {
                !commitment && incoming -> "Cancelar expectativas de recebimento?"
                !commitment -> "Cancelar previsões pendentes?"
                incoming -> "Cancelar recebimentos pendentes?"
                else -> "Dispensar parcelas pendentes?"
            })
            .setMessage(when {
                !commitment && incoming -> "${rows.size} expectativa(s), ${Money.formatBrl(remainingMinor)}. Apenas as expectativas de recebimento pendentes serão canceladas; nenhum pagamento ou reembolso será criado."
                commitment && incoming -> "${rows.size} recebimento(s), ${Money.formatBrl(remainingMinor)} em aberto. Confirme que estes valores não são mais devidos. O fato e as liquidações já realizadas permanecem. Se a operação cancelada teve valores recebidos, registre a devolução em uma ação separada; este cancelamento não cria pagamentos nem devoluções."
                commitment -> "${rows.size} parcela(s), ${Money.formatBrl(remainingMinor)} em aberto. Só confirme se o credor realmente dispensou essas obrigações. Pagamentos parciais continuarão no histórico."
                else -> "${rows.size} previsão(ões), ${Money.formatBrl(remainingMinor)}. Apenas as previsões pendentes serão canceladas; nenhum pagamento será criado ou removido."
            })
            .setNegativeButton("Voltar", null)
            .setPositiveButton(when {
                !commitment && incoming -> "Cancelar expectativas"
                !commitment -> "Cancelar previsões"
                incoming -> "Confirmar cancelamento"
                else -> "Confirmar dispensa"
            }) { _, _ ->
                cancelOperation(
                    operationId, legalReleaseConfirmed = commitment,
                    reason = when {
                        !commitment && incoming -> "Expectativas de recebimento canceladas pelo usuário"
                        !commitment -> "Previsões coletivas canceladas pelo usuário"
                        incoming -> "Cancelamento coletivo de recebíveis confirmado pelo usuário"
                        else -> "Dispensa coletiva confirmada pelo usuário"
                    },
                )
            }
            .show()
    }

    private fun persistBookMutation(
        success: String,
        focusDate: String? = null,
        reason: String? = null,
        afterSuccess: () -> Unit = {},
        action: (VaultService.VaultSession, CommandContext) -> org.json.JSONObject,
    ) {
        if (busy) return
        val active = session ?: return
        val context = CommandContext(
            requestId = UUID.randomUUID().toString(),
            today = planningToday(),
            recordedAt = UTC_MILLIS.format(Instant.now()),
            reason = reason,
        )
        busy = true
        message = ""
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val saved = action(active, context)
                runOnUiThread {
                    if (session !== active || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        busy = false
                        return@runOnUiThread
                    }
                    publishBookSnapshot(saved)
                    focusDate?.let { movementMonth = it.substring(0, 7) }
                    movementRows = MovementListQueries.forMonth(saved, movementMonth)
                    afterSuccess()
                    movementEditorOpen = false
                    closeManagementEditors()
                    busy = false
                    message = success
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível salvar a alteração." }
            }
        }
    }

    internal fun showFormMessage(value: String) { message = value }

    internal fun chooseCsvToImport() {
        if (busy) return
        if (session != null) lockVault()
        csvPreview = null
        message = ""
        openCsvPicker?.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"))
    }

    internal fun exportMovementsCsv() {
        if (busy || session == null) return
        val book = bookSnapshot ?: return
        try {
            val simple = BookMovementQueries.storedMovements(book)
            val exportable = simple.filter { it.recurrenceKey == null && (it.flowKind == null || it.flowKind == FlowKind.EXTERNAL) }
            pendingCsvOmittedCount = simple.size - exportable.size
            pendingCsvExport = MovementCsv.export(exportable)
            val day = planningToday()
            createCsvPicker?.launch("myfinance-movimentacoes-$day.csv")
                ?: run { pendingCsvExport = null; message = "O seletor de arquivos não está disponível." }
        } catch (error: Exception) {
            pendingCsvExport = null
            message = error.message ?: "Não foi possível preparar a exportação CSV."
        }
    }

    internal fun confirmCsvImportSkippingDuplicates() {
        val preview = csvPreview ?: return
        val duplicateIds = preview.duplicateIds.toSet()
        val importable = preview.records.filterNot { it.id in duplicateIds }
        if (importable.isEmpty()) {
            message = "Não há registros novos para importar. Os IDs existentes foram preservados."
            return
        }
        persistBookMutation(
            success = "${importable.size} movimentação(ões) importada(s); IDs existentes foram pulados.",
            afterSuccess = { csvPreview = null },
        ) { active, context -> active.importMovements(importable, context) }
    }

    private fun readSelectedCsv(uri: Uri) {
        val active = session ?: return
        val book = bookSnapshot ?: return
        val today = planningToday()
        busy = true
        csvPreview = null
        message = "Validando CSV e preparando a prévia…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val text = contentResolver.openInputStream(uri)?.use(::readLimitedCsvUtf8)
                    ?: throw IOException("Não foi possível ler o arquivo selecionado.")
                val preview = MovementCsv.preview(text, book, today)
                runOnUiThread {
                    if (session !== active || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        busy = false
                        return@runOnUiThread
                    }
                    csvPreview = preview
                    busy = false
                    message = "Prévia pronta: ${preview.records.size} registro(s), ${preview.duplicateIds.size} ID(s) já existente(s)."
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "CSV inválido ou incompatível." }
            }
        }
    }

    private fun writeSelectedCsv(uri: Uri) {
        val content = pendingCsvExport
        val omittedCount = pendingCsvOmittedCount
        pendingCsvExport = null
        pendingCsvOmittedCount = 0
        if (content == null) { message = "A exportação CSV expirou. Gere o arquivo novamente."; return }
        busy = true
        message = "Salvando o arquivo CSV em texto simples…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = content.toByteArray(StandardCharsets.UTF_8)
                try {
                    contentResolver.openOutputStream(uri, "w")?.use { stream -> stream.write(bytes); stream.flush() }
                        ?: throw IOException("O destino escolhido não permite gravar o CSV.")
                } finally { bytes.fill(0) }
                runOnUiThread {
                    busy = false
                    message = if (omittedCount == 0) "CSV salvo. É um relatório em texto simples, não um backup cifrado."
                    else "CSV salvo. $omittedCount registro(s) ligado(s) a recorrências foram omitidos; use backup cifrado para preservar vínculos."
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível salvar o CSV." }
            }
        }
    }

    private fun readLimitedCsvUtf8(input: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_CSV_FILE_BYTES) throw IOException("O arquivo CSV excede o limite de 2 MiB.")
                output.write(buffer, 0, count)
            }
            val bytes = output.toByteArray()
            try {
                return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) {
                throw IOException("O arquivo CSV não está em UTF-8 válido.")
            } finally { bytes.fill(0) }
        } finally { buffer.fill(0) }
    }

    internal fun selectSafeSpendScenario(value: SafeSpendScenario) {
        safeSpendScenario = value
        bookSnapshot?.let { snapshot ->
            safeSpendEstimate = BookSafeSpendQueries.estimate(snapshot, planningToday(), value)
        }
    }

    internal fun saveSafetyCushion(amountMinor: Long, afterSuccess: () -> Unit = {}) = persistBookMutation(
        "Margem de segurança salva.", afterSuccess = afterSuccess,
    ) { active, context ->
        active.setCushion(amountMinor, context)
    }

    internal fun savePlanningPreferences(timeZone: String, horizon: String, afterSuccess: () -> Unit = {}) = persistBookMutation(
        "Horizonte e fuso de planejamento salvos.",
        afterSuccess = {
            bookSnapshot?.let { snapshot ->
                movementMonth = currentMonth(snapshot)
                movementRows = MovementListQueries.forMonth(snapshot, movementMonth)
            }
            afterSuccess()
        },
    ) { active, context ->
        active.setPreferences(timeZone.trim(), horizon, context.copy(today = planningToday(timeZone.trim())))
    }

    internal fun saveProfileDisplayName(name: String, afterSuccess: () -> Unit = {}) = persistBookMutation(
        "Nome de exibição salvo.", afterSuccess = afterSuccess,
    ) { active, context ->
        active.setProfileName(name, context)
    }

    internal fun chooseBackupToRestore() {
        if (busy || profileExists) return
        message = ""
        openBackupPicker?.launch(arrayOf("*/*"))
    }

    private fun readSelectedBackup(uri: Uri) {
        if (profileExists) return
        busy = true
        message = "Lendo arquivo cifrado…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val serialized = contentResolver.openInputStream(uri)?.use(::readLimitedUtf8)
                    ?: throw IOException("Não foi possível ler o arquivo selecionado.")
                runOnUiThread {
                    selectedBackupEnvelope = serialized
                    importedBackupBook = null
                    busy = false
                    message = "Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo."
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível ler o backup." }
            }
        }
    }

    internal fun verifySelectedBackup(recoveryPassword: String) {
        if (busy || profileExists) return
        val serialized = selectedBackupEnvelope ?: run { message = "Selecione um arquivo de backup primeiro."; return }
        if (recoveryPassword.isEmpty()) { message = "Informe a senha de recuperação do backup."; return }
        val secret = recoveryPassword.toCharArray()
        busy = true
        message = "Validando senha, formato e registros…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val book = LegacyBookBackup.decrypt(serialized, secret)
                runOnUiThread {
                    if (profileExists || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        busy = false
                        return@runOnUiThread
                    }
                    importedBackupBook = book
                    busy = false
                    message = "Backup autenticado e validado. Confira a prévia antes de criar o perfil local."
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Senha incorreta ou backup inválido." }
            } finally { secret.fill('\u0000') }
        }
    }

    internal fun restoreSelectedBackup(username: String, localPassword: String, confirmation: String) {
        if (busy || profileExists) return
        if (localPassword != confirmation) { message = "As senhas locais não correspondem."; return }
        val imported = importedBackupBook?.let { org.json.JSONObject(it.toString()) }
            ?: run { message = "Valide o backup e confira a prévia antes de restaurar."; return }
        val secret = localPassword.toCharArray()
        busy = true
        message = "Criando perfil e restaurando o livro cifrado…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val created = vault.createProfileFromBackup(username, secret, currentMonth(), imported)
                val snapshot = created.snapshot()
                runOnUiThread {
                    selectedBackupEnvelope = null
                    importedBackupBook = null
                    publishSession(created, snapshot)
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível restaurar o backup." }
            } finally { secret.fill('\u0000') }
        }
    }

    internal fun clearBackupImport() {
        selectedBackupEnvelope = null
        importedBackupBook = null
        message = ""
    }

    internal fun exportEncryptedBackup(localPassword: String, recoveryPassword: String, confirmation: String) {
        if (busy) return
        if (localPassword.isEmpty()) { message = "Informe sua senha local para reautenticar a exportação."; return }
        if (localPassword == recoveryPassword) { message = "A senha de recuperação deve ser diferente da senha local."; return }
        if (recoveryPassword != confirmation) { message = "As senhas de recuperação não correspondem."; return }
        if (recoveryPassword.length < 12) { message = "Use pelo menos 12 caracteres na senha de recuperação."; return }
        val active = session ?: return
        val localSecret = localPassword.toCharArray()
        val recoverySecret = recoveryPassword.toCharArray()
        busy = true
        message = "Validando e cifrando o backup…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val serialized = active.encryptBackup(localSecret, recoverySecret)
                runOnUiThread {
                    if (session !== active || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        busy = false
                        return@runOnUiThread
                    }
                    pendingEncryptedBackup = serialized
                    busy = false
                    val day = planningToday()
                    createBackupPicker?.launch("myfinance-backup-$day.cofrebackup.json")
                        ?: run { pendingEncryptedBackup = null; message = "O seletor de arquivos não está disponível." }
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível cifrar o backup." }
            } finally {
                localSecret.fill('\u0000')
                recoverySecret.fill('\u0000')
            }
        }
    }

    private fun writeSelectedBackup(uri: Uri) {
        val serialized = pendingEncryptedBackup
        pendingEncryptedBackup = null
        if (serialized == null) { message = "O backup cifrado expirou. Gere-o novamente."; return }
        busy = true
        message = "Salvando somente o arquivo cifrado…"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = serialized.toByteArray(StandardCharsets.UTF_8)
                try {
                    contentResolver.openOutputStream(uri, "w")?.use { stream -> stream.write(bytes); stream.flush() }
                        ?: throw IOException("O destino escolhido não permite gravar o backup.")
                } finally { bytes.fill(0) }
                runOnUiThread { busy = false; message = "Backup cifrado salvo." }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível salvar o backup cifrado." }
            }
        }
    }

    private fun readLimitedUtf8(input: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_BACKUP_FILE_BYTES) throw IOException("O arquivo excede o limite de 20 MiB.")
                output.write(buffer, 0, count)
            }
            val bytes = output.toByteArray()
            try {
                return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) {
                throw IOException("O arquivo de backup não está em UTF-8 válido.")
            } finally { bytes.fill(0) }
        } finally { buffer.fill(0) }
    }

    internal fun changeMovementMonth(offset: Long) {
        movementMonth = Dates.monthAtOffset(movementMonth, offset)
        bookSnapshot?.let { movementRows = MovementListQueries.forMonth(it, movementMonth) }
    }

    internal fun saveMovement(movement: Movement, repeatUntilMonth: String?) {
        if (busy) return
        val active = session ?: return
        val today = planningToday()
        val context = CommandContext(
            requestId = UUID.randomUUID().toString(),
            today = today,
            recordedAt = UTC_MILLIS.format(Instant.now()),
        )
        val ruleId = if (repeatUntilMonth == null) null else UUID.randomUUID().toString()
        busy = true
        message = ""
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val saved = if (repeatUntilMonth == null) active.saveMovement(movement, context)
                    else active.saveMovementSeries(movement, repeatUntilMonth, requireNotNull(ruleId), context)
                runOnUiThread {
                    if (session !== active || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        busy = false
                        return@runOnUiThread
                    }
                    publishBookSnapshot(saved)
                    val date = movement.settledOn ?: movement.plannedSettlementOn ?: movement.expectedOn ?: movement.occurredOn
                    if (date != null) movementMonth = date.substring(0, 7)
                    movementRows = MovementListQueries.forMonth(saved, movementMonth)
                    movementEditorOpen = false
                    selectedMovement = null
                    busy = false
                    message = "Movimentação salva."
                }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível salvar a movimentação." }
            }
        }
    }

    internal fun createLocalProfile(username: String, password: String, confirmation: String) {
        if (password != confirmation) { message = "As senhas não correspondem."; return }
        busy = true; message = ""
        val secret = password.toCharArray()
        val name = username
        val month = openingMonth
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val created = vault.createProfile(name, secret, month, currentMonth())
                val snapshot = created.snapshot()
                runOnUiThread { publishSession(created, snapshot) }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível criar o perfil local." }
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    internal fun unlockWithPassword(password: String) {
        if (busy) return
        busy = true; message = ""
        val secret = password.toCharArray()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val opened = vault.unlock(secret, currentMonth())
                val snapshot = opened.snapshot()
                runOnUiThread { publishSession(opened, snapshot) }
            } catch (error: Exception) {
                runOnUiThread { busy = false; message = error.message ?: "Não foi possível abrir o cofre." }
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    internal fun unlockWithBiometrics() {
        if (busy) return
        val prepared = try { biometric.prepareUnlock() } catch (error: Exception) {
            message = error.message ?: "A biometria está indisponível. Use a senha local."
            return
        }
        pendingUnlock?.close()
        pendingUnlock = prepared
        message = ""
        val prompt = biometric.prompt(this, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                biometricPromptVisible = false
                val pending = pendingUnlock
                pendingUnlock = null
                val cipher = result.cryptoObject?.cipher
                if (pending == null || cipher == null) {
                    pending?.close(); message = "Não foi possível concluir a biometria. Use a senha local."; return
                }
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    pending.close(); lockVault(); return
                }
                busy = true
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        val payload = biometric.finishUnlock(cipher, pending.encryptedProfile)
                        pending.close()
                        val opened = vault.unlockFromBiometricPayload(payload, currentMonth())
                        val snapshot = opened.snapshot()
                        runOnUiThread { publishSession(opened, snapshot) }
                    } catch (error: Exception) {
                        pending.close()
                        runOnUiThread { busy = false; message = error.message ?: "Use a senha local para abrir o cofre." }
                    }
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                biometricPromptVisible = false
                pendingUnlock?.close(); pendingUnlock = null
                message = "A biometria não foi concluída. Use a senha local para continuar."
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) lockVault()
            }
        })
        try {
            biometricPromptVisible = true
            prompt.authenticate(biometric.promptInfo(), BiometricPrompt.CryptoObject(prepared.cipher))
        }
        catch (_: Exception) {
            biometricPromptVisible = false
            pendingUnlock?.close(); pendingUnlock = null
            message = "A biometria está indisponível. Use a senha local."
        }
    }

    internal fun enableBiometrics() {
        val active = session ?: return
        val payload = try { active.profilePayloadCopy() } catch (error: Exception) {
            message = error.message ?: "Abra o cofre novamente antes de ativar a biometria."; return
        }
        val cipher = try { biometric.prepareEnrollmentCipher() } catch (error: Exception) {
            payload.fill(0); message = error.message ?: "Configure uma biometria forte no aparelho."; return
        }
        pendingEnrollmentPayload?.fill(0)
        pendingEnrollmentPayload = payload
        message = ""
        val prompt = biometric.prompt(this, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                biometricPromptVisible = false
                val pending = pendingEnrollmentPayload
                pendingEnrollmentPayload = null
                val authenticatedCipher = result.cryptoObject?.cipher
                try {
                    check(pending != null && authenticatedCipher != null)
                    if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        pending.fill(0); lockVault(); return
                    }
                    biometric.saveEnrollment(authenticatedCipher, pending)
                    biometricEnabled = vault.hasBiometricEnvelope()
                    message = "Desbloqueio biométrico ativado. A senha local continua disponível."
                } catch (error: Exception) {
                    pending?.fill(0)
                    message = error.message ?: "Não foi possível ativar a biometria."
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                biometricPromptVisible = false
                pendingEnrollmentPayload?.fill(0); pendingEnrollmentPayload = null
                message = "A biometria não foi ativada. O perfil continua protegido pela senha local."
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) lockVault()
            }
        })
        try {
            biometricPromptVisible = true
            prompt.authenticate(biometric.promptInfo("Ativar desbloqueio biométrico"), BiometricPrompt.CryptoObject(cipher))
        }
        catch (_: Exception) {
            biometricPromptVisible = false
            pendingEnrollmentPayload?.fill(0); pendingEnrollmentPayload = null
            message = "Não foi possível iniciar a autenticação biométrica."
        }
    }

    internal fun lockVault() {
        busy = false
        pendingEnrollmentPayload?.fill(0); pendingEnrollmentPayload = null
        pendingUnlock?.close(); pendingUnlock = null
        try { session?.close() } finally {
            session = null; movementCount = 0; accountCount = 0; bookSnapshot = null
            movementRows = emptyList(); projectedMonths = emptyList(); annualIncomeProjectionMinor = 0L
            cashAccounts = emptyList(); openObligations = emptyList(); movementEditorOpen = false; selectedMovement = null
            projectCashFlows = emptyMap(); productionSummaries = emptyMap(); budgetSummaries = emptyMap(); stockPositions = emptyList()
            toolCostRows = emptyList(); csvPreview = null
            investmentPositions = emptyList(); financialPosition = null; safeSpendEstimate = null
            selectedTab = "home"; closeManagementEditors()
            selectedBackupEnvelope = null; importedBackupBook = null
            profileExists = vault.hasProfile(); biometricEnabled = vault.hasBiometricEnvelope()
            biometricAvailable = biometric.isAvailable(); message = ""
        }
    }

    internal fun disableBiometrics() {
        try {
            biometric.disable()
            biometricEnabled = false
            message = "Desbloqueio biométrico removido. A senha local continua disponível."
        } catch (error: Exception) {
            message = error.message ?: "Não foi possível remover o desbloqueio biométrico."
        }
    }

    private fun publishSession(opened: VaultService.VaultSession, snapshot: org.json.JSONObject) {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            opened.close()
            busy = false
            return
        }
        session = opened
        profileExists = true
        biometricEnabled = vault.hasBiometricEnvelope()
        movementMonth = currentMonth(snapshot)
        invoiceMonth = currentMonth(snapshot)
        publishBookSnapshot(snapshot)
        busy = false
        message = ""
        val csvUri = pendingCsvImportUri
        if (csvUri != null) {
            pendingCsvImportUri = null
            selectedTab = "organize"
            readSelectedCsv(csvUri)
        } else {
            selectedTab = "home"
        }
    }

    private fun currentMonth(): String = LocalDate.now(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT))
    private fun currentMonth(snapshot: org.json.JSONObject): String = LocalDate.now(planningZone(snapshot))
        .format(DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT))
    private fun monthStart(month: String): LocalDate = LocalDate.parse("$month-01")

    internal fun planningToday(): String = LocalDate.now(planningZone(bookSnapshot)).toString()

    private fun planningToday(snapshot: org.json.JSONObject): String = LocalDate.now(planningZone(snapshot)).toString()

    private fun planningToday(timeZone: String): String = LocalDate.now(planningZone(timeZone)).toString()

    private fun planningZone(snapshot: org.json.JSONObject?): ZoneId {
        val preferences = snapshot?.optJSONArray("preferences")
        val timeZone = preferences?.let { rows ->
            (0 until rows.length()).firstOrNull { rows.optJSONObject(it)?.optString("id") == "time-zone" }
                ?.let { rows.optJSONObject(it)?.optString("value") }
        } ?: "device"
        return planningZone(timeZone)
    }

    private fun planningZone(timeZone: String?): ZoneId = if (timeZone.isNullOrBlank() || timeZone == "device") {
        ZoneId.systemDefault()
    } else {
        runCatching { ZoneId.of(timeZone) }.getOrElse { ZoneId.systemDefault() }
    }

    internal fun profileDisplayName(): String {
        val preferences = bookSnapshot?.optJSONArray("preferences")
        val savedName = preferences?.let { rows ->
            (0 until rows.length()).firstOrNull { rows.optJSONObject(it)?.optString("id") == "profile-name" }
                ?.let { rows.optJSONObject(it)?.optString("value") }
        }.orEmpty()
        return savedName.ifBlank { session?.username?.trim().orEmpty().ifBlank { "Meu perfil local" } }
    }

    private fun publishBookSnapshot(snapshot: org.json.JSONObject) {
        bookSnapshot = snapshot
        movementRows = MovementListQueries.forMonth(snapshot, movementMonth)
        accountCount = snapshot.getJSONArray("accounts").length()
        val today = planningToday(snapshot)
        val throughMonth = Dates.monthAtOffset(today.substring(0, 7), 1)
        val through = YearMonth.parse(throughMonth).atEndOfMonth().toString()
        movementCount = MovementListQueries.totalCount(snapshot, through)
        projectedMonths = BookFinancialQueries.projectCashMonths(snapshot, today, throughMonth)
        annualIncomeProjectionMinor = BookFinancialQueries.projectAnnualIncome(snapshot, today)
        val accounts = snapshot.getJSONArray("accounts")
        cashAccounts = (0 until accounts.length()).map { accounts.getJSONObject(it) }
            .filter { it.optString("kind") == "cash" }
            .map { account ->
                CashAccountRow(
                    account.getString("id"), account.getString("name"), account.getString("moneyType"),
                    BookFinancialQueries.cashAccountBalance(snapshot, account.getString("id"), today),
                )
            }
        openObligations = BookOperationQueries.openObligations(snapshot)
        val projects = snapshot.getJSONArray("projects")
        projectCashFlows = (0 until projects.length()).associate { index ->
            val projectId = projects.getJSONObject(index).getString("id")
            projectId to BookProjectQueries.cashFlow(snapshot, projectId, through)
        }
        productionSummaries = (0 until projects.length()).associate { index ->
            val projectId = projects.getJSONObject(index).getString("id")
            projectId to BookProductionQueries.summary(snapshot, projectId)
        }
        budgetSummaries = BookBudgetQueries.summaries(snapshot)
        stockPositions = BookStockQueries.positions(snapshot)
        toolCostRows = BookToolQueries.rows(snapshot)
        investmentPositions = BookInvestmentQueries.positions(snapshot)
        financialPosition = BookFinancialQueries.financialPosition(snapshot, today)
        safeSpendEstimate = BookSafeSpendQueries.estimate(snapshot, today, safeSpendScenario)
    }

    companion object {
        private const val MAX_BACKUP_FILE_BYTES = 20 * 1024 * 1024
        private const val MAX_CSV_FILE_BYTES = 2 * 1024 * 1024
        private val UTC_MILLIS = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    }
}

@Composable
private fun FinanceEntry(activity: MainActivity) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var localPassword by remember { mutableStateOf("") }
    var recoveryPassword by remember { mutableStateOf("") }
    var restoreMode by remember { mutableStateOf(false) }
    var showBackupExport by remember { mutableStateOf(false) }
    var showProfileNameEditor by remember { mutableStateOf(false) }
    var showMovementFilters by remember { mutableStateOf(false) }
    var activeMovementFilter by remember { mutableStateOf(MovementListFilter()) }
    var movementFilterDraft by remember { mutableStateOf(MovementListFilter()) }
    var profileName by remember(activity.bookSnapshot) { mutableStateOf(activity.profileDisplayName()) }
    val floatingInputPreview = remember { FloatingInputPreviewState() }
    val contentScrollState = rememberScrollState()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val activeEditorKey = when {
        activity.movementEditorOpen -> "movement"
        activity.accountEditorOpen -> "account"
        activity.categoryEditorOpen -> "category"
        activity.cardEditorOpen -> "card"
        activity.acquisitionPlanEditorOpen -> "acquisition-plan"
        activity.toolEditorOpen -> "tool"
        activity.projectEditorOpen -> "project"
        activity.budgetEditorOpen -> "budget"
        activity.investmentAssetEditorOpen -> "investment-asset"
        activity.investmentTradeEditorOpen -> "investment-trade"
        activity.investmentDividendEditorOpen -> "investment-dividend"
        activity.stockItemEditorOpen -> "stock-item"
        activity.stockPurchaseEditorOpen -> "stock-purchase"
        activity.stockUseEditorOpen -> "stock-use"
        activity.productionCostEditorOpen -> "production-cost"
        activity.transferEditorOpen -> "transfer"
        activity.reserveEditorOpen -> "reserve"
        activity.invoicePaymentEditorOpen -> "invoice-payment"
        activity.operationEditorOpen -> "operation"
        activity.operationConfirmationEditorOpen -> "operation-confirmation"
        activity.settlementEditorOpen -> "settlement"
        activity.refundEditorOpen -> "refund"
        activity.recurrenceRevisionEditorOpen -> "recurrence-revision"
        activity.recurrenceOverrideEditorOpen -> "recurrence-override"
        activity.recurrenceEditorOpen -> "recurrence"
        showProfileNameEditor -> "profile-name"
        showBackupExport -> "backup-export"
        else -> null
    }
    val inlineEditorOpen = activeEditorKey != null && activeEditorKey !in setOf("profile-name", "backup-export")

    LaunchedEffect(activity.session, activity.selectedTab, activeEditorKey) {
        contentScrollState.scrollTo(0)
    }
    val showHomeHeader = activity.session == null || (activity.selectedTab == "home" && !inlineEditorOpen)

    DisposableEffect(activity.session) {
        if (activity.session != null) {
            restoreMode = false
            showBackupExport = false
            password = ""; confirmation = ""; localPassword = ""; recoveryPassword = ""
        }
        onDispose { }
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                password = ""
                confirmation = ""
                localPassword = ""
                recoveryPassword = ""
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFloatingInputPreview provides floatingInputPreview) {
            Column(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                    .padding(top = if (activity.session != null && !imeVisible) 84.dp else 0.dp)
                    .verticalScroll(contentScrollState).padding(
                        start = 24.dp,
                        top = 20.dp,
                        end = 24.dp,
                        bottom = 20.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
        if (showHomeHeader) {
            BasicText("myFinance", style = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Ink))
            BasicText("Android local · sem conta online", style = TextStyle(fontSize = 14.sp, color = Muted))
        }

        val active = activity.session
        if (active != null) {
            if (activity.selectedTab == "home" && !inlineEditorOpen) {
                Spacer(Modifier.height(10.dp))
                BasicText("Olá, ${activity.profileDisplayName()}", style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                val bookOpeningMonth = activity.bookSnapshot?.optString("openingMonth")
                    ?.takeIf { it.isNotBlank() } ?: active.profileOpeningMonth
                BasicText("Livro iniciado em $bookOpeningMonth", style = TextStyle(color = Muted))
                BasicText("${activity.movementCount} movimentações · ${activity.accountCount} contas", style = TextStyle(color = Ink))
            }
            if (activity.movementEditorOpen) {
                MovementEditor(activity, activity.selectedMovement)
            } else if (activity.projectEditorOpen) {
                ProjectEditor(activity, activity.selectedProject)
            } else if (activity.categoryEditorOpen) {
                CategoryEditor(activity, activity.selectedCategory)
            } else if (activity.cardEditorOpen) {
                CardEditor(activity, activity.selectedCard)
            } else if (activity.invoicePaymentEditorOpen) {
                InvoicePaymentEditor(activity, activity.selectedCard, activity.selectedInvoiceMonth)
            } else if (activity.acquisitionPlanEditorOpen) {
                AcquisitionPlanEditor(activity, activity.selectedPlan)
            } else if (activity.toolEditorOpen) {
                ToolEditor(activity, activity.selectedTool)
            } else if (activity.budgetEditorOpen) {
                BudgetEditor(activity, activity.selectedBudget)
            } else if (activity.investmentAssetEditorOpen) {
                InvestmentAssetEditor(activity, activity.selectedInvestmentAsset)
            } else if (activity.investmentTradeEditorOpen) {
                InvestmentTradeEditor(activity, activity.selectedInvestmentAssetId)
            } else if (activity.investmentDividendEditorOpen) {
                InvestmentDividendEditor(activity, activity.selectedInvestmentAssetId)
            } else if (activity.stockItemEditorOpen) {
                StockItemEditor(activity, activity.selectedStockItem)
            } else if (activity.stockPurchaseEditorOpen) {
                StockPurchaseEditor(activity)
            } else if (activity.stockUseEditorOpen) {
                StockUseEditor(activity)
            } else if (activity.productionCostEditorOpen) {
                ProductionCostEditor(activity)
            } else if (activity.accountEditorOpen) {
                AccountEditor(activity)
            } else if (activity.transferEditorOpen) {
                TransferEditor(activity)
            } else if (activity.reserveEditorOpen) {
                ReserveEditor(activity, activity.selectedReserve)
            } else if (activity.operationEditorOpen) {
                OperationEditor(activity, activity.selectedOperation, activity.selectedPlan)
            } else if (activity.operationConfirmationEditorOpen) {
                activity.selectedOperation?.let { OperationConfirmationEditor(activity, it) }
            } else if (activity.settlementEditorOpen) {
                activity.selectedSettlement?.let { SettlementCorrectionEditor(activity, it) }
                    ?: SettlementEditor(activity, activity.selectedObligation)
            } else if (activity.refundEditorOpen) {
                RefundEditor(activity, activity.selectedOperation, activity.selectedRefund)
            } else if (activity.recurrenceRevisionEditorOpen) {
                activity.selectedRecurrenceMovement?.let { RecurrenceRevisionEditor(activity, it) }
            } else if (activity.recurrenceOverrideEditorOpen) {
                RecurrenceOverrideEditor(activity, activity.selectedRecurrenceMovement)
            } else if (activity.recurrenceEditorOpen) {
                RecurrenceEditor(activity)
            } else when (activity.selectedTab) {
                "home" -> HomeContent(activity)
                "organize" -> OrganizerContent(activity)
                "views" -> ViewsContent(activity)
                "movements" -> {
                BasicText("Movimentações", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                ActionButton("＋ Nova movimentação", !activity.busy, activity::openNewMovement)
                MonthNavigation(activity)
                val hasDateRange = activeMovementFilter.periodFrom != null && activeMovementFilter.periodTo != null
                val sourceRows = if (hasDateRange) {
                    val book = activity.bookSnapshot
                    if (book == null) emptyList() else MovementListQueries.forDateRange(
                        book,
                        requireNotNull(activeMovementFilter.periodFrom),
                        requireNotNull(activeMovementFilter.periodTo),
                    )
                } else activity.movementRows
                val filteredRows = MovementListQueries.applyFilters(sourceRows, activeMovementFilter)
                val activeFilterCount = activeMovementFilter.activeCount()
                ActionButton(
                    when (activeFilterCount) {
                        0 -> "Filtrar"
                        1 -> "Filtrar · 1 filtro"
                        else -> "Filtrar · $activeFilterCount filtros"
                    },
                    !activity.busy,
                    onClick = { movementFilterDraft = activeMovementFilter; showMovementFilters = true },
                    secondary = true,
                )
                if (sourceRows.isEmpty()) {
                    BasicText(
                        if (hasDateRange) "Nenhuma movimentação neste intervalo." else "Nenhuma movimentação neste mês.",
                        style = TextStyle(color = Muted),
                    )
                } else if (filteredRows.isEmpty()) {
                    BasicText("Nenhuma movimentação corresponde aos filtros ativos.", style = TextStyle(color = Muted))
                }
                for (row in filteredRows) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BasicText(row.movement.title, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                        BasicText(
                            "${if (row.movement.direction == Direction.INCOME) "Entrada" else "Saída"} · ${Money.formatBrl(row.movement.amountMinor)} · ${natureLabel(row.movement.nature)}",
                            style = TextStyle(fontSize = 14.sp, color = Ink),
                        )
                        val cashDate = row.movement.settledOn ?: row.movement.plannedSettlementOn
                        BasicText(
                            "Lista: ${formatDate(row.displayDate)} · Fato: ${row.movement.occurredOn?.let(::formatDate) ?: "—"} · Previsto: ${row.movement.expectedOn?.let(::formatDate) ?: "—"} · Caixa: ${cashDate?.let(::formatDate) ?: "—"}",
                            style = TextStyle(fontSize = 12.sp, color = Muted),
                        )
                        if (row.editable) {
                            ActionButton("Editar", !activity.busy, onClick = { activity.openMovement(row.movement) })
                        }
                        if (row.editable && row.operationId == null && row.obligationId == null
                            && row.movement.recurrenceKey == null
                            && (row.movement.flowKind == null || row.movement.flowKind == FlowKind.EXTERNAL)) {
                            ActionButton(
                                "Gerenciar como operação",
                                !activity.busy && activity.cashAccounts.isNotEmpty(),
                                onClick = { activity.confirmPromoteMovement(row.movement) },
                                secondary = true,
                            )
                        }
                        if (row.operationId != null || row.obligationId != null) {
                            BasicText("Registro derivado; as alterações são aplicadas à operação, pagamento ou reembolso de origem.", style = TextStyle(fontSize = 12.sp, color = Muted))
                            ActionButton("Abrir origem", !activity.busy, onClick = { activity.openMovementSource(row) }, secondary = true)
                        }
                        if (row.movement.recurrenceKey != null) {
                            BasicText("Ocorrência vinculada a uma regra de recorrência.", style = TextStyle(fontSize = 12.sp, color = Muted))
                            if (row.movement.nature != Nature.REALIZED) ActionButton(activity.recurrenceActionLabel(row.movement), !activity.busy,
                                onClick = { activity.confirmRecurrenceActions(row.movement) }, secondary = true)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (showMovementFilters) {
                    Dialog(onDismissRequest = {
                        movementFilterDraft = activeMovementFilter
                        showMovementFilters = false
                    }) {
                        Column(
                            modifier = Modifier.fillMaxWidth().imePadding().heightIn(max = 500.dp).clip(RoundedCornerShape(16.dp))
                                .background(Color.White).padding(12.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BasicText("Filtrar movimentações", style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterActionButton("Fechar sem aplicar", !activity.busy, Modifier.weight(1f), secondary = true, onClick = {
                                    movementFilterDraft = activeMovementFilter
                                    showMovementFilters = false
                                })
                                FilterActionButton("Limpar", !activity.busy, Modifier.weight(1f), secondary = true, onClick = {
                                    movementFilterDraft = MovementListFilter()
                                })
                                FilterActionButton("Aplicar filtros", !activity.busy, Modifier.weight(1f), onClick = {
                                    activeMovementFilter = movementFilterDraft
                                    showMovementFilters = false
                                })
                            }
                            val draftFrom = movementFilterDraft.periodFrom
                            val draftTo = movementFilterDraft.periodTo
                            val periodLabel = if (draftFrom != null && draftTo != null) {
                                "Intervalo da lista · ${formatDate(draftFrom)} a ${formatDate(draftTo)}"
                            } else {
                                "Mês da lista · ${activity.movementMonth}"
                            }
                            ActionButton(periodLabel, !activity.busy, secondary = true, onClick = {
                                val month = YearMonth.parse(activity.movementMonth)
                                chooseMovementFilterOption(
                                    activity,
                                    "Período da lista",
                                    listOf("Mês selecionado", "Intervalo de datas"),
                                    if (draftFrom != null && draftTo != null) 1 else 0,
                                ) { index ->
                                    movementFilterDraft = if (index == 0) {
                                        movementFilterDraft.copy(periodFrom = null, periodTo = null)
                                    } else {
                                        movementFilterDraft.copy(
                                            periodFrom = draftFrom ?: month.atDay(1).toString(),
                                            periodTo = draftTo ?: month.atEndOfMonth().toString(),
                                        )
                                    }
                                }
                            })
                            if (draftFrom != null && draftTo != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterActionButton(
                                        "De · ${formatDate(draftFrom)}",
                                        !activity.busy,
                                        Modifier.weight(1f),
                                        secondary = true,
                                        onClick = {
                                            activity.chooseDate(draftFrom, { value ->
                                                movementFilterDraft = movementFilterDraft.copy(periodFrom = value)
                                            }, maximum = draftTo)
                                        },
                                    )
                                    FilterActionButton(
                                        "Até · ${formatDate(draftTo)}",
                                        !activity.busy,
                                        Modifier.weight(1f),
                                        secondary = true,
                                        onClick = {
                                            activity.chooseDate(draftTo, { value ->
                                                movementFilterDraft = movementFilterDraft.copy(periodTo = value)
                                            }, minimum = draftFrom)
                                        },
                                    )
                                }
                            }
                            ActionButton(
                                "Ordem cronológica · ${if (movementFilterDraft.order == MovementListOrder.NEWEST_FIRST) "Mais recentes primeiro" else "Mais antigos primeiro"}",
                                !activity.busy,
                                onClick = {
                                    chooseMovementFilterOption(
                                        activity,
                                        "Ordem cronológica",
                                        listOf("Mais recentes primeiro", "Mais antigos primeiro"),
                                        if (movementFilterDraft.order == MovementListOrder.NEWEST_FIRST) 0 else 1,
                                    ) { index ->
                                        movementFilterDraft = movementFilterDraft.copy(order = if (index == 0) MovementListOrder.NEWEST_FIRST else MovementListOrder.OLDEST_FIRST)
                                    }
                                },
                                secondary = true,
                            )
                            InputField("Buscar por descrição", movementFilterDraft.search, { movementFilterDraft = movementFilterDraft.copy(search = it) })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActionButton(
                                    "Situação · ${when (movementFilterDraft.nature) { null -> "Todas"; Nature.REALIZED -> "Realizadas"; Nature.COMMITMENT -> "Compromissos"; Nature.FORECAST -> "Previsões" }}",
                                    !activity.busy,
                                    onClick = {
                                        val options = listOf("Todas", "Realizadas", "Compromissos", "Previsões")
                                        val selected = when (movementFilterDraft.nature) { null -> 0; Nature.REALIZED -> 1; Nature.COMMITMENT -> 2; Nature.FORECAST -> 3 }
                                        chooseMovementFilterOption(activity, "Situação", options, selected) { index ->
                                            movementFilterDraft = movementFilterDraft.copy(nature = listOf(null, Nature.REALIZED, Nature.COMMITMENT, Nature.FORECAST)[index])
                                        }
                                    },
                                    secondary = true,
                                    modifier = Modifier.weight(1f),
                                )
                                ActionButton(
                                    "Tipo de movimento · ${when (movementFilterDraft.direction) { null -> "Todos"; Direction.INCOME -> "Entradas"; Direction.EXPENSE -> "Saídas" }}",
                                    !activity.busy,
                                    onClick = {
                                        val options = listOf("Todos", "Entradas", "Saídas")
                                        val selected = when (movementFilterDraft.direction) { null -> 0; Direction.INCOME -> 1; Direction.EXPENSE -> 2 }
                                        chooseMovementFilterOption(activity, "Tipo de movimento", options, selected) { index ->
                                            movementFilterDraft = movementFilterDraft.copy(direction = listOf(null, Direction.INCOME, Direction.EXPENSE)[index])
                                        }
                                    },
                                    secondary = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            val filterBook = activity.bookSnapshot
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MovementFilterSelector(
                                    activity,
                                    "Conta",
                                    movementEntityOptions(filterBook, "accounts", "Todas", "Sem conta"),
                                    movementFilterDraft.account,
                                    Modifier.weight(1f),
                                ) { movementFilterDraft = movementFilterDraft.copy(account = it) }
                                MovementFilterSelector(
                                    activity,
                                    "Cartão",
                                    movementEntityOptions(filterBook, "cards", "Todos", "Sem cartão"),
                                    movementFilterDraft.card,
                                    Modifier.weight(1f),
                                ) { movementFilterDraft = movementFilterDraft.copy(card = it) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MovementFilterSelector(
                                    activity,
                                    "Categoria",
                                    movementEntityOptions(filterBook, "categories", "Todas", "Sem categoria"),
                                    movementFilterDraft.category,
                                    Modifier.weight(1f),
                                ) { movementFilterDraft = movementFilterDraft.copy(category = it) }
                                MovementFilterSelector(
                                    activity,
                                    "Projeto",
                                    movementEntityOptions(filterBook, "projects", "Todos", "Sem projeto"),
                                    movementFilterDraft.project,
                                    Modifier.weight(1f),
                                ) { movementFilterDraft = movementFilterDraft.copy(project = it) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MovementFilterSelector(
                                    activity,
                                    "Origem",
                                    movementSourceOptions(),
                                    movementFilterDraft.source,
                                    Modifier.weight(1f),
                                ) { selected ->
                                    movementFilterDraft = movementFilterDraft.copy(source = selected)
                                }
                                MovementFilterSelector(
                                    activity,
                                    "Classe de evento",
                                    movementClassOptions(),
                                    movementFilterDraft.eventClass,
                                    Modifier.weight(1f),
                                ) { selected ->
                                    movementFilterDraft = movementFilterDraft.copy(eventClass = selected)
                                }
                            }
                        }
                    }
                }
                }
                else -> Unit
            }
            if (activity.selectedTab == "profile" && showProfileNameEditor) {
                BasicText("Nome de exibição", style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                BasicText("Este nome fica no livro cifrado. O usuário de acesso não muda e continua sendo usado para desbloquear o cofre.", style = TextStyle(fontSize = 13.sp, color = Muted))
                InputField("Nome de exibição (até 50 caracteres)", profileName, { profileName = it })
                ActionButton("Salvar nome de exibição", !activity.busy, onClick = {
                    val submittedName = profileName
                    activity.saveProfileDisplayName(submittedName) { showProfileNameEditor = false }
                })
                ActionButton("Cancelar", !activity.busy, onClick = { showProfileNameEditor = false }, secondary = true)
            } else if (activity.selectedTab == "profile" && showBackupExport) {
                BasicText("Exportar backup cifrado", style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                BasicText("Reautentique com a senha local e defina uma senha de recuperação independente. O arquivo salvo contém somente o backup cifrado.", style = TextStyle(fontSize = 13.sp, color = Muted))
                InputField("Senha local atual", localPassword, { localPassword = it }, KeyboardType.Password, isPassword = true)
                InputField("Senha de recuperação (mínimo 12 caracteres)", password, { password = it }, KeyboardType.Password, isPassword = true)
                InputField("Confirmar senha de recuperação", confirmation, { confirmation = it }, KeyboardType.Password, isPassword = true)
                ActionButton(if (activity.busy) "Cifrando…" else "Gerar arquivo cifrado", !activity.busy, onClick = {
                    val submittedLocalPassword = localPassword
                    val submittedPassword = password
                    val submittedConfirmation = confirmation
                    localPassword = ""; password = ""; confirmation = ""; showBackupExport = false
                    activity.exportEncryptedBackup(submittedLocalPassword, submittedPassword, submittedConfirmation)
                })
                ActionButton("Cancelar exportação", !activity.busy, onClick = {
                    localPassword = ""; password = ""; confirmation = ""; showBackupExport = false
                }, secondary = true)
            } else if (activity.selectedTab == "profile") {
                BasicText("Nome de exibição · ${activity.profileDisplayName()}", style = TextStyle(fontSize = 14.sp, color = Ink))
                ActionButton("Editar nome de exibição", !activity.busy, onClick = {
                    profileName = activity.profileDisplayName()
                    showProfileNameEditor = true
                }, secondary = true)
                ActionButton("Exportar backup cifrado", !activity.busy, onClick = {
                    localPassword = ""; password = ""; confirmation = ""; showBackupExport = true
                }, secondary = true)
            }
            if (activity.selectedTab == "profile" && activity.biometricAvailable) {
                ActionButton(
                    if (activity.biometricEnabled) "Reconfigurar desbloqueio biométrico" else "Ativar desbloqueio biométrico",
                    !activity.busy,
                    activity::enableBiometrics,
                )
                if (activity.biometricEnabled) {
                    ActionButton("Desativar desbloqueio biométrico", !activity.busy, activity::disableBiometrics, secondary = true)
                }
            }
            if (activity.selectedTab == "profile") {
                ActionButton("Trancar cofre", !activity.busy, activity::lockVault, secondary = true)
            }
        } else if (activity.profileExists) {
            BasicText("Desbloquear cofre", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            InputField("Senha local", password, { password = it }, KeyboardType.Password, isPassword = true)
            ActionButton(if (activity.busy) "Abrindo cofre…" else "Desbloquear com senha", !activity.busy, onClick = {
                val submitted = password; password = ""; activity.unlockWithPassword(submitted)
            })
            if (activity.biometricEnabled && activity.biometricAvailable) {
                ActionButton("Desbloquear com biometria", !activity.busy, activity::unlockWithBiometrics, secondary = true)
            }
            if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
            BasicText("Se a biometria estiver indisponível ou tiver sido alterada, use a senha local.", style = TextStyle(fontSize = 13.sp, color = Muted))
        } else {
            if (!restoreMode) {
                BasicText("Criar perfil local", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                InputField("Seu nome", username, { username = it })
                InputField("Senha local (mínimo 12 caracteres)", password, { password = it }, KeyboardType.Password, isPassword = true)
                InputField("Confirmar senha", confirmation, { confirmation = it }, KeyboardType.Password, isPassword = true)
                BasicText("Mês inicial do livro", style = TextStyle(fontSize = 14.sp, color = Muted))
                ActionButton(activity.openingMonth, !activity.busy, activity::chooseOpeningMonth, secondary = true)
                BasicText("O livro começa sem conta e sem saldo. Eles vêm dos registros que você adicionar.", style = TextStyle(fontSize = 13.sp, color = Muted))
                ActionButton(if (activity.busy) "Criando perfil…" else "Criar perfil protegido", !activity.busy, onClick = {
                    val submittedPassword = password
                    val submittedConfirmation = confirmation
                    password = ""; confirmation = ""
                    activity.createLocalProfile(username, submittedPassword, submittedConfirmation)
                })
                ActionButton("Restaurar backup cifrado existente", !activity.busy, onClick = {
                    restoreMode = true; password = ""; confirmation = ""; recoveryPassword = ""
                    activity.chooseBackupToRestore()
                }, secondary = true)
            } else {
                BasicText("Restaurar backup cifrado", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                BasicText("O backup será validado antes de criar um perfil novo. Nenhum perfil existente será substituído.", style = TextStyle(fontSize = 13.sp, color = Muted))
                ActionButton("Selecionar arquivo de backup", !activity.busy, onClick = activity::chooseBackupToRestore, secondary = true)
                if (activity.selectedBackupEnvelope != null && activity.importedBackupBook == null) {
                    InputField("Senha de recuperação do backup", recoveryPassword, { recoveryPassword = it }, KeyboardType.Password, isPassword = true)
                    ActionButton(if (activity.busy) "Validando…" else "Validar backup e mostrar prévia", !activity.busy, onClick = {
                        val submitted = recoveryPassword
                        activity.verifySelectedBackup(submitted)
                    })
                }
                activity.importedBackupBook?.let { book ->
                    val recordCount = book.getJSONArray("movements").length() + book.getJSONArray("obligations").length()
                    val accountTotal = book.getJSONArray("accounts").length()
                    BasicText("Prévia validada · início ${book.getString("openingMonth")} · $recordCount registros simples e obrigações · $accountTotal contas", style = TextStyle(fontSize = 13.sp, color = Ink))
                    BasicText("O conteúdo será instalado em um perfil local protegido por uma nova senha local. A senha de recuperação continua sendo necessária para backups futuros.", style = TextStyle(fontSize = 12.sp, color = Muted))
                    InputField("Nome do perfil", username, { username = it })
                    InputField("Nova senha local (mínimo 12 caracteres)", password, { password = it }, KeyboardType.Password, isPassword = true)
                    InputField("Confirmar nova senha local", confirmation, { confirmation = it }, KeyboardType.Password, isPassword = true)
                    ActionButton(if (activity.busy) "Restaurando…" else "Criar perfil com este backup", !activity.busy, onClick = {
                        val submittedPassword = password
                        val submittedConfirmation = confirmation
                        if (submittedPassword == recoveryPassword) {
                            activity.showFormMessage("A nova senha local deve ser diferente da senha de recuperação do backup.")
                        } else {
                            password = ""; confirmation = ""
                            activity.restoreSelectedBackup(username, submittedPassword, submittedConfirmation)
                        }
                    })
                }
                ActionButton("Cancelar restauração", !activity.busy, onClick = {
                    activity.clearBackupImport()
                    restoreMode = false; recoveryPassword = ""; password = ""; confirmation = ""
                }, secondary = true)
            }
        }

        if (activity.message.isNotBlank()) {
            BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
        }
        if (!activity.profileExists && activity.session == null) {
            BasicText("O cofre fica neste aparelho. Guarde a senha local; a recuperação de outro aparelho usa um backup e senha próprios.", style = TextStyle(fontSize = 12.sp, color = Muted))
        }
            }
        }
        if (activity.session != null && !imeVisible) {
            NavigationTabs(
                activity,
                Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (imeVisible && floatingInputPreview.label != null) {
            FloatingInputPreview(floatingInputPreview.label!!, floatingInputPreview.displayValue)
        }
    }
}

private class FloatingInputPreviewState {
    var owner: Any? by mutableStateOf(null)
        private set
    var label: String? by mutableStateOf(null)
        private set
    var displayValue: String by mutableStateOf("")
        private set

    fun show(field: Any, fieldLabel: String, value: String, isPassword: Boolean) {
        owner = field
        label = fieldLabel
        displayValue = when {
            isPassword && value.isNotEmpty() -> "••••••••"
            isPassword -> "Digite com segurança"
            value.isNotEmpty() -> value
            else -> "Digite neste campo"
        }
    }

    fun clear(field: Any) {
        if (owner == field) {
            owner = null
            label = null
            displayValue = ""
        }
    }
}

private val LocalFloatingInputPreview = staticCompositionLocalOf<FloatingInputPreviewState> {
    error("Floating input preview provider was not installed")
}

@Composable
private fun FloatingInputPreview(label: String, value: String) {
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .shadow(14.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White)
                .border(1.dp, Border, RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText("Editando: $label", style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText(value, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = Ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NavigationTabs(activity: MainActivity, modifier: Modifier = Modifier) {
    val tabs = listOf(
        Triple("home", "Início", "Início"),
        Triple("movements", "Mov.", "Movimentações"),
        Triple("views", "Visões", "Visões"),
        Triple("organize", "Organizar", "Organizar"),
        Triple("profile", "Perfil", "Perfil"),
    )
    Row(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabs.forEach { (key, label, accessibleLabel) ->
            val selected = activity.selectedTab == key
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (selected) Accent else Surface)
                    .selectable(selected = selected, role = Role.Tab) { activity.selectTab(key) }
                    .heightIn(min = 48.dp).padding(vertical = 10.dp, horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    modifier = Modifier.semantics { contentDescription = accessibleLabel },
                    style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (selected) Color.White else Ink),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HomeContent(activity: MainActivity) {
    BasicText("Resumo do caixa", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("Mês atual e próximo mês. Compromissos e previsões entram nas projeções.", style = TextStyle(fontSize = 13.sp, color = Muted))
    if (activity.projectedMonths.isEmpty()) {
        BasicText("Não há projeção mensal disponível.", style = TextStyle(color = Muted))
    }
    activity.projectedMonths.forEach { summary ->
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(monthLabel(summary.month), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Abertura · ${Money.formatBrl(summary.openingBalanceMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Entradas · ${Money.formatBrl(summary.inflowMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Saídas · ${Money.formatBrl(summary.outflowMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Fechamento · ${Money.formatBrl(summary.closingBalanceMinor)}", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Menor saldo diário · ${Money.formatBrl(summary.lowestBalanceMinor)} em ${formatDate(summary.lowestBalanceOn)}", style = TextStyle(fontSize = 12.sp, color = Muted))
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Surface)
            .semantics(mergeDescendants = true) {
                contentDescription = "Receita projetada no ano. Recebida + compromissos + previsões. ${Money.formatBrl(activity.annualIncomeProjectionMinor)}"
            }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BasicText("Receita projetada no ano", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink))
        BasicText("Recebida + compromissos + previsões", style = TextStyle(fontSize = 12.sp, color = Muted))
        BasicText(Money.formatBrl(activity.annualIncomeProjectionMinor), style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    }
    BasicText("Disponível seguro", style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val safeSpend = activity.safeSpendEstimate
    if (safeSpend == null) {
        BasicText("Sem entrada prevista para definir o horizonte do disponível.", style = TextStyle(fontSize = 13.sp, color = Muted))
    } else {
        BasicText("Até ${formatDate(safeSpend.horizonDate)}", style = TextStyle(fontSize = 13.sp, color = Muted))
        BasicText("${Money.formatBrl(safeSpend.spendableMinor)}", style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink))
        ChoiceRow(listOf(
            "Conservador" to (activity.safeSpendScenario == SafeSpendScenario.CONSERVATIVE),
            "Esperado" to (activity.safeSpendScenario == SafeSpendScenario.EXPECTED),
        )) { index ->
            activity.selectSafeSpendScenario(if (index == 0) SafeSpendScenario.CONSERVATIVE else SafeSpendScenario.EXPECTED)
        }
        BasicText(
            "Saldo mínimo projetado · ${Money.formatBrl(safeSpend.lowestProjectedBalanceMinor)} em ${formatDate(safeSpend.lowestBalanceOn)}",
            style = TextStyle(fontSize = 12.sp, color = Muted),
        )
        safeSpend.firstInsufficientOn?.let { date ->
            BasicText("Atenção: a projeção fica abaixo da reserva e da margem em ${formatDate(date)}.", style = TextStyle(fontSize = 13.sp, color = Notice))
        }
    }
    ActionButton("＋ Registrar movimentação", true, activity::openNewMovement)
}

@Composable
private fun ViewsContent(activity: MainActivity) {
    BasicText("Caixa por conta", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (activity.cashAccounts.isEmpty()) {
        BasicText("Cadastre uma conta para acompanhar o saldo separado por local.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", true, activity::openAccountEditor)
    }
    activity.cashAccounts.forEach { account ->
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp)) {
            BasicText(account.name, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText(if (account.moneyType == "physical") "Dinheiro físico" else "Dinheiro digital", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText(Money.formatBrl(account.balanceMinor), style = TextStyle(fontSize = 18.sp, color = Ink))
        }
    }
    BasicText("Caixa projetado", style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    activity.projectedMonths.forEach { summary ->
        BasicText("${monthLabel(summary.month)} · fechamento ${Money.formatBrl(summary.closingBalanceMinor)} · mínimo ${Money.formatBrl(summary.lowestBalanceMinor)}",
            style = TextStyle(fontSize = 13.sp, color = Ink))
    }
}

@Composable
private fun OrganizerContent(activity: MainActivity) {
    val book = activity.bookSnapshot
    BasicText("Organizar", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Importar movimentações CSV", !activity.busy, activity::chooseCsvToImport, secondary = true)
    ActionButton("Exportar movimentações CSV", !activity.busy && book != null, activity::exportMovementsCsv, secondary = true)
    BasicText("CSV é um relatório local em texto simples para movimentações simples. Para migrar o livro completo, use backup cifrado.",
        style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    activity.csvPreview?.let { preview ->
        val duplicateIds = preview.duplicateIds.toSet()
        val newCount = preview.records.count { it.id !in duplicateIds }
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            BasicText("Prévia do CSV", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("${preview.records.size} registro(s) · ${preview.duplicateIds.size} ID(s) já existentes · ${newCount} novo(s)", style = TextStyle(fontSize = 13.sp, color = Ink))
            preview.warnings.forEach { warning -> BasicText(warning, style = TextStyle(fontSize = 12.sp, color = Muted)) }
            if (preview.duplicateIds.isNotEmpty()) BasicText("IDs existentes serão pulados; nenhum registro atual será substituído.", style = TextStyle(fontSize = 12.sp, color = Muted))
            ActionButton("Importar $newCount registro(s) novo(s)", !activity.busy && newCount > 0, activity::confirmCsvImportSkippingDuplicates)
            ActionButton("Descartar prévia", !activity.busy, activity::discardCsvPreview, secondary = true)
        }
    }
    ActionButton("＋ Criar operação parcelada", !activity.busy && activity.cashAccounts.isNotEmpty(), activity::openOperationEditor)
    ActionButton("＋ Nova recorrência", !activity.busy && activity.cashAccounts.isNotEmpty(), activity::openRecurrenceEditor)
    ActionButton("＋ Cadastrar conta", !activity.busy, activity::openAccountEditor)
    ActionButton("Registrar transferência", !activity.busy && (book?.getJSONArray("accounts")?.length() ?: 0) >= 2, activity::openTransferEditor)
    ActionButton("＋ Criar reserva", !activity.busy, onClick = { activity.openReserveEditor() })
    ActionButton("＋ Criar projeto", !activity.busy, activity::openProjectEditor)
    ActionButton("＋ Criar orçamento mensal", !activity.busy, onClick = { activity.openBudgetEditor() })
    if (book == null) return

    var cushionEditorOpen by remember(book) { mutableStateOf(false) }
    var preferencesEditorOpen by remember(book) { mutableStateOf(false) }
    var cushionInput by remember(book) {
        val cushion = book.optLong("cushionMinor")
        mutableStateOf(if (cushion == 0L) "0,00" else Money.brlInputFromMinor(cushion))
    }
    val preferences = book.getJSONArray("preferences")
    fun preference(id: String, fallback: String): String =
        (0 until preferences.length()).firstOrNull { preferences.optJSONObject(it)?.optString("id") == id }
            ?.let { preferences.optJSONObject(it)?.optString("value") }
            ?.takeIf { it.isNotBlank() } ?: fallback
    var timeZoneInput by remember(book) { mutableStateOf(preference("time-zone", "device")) }
    var planningHorizon by remember(book) { mutableStateOf(preference("safe-horizon", "next-income")) }

    BasicText("Planejamento", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("Margem protegida · ${Money.formatBrl(book.optLong("cushionMinor"))}", style = TextStyle(fontSize = 13.sp, color = Muted))
    ActionButton(if (cushionEditorOpen) "Fechar ajuste de margem" else "Ajustar margem de segurança", !activity.busy,
        onClick = { cushionEditorOpen = !cushionEditorOpen }, secondary = true)
    if (cushionEditorOpen) {
        InputField("Margem protegida em reais", cushionInput, { cushionInput = it }, KeyboardType.Decimal)
        ActionButton("Salvar margem", !activity.busy, onClick = {
            val amountMinor = Money.parseBrlToMinor(cushionInput, allowZero = true)
            if (amountMinor == null) activity.showFormMessage("Informe uma margem de zero ou mais reais, com até dois centavos decimais.")
            else activity.saveSafetyCushion(amountMinor) { cushionEditorOpen = false }
        })
    }

    val horizonLabel = when (planningHorizon) {
        "30-days" -> "30 dias"
        "90-days" -> "90 dias"
        else -> "próxima entrada prevista"
    }
    BasicText("Horizonte · $horizonLabel · fuso · $timeZoneInput", style = TextStyle(fontSize = 13.sp, color = Muted))
    ActionButton(if (preferencesEditorOpen) "Fechar calendário e horizonte" else "Configurar horizonte e fuso", !activity.busy,
        onClick = { preferencesEditorOpen = !preferencesEditorOpen }, secondary = true)
    if (preferencesEditorOpen) {
        BasicText("O fuso interpreta hoje e a virada do mês. Datas e horários já registrados não serão reescritos.", style = TextStyle(fontSize = 12.sp, color = Muted))
        BasicText("Horizonte do disponível", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(listOf(
            "Entrada" to (planningHorizon == "next-income"),
            "30 dias" to (planningHorizon == "30-days"),
            "90 dias" to (planningHorizon == "90-days"),
        )) { selected -> planningHorizon = listOf("next-income", "30-days", "90-days")[selected] }
        InputField("Fuso de planejamento", timeZoneInput, { timeZoneInput = it })
        BasicText("Use device para seguir o aparelho ou informe um fuso IANA, por exemplo America/Sao_Paulo.", style = TextStyle(fontSize = 12.sp, color = Muted))
        ActionButton("Salvar horizonte e fuso", !activity.busy, onClick = {
            activity.savePlanningPreferences(timeZoneInput, planningHorizon) { preferencesEditorOpen = false }
        })
    }

    val categories = book.getJSONArray("categories")
    BasicText("Categorias", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("＋ Nova categoria", !activity.busy, onClick = { activity.openCategoryEditor() })
    for (index in 0 until categories.length()) {
        val category = categories.getJSONObject(index)
        val categoryType = category.optString("type").ifBlank { "custom" }
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(category.optString("name"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("${categoryType.replaceFirstChar { it.uppercase() }} · registros históricos preservados", style = TextStyle(fontSize = 11.sp, color = Muted))
            ActionButton("Editar categoria", !activity.busy, onClick = { activity.openCategoryEditor(category) }, secondary = true)
        }
    }

    val cards = book.getJSONArray("cards")
    BasicText("Cartões", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("＋ Cadastrar cartão", !activity.busy, onClick = { activity.openCardEditor() })
    if (cards.length() > 0) {
        ActionButton("Mês da fatura · ${monthLabel(activity.invoiceMonth)}", !activity.busy, onClick = {
            val month = activity.invoiceMonth
            activity.chooseDate("$month-01", onDate = { selected -> activity.selectInvoiceMonth(selected.substring(0, 7)) })
        }, secondary = true)
    }
    if (cards.length() == 0) BasicText("Nenhum cartão cadastrado.", style = TextStyle(fontSize = 12.sp, color = Muted))
    for (index in 0 until cards.length()) {
        val card = cards.getJSONObject(index)
        val invoice = BookInvoiceQueries.summary(book, card.optString("id"), activity.invoiceMonth, activity.planningToday())
        val hasOpenObligations = invoice.obligations.any { it.remainingMinor > 0L }
        val hasDigitalCash = activity.cashAccounts.any { it.moneyType == "digital" }
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(card.optString("name"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText(
                "Fatura ${monthLabel(invoice.month)} · em aberto ${Money.formatBrl(invoice.remainingMinor)} · crédito disponível ${Money.formatBrl(invoice.creditMinor)} · a pagar ${Money.formatBrl(invoice.payableMinor)}",
                style = TextStyle(fontSize = 12.sp, color = Muted),
            )
            if (hasOpenObligations) ActionButton(
                "Registrar pagamento da fatura",
                !activity.busy && hasDigitalCash && (invoice.payableMinor > 0L || invoice.creditMinor > 0L),
                onClick = { activity.openInvoicePaymentEditor(card, invoice.month) },
                secondary = true,
            ) else BasicText("Nenhuma obrigação aberta nesta fatura.", style = TextStyle(fontSize = 11.sp, color = Muted))
            ActionButton("Editar cartão", !activity.busy, onClick = { activity.openCardEditor(card) }, secondary = true)
        }
    }

    BasicText("Aquisições planejadas", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("＋ Planejar aquisição", !activity.busy, onClick = { activity.openAcquisitionPlanEditor() })
    val plans = book.getJSONArray("plans")
    if (plans.length() == 0) BasicText("Nenhuma aquisição planejada.", style = TextStyle(fontSize = 12.sp, color = Muted))
    for (index in 0 until plans.length()) {
        val plan = plans.getJSONObject(index)
        val estimate = if (plan.isNull("estimatedMinor")) null else plan.optLong("estimatedMinor")
        val target = if (plan.isNull("targetMinor")) null else plan.optLong("targetMinor")
        val converted = !plan.isNull("convertedOperationId")
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(plan.optString("title"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("${estimate?.let { "Estimativa ${Money.formatBrl(it)}" } ?: "Sem estimativa"} · ${target?.let { "meta ${Money.formatBrl(it)}" } ?: "sem meta"}", style = TextStyle(fontSize = 12.sp, color = Muted))
            if (plan.optString("notes").isNotBlank()) BasicText(plan.optString("notes"), style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText(if (converted) "Convertida em operação" else "Intenção sem efeito no caixa", style = TextStyle(fontSize = 11.sp, color = Muted))
            ActionButton("Editar aquisição", !activity.busy, onClick = { activity.openAcquisitionPlanEditor(plan) }, secondary = true)
            if (!converted) ActionButton("Converter em operação parcelada", !activity.busy && activity.cashAccounts.isNotEmpty(), onClick = { activity.openPlanConversion(plan) })
        }
    }

    BasicText("Ferramentas", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("＋ Cadastrar ferramenta", !activity.busy, onClick = { activity.openToolEditor() })
    if (activity.toolCostRows.isEmpty()) BasicText("Nenhuma ferramenta cadastrada.", style = TextStyle(fontSize = 12.sp, color = Muted))
    activity.toolCostRows.forEach { tool ->
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(tool.name, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Compra ${Money.formatBrl(tool.purchaseMinor)} · ${tool.uses} uso(s) · custo por uso ${tool.costPerUseMinor?.let(Money::formatBrl) ?: "indefinido"}", style = TextStyle(fontSize = 12.sp, color = Muted))
            ActionButton("Registrar uso", !activity.busy, onClick = { activity.requestToolUse(tool.id) }, secondary = true)
            val toolRows = book.getJSONArray("tools")
            val stored = (0 until toolRows.length()).map { toolRows.getJSONObject(it) }.firstOrNull { it.optString("id") == tool.id }
            stored?.let { ActionButton("Editar ferramenta", !activity.busy, onClick = { activity.openToolEditor(it) }, secondary = true) }
        }
    }

    BasicText("Orçamentos mensais", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val budgets = book.getJSONArray("budgets")
    if (budgets.length() == 0) BasicText("Nenhum orçamento cadastrado.", style = TextStyle(fontSize = 12.sp, color = Muted))
    for (index in 0 until budgets.length()) {
        val budget = budgets.getJSONObject(index)
        val categoryName = (0 until categories.length()).map { categories.getJSONObject(it) }
            .firstOrNull { it.optString("id") == budget.optString("categoryId") }?.optString("name") ?: "Categoria"
        val summary = activity.budgetSummaries[budget.optString("id")] ?: continue
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText("$categoryName · ${monthLabel(summary.month)}", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Base ${Money.formatBrl(summary.baselineMinor)} · planejado ${Money.formatBrl(summary.plannedMinor)}", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Despesas no fato ${Money.formatBrl(summary.spentMinor)} · desvio ${Money.formatBrl(summary.deviationMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            ActionButton("Revisar orçamento", !activity.busy, onClick = { activity.openBudgetEditor(budget) }, secondary = true)
        }
    }

    BasicText("Recorrências", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val recurrenceRules = book.getJSONArray("recurrenceRules")
    val genericRules = (0 until recurrenceRules.length()).map { recurrenceRules.getJSONObject(it) }
        .filter { !it.has("simpleTemplate") || it.isNull("simpleTemplate") }
    if (genericRules.isEmpty()) BasicText("Nenhuma recorrência geral cadastrada.", style = TextStyle(fontSize = 12.sp, color = Muted))
    for (rule in genericRules) {
        val kind = rule.optString("kind").replace('-', '_').uppercase(Locale.ROOT)
        val interval = rule.optLong("interval", 1L).coerceAtLeast(1L)
        val cadence = when (kind) {
            "MONTHLY" -> if (interval == 1L) "Mensal" else "A cada $interval meses"
            "INTERVAL" -> "A cada $interval dias"
            "AFTER_COMPLETION" -> "A cada $interval meses após a execução"
            "CONDITION" -> "Sugestão por condição"
            else -> "Recorrência"
        }
        val endOn = if (rule.isNull("endOn")) null else rule.optString("endOn")
        val count = if (rule.isNull("count")) null else rule.optLong("count")
        val accountName = activity.cashAccounts.firstOrNull { it.id == rule.optString("accountId") }?.name ?: "Conta"
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BasicText(rule.optString("title"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("$cadence · ${Money.formatBrl(rule.optLong("amountMinor"))} · ${if (rule.optBoolean("contractual")) "obrigação contratada" else "previsão"}", style = TextStyle(fontSize = 12.sp, color = Ink))
            BasicText("Conta $accountName · início ${formatDate(rule.optString("anchorOn"))}${endOn?.let { " · até ${formatDate(it)}" } ?: ""}${count?.let { " · $it ciclos" } ?: ""}", style = TextStyle(fontSize = 11.sp, color = Muted))
            if (kind == "CONDITION") BasicText("Condição: ${rule.optString("conditionNote")}. O app apenas acompanha esta nota; confirme manualmente e registre o fato quando acontecer.", style = TextStyle(fontSize = 12.sp, color = Muted))
            if (kind == "AFTER_COMPLETION") {
                val completedOn = if (rule.isNull("lastCompletedOn")) null else rule.optString("lastCompletedOn")
                BasicText("Última execução real: ${completedOn?.let(::formatDate) ?: "ainda não registrada"} · ${rule.optLong("completedCount")} ciclos confirmados. Registrar execução não confirma um pagamento.", style = TextStyle(fontSize = 11.sp, color = Muted))
                ActionButton("Registrar execução real", !activity.busy, onClick = {
                    val today = activity.planningToday()
                    activity.chooseDate(today, onDate = { activity.completeRecurrence(rule.optString("id"), it) }, maximum = today)
                }, secondary = true)
            }
        }
    }

    BasicText("Investimentos e patrimônio", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    activity.financialPosition?.let { position ->
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText("Caixa ${Money.formatBrl(position.cashMinor)} · investimentos ${Money.formatBrl(position.investmentMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Obrigações ${Money.formatBrl(position.debtMinor)} · recebíveis registrados ${Money.formatBrl(position.receivableMinor)}", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Crédito de cartão ${Money.formatBrl(position.cardCreditsMinor)}", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Patrimônio líquido financeiro · ${Money.formatBrl(position.netMinor)}", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Avaliações são manuais; reservas não são somadas outra vez e valorização não é receita recebida.", style = TextStyle(fontSize = 11.sp, color = Muted))
        }
    }
    ActionButton("＋ Cadastrar ativo", !activity.busy, activity::openInvestmentAssetEditor)
    val assets = book.getJSONArray("assets")
    if (activity.investmentPositions.isEmpty()) BasicText("Nenhum ativo de investimento cadastrado.", style = TextStyle(fontSize = 12.sp, color = Muted))
    activity.investmentPositions.forEach { position ->
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(position.name, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("${Exact.formatQuantity(position.quantity)} unidades · custo ${Money.formatBrl(position.costMinor)}", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Mercado ${Money.formatBrl(position.marketMinor)} · realizado ${Money.formatBrl(position.realizedGainMinor)}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Não realizado ${Money.formatBrl(position.unrealizedGainMinor)} · avaliação ${formatDate(position.valuedOn)}", style = TextStyle(fontSize = 11.sp, color = Muted))
            ActionButton("Registrar aporte ou resgate", !activity.busy, onClick = { activity.openInvestmentTradeEditor(position.id) }, secondary = true)
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("id") == position.id }
            asset?.let {
                if (it.has("estimatedDividendPerUnitMinor") && !it.isNull("estimatedDividendPerUnitMinor")
                    && it.has("dividendPeriodMonths") && !it.isNull("dividendPeriodMonths")
                    && it.has("nextDividendOn") && !it.isNull("nextDividendOn")) {
                    BasicText("Hipótese: ${Money.formatBrl(it.getLong("estimatedDividendPerUnitMinor"))} por unidade a cada ${it.getLong("dividendPeriodMonths")} mês(es), a partir de ${formatDate(it.getString("nextDividendOn"))}. A projeção não é garantia de pagamento.", style = TextStyle(fontSize = 11.sp, color = Muted))
                }
                ActionButton("Registrar provento recebido", !activity.busy, onClick = { activity.openInvestmentDividendEditor(position.id) }, secondary = true)
                ActionButton("Atualizar ativo e previsão", !activity.busy, onClick = { activity.openInvestmentAssetEditor(it) }, secondary = true)
            }
        }
    }

    BasicText("Operações, pagamentos e devoluções", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val operations = book.getJSONArray("operations")
    val operationNatureById = (0 until operations.length()).associate { index ->
        val operation = operations.getJSONObject(index)
        operation.getString("id") to operation.getString("nature")
    }
    val operationDetails = BookOperationQueries.operationDetails(book)
    if (operations.length() == 0) BasicText("Nenhuma operação cadastrada.", style = TextStyle(fontSize = 12.sp, color = Muted))
    for (operationIndex in 0 until operations.length()) {
        val operation = operations.getJSONObject(operationIndex)
        val operationId = operation.optString("id")
        val details = operationDetails[operationId] ?: continue
        val operationObligations = details.obligations
        val operationSettlements = details.settlements
        val operationRefunds = details.refunds
        val pendingRows = details.openObligations
        val directionLabel = if (operation.optString("direction") == "income") "Entrada" else "Saída"
        val natureLabel = if (operation.optString("nature") == "forecast") "Previsão" else "Compromisso"
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BasicText(operation.optString("title"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("$natureLabel · $directionLabel · ${Money.formatBrl(operation.optLong("amountMinor"))} · ${operationObligations.size} parcela(s)", style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Previsão-base ${Money.formatBrl(operation.optLong("baselineAmountMinor"))}", style = TextStyle(fontSize = 11.sp, color = Muted))
            BasicText("Fato ${operation.optString("occurredOn").takeIf { it.isNotBlank() && it != "null" }?.let(::formatDate) ?: "—"}", style = TextStyle(fontSize = 11.sp, color = Muted))
            if (operation.optString("nature") == "forecast") ActionButton("Confirmar previsão como compromisso", !activity.busy,
                onClick = { activity.openOperationConfirmationEditor(operation) }, secondary = true)
            ActionButton("Revisar operação", !activity.busy, onClick = { activity.openOperationEditor(operation) }, secondary = true)
            ActionButton(if (operation.optString("direction") == "income") "Registrar devolução ao cliente" else "Registrar reembolso", !activity.busy && details.mayRequestRefund,
                onClick = { activity.openRefundEditor(operation) }, secondary = true)
            if (pendingRows.isNotEmpty()) ActionButton(
                if (operation.optString("direction") == "income") "Cancelar recebimentos pendentes" else "Cancelar parcelas pendentes desta operação",
                !activity.busy,
                onClick = { activity.confirmWaiveOperation(operation) }, secondary = true)

            operationSettlements.forEach { payment ->
                val account = activity.cashAccounts.firstOrNull { it.id == payment.optString("accountId") }?.name
                    ?: if (payment.optString("method") == "card-credit") "Crédito de cartão" else "Conta"
                BasicText("Pagamento · ${Money.formatBrl(payment.optLong("amountMinor"))} · ${formatDate(payment.optString("settledOn"))} · $account", style = TextStyle(fontSize = 12.sp, color = Ink))
                ActionButton("Corrigir pagamento", !activity.busy, onClick = { activity.openSettlementCorrection(payment) }, secondary = true)
            }

            operationRefunds.forEach { refund ->
                    val status = when (refund.optString("status")) {
                        "pending" -> "pendente"
                        "received" -> "recebido em ${formatDate(refund.optString("receivedOn"))}"
                        else -> "cancelado"
                    }
                    BasicText("${if (operation.optString("direction") == "income") "Devolução" else "Reembolso"} · ${Money.formatBrl(refund.optLong("amountMinor"))} · $status · ${refund.optString("reason")}", style = TextStyle(fontSize = 12.sp, color = Muted))
                    if (refund.optString("status") == "pending") {
                        ActionButton("Confirmar recebimento/devolução", !activity.busy, onClick = {
                            activity.chooseDate(activity.planningToday(), onDate = { activity.receiveRefund(refund.optString("id"), it) }, maximum = activity.planningToday())
                        }, secondary = true)
                        ActionButton("Cancelar previsão", !activity.busy, onClick = { activity.confirmCancelRefund(refund.optString("id")) }, secondary = true)
                    }
                }
        }
    }

    BasicText("Parcelas em aberto", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (activity.openObligations.isEmpty()) BasicText("Nenhuma parcela em aberto.", style = TextStyle(color = Muted))
    activity.openObligations.forEach { row ->
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(row.operationTitle, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Parcela ${row.position}/${row.installmentCount}",
                style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Vencimento original · ${formatDate(row.dueOn)}",
                style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Pagamento previsto · ${formatDate(row.plannedOn)}",
                style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Em aberto · ${Money.formatBrl(row.remainingMinor)}${if (row.paidMinor > 0) " de ${Money.formatBrl(row.amountMinor)}" else ""}",
                style = TextStyle(fontSize = 13.sp, color = Ink))
            ActionButton("Registrar pagamento", !activity.busy, onClick = { activity.openSettlementEditor(row) }, secondary = true)
            ActionButton("Reagendar sem alterar vencimento", !activity.busy, onClick = {
                activity.chooseDate(row.plannedOn, onDate = { activity.rescheduleObligation(row.obligationId, it) })
            }, secondary = true)
            val isForecast = operationNatureById[row.operationId] == "forecast"
            val actionLabel = when {
                isForecast && row.direction == Direction.INCOME -> "Cancelar expectativa de recebimento"
                isForecast -> "Cancelar previsão"
                row.direction == Direction.INCOME -> "Cancelar recebível pendente"
                else -> "Dispensar dívida confirmada"
            }
            ActionButton(actionLabel, !activity.busy,
                onClick = { activity.confirmWaiveObligation(row) }, secondary = true)
        }
    }

    BasicText("Contas", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val accounts = book.getJSONArray("accounts")
    if (accounts.length() == 0) BasicText("Nenhuma conta cadastrada.", style = TextStyle(color = Muted))
    for (index in 0 until accounts.length()) {
        val account = accounts.getJSONObject(index)
        val kind = if (account.getString("kind") == "investment") "Investimento" else if (account.getString("moneyType") == "physical") "Caixa físico" else "Caixa digital"
        BasicText("${account.getString("name")} · $kind · abertura ${Money.formatBrl(account.getLong("openingMinor"))}",
            style = TextStyle(fontSize = 13.sp, color = Ink))
    }

    BasicText("Reservas", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val reserves = book.getJSONArray("reserves")
    if (reserves.length() == 0) BasicText("Nenhuma reserva cadastrada.", style = TextStyle(color = Muted))
    for (index in 0 until reserves.length()) {
        val reserve = reserves.getJSONObject(index)
        val accountId = if (reserve.has("accountId") && !reserve.isNull("accountId")) reserve.getString("accountId") else null
        val accountName = accountId?.let { id ->
            (0 until accounts.length()).firstOrNull { accounts.getJSONObject(it).optString("id") == id }
                ?.let { accounts.getJSONObject(it).optString("name") }
        } ?: "Caixa geral"
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                BasicText(reserve.getString("name"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                BasicText("${Money.formatBrl(reserve.getLong("amountMinor"))} · $accountName", style = TextStyle(fontSize = 12.sp, color = Muted))
            }
            ActionButton("Editar", !activity.busy, onClick = { activity.openReserveEditor(reserve) }, secondary = true)
        }
    }

    BasicText("Projetos", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    val projects = book.getJSONArray("projects")
    if (projects.length() == 0) BasicText("Nenhum projeto cadastrado.", style = TextStyle(color = Muted))
    val today = activity.planningToday()
    for (index in 0 until projects.length()) {
        val project = projects.getJSONObject(index)
        val projectId = project.getString("id")
        val effectiveFrom = if (project.has("effectiveFrom") && !project.isNull("effectiveFrom")) project.getString("effectiveFrom") else null
        val closedOn = if (project.has("closedOn") && !project.isNull("closedOn")) project.getString("closedOn") else null
        val flow = activity.projectCashFlows[projectId]
        val production = activity.productionSummaries[projectId]
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(project.getString("name"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            if (project.optString("description").isNotBlank()) BasicText(project.getString("description"), style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText(
                if (closedOn == null) "Ativo · desde ${effectiveFrom?.let(::formatDate) ?: "início não informado"}"
                else "Encerrado em ${formatDate(closedOn)} · início ${effectiveFrom?.let(::formatDate) ?: "não informado"}",
                style = TextStyle(fontSize = 12.sp, color = Muted),
            )
            flow?.let {
                BasicText("Realizado · entradas ${Money.formatBrl(it.realizedIncomeMinor)} · saídas ${Money.formatBrl(it.realizedExpenseMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
                BasicText("Compromissos · entradas ${Money.formatBrl(it.commitmentIncomeMinor)} · saídas ${Money.formatBrl(it.commitmentExpenseMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
                BasicText("Previsões · entradas ${Money.formatBrl(it.forecastIncomeMinor)} · saídas ${Money.formatBrl(it.forecastExpenseMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
            }
            production?.let {
                BasicText("Vendas registradas ${Money.formatBrl(it.salesMinor)} · custos informados ${Money.formatBrl(it.informedCostMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
                if (it.refundedSalesMinor > 0) BasicText("Devoluções efetivadas ${Money.formatBrl(it.refundedSalesMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
                BasicText("Resultado dos valores informados ${Money.formatBrl(it.grossResultMinor)}",
                    style = TextStyle(fontSize = 12.sp, color = Ink))
                BasicText("Este resultado não garante dinheiro recebido nem subtrai novamente compras de material já incluídas no custo informado.",
                    style = TextStyle(fontSize = 11.sp, color = Muted))
            }
            ActionButton("Editar projeto", !activity.busy, onClick = { activity.openProjectEditor(project) }, secondary = true)
            if (closedOn == null && (effectiveFrom == null || effectiveFrom <= today)) {
                ActionButton("Encerrar projeto", !activity.busy, onClick = {
                    activity.chooseDate(today, onDate = { date -> activity.closeProject(projectId, date) }, maximum = today)
                }, secondary = true)
            }
        }
    }

    BasicText("Estoque e produção", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Cadastrar item de estoque", !activity.busy, activity::openStockItemEditor)
    ActionButton("Registrar compra para o estoque", !activity.busy && activity.stockPositions.isNotEmpty() && activity.cashAccounts.isNotEmpty(), activity::openStockPurchaseEditor)
    ActionButton("Registrar consumo ou perda", !activity.busy && activity.stockPositions.isNotEmpty(), activity::openStockUseEditor)
    ActionButton("Informar custo de produção", !activity.busy && projects.length() > 0, activity::openProductionCostEditor)
    if (activity.stockPositions.isEmpty()) BasicText("Nenhum item de estoque cadastrado.", style = TextStyle(fontSize = 12.sp, color = Muted))
    activity.stockPositions.forEach { position ->
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(position.name, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Disponível · ${Exact.formatQuantity(position.quantity)} ${position.unit}", style = TextStyle(fontSize = 13.sp, color = Ink))
            BasicText("Comprado · ${Money.formatBrl(position.purchasedMinor)} · consumido ${Exact.formatQuantity(position.consumedQuantity)} · perdas ${Exact.formatQuantity(position.lostQuantity)} ${position.unit}",
                style = TextStyle(fontSize = 12.sp, color = Muted))
            val stockItems = book.getJSONArray("stockItems")
            val stockItem = (0 until stockItems.length()).map { stockItems.getJSONObject(it) }.firstOrNull { it.optString("id") == position.id }
            stockItem?.let { ActionButton("Editar item", !activity.busy, onClick = { activity.openStockItemEditor(it) }, secondary = true) }
        }
    }
    val productionCosts = book.getJSONArray("productionCosts")
    if (productionCosts.length() > 0) BasicText("Custos informados (não geram saída de caixa)", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    for (index in 0 until productionCosts.length()) {
        val cost = productionCosts.getJSONObject(index)
        BasicText("${cost.getString("title")} · ${Money.formatBrl(cost.getLong("amountMinor"))} · ${formatDate(cost.getString("occurredOn"))}",
            style = TextStyle(fontSize = 12.sp, color = Muted))
    }
}

@Composable
private fun CategoryEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val initialId = initial?.optString("id")
    val fixedProjectType = initial?.optString("type") == "project"
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    val types = listOf("unexpected", "leisure", "recurring", "extra", "custom")
    val labels = listOf("Imprevisto", "Lazer", "Recorrente", "Extra", "Personalizada")
    var type by remember(initialId) { mutableStateOf(initial?.optString("type")?.takeIf { it in types || it == "project" } ?: "custom") }
    BasicText(if (initial == null) "Nova categoria" else "Editar categoria", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome", name, { name = it })
    if (fixedProjectType) {
        BasicText("A categoria Projeto mantém seu tipo para preservar a classificação dos projetos existentes.", style = TextStyle(fontSize = 12.sp, color = Muted))
    } else {
        BasicText("Tipo", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(labels.mapIndexed { index, label -> label to (type == types[index]) }) { index -> type = types[index] }
    }
    BasicText("Categorias organizam registros e não alteram o caixa.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Salvar categoria", !activity.busy, onClick = {
        if (name.isBlank()) activity.showFormMessage("Informe o nome da categoria.")
        else activity.saveCategory(CategoryInput(initialId ?: UUID.randomUUID().toString(), name.trim(), if (fixedProjectType) "project" else type))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun CardEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val initialId = initial?.optString("id")
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    BasicText(if (initial == null) "Novo cartão" else "Editar cartão", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome do cartão", name, { name = it })
    BasicText("O cartão guarda o vínculo das compras. Informe a conta digital no formulário da operação.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Salvar cartão", !activity.busy, onClick = {
        if (name.isBlank()) activity.showFormMessage("Informe o nome do cartão.")
        else activity.saveCard(CardInput(initialId ?: UUID.randomUUID().toString(), name.trim()))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun InvoicePaymentEditor(activity: MainActivity, card: org.json.JSONObject?, month: String) {
    val book = activity.bookSnapshot ?: return
    val selectedCard = card ?: return
    val cardId = selectedCard.optString("id")
    val today = activity.planningToday()
    val digitalAccounts = activity.cashAccounts.filter { it.moneyType == "digital" }
    val initialSummary = BookInvoiceQueries.summary(book, cardId, month, today)
    var accountId by remember(cardId, month) { mutableStateOf(digitalAccounts.firstOrNull()?.id.orEmpty()) }
    var settledOn by remember(cardId, month) { mutableStateOf(today) }
    var amount by remember(cardId, month) { mutableStateOf(Money.brlInputFromMinor(initialSummary.payableMinor)) }
    var paymentMethod by remember(cardId, month) { mutableStateOf<PaymentMethod?>(null) }
    val summary = BookInvoiceQueries.summary(book, cardId, month, settledOn)
    val accountName = digitalAccounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta digital"
    val paymentMethodLabel = when (paymentMethod) {
        PaymentMethod.DEBIT -> "Débito"
        PaymentMethod.PIX -> "Pix"
        PaymentMethod.TRANSFER -> "Transferência"
        else -> "Não informar"
    }

    BasicText("Registrar pagamento de fatura", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    BasicText("${selectedCard.optString("name")} · ${monthLabel(month)}", style = TextStyle(fontSize = 14.sp, color = Muted))
    BasicText(
        "Em aberto ${Money.formatBrl(summary.remainingMinor)} · crédito disponível ${Money.formatBrl(summary.creditMinor)} · a pagar após crédito ${Money.formatBrl(summary.payableMinor)}",
        style = TextStyle(fontSize = 13.sp, color = Ink),
    )
    BasicText("Os créditos recebidos no cartão são aplicados primeiro. Só o valor pago em dinheiro reduz a conta.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Data efetiva · ${formatDate(settledOn)}", !activity.busy, onClick = {
        activity.chooseDate(settledOn, onDate = { settledOn = it }, maximum = today)
    }, secondary = true)
    ActionButton("Conta de pagamento · $accountName", !activity.busy && digitalAccounts.isNotEmpty(), onClick = {
        activity.chooseAccount(
            "Conta digital de pagamento",
            digitalAccounts.map { it.name to it.id },
            accountId,
        ) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    ActionButton("Forma de pagamento · $paymentMethodLabel", !activity.busy, onClick = {
        val choices = listOf(
            "Não informar" to null,
            "Pix" to PaymentMethod.PIX.name,
            "Transferência" to PaymentMethod.TRANSFER.name,
            "Débito" to PaymentMethod.DEBIT.name,
        )
        activity.chooseAccount("Forma de pagamento da fatura", choices, paymentMethod?.name) { selected ->
            paymentMethod = selected?.let { runCatching { PaymentMethod.valueOf(it) }.getOrNull() }
        }
    }, secondary = true)
    InputField("Valor pago em dinheiro", amount, { amount = it }, KeyboardType.Decimal)
    if (digitalAccounts.isEmpty()) BasicText("Cadastre uma conta digital de caixa para pagar a fatura.", style = TextStyle(fontSize = 12.sp, color = Notice))
    ActionButton("Confirmar pagamento da fatura", !activity.busy && digitalAccounts.isNotEmpty(), onClick = {
        val amountMinor = Money.parseBrlToMinor(amount, allowZero = true)
        when {
            digitalAccounts.none { it.id == accountId } -> activity.showFormMessage("Escolha uma conta digital de caixa.")
            amountMinor == null -> activity.showFormMessage("Informe um valor válido em reais.")
            amountMinor > summary.payableMinor -> activity.showFormMessage("Pagamento maior que a fatura após créditos.")
            amountMinor == 0L && summary.creditMinor == 0L -> activity.showFormMessage("Informe um pagamento ou crédito disponível.")
            else -> activity.saveInvoicePayment(
                InvoicePaymentInput(cardId, month, amountMinor, accountId, settledOn, paymentMethod),
            )
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun AcquisitionPlanEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val book = activity.bookSnapshot ?: return
    val initialId = initial?.optString("id")
    val projects = book.getJSONArray("projects")
    val projectOptions: List<Pair<String, String?>> = listOf("Sem projeto" to null) + (0 until projects.length()).map { index ->
        val row = projects.getJSONObject(index); row.optString("name") to row.optString("id")
    }
    var title by remember(initialId) { mutableStateOf(initial?.optString("title") ?: "") }
    var estimated by remember(initialId) { mutableStateOf(initial?.optLong("estimatedMinor")?.takeIf { initial?.isNull("estimatedMinor") == false }?.let(Money::brlInputFromMinor) ?: "") }
    var target by remember(initialId) { mutableStateOf(initial?.optLong("targetMinor")?.takeIf { initial?.isNull("targetMinor") == false }?.let(Money::brlInputFromMinor) ?: "") }
    var notes by remember(initialId) { mutableStateOf(initial?.optString("notes") ?: "") }
    var projectId by remember(initialId) { mutableStateOf(initial?.optString("projectId")?.takeIf { it.isNotBlank() && it != "null" }) }
    val projectLabel = projectOptions.firstOrNull { it.second == projectId }?.first ?: "Sem projeto"
    BasicText(if (initial == null) "Nova aquisição planejada" else "Editar aquisição planejada", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("O que pretende adquirir", title, { title = it })
    InputField("Valor estimado (opcional)", estimated, { estimated = it }, KeyboardType.Decimal)
    InputField("Meta de valor (opcional)", target, { target = it }, KeyboardType.Decimal)
    InputField("Observações", notes, { notes = it })
    ActionButton("Projeto · $projectLabel", !activity.busy, onClick = {
        activity.chooseAccount("Projeto da aquisição", projectOptions, projectId) { projectId = it }
    }, secondary = true)
    if (initial?.isNull("convertedOperationId") == false) BasicText("Convertida em operação ${initial.optString("convertedOperationId")}. O vínculo será preservado.", style = TextStyle(fontSize = 12.sp, color = Muted))
    BasicText("A intenção não cria previsão nem altera o saldo. Converta-a depois em uma operação para registrar parcelas e caixa previsto.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Salvar aquisição", !activity.busy, onClick = {
        val estimatedMinor = if (estimated.isBlank()) null else Money.parseBrlToMinor(estimated)
        val targetMinor = if (target.isBlank()) null else Money.parseBrlToMinor(target)
        when {
            title.isBlank() -> activity.showFormMessage("Informe o que pretende adquirir.")
            estimated.isNotBlank() && estimatedMinor == null -> activity.showFormMessage("Informe uma estimativa válida em reais.")
            target.isNotBlank() && targetMinor == null -> activity.showFormMessage("Informe uma meta válida em reais.")
            else -> activity.saveAcquisitionPlan(AcquisitionPlanInput(
                id = initialId ?: UUID.randomUUID().toString(), title = title.trim(), estimatedMinor = estimatedMinor,
                targetMinor = targetMinor, notes = notes.trim(), projectId = projectId,
                convertedOperationId = initial?.optString("convertedOperationId")?.takeIf { it.isNotBlank() && it != "null" },
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun ToolEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val book = activity.bookSnapshot ?: return
    val operations = book.getJSONArray("operations")
    val expenses = (0 until operations.length()).map { operations.getJSONObject(it) }.filter { it.optString("direction") == "expense" }
    val operationOptions = expenses.map { "${it.optString("title")} · ${Money.formatBrl(it.optLong("amountMinor"))}" to it.optString("id") }
    val initialId = initial?.optString("id")
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    var operationId by remember(initialId) { mutableStateOf(initial?.optString("operationId")?.takeIf { it.isNotBlank() && it != "null" } ?: operationOptions.firstOrNull()?.second.orEmpty()) }
    var attributed by remember(initialId) { mutableStateOf(initial?.let { if (it.optLong("attributedMinor") == 0L) "0,00" else Money.brlInputFromMinor(it.optLong("attributedMinor")) } ?: "0,00") }
    var residual by remember(initialId) { mutableStateOf(initial?.let { if (it.optLong("residualMinor") == 0L) "0,00" else Money.brlInputFromMinor(it.optLong("residualMinor")) } ?: "0,00") }
    var uses by remember(initialId) { mutableStateOf(initial?.optLong("uses")?.toString() ?: "0") }
    BasicText(if (initial == null) "Nova ferramenta" else "Editar ferramenta", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (operationOptions.isEmpty()) {
        BasicText("Registre uma operação de despesa para vincular a compra da ferramenta.", style = TextStyle(fontSize = 12.sp, color = Muted))
    } else {
        val operationLabel = operationOptions.firstOrNull { it.second == operationId }?.first ?: "Selecionar compra"
        ActionButton("Compra de origem · $operationLabel", !activity.busy, onClick = {
            activity.chooseAccount("Compra da ferramenta", operationOptions, operationId) { selected -> selected?.let { operationId = it } }
        }, secondary = true)
    }
    InputField("Nome da ferramenta", name, { name = it })
    InputField("Despesas atribuídas", attributed, { attributed = it }, KeyboardType.Decimal)
    InputField("Valor residual", residual, { residual = it }, KeyboardType.Decimal)
    InputField("Usos acumulados", uses, { uses = it }, KeyboardType.Number)
    BasicText("Custo por uso = compra + despesas atribuídas − residual, dividido pelos usos. Com zero usos, o custo fica indefinido.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Salvar ferramenta", !activity.busy && operationId.isNotBlank(), onClick = {
        val attributedMinor = Money.parseBrlToMinor(attributed, allowZero = true)
        val residualMinor = Money.parseBrlToMinor(residual, allowZero = true)
        val useCount = uses.toLongOrNull()
        when {
            name.isBlank() -> activity.showFormMessage("Informe o nome da ferramenta.")
            attributedMinor == null || residualMinor == null -> activity.showFormMessage("Informe custos válidos em reais.")
            useCount == null || useCount < 0 -> activity.showFormMessage("Informe zero ou mais usos.")
            else -> activity.saveTool(ToolInput(initialId ?: UUID.randomUUID().toString(), name.trim(), operationId, attributedMinor, residualMinor, useCount))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun ProjectEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val initialId = initial?.optString("id")
    val storedEffectiveFrom = initial?.let { if (it.has("effectiveFrom") && !it.isNull("effectiveFrom")) it.getString("effectiveFrom") else null }
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    var description by remember(initialId) { mutableStateOf(initial?.optString("description") ?: "") }
    val today = activity.planningToday()
    var effectiveFrom by remember(initialId) { mutableStateOf(storedEffectiveFrom ?: today) }
    BasicText(if (initial == null) "Novo projeto" else "Editar projeto", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome do projeto", name, { name = it; activity.showFormMessage("") })
    InputField("Descrição", description, { description = it })
    if (initial == null) {
        ActionButton("Início da vigência · ${formatDate(effectiveFrom)}", !activity.busy, onClick = {
            activity.chooseDate(effectiveFrom, onDate = { effectiveFrom = it })
        }, secondary = true)
    } else {
        BasicText(
            storedEffectiveFrom?.let { "A vigência e o histórico serão preservados · desde ${formatDate(it)}" }
                ?: "A vigência sem data e o histórico do projeto serão preservados.",
            style = TextStyle(fontSize = 12.sp, color = Muted),
        )
    }
    BasicText("O projeto organiza receitas e despesas. Criar ou editar nome e descrição não altera o caixa.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar projeto", !activity.busy, onClick = {
        if (name.isBlank()) activity.showFormMessage("Informe o nome do projeto.")
        else if (description.isBlank()) activity.showFormMessage("Informe a descrição do projeto.")
        else if (initialId == null) activity.saveProject(ProjectInput(UUID.randomUUID().toString(), name.trim(), description.trim(), effectiveFrom))
        else activity.editProject(ProjectEditInput(initialId, name.trim(), description.trim()))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun BudgetEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val book = activity.bookSnapshot ?: return
    val categories = book.getJSONArray("categories")
    if (categories.length() == 0) {
        BasicText("Cadastre uma categoria antes de criar um orçamento.", style = TextStyle(color = Muted))
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val initialId = initial?.optString("id")
    val defaultCategoryId = categories.getJSONObject(0).optString("id")
    var categoryId by remember(initialId) { mutableStateOf(initial?.optString("categoryId") ?: defaultCategoryId) }
    var month by remember(initialId) {
        mutableStateOf(initial?.optString("month") ?: activity.planningToday().substring(0, 7))
    }
    var amount by remember(initialId) {
        val minor = initial?.optLong("amountMinor") ?: 0L
        mutableStateOf(if (minor == 0L) "0,00" else Money.brlInputFromMinor(minor))
    }
    val categoryOptions = (0 until categories.length()).map { index ->
        val category = categories.getJSONObject(index)
        category.optString("name") to category.optString("id")
    }
    val categoryLabel = categoryOptions.firstOrNull { it.second == categoryId }?.first ?: "Selecionar categoria"
    BasicText(if (initial == null) "Novo orçamento mensal" else "Revisar orçamento mensal", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Categoria · $categoryLabel", !activity.busy, onClick = {
        activity.chooseAccount("Categoria do orçamento", categoryOptions, categoryId) { selected -> selected?.let { categoryId = it } }
    }, secondary = true)
    ActionButton("Mês · ${monthLabel(month)}", !activity.busy, onClick = {
        activity.chooseDate("$month-01", onDate = { selected -> month = selected.substring(0, 7) })
    }, secondary = true)
    InputField("Valor planejado em reais", amount, { amount = it; activity.showFormMessage("") }, KeyboardType.Decimal)
    BasicText(
        if (initial == null) "O orçamento organiza o plano; não cria entrada nem saída de caixa."
        else "A base inicial permanece registrada; esta revisão altera o valor planejado para o mês escolhido.",
        style = TextStyle(fontSize = 12.sp, color = Muted),
    )
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton(if (initial == null) "Salvar orçamento" else "Salvar revisão", !activity.busy, onClick = {
        val minor = Money.parseBrlToMinor(amount, allowZero = true)
        if (minor == null) activity.showFormMessage("Informe um valor válido em reais.")
        else activity.saveBudget(BudgetInput(
            initialId ?: UUID.randomUUID().toString(), categoryId, month, minor,
            initial?.optLong("baselineMinor") ?: minor,
        ))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun RecurrenceEditor(activity: MainActivity) {
    val book = activity.bookSnapshot ?: return
    val accounts = activity.cashAccounts
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa antes de criar uma recorrência.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val today = activity.planningToday()
    val categories = book.getJSONArray("categories")
    val projects = book.getJSONArray("projects")
    val accountOptions = accounts.map { it.name to it.id }
    val categoryOptions = listOf("Sem categoria" to null) + (0 until categories.length()).map { index ->
        val row = categories.getJSONObject(index); row.optString("name") to row.optString("id")
    }
    val projectOptions = listOf("Sem projeto" to null) + (0 until projects.length()).map { index ->
        val row = projects.getJSONObject(index); row.optString("name") to row.optString("id")
    }
    var title by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(RecurrenceKind.MONTHLY) }
    var direction by remember { mutableStateOf(Direction.EXPENSE) }
    var anchorOn by remember { mutableStateOf(today) }
    var intervalText by remember { mutableStateOf("1") }
    var countText by remember { mutableStateOf("") }
    var endOn by remember { mutableStateOf<String?>(null) }
    var contractual by remember { mutableStateOf(false) }
    var accountId by remember { mutableStateOf(accounts.first().id) }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var projectId by remember { mutableStateOf<String?>(null) }
    var conditionNote by remember { mutableStateOf("") }
    val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"
    val categoryName = categoryOptions.firstOrNull { it.second == categoryId }?.first ?: "Sem categoria"
    val projectName = projectOptions.firstOrNull { it.second == projectId }?.first ?: "Sem projeto"

    BasicText("Nova recorrência", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("As ocorrências são previsões ou compromissos. O app não registra pagamentos automaticamente.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Nome da recorrência", title, { title = it; activity.showFormMessage("") })
    InputField("Valor por ocorrência em reais", amount, { amount = it }, KeyboardType.Decimal)
    ChoiceRow(listOf("Despesa" to (direction == Direction.EXPENSE), "Receita" to (direction == Direction.INCOME))) { index ->
        direction = if (index == 0) Direction.EXPENSE else Direction.INCOME
    }
    ChoiceRow(listOf("Mensal" to (kind == RecurrenceKind.MONTHLY), "Intervalo em dias" to (kind == RecurrenceKind.INTERVAL))) { index ->
        kind = if (index == 0) RecurrenceKind.MONTHLY else RecurrenceKind.INTERVAL
    }
    ChoiceRow(listOf("Após execução" to (kind == RecurrenceKind.AFTER_COMPLETION), "Por condição" to (kind == RecurrenceKind.CONDITION))) { index ->
        kind = if (index == 0) RecurrenceKind.AFTER_COMPLETION else RecurrenceKind.CONDITION
    }
    ActionButton("Data inicial · ${formatDate(anchorOn)}", !activity.busy, onClick = {
        activity.chooseDate(anchorOn, onDate = { anchorOn = it })
    }, secondary = true)
    if (kind != RecurrenceKind.CONDITION) {
        val intervalLabel = when (kind) {
            RecurrenceKind.MONTHLY -> "Intervalo em meses"
            RecurrenceKind.INTERVAL -> "Intervalo em dias"
            RecurrenceKind.AFTER_COMPLETION -> "Meses após a execução"
            RecurrenceKind.CONDITION -> "Intervalo"
        }
        InputField(intervalLabel, intervalText, { intervalText = it }, KeyboardType.Number)
    }
    ActionButton("Data final · ${endOn?.let(::formatDate) ?: "sem data final"}", !activity.busy, onClick = {
        activity.chooseDate(endOn ?: anchorOn, onDate = { endOn = it })
    }, secondary = true)
    if (endOn != null) ActionButton("Remover data final", !activity.busy, onClick = { endOn = null }, secondary = true)
    InputField("Quantidade máxima de ciclos · opcional", countText, { countText = it }, KeyboardType.Number)
    ChoiceRow(listOf("Previsão" to !contractual, "Obrigação contratada" to contractual)) { index -> contractual = index == 1 }
    ActionButton("Conta · $accountName", !activity.busy, onClick = {
        activity.chooseAccount("Conta da recorrência", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    ActionButton("Categoria · $categoryName", !activity.busy, onClick = {
        activity.chooseAccount("Categoria", categoryOptions, categoryId) { categoryId = it }
    }, secondary = true)
    ActionButton("Projeto · $projectName", !activity.busy, onClick = {
        activity.chooseAccount("Projeto", projectOptions, projectId) { projectId = it }
    }, secondary = true)
    if (kind == RecurrenceKind.CONDITION) {
        InputField("Condição a acompanhar", conditionNote, { conditionNote = it })
        BasicText("Condições são somente lembretes nesta versão. Confirme manualmente quando ocorrer; nada será criado ou pago pelo app.", style = TextStyle(fontSize = 12.sp, color = Muted))
    }
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar recorrência", !activity.busy, onClick = {
        val minor = Money.parseBrlToMinor(amount)
        val interval = intervalText.toLongOrNull()
        val count = if (countText.isBlank()) null else countText.toLongOrNull()
        when {
            title.isBlank() -> activity.showFormMessage("Informe o nome da recorrência.")
            minor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            intervalText.isNotBlank() && interval == null -> activity.showFormMessage("Informe um intervalo inteiro válido.")
            kind != RecurrenceKind.CONDITION && (interval == null || interval <= 0) -> activity.showFormMessage("O intervalo precisa ser maior que zero.")
            countText.isNotBlank() && (count == null || count <= 0) -> activity.showFormMessage("A quantidade precisa ser um inteiro positivo.")
            else -> activity.saveRecurrenceRule(RecurrenceRule(
                id = UUID.randomUUID().toString(), title = title.trim(), version = 1, kind = kind,
                anchorOn = anchorOn, interval = if (kind == RecurrenceKind.CONDITION) 1 else interval!!,
                endOn = endOn, count = count, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                canceledFrom = null, contractual = contractual, amountMinor = minor, direction = direction,
                accountId = accountId, categoryId = categoryId, projectId = projectId,
                lastCompletedOn = null, completedCount = 0,
                conditionNote = if (kind == RecurrenceKind.CONDITION) conditionNote.trim().takeIf { it.isNotEmpty() } else null,
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun InvestmentAssetEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val initialId = initial?.optString("id")
    val today = activity.planningToday()
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    var price by remember(initialId) {
        val minor = initial?.optLong("marketUnitPriceMinor") ?: 0L
        mutableStateOf(if (minor == 0L) "0,00" else Money.brlInputFromMinor(minor))
    }
    var valuedOn by remember(initialId) { mutableStateOf(initial?.optString("valuedOn") ?: today) }
    val existingEstimate = initial?.takeIf { it.has("estimatedDividendPerUnitMinor") && !it.isNull("estimatedDividendPerUnitMinor") }
        ?.optLong("estimatedDividendPerUnitMinor")
    val existingPeriod = initial?.takeIf { it.has("dividendPeriodMonths") && !it.isNull("dividendPeriodMonths") }
        ?.optLong("dividendPeriodMonths")
    var dividendEstimate by remember(initialId) { mutableStateOf(existingEstimate?.let(Money::brlInputFromMinor) ?: "") }
    var dividendPeriod by remember(initialId) { mutableStateOf(existingPeriod?.toString() ?: "") }
    var nextDividendOn by remember(initialId) {
        mutableStateOf(initial?.takeIf { it.has("nextDividendOn") && !it.isNull("nextDividendOn") }?.optString("nextDividendOn") ?: "")
    }
    BasicText(if (initial == null) "Cadastrar ativo" else "Atualizar ativo e previsão", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome do ativo", name, { name = it; activity.showFormMessage("") })
    InputField("Valor de mercado por unidade (R$)", price, { price = it }, KeyboardType.Decimal)
    ActionButton("Data da avaliação · ${formatDate(valuedOn)}", !activity.busy, onClick = {
        activity.chooseDate(valuedOn, onDate = { valuedOn = it }, maximum = today)
    }, secondary = true)
    BasicText("A avaliação é informada manualmente. Valorização não é renda nem dinheiro recebido.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Provento estimado por unidade (R$)", dividendEstimate, { dividendEstimate = it; activity.showFormMessage("") }, KeyboardType.Decimal)
    InputField("Periodicidade estimada em meses", dividendPeriod, { dividendPeriod = it; activity.showFormMessage("") }, KeyboardType.Number)
    ActionButton("Próximo pagamento estimado · ${if (nextDividendOn.isBlank()) "selecionar data" else formatDate(nextDividendOn)}", !activity.busy, onClick = {
        activity.chooseDate(nextDividendOn.ifBlank { today }, onDate = { nextDividendOn = it })
    }, secondary = true)
    BasicText("Preencha os três campos para criar uma projeção. A hipótese usa a quantidade registrada na data e nunca confirma recebimento automaticamente; deixe tudo vazio para não projetar dividendos.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton(if (initial == null) "Salvar ativo" else "Salvar avaliação", !activity.busy, onClick = {
        val minor = Money.parseBrlToMinor(price, allowZero = true)
        val estimateBlank = dividendEstimate.isBlank()
        val periodBlank = dividendPeriod.isBlank()
        val dateBlank = nextDividendOn.isBlank()
        val estimatedMinor = if (estimateBlank) null else Money.parseBrlToMinor(dividendEstimate)
        val periodMonths = if (periodBlank) null else dividendPeriod.toLongOrNull()
        when {
            name.isBlank() -> activity.showFormMessage("Informe o nome do ativo.")
            minor == null -> activity.showFormMessage("Informe um valor válido em reais.")
            listOf(estimateBlank, periodBlank, dateBlank).distinct().size > 1 -> activity.showFormMessage("Preencha os três campos da previsão ou deixe todos vazios.")
            !estimateBlank && estimatedMinor == null -> activity.showFormMessage("Informe um provento positivo em reais por unidade.")
            !periodBlank && (periodMonths == null || periodMonths !in 1..1200) -> activity.showFormMessage("Informe uma periodicidade entre 1 e 1200 meses.")
            else -> activity.saveInvestmentAsset(InvestmentAssetInput(initialId ?: UUID.randomUUID().toString(), name.trim(), minor, valuedOn,
                estimatedMinor, periodMonths, nextDividendOn.takeIf { it.isNotBlank() }))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun InvestmentDividendEditor(activity: MainActivity, assetId: String?) {
    val book = activity.bookSnapshot ?: return
    val asset = (0 until book.getJSONArray("assets").length()).map { book.getJSONArray("assets").getJSONObject(it) }
        .firstOrNull { it.optString("id") == assetId } ?: return
    val cashAccounts = (0 until book.getJSONArray("accounts").length()).map { book.getJSONArray("accounts").getJSONObject(it) }
        .filter { it.optString("kind") == "cash" }
    if (cashAccounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa para registrar onde o provento foi recebido.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val today = activity.planningToday()
    var amount by remember(assetId) { mutableStateOf("") }
    var receivedOn by remember(assetId) { mutableStateOf(today) }
    var expectedOn by remember(assetId) {
        mutableStateOf(asset.takeIf { it.has("nextDividendOn") && !it.isNull("nextDividendOn") }?.optString("nextDividendOn") ?: "")
    }
    var linksEstimate by remember(assetId) { mutableStateOf(expectedOn.isNotBlank()) }
    var accountId by remember(assetId) { mutableStateOf(cashAccounts.first().optString("id")) }
    val accountOptions = cashAccounts.map { "${it.optString("name")} · caixa" to it.optString("id") }
    val accountLabel = accountOptions.firstOrNull { it.second == accountId }?.first ?: "Selecionar conta"
    BasicText("Registrar provento recebido · ${asset.optString("name")}", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Valor efetivamente recebido (R$)", amount, { amount = it; activity.showFormMessage("") }, KeyboardType.Decimal)
    ActionButton("Data do recebimento · ${formatDate(receivedOn)}", !activity.busy, onClick = {
        activity.chooseDate(receivedOn, onDate = { receivedOn = it }, maximum = today)
    }, secondary = true)
    ChoiceRow(listOf("Vincular a uma previsão" to linksEstimate, "Recebimento sem previsão" to !linksEstimate)) { index -> linksEstimate = index == 0 }
    if (linksEstimate) ActionButton("Data esperada · ${if (expectedOn.isBlank()) "selecionar data" else formatDate(expectedOn)}", !activity.busy, onClick = {
        activity.chooseDate(expectedOn.ifBlank { today }, onDate = { expectedOn = it })
    }, secondary = true)
    ActionButton("Conta de caixa · $accountLabel", !activity.busy, onClick = {
        activity.chooseAccount("Conta que recebeu o provento", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    BasicText("Esse registro aumenta o caixa somente na data efetiva e não altera compra, quantidade ou custo do ativo.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar recebimento", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            linksEstimate && expectedOn.isBlank() -> activity.showFormMessage("Escolha a data da previsão vinculada.")
            else -> activity.saveInvestmentDividend(InvestmentDividendInput(
                id = UUID.randomUUID().toString(), assetId = asset.getString("id"), amountMinor = amountMinor,
                receivedOn = receivedOn, expectedOn = expectedOn.takeIf { linksEstimate }, accountId = accountId,
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun InvestmentTradeEditor(activity: MainActivity, assetId: String?) {
    val book = activity.bookSnapshot ?: return
    val position = activity.investmentPositions.firstOrNull { it.id == assetId } ?: return
    val accountJson = book.getJSONArray("accounts")
    val accounts = (0 until accountJson.length()).map { accountJson.getJSONObject(it) }
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta antes de registrar o aporte ou resgate.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val today = activity.planningToday()
    var kind by remember(assetId) { mutableStateOf(InvestmentTradeKind.BUY) }
    var quantity by remember(assetId) { mutableStateOf("") }
    var amount by remember(assetId) { mutableStateOf("") }
    var costBasis by remember(assetId) { mutableStateOf("0,00") }
    var accountId by remember(assetId) { mutableStateOf(accounts.first().optString("id")) }
    var occurredOn by remember(assetId) { mutableStateOf(today) }
    val accountOptions = accounts.map { account ->
        val kindLabel = if (account.optString("kind") == "investment") "investimento" else "caixa"
        "${account.optString("name")} · $kindLabel" to account.optString("id")
    }
    val accountLabel = accountOptions.firstOrNull { it.second == accountId }?.first ?: "Selecionar conta"
    BasicText("Aporte ou resgate · ${position.name}", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("Posição atual · ${Exact.formatQuantity(position.quantity)} unidades · custo ${Money.formatBrl(position.costMinor)}", style = TextStyle(fontSize = 12.sp, color = Muted))
    ChoiceRow(listOf("Aporte / compra" to (kind == InvestmentTradeKind.BUY), "Resgate / venda" to (kind == InvestmentTradeKind.SELL))) { index ->
        kind = if (index == 0) InvestmentTradeKind.BUY else InvestmentTradeKind.SELL
    }
    InputField("Quantidade de unidades", quantity, { quantity = it; activity.showFormMessage("") }, KeyboardType.Decimal)
    InputField(if (kind == InvestmentTradeKind.BUY) "Valor total da compra (R$)" else "Valor líquido recebido (R$)", amount, { amount = it }, KeyboardType.Decimal)
    if (kind == InvestmentTradeKind.SELL) {
        InputField("Custo de aquisição baixado (R$)", costBasis, { costBasis = it }, KeyboardType.Decimal)
        BasicText("Informe o custo correspondente à parte vendida; o app não estima custo médio ou FIFO.", style = TextStyle(fontSize = 12.sp, color = Muted))
    }
    ActionButton("Conta da movimentação · $accountLabel", !activity.busy, onClick = {
        activity.chooseAccount("Conta usada no investimento", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    ActionButton("Data efetiva · ${formatDate(occurredOn)}", !activity.busy, onClick = {
        activity.chooseDate(occurredOn, onDate = { occurredOn = it }, maximum = today)
    }, secondary = true)
    BasicText("O registro é manual e afeta a conta escolhida; não envia ordem a corretora.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton(if (kind == InvestmentTradeKind.BUY) "Registrar aporte" else "Registrar resgate", !activity.busy, onClick = {
        val scaled = Exact.parseQuantity(quantity)
        val amountMinor = Money.parseBrlToMinor(amount)
        val costMinor = if (kind == InvestmentTradeKind.BUY) 0L else Money.parseBrlToMinor(costBasis, allowZero = true)
        when {
            scaled == null -> activity.showFormMessage("Informe uma quantidade positiva com até seis casas decimais.")
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            costMinor == null -> activity.showFormMessage("Informe o custo baixado em reais.")
            else -> activity.recordInvestmentTrade(InvestmentTradeInput(
                id = UUID.randomUUID().toString(), assetId = position.id, kind = kind,
                quantity = scaled, amountMinor = amountMinor, costBasisMinor = costMinor,
                accountId = accountId, occurredOn = occurredOn,
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun StockItemEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    var name by remember(initial?.optString("id")) { mutableStateOf(initial?.optString("name") ?: "") }
    var unit by remember(initial?.optString("id")) { mutableStateOf(initial?.optString("unit") ?: "un") }
    val units = listOf("kg", "g", "un", "L", "mL", "m")
    BasicText(if (initial == null) "Novo item de estoque" else "Editar item de estoque", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome do item", name, { name = it; activity.showFormMessage("") })
    BasicText("Unidade usada para todas as compras e consumos", style = TextStyle(fontSize = 13.sp, color = Muted))
    ChoiceRow(units.map { it to (unit == it) }) { index -> unit = units[index] }
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar item", !activity.busy, onClick = {
        if (name.isBlank()) activity.showFormMessage("Informe o nome do item.")
        else activity.saveStockItem(StockItemInput(initial?.optString("id") ?: UUID.randomUUID().toString(), name.trim(), unit))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun StockPurchaseEditor(activity: MainActivity) {
    val positions = activity.stockPositions
    val accounts = activity.cashAccounts
    if (positions.isEmpty()) {
        BasicText("Cadastre um item antes de registrar a compra.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar item", !activity.busy, activity::openStockItemEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa antes de registrar a compra.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val today = activity.planningToday()
    var itemId by remember { mutableStateOf(positions.first().id) }
    var accountId by remember { mutableStateOf(accounts.first().id) }
    var quantity by remember { mutableStateOf("") }
    var operationAmount by remember { mutableStateOf("") }
    var stockCost by remember { mutableStateOf("") }
    var acquiredOn by remember { mutableStateOf(today) }
    var dueOn by remember { mutableStateOf(today) }
    val item = positions.firstOrNull { it.id == itemId } ?: positions.first()
    val itemOptions = positions.map { "${it.name} · ${Exact.formatQuantity(it.quantity)} ${it.unit}" to it.id }
    val accountOptions = accounts.map { it.name to it.id }
    BasicText("Compra para o estoque", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Item · ${item.name} (${item.unit})", !activity.busy, onClick = {
        activity.chooseAccount("Item comprado", itemOptions, itemId) { selected -> selected?.let { itemId = it } }
    }, secondary = true)
    InputField("Quantidade comprada", quantity, { quantity = it }, KeyboardType.Decimal)
    InputField("Valor total da compra", operationAmount, { operationAmount = it }, KeyboardType.Decimal)
    InputField("Valor atribuído a este item", stockCost, { stockCost = it }, KeyboardType.Decimal)
    ActionButton("Data da aquisição · ${formatDate(acquiredOn)}", !activity.busy, onClick = {
        activity.chooseDate(acquiredOn, onDate = { acquiredOn = it }, maximum = today)
    }, secondary = true)
    ActionButton("Vencimento · ${formatDate(dueOn)}", !activity.busy, onClick = {
        activity.chooseDate(dueOn, onDate = { dueOn = it })
    }, secondary = true)
    ActionButton("Conta da compra · ${accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"}", !activity.busy, onClick = {
        activity.chooseAccount("Conta da compra", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    BasicText("A compra cria uma obrigação; registre o pagamento em Parcelas em aberto. A quantidade só entra no estoque uma vez.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Registrar compra", !activity.busy, onClick = {
        val quantityScaled = Exact.parseQuantity(quantity)
        val totalMinor = Money.parseBrlToMinor(operationAmount)
        val stockCostMinor = Money.parseBrlToMinor(stockCost)
        when {
            quantityScaled == null -> activity.showFormMessage("Informe uma quantidade positiva com até seis casas decimais.")
            totalMinor == null || stockCostMinor == null -> activity.showFormMessage("Informe valores positivos em reais.")
            stockCostMinor > totalMinor -> activity.showFormMessage("O custo atribuído ao item não pode exceder a compra.")
            else -> {
                val operationId = UUID.randomUUID().toString()
                val operation = OperationInput(
                    id = operationId, title = "Compra de estoque · ${item.name}", direction = Direction.EXPENSE,
                    amountMinor = totalMinor, nature = Nature.COMMITMENT, occurredOn = acquiredOn, expectedOn = null,
                    accountId = accountId, categoryId = null, projectId = null, cardId = null, dueOn = dueOn,
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                )
                val lot = StockLotInput(UUID.randomUUID().toString(), item.id, operationId, quantityScaled, stockCostMinor, acquiredOn)
                activity.purchaseStock(operation, lot)
            }
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun StockUseEditor(activity: MainActivity) {
    val positions = activity.stockPositions
    if (positions.isEmpty()) return
    val book = activity.bookSnapshot ?: return
    val today = activity.planningToday()
    var itemId by remember { mutableStateOf(positions.first().id) }
    var quantity by remember { mutableStateOf("") }
    var occurredOn by remember { mutableStateOf(today) }
    var kind by remember { mutableStateOf("consumption") }
    var projectId by remember { mutableStateOf<String?>(null) }
    val item = positions.firstOrNull { it.id == itemId } ?: positions.first()
    val itemOptions = positions.map { "${it.name} · ${Exact.formatQuantity(it.quantity)} ${it.unit}" to it.id }
    val projects = book.getJSONArray("projects")
    val projectOptions = listOf("Sem projeto" to null) + (0 until projects.length()).map { index ->
        val row = projects.getJSONObject(index); row.getString("name") to row.getString("id")
    }
    BasicText("Consumo ou perda de estoque", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Item · ${item.name} · disponível ${Exact.formatQuantity(item.quantity)} ${item.unit}", !activity.busy, onClick = {
        activity.chooseAccount("Item movimentado", itemOptions, itemId) { selected -> selected?.let { itemId = it } }
    }, secondary = true)
    ChoiceRow(listOf("Consumo" to (kind == "consumption"), "Perda" to (kind == "loss"))) { index ->
        kind = if (index == 0) "consumption" else "loss"
    }
    InputField("Quantidade", quantity, { quantity = it }, KeyboardType.Decimal)
    ActionButton("Data · ${formatDate(occurredOn)}", !activity.busy, onClick = {
        activity.chooseDate(occurredOn, onDate = { occurredOn = it }, maximum = today)
    }, secondary = true)
    val projectLabel = projectOptions.firstOrNull { it.second == projectId }?.first ?: "Selecionar projeto"
    ActionButton("Projeto · $projectLabel", !activity.busy, onClick = {
        activity.chooseAccount("Projeto associado", projectOptions, projectId) { projectId = it }
    }, secondary = true)
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Registrar ${if (kind == "loss") "perda" else "consumo"}", !activity.busy, onClick = {
        val scaled = Exact.parseQuantity(quantity)
        if (scaled == null) activity.showFormMessage("Informe uma quantidade positiva com até seis casas decimais.")
        else activity.consumeStock(StockUseInput(UUID.randomUUID().toString(), itemId, scaled, occurredOn, projectId, kind))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun ProductionCostEditor(activity: MainActivity) {
    val book = activity.bookSnapshot ?: return
    val projects = book.getJSONArray("projects")
    if (projects.length() == 0) {
        BasicText("Cadastre um projeto antes de informar custos de produção.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar projeto", !activity.busy, activity::openProjectEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }
    val today = activity.planningToday()
    var projectId by remember { mutableStateOf(projects.getJSONObject(0).getString("id")) }
    var saleOperationId by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("0,00") }
    var occurredOn by remember { mutableStateOf(today) }
    val projectOptions = (0 until projects.length()).map { index ->
        val row = projects.getJSONObject(index); row.getString("name") to row.getString("id")
    }
    val projectLabel = projectOptions.firstOrNull { it.second == projectId }?.first ?: "Selecionar projeto"
    val operations = book.getJSONArray("operations")
    val saleOptions = listOf("Sem venda vinculada" to null) + (0 until operations.length()).mapNotNull { index ->
        val operation = operations.getJSONObject(index)
        if (operation.optString("direction") == "income" && operation.optString("projectId") == projectId)
            operation.getString("title") to operation.getString("id") else null
    }
    val saleLabel = saleOptions.firstOrNull { it.second == saleOperationId }?.first ?: "Sem venda vinculada"
    BasicText("Informar custo produtivo", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    ActionButton("Projeto · $projectLabel", !activity.busy, onClick = {
        activity.chooseAccount("Projeto do custo", projectOptions, projectId) { selected -> selected?.let { projectId = it; saleOperationId = null } }
    }, secondary = true)
    InputField("Descrição do custo", title, { title = it; activity.showFormMessage("") })
    InputField("Valor em reais", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton("Data do custo · ${formatDate(occurredOn)}", !activity.busy, onClick = {
        activity.chooseDate(occurredOn, onDate = { occurredOn = it }, maximum = today)
    }, secondary = true)
    ActionButton("Venda associada · $saleLabel", !activity.busy, onClick = {
        activity.chooseAccount("Venda (opcional)", saleOptions, saleOperationId) { saleOperationId = it }
    }, secondary = true)
    BasicText("O custo informa o resultado produtivo; não cria pagamento nem nova saída de caixa.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar custo", !activity.busy, onClick = {
        val minor = Money.parseBrlToMinor(amount, allowZero = true)
        when {
            title.isBlank() -> activity.showFormMessage("Informe a descrição do custo.")
            minor == null -> activity.showFormMessage("Informe um valor válido em reais.")
            else -> activity.saveProductionCost(ProductionCostInput(UUID.randomUUID().toString(), title.trim(), projectId, saleOperationId, minor, occurredOn))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun AccountEditor(activity: MainActivity) {
    val book = activity.bookSnapshot ?: return
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("cash") }
    var moneyType by remember { mutableStateOf("digital") }
    var openingAmount by remember { mutableStateOf("0,00") }
    var eligible by remember { mutableStateOf(true) }
    BasicText("Nova conta", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome", name, { name = it })
    BasicText("Tipo", style = TextStyle(fontSize = 13.sp, color = Muted))
    ChoiceRow(listOf("Caixa" to (kind == "cash"), "Investimento" to (kind == "investment"))) { index ->
        kind = if (index == 0) "cash" else "investment"
        if (kind == "investment") eligible = false
    }
    BasicText("Onde fica o dinheiro", style = TextStyle(fontSize = 13.sp, color = Muted))
    ChoiceRow(listOf("Digital" to (moneyType == "digital"), "Físico" to (moneyType == "physical"))) { index ->
        moneyType = if (index == 0) "digital" else "physical"
    }
    InputField("Saldo na abertura do livro (pode ser negativo)", openingAmount, { openingAmount = it }, KeyboardType.Decimal)
    BasicText("Data da abertura · ${formatDate("${book.getString("openingMonth")}-01")}", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (kind == "cash") {
        ChoiceRow(listOf("Elegível" to eligible, "Não elegível" to !eligible)) { index -> eligible = index == 0 }
    }
    ActionButton("Salvar conta", !activity.busy, onClick = {
        val openingMinor = Money.parseBrlToMinor(openingAmount, allowNegative = true, allowZero = true)
        if (name.isBlank()) activity.showFormMessage("Informe o nome da conta.")
        else if (openingMinor == null) activity.showFormMessage("Informe um saldo válido em reais.")
        else activity.saveAccount(AccountInput(
            id = UUID.randomUUID().toString(), name = name.trim(), kind = kind, moneyType = moneyType,
            openingOn = "${book.getString("openingMonth")}-01", openingMinor = openingMinor,
            eligible = kind == "cash" && eligible,
        ))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun TransferEditor(activity: MainActivity) {
    val book = activity.bookSnapshot ?: return
    val accountsJson = book.getJSONArray("accounts")
    val accounts = (0 until accountsJson.length()).map { accountsJson.getJSONObject(it) }
    val options = accounts.map { account ->
        val kind = if (account.optString("kind") == "investment") "investimento" else if (account.optString("moneyType") == "physical") "físico" else "digital"
        "${account.optString("name")} · $kind" to account.optString("id")
    }
    var fromId by remember { mutableStateOf(options.firstOrNull()?.second ?: "") }
    var toId by remember { mutableStateOf(options.getOrNull(1)?.second ?: "") }
    var amount by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(activity.planningToday()) }
    fun label(id: String): String = options.firstOrNull { it.second == id }?.first ?: "Selecionar conta"
    BasicText("Nova transferência", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (options.size < 2) BasicText("Cadastre duas contas antes de transferir.", style = TextStyle(color = Muted))
    ActionButton("Origem · ${label(fromId)}", !activity.busy && options.isNotEmpty(), onClick = {
        activity.chooseAccount("Conta de origem", options.map { it.first to it.second }, fromId) { selected -> selected?.let { fromId = it } }
    }, secondary = true)
    ActionButton("Destino · ${label(toId)}", !activity.busy && options.isNotEmpty(), onClick = {
        activity.chooseAccount("Conta de destino", options.map { it.first to it.second }, toId) { selected -> selected?.let { toId = it } }
    }, secondary = true)
    InputField("Valor em reais", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton("Data · ${formatDate(date)}", !activity.busy, onClick = {
        activity.chooseDate(date, { date = it }, activity.planningToday())
    }, secondary = true)
    ActionButton("Salvar transferência", !activity.busy && options.size >= 2, onClick = {
        val minor = Money.parseBrlToMinor(amount)
        when {
            fromId == toId -> activity.showFormMessage("Escolha contas diferentes.")
            minor == null -> activity.showFormMessage("Informe um valor positivo com até duas casas decimais.")
            else -> activity.saveTransfer(TransferInput(UUID.randomUUID().toString(), fromId, toId, minor, date))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun ReserveEditor(activity: MainActivity, initial: org.json.JSONObject?) {
    val book = activity.bookSnapshot ?: return
    val accounts = book.getJSONArray("accounts")
    val cashAccounts = (0 until accounts.length()).map { accounts.getJSONObject(it) }.filter { it.optString("kind") == "cash" }
    val choices: List<Pair<String, String?>> = listOf("Caixa geral" to null) + cashAccounts.map { it.optString("name") to it.optString("id") }
    val initialId = initial?.optString("id")
    var name by remember(initialId) { mutableStateOf(initial?.optString("name") ?: "") }
    var amount by remember(initialId) {
        val minor = initial?.optLong("amountMinor") ?: 0L
        mutableStateOf(if (minor == 0L) "0,00" else Money.brlInputFromMinor(minor))
    }
    var accountId by remember(initialId) {
        mutableStateOf(initial?.let { if (it.has("accountId") && !it.isNull("accountId")) it.optString("accountId") else null })
    }
    val selectedAccountLabel = choices.firstOrNull { it.second == accountId }?.first ?: "Caixa geral"
    BasicText(if (initial == null) "Nova reserva" else "Editar reserva", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    InputField("Nome da reserva", name, { name = it })
    ActionButton("Destino · $selectedAccountLabel", !activity.busy, onClick = {
        activity.chooseAccount("Onde reservar", choices, accountId) { selected -> accountId = selected }
    }, secondary = true)
    InputField("Valor reservado", amount, { amount = it }, KeyboardType.Decimal)
    BasicText("Para liberar uma reserva, reduza o valor até zero. A reserva não altera o saldo da conta.", style = TextStyle(fontSize = 12.sp, color = Muted))
    ActionButton("Salvar reserva", !activity.busy, onClick = {
        val minor = Money.parseBrlToMinor(amount, allowZero = true)
        if (name.isBlank()) activity.showFormMessage("Informe o nome da reserva.")
        else if (minor == null) activity.showFormMessage("Informe um valor válido em reais.")
        else activity.saveReserve(ReserveInput(initial?.optString("id") ?: UUID.randomUUID().toString(), name.trim(), minor, accountId))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun OperationConfirmationEditor(activity: MainActivity, operation: org.json.JSONObject) {
    val operationId = operation.optString("id")
    val today = activity.planningToday()
    var amount by remember(operationId) { mutableStateOf(Money.brlInputFromMinor(operation.optLong("amountMinor"))) }
    var occurredOn by remember(operationId) {
        mutableStateOf(operation.optString("occurredOn").takeIf { it.isNotBlank() && it != "null" })
    }

    BasicText("Confirmar previsão", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText(operation.optString("title"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText(
        "A previsão será conciliada como compromisso. A previsão-base de ${Money.formatBrl(operation.optLong("baselineAmountMinor"))} e os pagamentos existentes serão preservados; confirmar não registra pagamento.",
        style = TextStyle(fontSize = 12.sp, color = Muted),
    )
    InputField("Total confirmado em reais", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton(occurredOn?.let { "Data do fato · ${formatDate(it)}" } ?: "Data do fato (opcional)", !activity.busy, onClick = {
        activity.chooseDate(occurredOn ?: today, onDate = { occurredOn = it }, maximum = today)
    }, secondary = true)
    occurredOn?.let {
        ActionButton("Limpar data do fato", !activity.busy, onClick = { occurredOn = null }, secondary = true)
    }
    ActionButton("Confirmar como compromisso", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        if (amountMinor == null) activity.showFormMessage("Informe um total confirmado positivo em reais.")
        else activity.confirmOperation(OperationConfirmationInput(operationId, amountMinor, occurredOn))
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun OperationEditor(activity: MainActivity, initial: org.json.JSONObject?, plan: org.json.JSONObject? = null) {
    val accounts = activity.cashAccounts
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa antes de criar uma operação.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }

    val today = activity.planningToday()
    val book = activity.bookSnapshot
    val initialId = initial?.optString("id")
    val editorKey = initialId ?: plan?.optString("id")
    val obligations = book?.getJSONArray("obligations")
    val initialInstallments = if (initialId == null || obligations == null) emptyList() else (0 until obligations.length())
        .map { obligations.getJSONObject(it) }.filter { it.optString("operationId") == initialId }.sortedBy { it.optInt("position") }
    val initialMethod = initial?.optString("paymentMethod")?.takeIf { it.isNotBlank() && it != "null" }
        ?.let { raw -> runCatching { PaymentMethod.valueOf(raw.uppercase(Locale.ROOT).replace('-', '_')) }.getOrNull() }
    var paymentMethod by remember(editorKey) { mutableStateOf(initialMethod) }
    val eligibleAccounts = when (paymentMethod) {
        PaymentMethod.PHYSICAL_CASH -> accounts.filter { it.moneyType == "physical" }
        PaymentMethod.DEBIT, PaymentMethod.PIX, PaymentMethod.TRANSFER, PaymentMethod.CREDIT_CARD, PaymentMethod.DIGITAL_OTHER -> accounts.filter { it.moneyType == "digital" }
        null -> accounts
    }
    val accountOptions = eligibleAccounts.map { it.name to it.id }
    var title by remember(editorKey) { mutableStateOf(initial?.optString("title") ?: plan?.optString("title") ?: "") }
    val planAmount = plan?.let { if (!it.isNull("targetMinor")) it.optLong("targetMinor") else if (!it.isNull("estimatedMinor")) it.optLong("estimatedMinor") else null }
    var amount by remember(editorKey) { mutableStateOf(initial?.let { Money.brlInputFromMinor(it.optLong("amountMinor")) } ?: planAmount?.let(Money::brlInputFromMinor).orEmpty()) }
    var direction by remember(editorKey) { mutableStateOf(initial?.optString("direction")?.uppercase()?.let { runCatching { Direction.valueOf(it) }.getOrNull() } ?: Direction.EXPENSE) }
    var nature by remember(editorKey) { mutableStateOf(initial?.optString("nature")?.uppercase()?.let { runCatching { Nature.valueOf(it) }.getOrNull() } ?: Nature.COMMITMENT) }
    var accountId by remember(editorKey) { mutableStateOf(initial?.optString("accountId") ?: eligibleAccounts.first().id) }
    val cards = book?.getJSONArray("cards")
    var cardId by remember(editorKey) { mutableStateOf(initial?.optString("cardId")?.takeIf { it.isNotBlank() && it != "null" }) }
    var categoryId by remember(editorKey) { mutableStateOf(initial?.optString("categoryId")?.takeIf { it.isNotBlank() && it != "null" } ) }
    var projectId by remember(editorKey) { mutableStateOf(initial?.optString("projectId")?.takeIf { it.isNotBlank() && it != "null" }
        ?: plan?.optString("projectId")?.takeIf { it.isNotBlank() && it != "null" }) }
    var occurredOn by remember(editorKey) { mutableStateOf(initial?.optString("occurredOn")?.takeIf { it.isNotBlank() && it != "null" }) }
    var expectedOn by remember(editorKey) { mutableStateOf(initial?.optString("expectedOn")?.takeIf { it.isNotBlank() && it != "null" }) }
    var dueOn by remember(editorKey) { mutableStateOf(initialInstallments.firstOrNull()?.optString("dueOn") ?: today) }
    var installmentCount by remember(editorKey) { mutableStateOf(initialInstallments.size.takeIf { it > 0 }?.toString() ?: "1") }
    var shortMonthPolicy by remember { mutableStateOf(ShortMonthPolicy.LAST_DAY) }
    val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"
    val editing = initial != null

    BasicText(when { editing -> "Revisar operação"; plan != null -> "Converter aquisição em operação"; else -> "Nova operação parcelada" }, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (plan != null) BasicText("A aquisição é uma intenção sem efeito no caixa. Ao converter, esta operação cria as parcelas previstas e mantém o vínculo com o plano.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Descrição", title, { title = it; activity.showFormMessage("") })
    InputField("Valor total em reais", amount, { amount = it }, KeyboardType.Decimal)
    if (editing) {
        BasicText("${if (direction == Direction.INCOME) "Entrada" else "Saída"} · ${if (nature == Nature.COMMITMENT) "Compromisso" else "Previsão"}", style = TextStyle(fontSize = 13.sp, color = Muted))
        BasicText("${initialInstallments.size} parcela(s), vencimentos e pagamentos preservados. O novo total será rateado entre as parcelas, respeitando o que já foi pago.", style = TextStyle(fontSize = 12.sp, color = Muted))
    } else {
        BasicText("Tipo", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(listOf("Saída" to (direction == Direction.EXPENSE), "Entrada" to (direction == Direction.INCOME))) { index ->
            direction = if (index == 0) Direction.EXPENSE else Direction.INCOME
        }
        BasicText("Estado", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(listOf("Compromisso" to (nature == Nature.COMMITMENT), "Previsão" to (nature == Nature.FORECAST))) { index ->
            nature = if (index == 0) Nature.COMMITMENT else Nature.FORECAST
        }
    }
    if (accountOptions.isNotEmpty()) ActionButton("Conta de caixa · $accountName", !activity.busy, onClick = {
        activity.chooseAccount("Conta da operação", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    if (!editing) {
        val methods = listOf(
            "Não informar" to null,
            "Pix" to PaymentMethod.PIX.name,
            "Transferência" to PaymentMethod.TRANSFER.name,
            "Débito" to PaymentMethod.DEBIT.name,
            "Dinheiro físico" to PaymentMethod.PHYSICAL_CASH.name,
            "Crédito no cartão" to PaymentMethod.CREDIT_CARD.name,
            "Outro digital" to PaymentMethod.DIGITAL_OTHER.name,
        )
        val methodLabel = methods.firstOrNull { it.second == paymentMethod?.name }?.first ?: "Não informar"
        ActionButton("Forma de pagamento · $methodLabel", !activity.busy, onClick = {
            activity.chooseAccount("Forma de pagamento", methods, paymentMethod?.name) { selected ->
                paymentMethod = selected?.let { runCatching { PaymentMethod.valueOf(it) }.getOrNull() }
                val validAccounts = when (paymentMethod) {
                    PaymentMethod.PHYSICAL_CASH -> accounts.filter { it.moneyType == "physical" }
                    PaymentMethod.DEBIT, PaymentMethod.PIX, PaymentMethod.TRANSFER, PaymentMethod.CREDIT_CARD, PaymentMethod.DIGITAL_OTHER -> accounts.filter { it.moneyType == "digital" }
                    null -> accounts
                }
                if (validAccounts.none { it.id == accountId }) validAccounts.firstOrNull()?.let { accountId = it.id }
                if (paymentMethod != PaymentMethod.CREDIT_CARD) cardId = null
            }
        }, secondary = true)
        if (paymentMethod == PaymentMethod.CREDIT_CARD) {
            val cardOptions = cards?.let { values -> (0 until values.length()).map { index ->
                val card = values.getJSONObject(index); card.optString("name") to card.optString("id")
            } }.orEmpty()
            val cardLabel = cardOptions.firstOrNull { it.second == cardId }?.first ?: "Selecionar cartão"
            if (cardOptions.isEmpty()) {
                BasicText("Cadastre um cartão antes de usar crédito.", style = TextStyle(fontSize = 12.sp, color = Muted))
                ActionButton("Cadastrar cartão", !activity.busy, onClick = { activity.openCardEditor() }, secondary = true)
            } else {
                ActionButton("Cartão · $cardLabel", !activity.busy, onClick = {
                    activity.chooseAccount("Cartão da compra", cardOptions, cardId) { cardId = it }
                }, secondary = true)
            }
        }
    }
    ClassificationPicker(activity, categoryId, projectId) { choice ->
        categoryId = choice.categoryId
        projectId = choice.projectId
    }
    ActionButton(occurredOn?.let(::formatDate) ?: "Data do fato (opcional)", !activity.busy, onClick = {
        activity.chooseDate(occurredOn ?: today, onDate = { occurredOn = it }, maximum = today)
    }, secondary = true)
    occurredOn?.let {
        ActionButton("Limpar data do fato", !activity.busy, onClick = { occurredOn = null }, secondary = true)
    }
    ActionButton(expectedOn?.let { "Data prevista do evento · ${formatDate(it)}" } ?: "Data prevista do evento (opcional)", !activity.busy, onClick = {
        activity.chooseDate(expectedOn ?: dueOn, onDate = { expectedOn = it })
    }, secondary = true)
    expectedOn?.let {
        ActionButton("Limpar data prevista", !activity.busy, onClick = { expectedOn = null }, secondary = true)
    }
    if (!editing) {
        ActionButton("Vencimento da primeira parcela · ${formatDate(dueOn)}", !activity.busy, onClick = {
            activity.chooseDate(dueOn, onDate = { dueOn = it })
        }, secondary = true)
        InputField("Quantidade de parcelas", installmentCount, { installmentCount = it }, KeyboardType.Number)
        BasicText("Mês curto", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(listOf(
            "Usar último dia" to (shortMonthPolicy == ShortMonthPolicy.LAST_DAY),
            "Avançar para mês seguinte" to (shortMonthPolicy == ShortMonthPolicy.NEXT_MONTH),
        )) { index -> shortMonthPolicy = if (index == 0) ShortMonthPolicy.LAST_DAY else ShortMonthPolicy.NEXT_MONTH }
        BasicText("A parcela é dividida em centavos inteiros; o vencimento é calculado a partir da primeira data escolhida.",
            style = TextStyle(fontSize = 12.sp, color = Muted))
    }
    ActionButton(if (editing) "Salvar revisão" else "Salvar operação", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        val count = if (editing) initialInstallments.size else installmentCount.trim().toIntOrNull()
        when {
            title.isBlank() -> activity.showFormMessage("Informe a descrição da operação.")
            amountMinor == null -> activity.showFormMessage("Informe um valor total positivo em reais.")
            count == null || count !in 1..1200 -> activity.showFormMessage("Informe de 1 a 1.200 parcelas.")
            paymentMethod == PaymentMethod.CREDIT_CARD && cardId == null -> activity.showFormMessage("Escolha o cartão de crédito da compra.")
            else -> {
                val input = OperationInput(
                id = initialId ?: UUID.randomUUID().toString(), title = title.trim(), direction = direction, amountMinor = amountMinor,
                nature = nature, occurredOn = occurredOn, expectedOn = expectedOn, accountId = accountId,
                categoryId = categoryId, projectId = projectId,
                cardId = if (paymentMethod == PaymentMethod.CREDIT_CARD) cardId else initial?.optString("cardId")?.takeIf { it.isNotBlank() && it != "null" }, dueOn = dueOn,
                installmentCount = count, shortMonthPolicy = shortMonthPolicy, paymentMethod = paymentMethod,
                occurredTime = initial?.optString("occurredTime")?.takeIf { it.isNotBlank() && it != "null" },
            )
                when {
                    editing -> activity.reviseOperation(input)
                    plan != null -> activity.convertAcquisitionPlan(plan.optString("id"), input)
                    else -> activity.saveOperation(input)
                }
            }
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun SettlementEditor(activity: MainActivity, obligation: OpenObligationRow?) {
    if (obligation == null) return
    val accounts = activity.cashAccounts
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa para registrar o pagamento.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }

    val today = activity.planningToday()
    val accountOptions = accounts.map { it.name to it.id }
    var amount by remember(obligation.obligationId) { mutableStateOf(Money.brlInputFromMinor(obligation.remainingMinor)) }
    var accountId by remember(obligation.obligationId) {
        mutableStateOf(accounts.firstOrNull { it.id == obligation.accountId }?.id ?: accounts.first().id)
    }
    var settledOn by remember(obligation.obligationId) { mutableStateOf(today) }
    val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"

    BasicText("Registrar pagamento", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText(obligation.operationTitle, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("Parcela ${obligation.position}/${obligation.installmentCount} · vencimento ${formatDate(obligation.dueOn)}",
        style = TextStyle(fontSize = 12.sp, color = Muted))
    BasicText("Valor ainda em aberto · ${Money.formatBrl(obligation.remainingMinor)}", style = TextStyle(fontSize = 14.sp, color = Ink))
    InputField("Valor pago em reais (aceita pagamento parcial)", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton("Conta de pagamento · $accountName", !activity.busy, onClick = {
        activity.chooseAccount("Conta de pagamento", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
    ActionButton("Data efetiva · ${formatDate(settledOn)}", !activity.busy, onClick = {
        activity.chooseDate(settledOn, onDate = { settledOn = it }, maximum = today)
    }, secondary = true)
    ActionButton("Confirmar pagamento", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            amountMinor > obligation.remainingMinor -> activity.showFormMessage("O valor excede o saldo em aberto da parcela.")
            else -> activity.saveSettlement(SettlementInput(
                id = UUID.randomUUID().toString(), obligationId = obligation.obligationId, amountMinor = amountMinor,
                settledOn = settledOn, accountId = accountId, method = SettlementMethod.CASH, creditRefundId = null,
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun SettlementCorrectionEditor(activity: MainActivity, settlement: org.json.JSONObject) {
    val book = activity.bookSnapshot ?: return
    val obligations = book.getJSONArray("obligations")
    val obligation = (0 until obligations.length()).map { obligations.getJSONObject(it) }
        .firstOrNull { it.optString("id") == settlement.optString("obligationId") } ?: return
    val operations = book.getJSONArray("operations")
    val operation = (0 until operations.length()).map { operations.getJSONObject(it) }
        .firstOrNull { it.optString("id") == obligation.optString("operationId") } ?: return
    val cashSettlement = settlement.optString("method") == SettlementMethod.CASH.value
    val settlementId = settlement.optString("id")
    val accounts = activity.cashAccounts
    val accountOptions = accounts.map { it.name to it.id }
    var amount by remember(settlementId) { mutableStateOf(Money.brlInputFromMinor(settlement.optLong("amountMinor"))) }
    var settledOn by remember(settlementId) { mutableStateOf(settlement.optString("settledOn")) }
    var accountId by remember(settlementId) { mutableStateOf(settlement.optString("accountId").takeIf { it.isNotBlank() && it != "null" }) }
    var reason by remember(settlementId) { mutableStateOf("") }
    val paymentMethod = settlement.optString("paymentMethod").takeIf { it.isNotBlank() && it != "null" }
        ?.let { raw -> runCatching { PaymentMethod.valueOf(raw.uppercase(Locale.ROOT).replace('-', '_')) }.getOrNull() }

    BasicText("Corrigir pagamento registrado", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("${operation.optString("title")} · parcela ${obligation.optInt("position")} · vencimento ${formatDate(obligation.optString("dueOn"))}", style = TextStyle(fontSize = 13.sp, color = Muted))
    BasicText("O vínculo com a obrigação e o meio de liquidação ficam preservados. A correção será auditada.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Valor efetivo em reais", amount, { amount = it }, KeyboardType.Decimal)
    if (cashSettlement) {
        val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"
        ActionButton("Conta de caixa · $accountName", !activity.busy && accountOptions.isNotEmpty(), onClick = {
            activity.chooseAccount("Conta do pagamento", accountOptions, accountId) { selected -> accountId = selected }
        }, secondary = true)
    } else {
        BasicText("Crédito de cartão · o vínculo do crédito permanece o mesmo.", style = TextStyle(fontSize = 12.sp, color = Muted))
    }
    ActionButton("Data efetiva · ${formatDate(settledOn)}", !activity.busy, onClick = {
        activity.chooseDate(settledOn, onDate = { settledOn = it }, maximum = activity.planningToday())
    }, secondary = true)
    InputField("Motivo obrigatório da correção", reason, { reason = it })
    ActionButton("Salvar correção auditada", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            reason.isBlank() -> activity.showFormMessage("Informe o motivo da correção do pagamento.")
            cashSettlement && accountId == null -> activity.showFormMessage("Selecione a conta do pagamento.")
            else -> activity.correctSettlement(
                SettlementInput(
                    id = settlementId,
                    obligationId = settlement.optString("obligationId"),
                    amountMinor = amountMinor,
                    settledOn = settledOn,
                    accountId = if (cashSettlement) accountId else null,
                    method = if (cashSettlement) SettlementMethod.CASH else SettlementMethod.CARD_CREDIT,
                    creditRefundId = settlement.optString("creditRefundId").takeIf { it.isNotBlank() && it != "null" },
                    paymentMethod = paymentMethod,
                    settledTime = settlement.optString("settledTime").takeIf { it.isNotBlank() && it != "null" },
                ), reason.trim(),
            )
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun RefundEditor(activity: MainActivity, operation: org.json.JSONObject?, initial: org.json.JSONObject?) {
    val original = operation ?: return
    val operationId = original.optString("id")
    val book = activity.bookSnapshot ?: return
    if (initial != null) {
        val pending = initial.optString("status") == RefundStatus.PENDING.value
        BasicText(if (original.optString("direction") == "income") "Devolução ao cliente" else "Reembolso da compra", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
        BasicText("${original.optString("title")} · ${Money.formatBrl(initial.optLong("amountMinor"))}", style = TextStyle(fontSize = 14.sp, color = Ink))
        BasicText("Motivo: ${initial.optString("reason")}", style = TextStyle(fontSize = 12.sp, color = Muted))
        BasicText(if (pending) "Previsão para ${formatDate(initial.optString("plannedOn"))}; ainda não altera o caixa." else if (initial.optString("status") == RefundStatus.RECEIVED.value) "Recebido em ${formatDate(initial.optString("receivedOn"))}." else "Previsão cancelada.", style = TextStyle(fontSize = 12.sp, color = Muted))
        if (pending) {
            ActionButton("Confirmar recebimento", !activity.busy, onClick = {
                val today = activity.planningToday()
                activity.chooseDate(today, onDate = { activity.receiveRefund(initial.optString("id"), it) }, maximum = today)
            })
            ActionButton("Cancelar previsão", !activity.busy, onClick = { activity.confirmCancelRefund(initial.optString("id")) }, secondary = true)
        }
        ActionButton("Voltar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }

    val today = activity.planningToday()
    val accounts = activity.cashAccounts
    val operationCardId = original.optString("cardId").takeIf { it.isNotBlank() && it != "null" }
    var amount by remember(operationId) { mutableStateOf("") }
    var reason by remember(operationId) { mutableStateOf("") }
    var plannedOn by remember(operationId) { mutableStateOf(today) }
    var destination by remember(operationId) { mutableStateOf(RefundDestination.ACCOUNT) }
    var accountId by remember(operationId) { mutableStateOf(accounts.firstOrNull()?.id) }
    val accountOptions = accounts.map { it.name to it.id }
    val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"
    val cardName = (0 until book.getJSONArray("cards").length()).map { book.getJSONArray("cards").getJSONObject(it) }
        .firstOrNull { it.optString("id") == operationCardId }?.optString("name") ?: "Cartão da operação"

    BasicText(if (original.optString("direction") == "income") "Registrar devolução ao cliente" else "Registrar reembolso", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("Operação: ${original.optString("title")} · ${Money.formatBrl(original.optLong("amountMinor"))}", style = TextStyle(fontSize = 13.sp, color = Muted))
    BasicText("Um reembolso pendente é apenas uma previsão. O caixa só muda quando você confirmar o recebimento.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Valor a devolver em reais", amount, { amount = it }, KeyboardType.Decimal)
    InputField("Motivo", reason, { reason = it })
    if (operationCardId != null) {
        ChoiceRow(listOf("Conta" to (destination == RefundDestination.ACCOUNT), "Crédito no cartão" to (destination == RefundDestination.CARD))) { index ->
            destination = if (index == 0) RefundDestination.ACCOUNT else RefundDestination.CARD
        }
    }
    if (destination == RefundDestination.ACCOUNT) {
        ActionButton("Destino · $accountName", !activity.busy && accountOptions.isNotEmpty(), onClick = {
            activity.chooseAccount("Conta que receberá a devolução", accountOptions, accountId) { selected -> accountId = selected }
        }, secondary = true)
        if (accountOptions.isEmpty()) BasicText("Cadastre uma conta de caixa para receber o reembolso.", style = TextStyle(fontSize = 12.sp, color = Notice))
    } else {
        BasicText("Destino · $cardName. Este crédito não entra no saldo bancário.", style = TextStyle(fontSize = 12.sp, color = Muted))
    }
    ActionButton("Data prevista · ${formatDate(plannedOn)}", !activity.busy, onClick = {
        activity.chooseDate(plannedOn, onDate = { plannedOn = it })
    }, secondary = true)
    ActionButton("Salvar reembolso pendente", !activity.busy && (destination == RefundDestination.CARD || accountOptions.isNotEmpty()), onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            reason.isBlank() -> activity.showFormMessage("Informe o motivo do reembolso ou devolução.")
            destination == RefundDestination.ACCOUNT && accountId == null -> activity.showFormMessage("Escolha a conta que receberá o valor.")
            else -> activity.requestRefund(RefundInput(
                id = UUID.randomUUID().toString(), operationId = operationId, amountMinor = amountMinor,
                status = RefundStatus.PENDING, plannedOn = plannedOn, receivedOn = null,
                destination = destination, accountId = if (destination == RefundDestination.ACCOUNT) accountId else null,
                cardId = if (destination == RefundDestination.CARD) operationCardId else null, reason = reason.trim(),
            ))
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun RecurrenceOverrideEditor(activity: MainActivity, movement: Movement?) {
    val occurrence = movement ?: return
    val key = occurrence.recurrenceKey ?: return
    val separator = key.lastIndexOf(':')
    if (separator <= 0) return
    val ruleId = key.substring(0, separator)
    val position = key.substring(separator + 1).toLongOrNull() ?: return
    var title by remember(key) { mutableStateOf(occurrence.title) }
    var amount by remember(key) { mutableStateOf(Money.brlInputFromMinor(occurrence.amountMinor)) }
    var date by remember(key) { mutableStateOf(occurrence.expectedOn ?: activity.planningToday()) }

    BasicText("Editar somente esta ocorrência", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("A regra geral e as outras datas ficam preservadas. A data do fato e a data de caixa continuam independentes.", style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Descrição desta ocorrência", title, { title = it })
    InputField("Valor desta ocorrência em reais", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton("Data do fato · ${formatDate(date)}", !activity.busy, onClick = {
        activity.chooseDate(date, onDate = { date = it })
    }, secondary = true)
    ActionButton("Salvar exceção individual", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            title.isBlank() -> activity.showFormMessage("Informe a descrição desta ocorrência.")
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            else -> activity.saveRecurrenceOverride(ruleId, position, title.trim(), amountMinor, date)
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun RecurrenceRevisionEditor(activity: MainActivity, movement: Movement) {
    val key = movement.recurrenceKey ?: return
    val position = key.substringAfterLast(':').toLongOrNull() ?: return
    var title by remember(key) { mutableStateOf(movement.title) }
    var amount by remember(key) { mutableStateOf(Money.brlInputFromMinor(movement.amountMinor)) }
    val date = movement.expectedOn ?: movement.plannedSettlementOn ?: movement.displayOn

    BasicText("Revisar esta e as próximas ocorrências", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    BasicText("A partir do ciclo ${position + 1}${date?.let { " · ${formatDate(it)}" }.orEmpty()}. Ocorrências pagas e seus históricos serão preservados.",
        style = TextStyle(fontSize = 12.sp, color = Muted))
    InputField("Descrição desta e das próximas ocorrências", title, { title = it })
    InputField("Valor por ocorrência em reais", amount, { amount = it }, KeyboardType.Decimal)
    ActionButton("Salvar revisão da série", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        when {
            title.isBlank() -> activity.showFormMessage("Informe a descrição da série.")
            amountMinor == null -> activity.showFormMessage("Informe um valor positivo em reais.")
            else -> activity.reviseRecurrence(movement, amountMinor, title.trim())
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
}

@Composable
private fun MonthNavigation(activity: MainActivity) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MonthStep("‹", Modifier.weight(1f)) { activity.changeMovementMonth(-1) }
        BasicText(monthLabel(activity.movementMonth), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink))
        MonthStep("›", Modifier.weight(1f)) { activity.changeMovementMonth(1) }
    }
}

@Composable
private fun MonthStep(label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).background(Surface)
            .clickable(onClick = onClick).padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(label, style = TextStyle(fontSize = 22.sp, color = Ink)) }
}

@Composable
private fun MovementEditor(activity: MainActivity, initial: Movement?) {
    var title by remember(initial?.id) { mutableStateOf(initial?.title ?: "") }
    var amount by remember(initial?.id) { mutableStateOf(initial?.let { Money.brlInputFromMinor(it.amountMinor) } ?: "") }
    var direction by remember(initial?.id) { mutableStateOf(initial?.direction ?: Direction.EXPENSE) }
    var nature by remember(initial?.id) { mutableStateOf(initial?.nature ?: Nature.REALIZED) }
    var categoryId by remember(initial?.id) { mutableStateOf(initial?.categoryId) }
    var projectId by remember(initial?.id) { mutableStateOf(initial?.projectId) }
    var occurredDate by remember(initial?.id) {
        mutableStateOf(initial?.occurredOn ?: if (initial == null) activity.planningToday() else null)
    }
    var expectedDate by remember(initial?.id) { mutableStateOf(initial?.expectedOn) }
    val eventDate = occurredDate ?: expectedDate ?: activity.planningToday()
    var cashDate by remember(initial?.id) {
        mutableStateOf(initial?.settledOn ?: initial?.plannedSettlementOn ?: eventDate)
    }
    var paymentDateManual by remember(initial?.id) { mutableStateOf(initial != null && cashDate != (occurredDate ?: expectedDate)) }
    var repeatMonthly by remember(initial?.id) { mutableStateOf(false) }
    var endMonth by remember(initial?.id) { mutableStateOf(Dates.monthAtOffset(eventDate.substring(0, 7), 1)) }

    BasicText(if (initial == null) "Nova movimentação" else "Editar movimentação", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Descrição", title, { title = it; activity.showFormMessage("") })
    InputField("Valor em reais", amount, { amount = it; activity.showFormMessage("") }, KeyboardType.Decimal)
    BasicText("Tipo", style = TextStyle(fontSize = 14.sp, color = Muted))
    ChoiceRow(
        listOf("Saída" to (direction == Direction.EXPENSE), "Entrada" to (direction == Direction.INCOME)),
    ) { index -> direction = if (index == 0) Direction.EXPENSE else Direction.INCOME }
    BasicText("Situação", style = TextStyle(fontSize = 14.sp, color = Muted))
    ChoiceRow(
        listOf("Realizado" to (nature == Nature.REALIZED), "Compromisso" to (nature == Nature.COMMITMENT), "Previsão" to (nature == Nature.FORECAST)),
    ) { index ->
        val selected = listOf(Nature.REALIZED, Nature.COMMITMENT, Nature.FORECAST)[index]
        if (selected == Nature.FORECAST && occurredDate != null && expectedDate == null) {
            expectedDate = occurredDate
            occurredDate = null
        } else if (selected != Nature.FORECAST && occurredDate == null && expectedDate != null) {
            occurredDate = expectedDate
            expectedDate = null
        }
        nature = selected
    }
    ClassificationPicker(activity, categoryId, projectId) { choice ->
        categoryId = choice.categoryId
        projectId = choice.projectId
    }

    BasicText("Data do fato, se aconteceu", style = TextStyle(fontSize = 14.sp, color = Muted))
    ActionButton(occurredDate?.let(::formatDate) ?: "Selecionar data do fato", !activity.busy, onClick = {
        activity.chooseDate(occurredDate ?: eventDate, onDate = { chosen ->
            val oldAnchor = occurredDate ?: expectedDate
            occurredDate = chosen
            if (nature == Nature.FORECAST && expectedDate == chosen) expectedDate = null
            val newAnchor = occurredDate ?: expectedDate
            if (!paymentDateManual && cashDate == oldAnchor && newAnchor != null) cashDate = newAnchor
            val firstAllowed = Dates.monthAtOffset(chosen.substring(0, 7), 1)
            if (endMonth < firstAllowed) endMonth = firstAllowed
        })
    }, secondary = true)
    if (occurredDate != null) {
        ActionButton("Ainda não aconteceu", !activity.busy, onClick = {
            val oldAnchor = occurredDate
            occurredDate = null
            val newAnchor = expectedDate
            if (!paymentDateManual && cashDate == oldAnchor && newAnchor != null) cashDate = newAnchor
        }, secondary = true)
    }
    BasicText("Data prevista do evento, opcional", style = TextStyle(fontSize = 14.sp, color = Muted))
    ActionButton(expectedDate?.let(::formatDate) ?: "Selecionar data prevista", !activity.busy, onClick = {
        activity.chooseDate(expectedDate ?: eventDate, onDate = { chosen ->
            val oldAnchor = occurredDate ?: expectedDate
            expectedDate = chosen
            if (nature == Nature.FORECAST && occurredDate == chosen) occurredDate = null
            val newAnchor = occurredDate ?: expectedDate
            if (!paymentDateManual && cashDate == oldAnchor && newAnchor != null) cashDate = newAnchor
            val firstAllowed = Dates.monthAtOffset(chosen.substring(0, 7), 1)
            if (endMonth < firstAllowed) endMonth = firstAllowed
        })
    }, secondary = true)
    if (expectedDate != null) {
        ActionButton("Limpar data prevista", !activity.busy, onClick = {
            val oldAnchor = expectedDate
            expectedDate = null
            val newAnchor = occurredDate
            if (!paymentDateManual && cashDate == oldAnchor && newAnchor != null) cashDate = newAnchor
        }, secondary = true)
    }
    BasicText(if (nature == Nature.REALIZED) "Data do pagamento/recebimento" else "Data prevista do caixa", style = TextStyle(fontSize = 14.sp, color = Muted))
    ActionButton(formatDate(cashDate), !activity.busy, onClick = {
        activity.chooseDate(cashDate, onDate = { chosen ->
            cashDate = chosen
            paymentDateManual = chosen != eventDate
        })
    }, secondary = true)

    if (initial == null) {
        BasicText("Repetição", style = TextStyle(fontSize = 14.sp, color = Muted))
        ChoiceRow(listOf("Sem repetição" to !repeatMonthly, "Mensal" to repeatMonthly)) { index ->
            repeatMonthly = index == 1
            if (repeatMonthly && endMonth <= eventDate.substring(0, 7)) {
                endMonth = Dates.monthAtOffset(eventDate.substring(0, 7), 1)
            }
        }
        if (repeatMonthly) {
            val firstAllowed = Dates.monthAtOffset(eventDate.substring(0, 7), 1)
            val lastAllowed = Dates.monthAtOffset(eventDate.substring(0, 7), 35)
            ActionButton("Repetir mensalmente até ${monthLabel(endMonth)}", !activity.busy, onClick = {
                activity.chooseMonth(endMonth, firstAllowed, lastAllowed) { selected -> endMonth = selected }
            }, secondary = true)
            BasicText("Inclui o primeiro registro, até 36 meses. Dias inexistentes usam o último dia do mês.", style = TextStyle(fontSize = 12.sp, color = Muted))
        }
    }

    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton(if (activity.busy) "Salvando…" else "Salvar movimentação", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        if (title.isBlank()) {
            activity.showFormMessage("Informe a descrição.")
        } else if (amountMinor == null) {
            activity.showFormMessage("Informe um valor positivo com até dois centavos decimais.")
        } else {
            val realized = nature == Nature.REALIZED
            val movement = Movement(
                id = initial?.id ?: UUID.randomUUID().toString(),
                title = title.trim(), currency = initial?.currency ?: "BRL", direction = direction,
                moneyType = initial?.moneyType ?: MoneyType.DIGITAL, amountMinor = amountMinor, nature = nature,
                occurredOn = occurredDate,
                expectedOn = expectedDate,
                plannedSettlementOn = if (realized) null else cashDate,
                settledOn = if (realized) cashDate else null,
                occurredTime = initial?.occurredTime, settledTime = initial?.settledTime,
                cardId = initial?.cardId, projectId = projectId,
                paymentMethod = initial?.paymentMethod, flowKind = initial?.flowKind ?: FlowKind.EXTERNAL,
                displayOn = initial?.displayOn, accountId = initial?.accountId, categoryId = categoryId,
                recurrenceKey = initial?.recurrenceKey,
            )
            activity.saveMovement(movement, if (repeatMonthly && initial == null) endMonth else null)
        }
    })
    ActionButton("Cancelar", !activity.busy, activity::closeMovementEditor, secondary = true)
}

@Composable
private fun ChoiceRow(options: List<Pair<String, Boolean>>, onSelected: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { index, option ->
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (option.second) Accent else Surface)
                    .border(1.dp, if (option.second) Accent else Border, RoundedCornerShape(10.dp))
                    .clearAndSetSemantics {
                        contentDescription = option.first
                        role = Role.RadioButton
                        selected = option.second
                        onClick(label = "Selecionar ${option.first}") {
                            onSelected(index)
                            true
                        }
                    }
                    .clickable(onClickLabel = "Selecionar ${option.first}") { onSelected(index) }
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(option.first, style = TextStyle(fontSize = 13.sp, color = if (option.second) Color.White else Ink))
            }
        }
    }
}

@Composable
private fun ClassificationPicker(
    activity: MainActivity,
    categoryId: String?,
    projectId: String?,
    onSelected: (ClassificationChoice) -> Unit,
) {
    val choices = activity.classificationChoices()
    val selectedLabel = choices.firstOrNull { it.categoryId == categoryId && it.projectId == projectId }?.label ?: "Sem categoria"
    ActionButton("Categoria · $selectedLabel", !activity.busy, onClick = {
        activity.chooseClassification(categoryId, projectId, onSelected)
    }, secondary = true)
}

private fun formatDate(value: String): String = Dates.formatBrazilianDate(value)
private fun monthLabel(value: String): String = LocalDate.parse("$value-01")
    .format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("pt-BR")))
private fun natureLabel(value: Nature): String = when (value) {
    Nature.REALIZED -> "Realizado"
    Nature.COMMITMENT -> "Compromisso"
    Nature.FORECAST -> "Previsão"
}

@Composable
private fun InputField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false,
) {
    val requester = remember { BringIntoViewRequester() }
    val preview = LocalFloatingInputPreview.current
    val previewOwner = remember { Any() }
    var isFocused by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(isFocused, imeVisible) {
        if (isFocused) {
            requester.bringIntoView()
            if (imeVisible) {
                kotlinx.coroutines.delay(300)
                requester.bringIntoView()
            }
        }
    }
    LaunchedEffect(isFocused, value, label, isPassword) {
        if (isFocused) preview.show(previewOwner, label, value, isPassword)
    }
    DisposableEffect(previewOwner) {
        onDispose { preview.clear(previewOwner) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(label, style = TextStyle(fontSize = 14.sp, color = Muted))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 16.sp, color = Ink),
            cursorBrush = SolidColor(Accent),
            visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(requester)
                .onFocusEvent { state -> isFocused = state.isFocused }
                .semantics { contentDescription = label }
                .border(1.dp, Border, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 16.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) BasicText(label, style = TextStyle(fontSize = 16.sp, color = Muted))
                    inner()
                }
            },
        )
    }
}

@Composable
private fun ActionButton(label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, secondary: Boolean = false) {
    val background = if (secondary) Surface else Accent
    val foreground = if (secondary) Ink else Color.White
    Box(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (enabled) background else Border)
            .border(1.dp, if (secondary) Border else background, RoundedCornerShape(10.dp))
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) onClick(label = label) { onClick(); true } else disabled()
            }
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = foreground))
    }
}

@Composable
private fun FilterActionButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
    onClick: () -> Unit,
) {
    val background = if (secondary) Surface else Accent
    val foreground = if (secondary) Ink else Color.White
    Box(
        modifier = modifier.clip(RoundedCornerShape(10.dp))
            .background(if (enabled) background else Border)
            .border(1.dp, if (secondary) Border else background, RoundedCornerShape(10.dp))
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) onClick(label = label) { onClick(); true } else disabled()
            }
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = foreground))
    }
}

private fun chooseMovementFilterOption(
    activity: MainActivity,
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
) {
    android.app.AlertDialog.Builder(activity)
        .setTitle(title)
        .setSingleChoiceItems(options.toTypedArray(), selectedIndex) { dialog, index ->
            onSelected(index)
            dialog.dismiss()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

@Composable
private fun <T> MovementFilterSelector(
    activity: MainActivity,
    title: String,
    options: List<Pair<String, T>>,
    selected: T,
    modifier: Modifier = Modifier,
    onSelected: (T) -> Unit,
) {
    val selectedIndex = options.indexOfFirst { it.second == selected }.coerceAtLeast(0)
    ActionButton(
        "$title · ${options.getOrNull(selectedIndex)?.first ?: "Todas"}",
        !activity.busy,
        onClick = {
            chooseMovementFilterOption(activity, title, options.map { it.first }, selectedIndex) { index ->
                if (index in options.indices) onSelected(options[index].second)
            }
        },
        secondary = true,
        modifier = modifier,
    )
}

private fun movementEntityOptions(
    book: org.json.JSONObject?,
    table: String,
    allLabel: String,
    missingLabel: String,
): List<Pair<String, MovementListSelection>> {
    val options = mutableListOf(
        allLabel to MovementListSelection.All,
        missingLabel to MovementListSelection.Missing,
    )
    val rows = book?.optJSONArray(table) ?: return options
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val id = row.optString("id").takeIf(String::isNotBlank) ?: continue
        val name = row.optString("name").takeIf(String::isNotBlank) ?: continue
        options += name to MovementListSelection.Id(id)
    }
    return options
}

private fun movementSourceOptions(): List<Pair<String, MovementListSource?>> = listOf(
    "Todas" to null,
    "Movimento simples" to MovementListSource.MOVEMENT,
    "Obrigação/parcela" to MovementListSource.OBLIGATION,
    "Pagamento" to MovementListSource.PAYMENT,
    "Reembolso" to MovementListSource.REFUND,
    "Transferência" to MovementListSource.TRANSFER,
    "Investimento" to MovementListSource.INVESTMENT,
    "Recorrência" to MovementListSource.RECURRENCE,
)

private fun movementClassOptions(): List<Pair<String, MovementListClass?>> = listOf(
    "Todas" to null,
    "Externo" to MovementListClass.EXTERNAL,
    "Transferência" to MovementListClass.TRANSFER,
    "Investimento" to MovementListClass.INVESTMENT,
    "Reembolso" to MovementListClass.REFUND,
)

private val Ink = Color(0xFF1B242A)
private val Muted = Color(0xFF5D6B73)
private val Accent = Color(0xFF246B57)
private val Border = Color(0xFFD5DED9)
private val Surface = Color(0xFFF3F7F4)
private val Notice = Color(0xFF8B3B24)
