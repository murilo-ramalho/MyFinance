package br.com.myfinance.kotlin

import android.app.DatePickerDialog
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import br.com.myfinance.kotlin.vault.BiometricKeyWrapper
import br.com.myfinance.kotlin.vault.VaultService
import br.com.myfinance.kotlin.compatibility.LegacyBookBackup
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.SettlementMethod
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.queries.MovementListQueries
import br.com.myfinance.kotlin.queries.MovementListRow
import br.com.myfinance.kotlin.queries.BookOperationQueries
import br.com.myfinance.kotlin.queries.OpenObligationRow
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookProjectQueries
import br.com.myfinance.kotlin.queries.ProjectCashFlowSummary
import br.com.myfinance.kotlin.queries.BookStockQueries
import br.com.myfinance.kotlin.queries.StockPositionRow
import br.com.myfinance.domain.Dates
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Money
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.MonthSummary
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.LocalDate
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
    internal var movementCount by mutableStateOf(0)
        private set
    internal var accountCount by mutableStateOf(0)
    internal var bookSnapshot by mutableStateOf<org.json.JSONObject?>(null)
        private set
    internal var movementMonth by mutableStateOf(currentMonth())
        private set
    internal var movementRows by mutableStateOf<List<MovementListRow>>(emptyList())
        private set
    internal var projectedMonths by mutableStateOf<List<MonthSummary>>(emptyList())
        private set
    internal var cashAccounts by mutableStateOf<List<CashAccountRow>>(emptyList())
        private set
    internal var openObligations by mutableStateOf<List<OpenObligationRow>>(emptyList())
        private set
    internal var projectCashFlows by mutableStateOf<Map<String, ProjectCashFlowSummary>>(emptyMap())
        private set
    internal var stockPositions by mutableStateOf<List<StockPositionRow>>(emptyList())
        private set
    internal var selectedTab by mutableStateOf("home")
        private set
    internal var movementEditorOpen by mutableStateOf(false)
        private set
    internal var accountEditorOpen by mutableStateOf(false)
        private set
    internal var projectEditorOpen by mutableStateOf(false)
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
    internal var operationEditorOpen by mutableStateOf(false)
        private set
    internal var settlementEditorOpen by mutableStateOf(false)
        private set
    internal var selectedObligation by mutableStateOf<OpenObligationRow?>(null)
        private set
    internal var selectedReserve by mutableStateOf<org.json.JSONObject?>(null)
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
    private var pendingEncryptedBackup: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    internal fun chooseDate(value: String, onDate: (String) -> Unit, maximum: String? = null) {
        val initial = try { LocalDate.parse(value) } catch (_: Exception) { LocalDate.now(ZoneId.systemDefault()) }
        DatePickerDialog(this, { _, year, month, day ->
            onDate(String.format(Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day))
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
            maximum?.let { datePicker.maxDate = LocalDate.parse(it).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }
            show()
        }
    }

    internal fun chooseMonth(value: String, minimum: String, maximum: String, onMonth: (String) -> Unit) {
        val initial = try { LocalDate.parse("$value-01") } catch (_: Exception) { LocalDate.now(ZoneId.systemDefault()).withDayOfMonth(1) }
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
            message = "A edição de ocorrências vinculadas a uma série ainda está sendo migrada."
            return
        }
        selectedMovement = movement
        selectedTab = "movements"
        movementEditorOpen = true
        message = ""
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

    internal fun openProjectEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        projectEditorOpen = true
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

    internal fun openOperationEditor() {
        selectedTab = "organize"
        closeManagementEditors()
        operationEditorOpen = true
        message = ""
    }

    internal fun openSettlementEditor(obligation: OpenObligationRow) {
        selectedTab = "organize"
        closeManagementEditors()
        selectedObligation = obligation
        settlementEditorOpen = true
        message = ""
    }

    internal fun closeManagementEditors() {
        accountEditorOpen = false
        projectEditorOpen = false
        stockItemEditorOpen = false
        stockPurchaseEditorOpen = false
        stockUseEditorOpen = false
        productionCostEditorOpen = false
        transferEditorOpen = false
        reserveEditorOpen = false
        operationEditorOpen = false
        settlementEditorOpen = false
        selectedReserve = null
        selectedStockItem = null
        selectedObligation = null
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

    internal fun saveProject(input: ProjectInput) = persistBookMutation("Projeto salvo.") { active, context ->
        active.saveProject(input, context)
    }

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

    internal fun saveSettlement(input: SettlementInput) = persistBookMutation("Pagamento registrado.", input.settledOn) { active, context ->
        active.settlePayment(input, context)
    }

    private fun persistBookMutation(
        success: String,
        focusDate: String? = null,
        action: (VaultService.VaultSession, CommandContext) -> org.json.JSONObject,
    ) {
        if (busy) return
        val active = session ?: return
        val context = CommandContext(
            requestId = UUID.randomUUID().toString(),
            today = LocalDate.now(ZoneId.systemDefault()).toString(),
            recordedAt = UTC_MILLIS.format(Instant.now()),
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
                    val day = LocalDate.now(ZoneId.systemDefault()).toString()
                    createBackupPicker?.launch("myfinance-backup-$day.cofrebackup")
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
        val today = LocalDate.now(ZoneId.systemDefault()).toString()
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
            movementRows = emptyList(); projectedMonths = emptyList(); cashAccounts = emptyList(); openObligations = emptyList(); movementEditorOpen = false; selectedMovement = null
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
        movementMonth = currentMonth()
        publishBookSnapshot(snapshot)
        selectedTab = "home"
        busy = false
        message = ""
    }

    private fun currentMonth(): String = LocalDate.now(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT))
    private fun monthStart(month: String): LocalDate = LocalDate.parse("$month-01")

    private fun publishBookSnapshot(snapshot: org.json.JSONObject) {
        bookSnapshot = snapshot
        movementRows = MovementListQueries.forMonth(snapshot, movementMonth)
        movementCount = MovementListQueries.totalCount(snapshot)
        accountCount = snapshot.getJSONArray("accounts").length()
        val today = LocalDate.now(ZoneId.systemDefault()).toString()
        val through = Dates.monthAtOffset(today.substring(0, 7), 1)
        projectedMonths = BookFinancialQueries.projectCashMonths(snapshot, today, through)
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
            projectId to BookProjectQueries.cashFlow(snapshot, projectId)
        }
        stockPositions = BookStockQueries.positions(snapshot)
    }

    companion object {
        private const val MAX_BACKUP_FILE_BYTES = 20 * 1024 * 1024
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

    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BasicText("myFinance", style = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Ink))
        BasicText("Android local · sem conta online", style = TextStyle(fontSize = 14.sp, color = Muted))

        val active = activity.session
        if (active != null) {
            Spacer(Modifier.height(10.dp))
            BasicText("Olá, ${active.username}", style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Livro iniciado em ${active.profileOpeningMonth}", style = TextStyle(color = Muted))
            BasicText("${activity.movementCount} movimentações · ${activity.accountCount} contas", style = TextStyle(color = Ink))
            NavigationTabs(activity)
            if (activity.movementEditorOpen) {
                MovementEditor(activity, activity.selectedMovement)
            } else if (activity.projectEditorOpen) {
                ProjectEditor(activity)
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
                OperationEditor(activity)
            } else if (activity.settlementEditorOpen) {
                SettlementEditor(activity, activity.selectedObligation)
            } else when (activity.selectedTab) {
                "home" -> HomeContent(activity)
                "organize" -> OrganizerContent(activity)
                "views" -> ViewsContent(activity)
                "movements" -> {
                BasicText("Movimentações", style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Ink))
                ActionButton("＋ Nova movimentação", !activity.busy, activity::openNewMovement)
                MonthNavigation(activity)
                if (activity.movementRows.isEmpty()) {
                    BasicText("Nenhuma movimentação neste mês.", style = TextStyle(color = Muted))
                }
                for (row in activity.movementRows) {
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
                        } else if (row.movement.recurrenceKey != null) {
                            BasicText("Ocorrência de uma série; a edição da série ainda está sendo migrada.", style = TextStyle(fontSize = 12.sp, color = Muted))
                        } else if (row.operationId != null || row.obligationId != null) {
                            BasicText("Registro derivado; a ação na origem ainda está sendo migrada.", style = TextStyle(fontSize = 12.sp, color = Muted))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                }
                else -> Unit
            }
            if (activity.selectedTab == "profile" && showBackupExport) {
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

@Composable
private fun NavigationTabs(activity: MainActivity) {
    val tabs = listOf("home" to "Início", "movements" to "Mov.", "views" to "Visões", "organize" to "Organizar", "profile" to "Perfil")
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        tabs.forEach { (key, label) ->
            val selected = activity.selectedTab == key
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (selected) Accent else Surface)
                    .clickable { activity.selectTab(key) }.padding(vertical = 10.dp, horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(label, style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (selected) Color.White else Ink))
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
    ActionButton("＋ Criar operação parcelada", !activity.busy && activity.cashAccounts.isNotEmpty(), activity::openOperationEditor)
    ActionButton("＋ Cadastrar conta", !activity.busy, activity::openAccountEditor)
    ActionButton("Registrar transferência", !activity.busy && (book?.getJSONArray("accounts")?.length() ?: 0) >= 2, activity::openTransferEditor)
    ActionButton("＋ Criar reserva", !activity.busy, onClick = { activity.openReserveEditor() })
    ActionButton("＋ Criar projeto", !activity.busy, activity::openProjectEditor)
    if (book == null) return

    BasicText("Parcelas em aberto", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    if (activity.openObligations.isEmpty()) BasicText("Nenhuma parcela em aberto.", style = TextStyle(color = Muted))
    activity.openObligations.forEach { row ->
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(row.operationTitle, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink))
            BasicText("Parcela ${row.position}/${row.installmentCount} · vencimento ${formatDate(row.dueOn)}",
                style = TextStyle(fontSize = 12.sp, color = Muted))
            BasicText("Em aberto · ${Money.formatBrl(row.remainingMinor)}${if (row.paidMinor > 0) " de ${Money.formatBrl(row.amountMinor)}" else ""}",
                style = TextStyle(fontSize = 13.sp, color = Ink))
            ActionButton("Registrar pagamento", !activity.busy, onClick = { activity.openSettlementEditor(row) }, secondary = true)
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
    val today = LocalDate.now(ZoneId.systemDefault()).toString()
    for (index in 0 until projects.length()) {
        val project = projects.getJSONObject(index)
        val projectId = project.getString("id")
        val effectiveFrom = if (project.has("effectiveFrom") && !project.isNull("effectiveFrom")) project.getString("effectiveFrom") else null
        val closedOn = if (project.has("closedOn") && !project.isNull("closedOn")) project.getString("closedOn") else null
        val flow = activity.projectCashFlows[projectId]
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
private fun ProjectEditor(activity: MainActivity) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    val today = LocalDate.now(ZoneId.systemDefault()).toString()
    var effectiveFrom by remember { mutableStateOf(today) }
    BasicText("Novo projeto", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Nome do projeto", name, { name = it; activity.showFormMessage("") })
    InputField("Descrição", description, { description = it })
    ActionButton("Início da vigência · ${formatDate(effectiveFrom)}", !activity.busy, onClick = {
        activity.chooseDate(effectiveFrom, onDate = { effectiveFrom = it })
    }, secondary = true)
    BasicText("O projeto organiza receitas e despesas já registradas. Criá-lo não altera o caixa.", style = TextStyle(fontSize = 12.sp, color = Muted))
    if (activity.message.isNotBlank()) BasicText(activity.message, style = TextStyle(fontSize = 14.sp, color = Notice))
    ActionButton("Salvar projeto", !activity.busy, onClick = {
        if (name.isBlank()) activity.showFormMessage("Informe o nome do projeto.")
        else if (description.isBlank()) activity.showFormMessage("Informe a descrição do projeto.")
        else activity.saveProject(ProjectInput(UUID.randomUUID().toString(), name.trim(), description.trim(), effectiveFrom))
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
    val today = LocalDate.now(ZoneId.systemDefault()).toString()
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
    val today = LocalDate.now(ZoneId.systemDefault()).toString()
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
    val today = LocalDate.now(ZoneId.systemDefault()).toString()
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
    var date by remember { mutableStateOf(LocalDate.now(ZoneId.systemDefault()).toString()) }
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
        activity.chooseDate(date, { date = it }, LocalDate.now(ZoneId.systemDefault()).toString())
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
private fun OperationEditor(activity: MainActivity) {
    val accounts = activity.cashAccounts
    if (accounts.isEmpty()) {
        BasicText("Cadastre uma conta de caixa antes de criar uma operação.", style = TextStyle(color = Muted))
        ActionButton("Cadastrar conta", !activity.busy, activity::openAccountEditor)
        ActionButton("Cancelar", !activity.busy, activity::closeManagementEditors, secondary = true)
        return
    }

    val today = LocalDate.now(ZoneId.systemDefault()).toString()
    val accountOptions = accounts.map { it.name to it.id }
    var title by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf(Direction.EXPENSE) }
    var nature by remember { mutableStateOf(Nature.COMMITMENT) }
    var accountId by remember { mutableStateOf(accounts.first().id) }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var projectId by remember { mutableStateOf<String?>(null) }
    var occurredOn by remember { mutableStateOf<String?>(null) }
    var expectedOn by remember { mutableStateOf<String?>(null) }
    var dueOn by remember { mutableStateOf(today) }
    var installmentCount by remember { mutableStateOf("1") }
    var shortMonthPolicy by remember { mutableStateOf(ShortMonthPolicy.LAST_DAY) }
    val accountName = accounts.firstOrNull { it.id == accountId }?.name ?: "Selecionar conta"

    BasicText("Nova operação parcelada", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink))
    InputField("Descrição", title, { title = it; activity.showFormMessage("") })
    InputField("Valor total em reais", amount, { amount = it }, KeyboardType.Decimal)
    BasicText("Tipo", style = TextStyle(fontSize = 14.sp, color = Muted))
    ChoiceRow(listOf("Saída" to (direction == Direction.EXPENSE), "Entrada" to (direction == Direction.INCOME))) { index ->
        direction = if (index == 0) Direction.EXPENSE else Direction.INCOME
    }
    BasicText("Estado", style = TextStyle(fontSize = 14.sp, color = Muted))
    ChoiceRow(listOf("Compromisso" to (nature == Nature.COMMITMENT), "Previsão" to (nature == Nature.FORECAST))) { index ->
        nature = if (index == 0) Nature.COMMITMENT else Nature.FORECAST
    }
    ActionButton("Conta de caixa · $accountName", !activity.busy, onClick = {
        activity.chooseAccount("Conta da operação", accountOptions, accountId) { selected -> selected?.let { accountId = it } }
    }, secondary = true)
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
    ActionButton("Salvar operação", !activity.busy, onClick = {
        val amountMinor = Money.parseBrlToMinor(amount)
        val count = installmentCount.trim().toIntOrNull()
        when {
            title.isBlank() -> activity.showFormMessage("Informe a descrição da operação.")
            amountMinor == null -> activity.showFormMessage("Informe um valor total positivo em reais.")
            count == null || count !in 1..1200 -> activity.showFormMessage("Informe de 1 a 1.200 parcelas.")
            else -> activity.saveOperation(OperationInput(
                id = UUID.randomUUID().toString(), title = title.trim(), direction = direction, amountMinor = amountMinor,
                nature = nature, occurredOn = occurredOn, expectedOn = expectedOn, accountId = accountId,
                categoryId = categoryId, projectId = projectId, cardId = null, dueOn = dueOn,
                installmentCount = count, shortMonthPolicy = shortMonthPolicy,
            ))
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

    val today = LocalDate.now(ZoneId.systemDefault()).toString()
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
        mutableStateOf(initial?.occurredOn ?: if (initial == null) LocalDate.now(ZoneId.systemDefault()).toString() else null)
    }
    var expectedDate by remember(initial?.id) { mutableStateOf(initial?.expectedOn) }
    val eventDate = occurredDate ?: expectedDate ?: LocalDate.now(ZoneId.systemDefault()).toString()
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
                    .clickable { onSelected(index) }.padding(horizontal = 8.dp, vertical = 12.dp),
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
    val scope = rememberCoroutineScope()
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
                .onFocusEvent { state -> if (state.isFocused) scope.launch { requester.bringIntoView() } }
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
private fun ActionButton(label: String, enabled: Boolean, onClick: () -> Unit, secondary: Boolean = false) {
    val background = if (secondary) Surface else Accent
    val foreground = if (secondary) Ink else Color.White
    Box(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (enabled) background else Border)
            .border(1.dp, if (secondary) Border else background, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = foreground))
    }
}

private val Ink = Color(0xFF1B242A)
private val Muted = Color(0xFF5D6B73)
private val Accent = Color(0xFF246B57)
private val Border = Color(0xFFD5DED9)
private val Surface = Color(0xFFF3F7F4)
private val Notice = Color(0xFF8B3B24)
