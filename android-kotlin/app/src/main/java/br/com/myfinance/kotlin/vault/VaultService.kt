package br.com.myfinance.kotlin.vault

import android.content.Context
import br.com.myfinance.kotlin.BookStructureChecks
import br.com.myfinance.kotlin.commands.BookCommandService
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.OperationConfirmationInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.ProjectEditInput
import br.com.myfinance.kotlin.commands.BudgetInput
import br.com.myfinance.kotlin.commands.InvestmentAssetInput
import br.com.myfinance.kotlin.commands.InvestmentTradeInput
import br.com.myfinance.kotlin.commands.InvestmentDividendInput
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.CategoryInput
import br.com.myfinance.kotlin.commands.CardInput
import br.com.myfinance.kotlin.commands.AcquisitionPlanInput
import br.com.myfinance.kotlin.commands.ToolInput
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.InvoicePaymentInput
import br.com.myfinance.kotlin.commands.RefundInput
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.compatibility.LegacyBookBackup
import br.com.myfinance.kotlin.compatibility.LegacyEnvelope
import br.com.myfinance.kotlin.persistence.EmptyBookFactory
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONObject
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.kotlin.commands.RecurrenceScope
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Owns profile creation, password envelope handling, pending-book recovery and live SQLCipher sessions. */
class VaultService(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
    private val pendingFile = File(appContext.filesDir, PENDING_BOOK_NAME)
    private val profilePayloadCodec = ProfilePayloadCodec()

    fun hasProfile(): Boolean = preferences.contains(PROFILE_ENVELOPE)
    fun hasBiometricEnvelope(): Boolean = preferences.contains(BIOMETRIC_ENVELOPE)
    fun biometricEnvelope(): String? = preferences.getString(BIOMETRIC_ENVELOPE, null)
    fun saveBiometricEnvelope(value: String) {
        check(preferences.edit().putString(BIOMETRIC_ENVELOPE, value).commit()) { "Não foi possível salvar a proteção biométrica." }
    }
    fun clearBiometricEnvelope() {
        check(preferences.edit().remove(BIOMETRIC_ENVELOPE).commit()) { "Não foi possível remover a proteção biométrica." }
    }

    /** Creates a new empty profile; the database is verified before profile material is saved. */
    fun createProfile(username: String, password: CharArray, openingMonth: String, todayMonth: String): VaultSession =
        createProfileWithBook(username, password, openingMonth, todayMonth) { EmptyBookFactory.create(openingMonth) }

    /** Creates a new local profile from a fully validated legacy backup; existing profiles are never overwritten. */
    fun createProfileFromBackup(username: String, password: CharArray, todayMonth: String, importedBook: JSONObject): VaultSession {
        val detachedBook = try { JSONObject(importedBook.toString()) } catch (_: Exception) {
            password.fill('\u0000')
            throw IllegalArgumentException("O backup não contém um livro válido.")
        }
        val openingMonth = try { detachedBook.getString("openingMonth") } catch (_: Exception) {
            password.fill('\u0000')
            throw IllegalArgumentException("O backup não contém um mês inicial válido.")
        }
        return createProfileWithBook(username, password, openingMonth, todayMonth) { detachedBook }
    }

    private fun createProfileWithBook(
        username: String,
        password: CharArray,
        openingMonth: String,
        todayMonth: String,
        initialBook: () -> JSONObject,
    ): VaultSession {
        var transferred = false
        var key: ByteArray? = null
        var store: SqlCipherBookDatabase? = null
        try {
            validateMonth(openingMonth); validateMonth(todayMonth)
            require(openingMonth <= todayMonth) { "O mês inicial não pode estar no futuro." }
            val cleanName = validateUsername(username)
            require(password.size >= 12) { "Use pelo menos 12 caracteres na senha local." }
            check(!hasProfile()) { "Já existe um perfil local. Desbloqueie-o ou restaure um backup." }
            check(!appContext.getDatabasePath(SqlCipherBookDatabase.DATABASE_NAME).exists()) {
                "Existe um banco local sem perfil recuperável. O arquivo foi mantido intacto."
            }

            val book = initialBook()
            require(book.getString("openingMonth") == openingMonth) { "O mês inicial do livro não corresponde ao perfil." }
            BookStructureChecks.check(book)
            BookFinancialQueries.assertSafeAmounts(book, monthEnd(todayMonth))

            key = ByteArray(32).also(SecureRandom()::nextBytes)
            verifySqlCipherCapability(key)

            // Keep an authenticated encrypted copy so a process interruption during first commit can recover.
            val localPassword = rawKeyPassword(key)
            val pendingEnvelope = LegacyBookBackup.encrypt(JSONObject(book.toString()), localPassword)
            writePendingAtomically(pendingEnvelope)

            val payload = profilePayloadCodec.encode(key, cleanName, openingMonth)
            val wrapped = LegacyEnvelope.seal(payload, "device-key", password)
            check(preferences.edit().putString(PROFILE_ENVELOPE, wrapped).remove(BIOMETRIC_ENVELOPE).commit()) {
                "Não foi possível salvar o perfil local."
            }

            store = SqlCipherBookDatabase.open(appContext, key)
            check(store.currentRevision() == null)
            store.restoreBook(book, null)
            val committed = store.loadBook() ?: throw IOException("O primeiro livro não foi confirmado.")
            check(sameJson(committed, book))
            removePending()

            val session = VaultSession(cleanName, openingMonth, key, store)
            transferred = true
            return session
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: IllegalStateException) {
            throw error
        } catch (_: Exception) {
            throw IOException("Não foi possível criar o perfil local. O aplicativo anterior e seus dados não foram acessados.")
        } finally {
            password.fill('\u0000')
            if (!transferred) {
                try { store?.close() } catch (_: Exception) { }
                key?.fill(0)
            }
        }
    }

    fun unlock(password: CharArray, todayMonth: String): VaultSession {
        var payload: ByteArray? = null
        var material: ProfileMaterial? = null
        try {
            validateMonth(todayMonth)
            val wrapped = preferences.getString(PROFILE_ENVELOPE, null)
                ?: throw IOException("Nenhum perfil local foi encontrado.")
            payload = LegacyEnvelope.open(wrapped, "device-key", password)
            material = profilePayloadCodec.decode(payload)
            payload.fill(0); payload = null
            return openMaterial(material, todayMonth).also { material = null }
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: IOException) {
            throw error
        } catch (_: Exception) {
            throw IOException("Não foi possível abrir o cofre. Confira a senha local ou restaure um backup válido.")
        } finally {
            password.fill('\u0000')
            payload?.fill(0)
            material?.key?.fill(0)
        }
    }

    /** Used only after an auth-per-use Android Keystore Cipher has successfully unwrapped this payload. */
    fun unlockFromBiometricPayload(payload: ByteArray, todayMonth: String): VaultSession {
        var material: ProfileMaterial? = null
        try {
            validateMonth(todayMonth)
            material = profilePayloadCodec.decode(payload)
            return openMaterial(material, todayMonth).also { material = null }
        } catch (error: IOException) {
            throw error
        } catch (_: Exception) {
            throw IOException("A biometria não abriu o cofre. Use a senha local para continuar.")
        } finally {
            payload.fill(0)
            material?.key?.fill(0)
        }
    }

    fun changePassword(session: VaultSession, currentPassword: CharArray, nextPassword: CharArray) {
        var oldPayload: ByteArray? = null
        val replacementPayload = session.profilePayloadCopy()
        try {
            require(nextPassword.size >= 12) { "Use pelo menos 12 caracteres na senha local." }
            val wrapped = preferences.getString(PROFILE_ENVELOPE, null) ?: throw IOException("Perfil indisponível.")
            oldPayload = LegacyEnvelope.open(wrapped, "device-key", currentPassword)
            check(oldPayload.contentEquals(replacementPayload)) { "A senha atual não corresponde ao perfil aberto." }
            val replacement = LegacyEnvelope.seal(replacementPayload.copyOf(), "device-key", nextPassword)
            check(preferences.edit().putString(PROFILE_ENVELOPE, replacement).commit()) { "Não foi possível atualizar a senha local." }
        } finally {
            currentPassword.fill('\u0000'); nextPassword.fill('\u0000')
            oldPayload?.fill(0); replacementPayload.fill(0)
        }
    }

    private fun openMaterial(material: ProfileMaterial, todayMonth: String): VaultSession {
        var store: SqlCipherBookDatabase? = null
        try {
            validateMonth(material.openingMonth)
            store = SqlCipherBookDatabase.open(appContext, material.key)
            var book = store.loadBook()
            if (book == null) {
                if (!pendingFile.isFile) throw IOException("O cofre não contém um livro inicial recuperável.")
                val pending = pendingFile.readText(StandardCharsets.UTF_8)
                val keyPassword = rawKeyPassword(material.key)
                val recovered = LegacyBookBackup.decrypt(pending, keyPassword)
                BookStructureChecks.check(recovered)
                BookFinancialQueries.assertSafeAmounts(recovered, monthEnd(todayMonth))
                store.restoreBook(recovered, null)
                book = store.loadBook() ?: throw IOException("A recuperação do livro não foi confirmada.")
                check(sameJson(book, recovered))
            }
            BookStructureChecks.check(book)
            BookFinancialQueries.assertSafeAmounts(book, monthEnd(todayMonth))
            validateMonth(book.getString("openingMonth"))
            if (book.getString("openingMonth") > todayMonth) throw IOException("A abertura do livro está no futuro. Confira a data do aparelho.")
            removePending()
            val session = VaultSession(material.username, material.openingMonth, material.key, store)
            store = null; material.key = byteArrayOf()
            return session
        } catch (error: IOException) {
            throw error
        } catch (_: Exception) {
            throw IOException("Não foi possível abrir ou validar o cofre. Nenhum banco em texto puro foi usado.")
        } finally {
            try { store?.close() } catch (_: Exception) { }
            if (store != null) material.key.fill(0)
        }
    }

    private fun verifySqlCipherCapability(key: ByteArray) {
        val file = File(appContext.cacheDir, "myfinance-capability-${java.util.UUID.randomUUID()}.db")
        try {
            SqlCipherBookDatabase.open(file, key).use { check(it.loadBook() == null) }
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    private fun writePendingAtomically(contents: String) {
        val temporary = File(appContext.filesDir, "$PENDING_BOOK_NAME.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(contents.toByteArray(StandardCharsets.UTF_8))
                stream.fd.sync()
            }
            if (!temporary.renameTo(pendingFile)) throw IOException("Não foi possível preparar a recuperação do perfil.")
        } finally { if (temporary.exists()) temporary.delete() }
    }

    private fun removePending() {
        if (pendingFile.exists()) try { pendingFile.delete() } catch (_: Exception) { }
    }

    private fun sameJson(left: Any?, right: Any?): Boolean = when {
        left is JSONObject && right is JSONObject -> {
            val leftKeys = left.keys().asSequence().toSet(); val rightKeys = right.keys().asSequence().toSet()
            leftKeys == rightKeys && leftKeys.all { sameJson(left.get(it), right.get(it)) }
        }
        left is org.json.JSONArray && right is org.json.JSONArray -> left.length() == right.length() &&
            (0 until left.length()).all { sameJson(left.get(it), right.get(it)) }
        left is Number && right is Number -> java.math.BigDecimal(left.toString()).compareTo(java.math.BigDecimal(right.toString())) == 0
        else -> left == right
    }

    private fun rawKeyPassword(key: ByteArray): CharArray {
        require(key.size == 32)
        val hex = "0123456789abcdef"
        return CharArray(64) { index ->
            val value = key[index / 2].toInt() and 0xff
            hex[if (index % 2 == 0) value ushr 4 else value and 0x0f]
        }
    }

    private fun validateUsername(input: String): String {
        val value = input.trim()
        require(value.isNotEmpty() && value.codePointCount(0, value.length) <= 50 && value.none { it.code < 32 || it.code in 127..159 }) {
            "Informe um nome com até 50 caracteres."
        }
        return value
    }

    private fun validateMonth(month: String) {
        require(MONTH_PATTERN.matches(month) && month.substring(0, 4) != "0000") { "Mês inicial inválido." }
        try { LocalDate.parse("$month-01", MONTH_DATE_FORMAT) } catch (_: Exception) { throw IllegalArgumentException("Mês inicial inválido.") }
    }

    private fun monthEnd(month: String): String = YearMonth.parse(month).atEndOfMonth().toString()

    private data class ProfileMaterial(val username: String, val openingMonth: String, var key: ByteArray)

    private inner class ProfilePayloadCodec {
        private val magic = byteArrayOf('M'.code.toByte(), 'F'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())

        fun encode(key: ByteArray, username: String, openingMonth: String): ByteArray {
            require(key.size == 32)
            val name = username.toByteArray(StandardCharsets.UTF_8)
            require(name.isNotEmpty() && name.size <= 200)
            val month = openingMonth.toByteArray(StandardCharsets.US_ASCII)
            require(month.size == 7)
            return try {
                ByteBuffer.allocate(magic.size + 2 + name.size + month.size + key.size)
                    .put(magic).putShort(name.size.toShort()).put(name).put(month).put(key).array()
            } finally { name.fill(0); month.fill(0) }
        }

        fun decode(payload: ByteArray): ProfileMaterial {
            require(payload.size in (magic.size + 2 + 1 + 7 + 32)..(magic.size + 2 + 200 + 7 + 32))
            val buffer = ByteBuffer.wrap(payload)
            val header = ByteArray(magic.size); buffer.get(header)
            try { require(header.contentEquals(magic)) } finally { header.fill(0) }
            val nameLength = buffer.short.toInt() and 0xffff
            require(nameLength in 1..200 && buffer.remaining() == nameLength + 7 + 32)
            val nameBytes = ByteArray(nameLength); buffer.get(nameBytes)
            val username = try {
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(nameBytes)).toString()
            } finally { nameBytes.fill(0) }
            val monthBytes = ByteArray(7); buffer.get(monthBytes)
            val openingMonth = try { String(monthBytes, StandardCharsets.US_ASCII) } finally { monthBytes.fill(0) }
            validateMonth(openingMonth)
            val key = ByteArray(32); buffer.get(key)
            try { validateUsername(username) } catch (_: Exception) { key.fill(0); throw IllegalArgumentException("Perfil local inválido.") }
            return ProfileMaterial(username, openingMonth, key)
        }
    }

    inner class VaultSession internal constructor(
        val username: String,
        val profileOpeningMonth: String,
        private val key: ByteArray,
        private val database: SqlCipherBookDatabase,
    ) : AutoCloseable {
        @Volatile private var live = true

        fun snapshot(): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return database.loadBook() ?: throw IOException("O cofre não contém um livro válido.")
        }

        /** Reauthenticates before exporting the validated book under its independent recovery password. */
        fun encryptBackup(localPassword: CharArray, recoveryPassword: CharArray): String {
            var expectedPayload: ByteArray? = null
            var authenticatedPayload: ByteArray? = null
            try {
                check(live) { "A sessão foi bloqueada." }
                require(!localPassword.contentEquals(recoveryPassword)) {
                    "A senha de recuperação deve ser diferente da senha local."
                }
                expectedPayload = profilePayloadCopy()
                val wrapped = preferences.getString(PROFILE_ENVELOPE, null)
                    ?: throw IOException("Perfil indisponível.")
                authenticatedPayload = LegacyEnvelope.open(wrapped, "device-key", localPassword)
                check(java.security.MessageDigest.isEqual(expectedPayload, authenticatedPayload)) {
                    "A senha local não corresponde ao perfil aberto."
                }
                return LegacyBookBackup.encrypt(snapshot(), recoveryPassword)
            } finally {
                localPassword.fill('\u0000'); recoveryPassword.fill('\u0000')
                expectedPayload?.fill(0); authenticatedPayload?.fill(0)
            }
        }

        fun saveMovement(movement: Movement, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveMovement(movement, context)
        }

        fun promoteMovement(movementId: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).promoteMovement(movementId, context)
        }

        fun saveAccount(account: AccountInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveAccount(account, context)
        }

        fun saveCategory(category: CategoryInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveCategory(category, context)
        }

        fun saveCard(card: CardInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveCard(card, context)
        }

        fun saveAcquisitionPlan(plan: AcquisitionPlanInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveAcquisitionPlan(plan, context)
        }

        fun convertPlan(planId: String, operation: OperationInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).convertPlan(planId, operation, context)
        }

        fun saveTool(tool: ToolInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveTool(tool, context)
        }

        fun recordToolUse(toolId: String, count: Long, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).recordToolUse(toolId, count, context)
        }

        fun setCushion(amountMinor: Long, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).setCushion(amountMinor, context)
        }

        fun setProfileName(name: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).setProfileName(name, context)
        }

        fun setPreferences(timeZone: String, horizon: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).setPreferences(timeZone, horizon, context)
        }

        fun importMovements(movements: List<Movement>, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).importMovements(movements, context)
        }

        fun saveProject(project: ProjectInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveProject(project, context)
        }

        fun editProject(project: ProjectEditInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).editProject(project, context)
        }

        fun saveBudget(budget: BudgetInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveBudget(budget, context)
        }

        fun saveInvestmentAsset(asset: InvestmentAssetInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveInvestmentAsset(asset, context)
        }

        fun recordInvestmentTrade(trade: InvestmentTradeInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).recordInvestmentTrade(trade, context)
        }

        fun saveInvestmentDividend(dividend: InvestmentDividendInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveInvestmentDividend(dividend, context)
        }

        fun closeProject(projectId: String, closedOn: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).closeProject(projectId, closedOn, context)
        }

        fun saveStockItem(item: StockItemInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveStockItem(item, context)
        }

        fun purchaseStock(operation: OperationInput, lot: StockLotInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).purchaseStock(operation, lot, context)
        }

        fun consumeStock(use: StockUseInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).consumeStock(use, context)
        }

        fun saveProductionCost(cost: ProductionCostInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveProductionCost(cost, context)
        }

        fun saveMovementSeries(movement: Movement, endMonth: String, ruleId: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveMovementSeries(movement, endMonth, ruleId, context)
        }

        fun saveRecurrenceException(exception: RecurrenceException, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveRecurrenceException(exception, context)
        }

        fun saveRecurrenceRule(rule: RecurrenceRule, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveRecurrenceRule(rule, context)
        }

        fun reviseRecurrence(ruleId: String, fromPosition: Long, amountMinor: Long, title: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).reviseRecurrence(ruleId, fromPosition, amountMinor, title, context)
        }

        fun completeRecurrence(ruleId: String, completedOn: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).completeRecurrence(ruleId, completedOn, context)
        }

        fun materializeRecurrenceOccurrence(ruleId: String, position: Long, through: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).materializeRecurrenceOccurrence(ruleId, position, through, context)
        }

        fun cancelSimpleRecurrence(ruleId: String, scope: RecurrenceScope, position: Long, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).cancelSimpleRecurrence(ruleId, scope, position, context)
        }

        fun cancelRecurrence(
            ruleId: String,
            scope: RecurrenceScope,
            position: Long,
            occurrenceOn: String?,
            legalReleaseConfirmed: Boolean,
            context: CommandContext,
        ): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).cancelRecurrence(ruleId, scope, position, occurrenceOn, legalReleaseConfirmed, context)
        }

        fun createOperation(operation: OperationInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).createOperation(operation, context)
        }

        fun editOperation(
            operationId: String,
            title: String,
            categoryId: String?,
            projectId: String?,
            occurredOn: String?,
            context: CommandContext,
        ): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).editOperation(operationId, title, categoryId, projectId, occurredOn, context)
        }

        fun reviseOperation(operation: OperationInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).reviseOperation(operation, context)
        }

        fun confirmOperation(operation: OperationConfirmationInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).confirmOperation(operation, context)
        }

        fun settlePayment(settlement: SettlementInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).settlePayment(settlement, context)
        }

        fun payInvoice(payment: InvoicePaymentInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).payInvoice(payment, context)
        }

        fun correctSettlement(settlement: SettlementInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).correctSettlement(settlement, context)
        }

        fun recordTransfer(transfer: TransferInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).recordTransfer(transfer, context)
        }

        fun saveReserve(reserve: ReserveInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).saveReserve(reserve, context)
        }

        fun requestRefund(refund: RefundInput, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).requestRefund(refund, context)
        }

        fun receiveRefund(refundId: String, receivedOn: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).receiveRefund(refundId, receivedOn, context)
        }

        fun cancelRefund(refundId: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).cancelRefund(refundId, context)
        }

        fun rescheduleObligation(obligationId: String, plannedOn: String, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).rescheduleObligation(obligationId, plannedOn, context)
        }

        fun waiveObligations(obligationIds: List<String>, legalReleaseConfirmed: Boolean, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).waiveObligations(obligationIds, legalReleaseConfirmed, context)
        }

        fun cancelOperation(operationId: String, legalReleaseConfirmed: Boolean, context: CommandContext): JSONObject {
            check(live) { "A sessão foi bloqueada." }
            return BookCommandService(database).cancelOperation(operationId, legalReleaseConfirmed, context)
        }

        fun profilePayloadCopy(): ByteArray {
            check(live) { "A sessão foi bloqueada." }
            return profilePayloadCodec.encode(key, username, profileOpeningMonth)
        }

        override fun close() {
            if (!live) return
            live = false
            try { database.close() } finally { key.fill(0) }
        }
    }

    companion object {
        private const val PREFERENCES_FILE = "myfinance-vault-v1"
        private const val PROFILE_ENVELOPE = "profile-envelope"
        private const val BIOMETRIC_ENVELOPE = "biometric-envelope"
        private const val PENDING_BOOK_NAME = "myfinance-initial-book.pending.mfb"
        private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
        private val MONTH_DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)
    }
}
