package br.com.myfinance.kotlin

import android.app.Activity
import android.database.sqlite.SQLiteDatabase as PlatformSQLiteDatabase
import android.os.Bundle
import android.widget.TextView
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Money
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.ExceptionAction
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import br.com.myfinance.domain.SafeSpendScenario
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.BookCommandService
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.OperationConfirmationInput
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.ProjectEditInput
import br.com.myfinance.kotlin.commands.BudgetInput
import br.com.myfinance.kotlin.commands.InvestmentAssetInput
import br.com.myfinance.kotlin.commands.InvestmentTradeInput
import br.com.myfinance.kotlin.commands.InvestmentTradeKind
import br.com.myfinance.kotlin.commands.InvestmentDividendInput
import br.com.myfinance.kotlin.commands.CategoryInput
import br.com.myfinance.kotlin.commands.CardInput
import br.com.myfinance.kotlin.commands.InvoicePaymentInput
import br.com.myfinance.kotlin.commands.AcquisitionPlanInput
import br.com.myfinance.kotlin.commands.ToolInput
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.RefundDestination
import br.com.myfinance.kotlin.commands.RefundInput
import br.com.myfinance.kotlin.commands.RefundStatus
import br.com.myfinance.kotlin.commands.RecurrenceScope
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.SettlementMethod
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.compatibility.LegacyBookBackup
import br.com.myfinance.kotlin.compatibility.LegacyEnvelope
import br.com.myfinance.kotlin.compatibility.MovementCsv
import br.com.myfinance.kotlin.persistence.EmptyBookFactory
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.persistence.requireSqlCipherVersion
import br.com.myfinance.kotlin.queries.BookMovementQueries
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookInvoiceQueries
import br.com.myfinance.kotlin.queries.BookOperationQueries
import br.com.myfinance.kotlin.queries.BookRecurrenceQueries
import br.com.myfinance.kotlin.queries.RecurrenceCancellationScope
import br.com.myfinance.kotlin.queries.BookProjectQueries
import br.com.myfinance.kotlin.queries.BookStockQueries
import br.com.myfinance.kotlin.queries.BookBudgetQueries
import br.com.myfinance.kotlin.queries.BookInvestmentQueries
import br.com.myfinance.kotlin.queries.BookSafeSpendQueries
import br.com.myfinance.kotlin.queries.BookToolQueries
import br.com.myfinance.kotlin.queries.MovementListFilter
import br.com.myfinance.kotlin.queries.MovementListQueries
import br.com.myfinance.kotlin.queries.MovementListSelection
import br.com.myfinance.kotlin.vault.BiometricKeyWrapper
import br.com.myfinance.kotlin.vault.VaultService
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/** Disposable synthetic proof, available only in the isolated debug build. */
class CipherProofActivity : Activity() {
    @Volatile private var proofStage = "startup"
        set(value) {
            field = value
            runOnUiThread { statusView?.text = "Prova sintética: $value" }
        }
    private var statusView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this)
        statusView = view
        view.text = "Prova sintética: startup"
        setContentView(view)
        Thread {
            val result = try { prove(); "SQLCIPHER_PROOF_PASSED" } catch (error: Throwable) {
                android.util.Log.e("MyFinanceProof", "Synthetic proof failed at $proofStage", error)
                val detail = error.toString().replace(Regex("\\s+"), "_").take(320)
                "SQLCIPHER_PROOF_FAILED_${proofStage}_DETAIL_$detail"
            }
            runOnUiThread { view.text = result }
        }.start()
    }

    private fun proveRecurrenceSaveIdempotency(
        session: VaultService.VaultSession,
        rule: RecurrenceRule,
        context: CommandContext,
    ): JSONObject {
        val created = session.saveRecurrenceRule(rule, context)
        val auditCount = created.getJSONArray("audit").length()
        check(session.saveRecurrenceRule(rule, context).getJSONArray("audit").length() == auditCount)
        val repeatContext = context.copy(
            requestId = "request-after-completion-rule-repeat", recordedAt = "2026-12-05T16:00:10.001Z",
        )
        val repeated = session.saveRecurrenceRule(rule, repeatContext)
        check(repeated.getJSONArray("audit").length() == auditCount + 1
            && repeated.getJSONArray("audit").getJSONObject(auditCount).getJSONArray("changes").length() == 0)
        val versioned = session.saveRecurrenceRule(
            rule.copy(version = rule.version + 1),
            repeatContext.copy(requestId = "request-after-completion-rule-version", recordedAt = "2026-12-05T16:00:10.002Z"),
        )
        val change = versioned.getJSONArray("audit").getJSONObject(auditCount + 1).getJSONArray("changes").getJSONObject(0)
        check(change.getString("table") == "recurrenceRules"
            && change.getJSONObject("before").getLong("version") == rule.version
            && change.getJSONObject("after").getLong("version") == rule.version + 1)
        val beforeConflict = versioned.toString()
        val conflictingRuleRejected = try {
            session.saveRecurrenceRule(
                rule.copy(version = rule.version + 1, amountMinor = rule.amountMinor + 1),
                repeatContext.copy(requestId = "request-after-completion-rule-conflict", recordedAt = "2026-12-05T16:00:10.003Z"),
            ); false
        } catch (_: IllegalArgumentException) { true }
        check(conflictingRuleRejected && session.snapshot().toString() == beforeConflict)

        val simpleMovement = Movement(
            id = "simple-recurrence-source-proof", title = "Conta simples de prova",
            direction = Direction.EXPENSE, moneyType = MoneyType.DIGITAL, amountMinor = 1000,
            nature = Nature.REALIZED, occurredOn = "2026-12-04", settledOn = "2026-12-05",
        )
        val simpleSeriesId = "simple-recurrence-rule-proof"
        session.saveMovementSeries(
            simpleMovement, "2027-01", simpleSeriesId,
            context.copy(requestId = "request-simple-recurrence-create-proof", recordedAt = "2026-12-05T16:00:10.004Z"),
        )
        val simpleRule = RecurrenceRule(
            id = simpleSeriesId, title = simpleMovement.title, version = 1,
            kind = RecurrenceKind.MONTHLY, anchorOn = "2026-12-04", interval = 1,
            endOn = null, count = 2, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            canceledFrom = null, contractual = false, amountMinor = simpleMovement.amountMinor,
            direction = simpleMovement.direction, accountId = null, categoryId = null, projectId = null,
            lastCompletedOn = null, completedCount = 0, conditionNote = null, simpleTemplate = simpleMovement,
        )
        val simpleBefore = session.snapshot()
        val repeatedSimple = session.saveRecurrenceRule(
            simpleRule, context.copy(requestId = "request-simple-recurrence-rule-replay", recordedAt = "2026-12-05T16:00:10.005Z"),
        )
        check(repeatedSimple.getJSONArray("audit").length() == simpleBefore.getJSONArray("audit").length() + 1
            && repeatedSimple.getJSONArray("audit").getJSONObject(repeatedSimple.getJSONArray("audit").length() - 1)
                .getJSONArray("changes").length() == 0)
        return versioned
    }

    private fun proveSimpleRecurrenceRuleReattachment(sqlCipherKey: ByteArray) {
        proofStage = "simple-recurrence-reattach-setup"
        val file = File.createTempFile("cipher-proof-simple-recurrence-", ".db", cacheDir)
        var database: SqlCipherBookDatabase? = null
        try {
            // createTempFile leaves an empty file; the production database opener correctly
            // rejects existing zero-byte databases as possible truncation/corruption.
            check(file.delete())
            proofStage = "simple-recurrence-reattach-open"
            val db = SqlCipherBookDatabase.open(file, sqlCipherKey)
            database = db
            proofStage = "simple-recurrence-reattach-empty-book"
            db.restoreBook(EmptyBookFactory.create("2026-12"), null)
            val service = BookCommandService(db)
            val movement = Movement(
                id = "simple-recurrence-reattach-source", title = "Registro para religar série",
                direction = Direction.EXPENSE, moneyType = MoneyType.DIGITAL, amountMinor = 1500,
                nature = Nature.REALIZED, occurredOn = "2026-12-04", settledOn = "2026-12-05",
            )
            val ruleId = "simple-recurrence-reattach-rule"
            proofStage = "simple-recurrence-reattach-create-source"
            val created = service.saveMovementSeries(
                movement, "2027-01", ruleId,
                CommandContext("request-simple-recurrence-source", "2026-12-05", "2026-12-05T16:00:20.000Z"),
            )
            val orphaned = JSONObject(created.toString()).put("recurrenceRules", JSONArray())
            proofStage = "simple-recurrence-reattach-orphan-fixture"
            db.restoreBook(orphaned, created.getJSONArray("audit").length())
            val source = db.loadBook()!!.getJSONArray("movements").getJSONObject(0)
            check(source.getString("recurrenceKey") == "$ruleId:0")

            val rule = RecurrenceRule(
                id = ruleId, title = movement.title, version = 1,
                kind = RecurrenceKind.MONTHLY, anchorOn = "2026-12-04", interval = 1,
                endOn = null, count = 2, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                canceledFrom = null, contractual = false, amountMinor = movement.amountMinor,
                direction = movement.direction, accountId = null, categoryId = null, projectId = null,
                lastCompletedOn = null, completedCount = 0, conditionNote = null, simpleTemplate = movement,
            )
            val context = CommandContext("request-simple-recurrence-rule-reattach", "2026-12-05", "2026-12-05T16:00:20.001Z")
            val before = db.loadBook()!!
            proofStage = "simple-recurrence-reattach-save-rule"
            val repaired = service.saveRecurrenceRule(rule, context)
            val ruleRow = repaired.getJSONArray("recurrenceRules").getJSONObject(0)
            val change = repaired.getJSONArray("audit").getJSONObject(repaired.getJSONArray("audit").length() - 1)
                .getJSONArray("changes").getJSONObject(0)
            check(ruleRow.getString("id") == ruleId && change.getString("table") == "recurrenceRules"
                && change.getString("id") == ruleId && change.get("before") == JSONObject.NULL
                && change.getJSONObject("after").getString("id") == ruleId
                && repaired.getJSONArray("audit").length() == before.getJSONArray("audit").length() + 1)
            val exactRetry = service.saveRecurrenceRule(rule, context)
            check(exactRetry.toString() == repaired.toString())
            val newRequestRetry = service.saveRecurrenceRule(
                rule, context.copy(requestId = "request-simple-recurrence-rule-replay", recordedAt = "2026-12-05T16:00:20.002Z"),
            )
            check(newRequestRetry.getJSONArray("audit").length() == repaired.getJSONArray("audit").length() + 1
                && newRequestRetry.getJSONArray("audit").getJSONObject(newRequestRetry.getJSONArray("audit").length() - 1)
                    .getJSONArray("changes").length() == 0)

            val beforeInvalid = db.loadBook()!!.toString()
            val invalidRule = rule.copy(
                id = "simple-recurrence-without-source",
                simpleTemplate = movement.copy(id = "missing-simple-recurrence-source"),
            )
            proofStage = "simple-recurrence-reattach-reject-invalid-source"
            val invalidRejected = try {
                service.saveRecurrenceRule(
                    invalidRule,
                    context.copy(requestId = "request-simple-recurrence-invalid-source", recordedAt = "2026-12-05T16:00:20.003Z"),
                ); false
            } catch (_: IllegalArgumentException) { true }
            check(invalidRejected && db.loadBook()!!.toString() == beforeInvalid)
        } finally {
            try { database?.close() } finally { SQLiteDatabase.deleteDatabase(file) }
        }
    }

    private fun proveV1MigrationRollback(sqlCipherKey: ByteArray, rawKey: ByteArray) {
        proofStage = "v1-rollback-setup"
        val file = File.createTempFile("cipher-proof-v1-failure-", ".db", cacheDir)
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun open(password: ByteArray): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, password, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        fun scalar(db: SQLiteDatabase, query: String): String = db.rawQuery(query, emptyArray()).use { cursor ->
            check(cursor.moveToFirst()); cursor.getString(0)
        }
        try {
            open(rawKey).use { db ->
                db.execSQL("CREATE TABLE categories (id TEXT PRIMARY KEY NOT NULL, payload TEXT NOT NULL)")
                db.execSQL("INSERT INTO categories VALUES (?, ?)", arrayOf<Any>("v1-collision", "\"preservar\""))
                db.execSQL("PRAGMA user_version = 0")
            }
            val beforeFailure = file.readBytes()
            proofStage = "v1-migration-failure"
            val rejected = try { SqlCipherBookDatabase.open(file, sqlCipherKey).close(); false } catch (_: IOException) { true }
            check(rejected && file.exists())
            proofStage = "v1-rollback-preserved"
            check(file.readBytes().contentEquals(beforeFailure))
            open(rawKey).use { db ->
                check(scalar(db, "PRAGMA user_version") == "0")
                check(scalar(db, "PRAGMA integrity_check") == "ok")
                check(scalar(db, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'") == "1")
                check(scalar(db, "SELECT payload FROM categories WHERE id = 'v1-collision'") == "\"preservar\"")
            }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun proveRecurrenceCancellationRollback(database: SqlCipherBookDatabase, file: File, rawKey: ByteArray) {
        proofStage = "recurrence-cancellation-rollback-setup"
        val existing = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val empty = JSONObject(existing.toString())
        for (table in BookStructureChecks.tableNames) empty.put(table, JSONArray())
        empty.put("baselineMovements", JSONArray()).put("requests", JSONArray()).put("audit", JSONArray())
        database.restoreBook(empty, database.currentRevision())
        val commands = BookCommandService(database)
        val ruleId = "atomic-series-cancel-proof"
        val movement = Movement(
            id = "atomic-series-cancel-source", title = "Fato sintético para rollback",
            direction = Direction.EXPENSE, moneyType = MoneyType.DIGITAL, amountMinor = 1000,
            nature = Nature.REALIZED, occurredOn = "2026-12-04", settledOn = "2026-12-05",
        )
        val template = JSONObject()
            .put("id", movement.id).put("title", movement.title).put("currency", "BRL")
            .put("direction", "expense").put("moneyType", "digital").put("amountMinor", 1000)
            .put("nature", "realized").put("occurredOn", movement.occurredOn)
            .put("expectedOn", JSONObject.NULL).put("plannedSettlementOn", JSONObject.NULL)
            .put("settledOn", movement.settledOn).put("occurredTime", JSONObject.NULL)
            .put("settledTime", JSONObject.NULL).put("cardId", JSONObject.NULL)
            .put("projectId", JSONObject.NULL).put("flowKind", JSONObject.NULL)
            .put("displayOn", JSONObject.NULL).put("accountId", JSONObject.NULL)
            .put("categoryId", JSONObject.NULL).put("recurrenceKey", JSONObject.NULL)
        val fixtureRule = JSONObject()
            .put("id", ruleId).put("title", movement.title).put("version", 1)
            .put("kind", "monthly").put("anchorOn", movement.occurredOn).put("interval", 1)
            .put("endOn", JSONObject.NULL).put("count", 2).put("shortMonthPolicy", "last-day")
            .put("canceledFrom", JSONObject.NULL).put("contractual", false).put("amountMinor", 1000)
            .put("direction", "expense").put("accountId", JSONObject.NULL)
            .put("categoryId", JSONObject.NULL).put("projectId", JSONObject.NULL)
            .put("lastCompletedOn", JSONObject.NULL).put("completedCount", 0)
            .put("conditionNote", JSONObject.NULL).put("simpleTemplate", template)
        val projectedSeries = JSONObject(empty.toString())
        projectedSeries.getJSONArray("recurrenceRules").put(fixtureRule)
        projectedSeries.getJSONArray("movements").put(JSONObject(template.toString()).put("recurrenceKey", "$ruleId:0"))
        BookStructureChecks.check(projectedSeries)
        val created = commands.saveMovementSeries(
            movement, "2027-01", ruleId,
            CommandContext("request-atomic-series-create-proof", "2026-12-05", "2026-12-05T16:16:00.000Z"),
        )
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val exceptionId = "$ruleId:exception:1"
        val seriesFlows = BookMovementQueries.cashFlows(before, "2027-01-31").map { it.movement }
            .filter { it.recurrenceKey?.startsWith("$ruleId:") == true }
        check(before.getJSONArray("recurrenceRules").let { rows ->
            (0 until rows.length()).any { rows.getJSONObject(it).optString("id") == ruleId }
        } && created.toString() == before.toString()
            && seriesFlows.map { it.recurrenceKey } == listOf("$ruleId:0", "$ruleId:1"))

        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        openRaw().use { db ->
            db.execSQL("""CREATE TRIGGER abort_series_exception BEFORE INSERT ON recurrenceExceptions
                WHEN NEW.id = '$exceptionId' BEGIN SELECT RAISE(ABORT, 'synthetic recurrence cancellation failure'); END""".trimIndent())
        }
        val beforeFailureBytes = file.readBytes()
        proofStage = "recurrence-cancellation-rollback-attempt"
        val rejected = try {
            commands.cancelRecurrence(
                ruleId, RecurrenceScope.PENDING, 0, null, false,
                CommandContext("request-atomic-series-cancel-proof", "2026-12-05", "2026-12-05T16:16:01.000Z"),
            ); false
        } catch (_: IOException) { true }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética.")
            check(rejected && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == "request-atomic-series-cancel-proof"
                }
                && (0 until after.getJSONArray("recurrenceExceptions").length()).none {
                    after.getJSONArray("recurrenceExceptions").getJSONObject(it).optString("id") == exceptionId
                })
        } finally {
            openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_series_exception") }
        }
    }

    private fun proveRecurrenceMaterializationRollback(database: SqlCipherBookDatabase, file: File, rawKey: ByteArray) {
        proofStage = "recurrence-materialization-rollback-setup"
        database.restoreBook(EmptyBookFactory.create("2026-10"), database.currentRevision())
        val commands = BookCommandService(database)
        commands.saveAccount(AccountInput(
            id = "atomic-materialize-cash", name = "Conta sintética para ocorrência", kind = "cash",
            moneyType = "digital", openingOn = "2026-10-01", openingMinor = 0, eligible = true,
        ), CommandContext("request-atomic-materialize-account", "2026-10-25", "2026-10-25T16:17:30.000Z"))
        val rule = RecurrenceRule(
            id = "atomic-materialize-series", title = "Conta mensal", version = 1,
            kind = RecurrenceKind.MONTHLY, anchorOn = "2026-11-10", interval = 1,
            endOn = "2027-01-10", count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            canceledFrom = null, contractual = false, amountMinor = 5000, direction = Direction.EXPENSE,
            accountId = "atomic-materialize-cash", categoryId = null, projectId = null,
            lastCompletedOn = null, completedCount = 0, conditionNote = null,
        )
        commands.saveRecurrenceRule(rule, CommandContext("request-atomic-materialize-rule", "2026-10-25", "2026-10-25T16:17:31.000Z"))
        val before = database.loadBook() ?: error("Livro antes da materialização não foi relido.")
        val beforeRevision = requireNotNull(database.currentRevision())
        val operationId = "occurrence:${rule.id}:0"
        val obligationId = "$operationId:installment:1"
        val request = CommandContext("request-atomic-materialize-occurrence", "2026-10-25", "2026-10-25T16:17:32.000Z")
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        openRaw().use { raw ->
            raw.execSQL("""CREATE TRIGGER abort_materialized_obligation BEFORE INSERT ON obligations
                WHEN NEW.id = '$obligationId' BEGIN SELECT RAISE(ABORT, 'synthetic occurrence obligation failure'); END""".trimIndent())
        }
        val beforeFailureBytes = file.readBytes()
        proofStage = "recurrence-materialization-rollback-attempt"
        val rejected = try {
            commands.materializeRecurrenceOccurrence(rule.id, 0, "2026-11-30", request)
            false
        } catch (_: IOException) { true }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha na materialização.")
            val triggerStillInstalled = openRaw().use { raw ->
                raw.rawQuery("SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name = 'abort_materialized_obligation'", emptyArray()).use { cursor ->
                    check(cursor.moveToFirst()); cursor.getInt(0) == 1
                }
            }
            check(rejected && triggerStillInstalled && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString() && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("operations").length()).none {
                    after.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
                }
                && (0 until after.getJSONArray("obligations").length()).none {
                    after.getJSONArray("obligations").getJSONObject(it).optString("id") == obligationId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == request.requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == request.requestId
                })
        } finally {
            openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_materialized_obligation") }
        }

        proofStage = "recurrence-materialization-rollback-retry"
        val committed = commands.materializeRecurrenceOccurrence(rule.id, 0, "2026-11-30", request)
        val persisted = database.loadBook() ?: error("Livro SQLCipher ausente após materialização.")
        val operation = (0 until persisted.getJSONArray("operations").length())
            .map { persisted.getJSONArray("operations").getJSONObject(it) }
            .single { it.optString("id") == operationId }
        val obligation = (0 until persisted.getJSONArray("obligations").length())
            .map { persisted.getJSONArray("obligations").getJSONObject(it) }
            .single { it.optString("id") == obligationId }
        val committedRevision = database.currentRevision()
        check(committed.toString() == persisted.toString() && committedRevision == beforeRevision + 1
            && operation.optString("recurrenceKey") == "${rule.id}:0"
            && operation.optString("expectedOn") == "2026-11-10" && operation.getLong("amountMinor") == 5000L
            && obligation.optString("operationId") == operationId
            && obligation.optString("plannedOn") == "2026-11-10" && obligation.getLong("amountMinor") == 5000L
            && (0 until persisted.getJSONArray("audit").length()).count {
                persisted.getJSONArray("audit").getJSONObject(it).optString("requestId") == request.requestId
            } == 1
            && (0 until persisted.getJSONArray("requests").length()).count {
                persisted.getJSONArray("requests").getJSONObject(it).optString("id") == request.requestId
            } == 1)
        proofStage = "recurrence-materialization-rollback-idempotent-retry"
        val retried = commands.materializeRecurrenceOccurrence(rule.id, 0, "2026-11-30", request)
        check(retried.toString() == persisted.toString() && database.currentRevision() == committedRevision)
    }

    private fun proveMaterializedRecurrenceOverrideRollback(database: SqlCipherBookDatabase, file: File, rawKey: ByteArray) {
        proofStage = "materialized-recurrence-override-rollback-setup"
        database.restoreBook(EmptyBookFactory.create("2026-10"), database.currentRevision())
        val commands = BookCommandService(database)
        var index = 0
        fun context(requestId: String): CommandContext {
            val second = (index++).toString().padStart(2, '0')
            return CommandContext(requestId, "2026-10-25", "2026-10-25T16:17:$second.000Z")
        }
        commands.saveAccount(AccountInput(
            id = "atomic-override-cash", name = "Conta sintética para exceção", kind = "cash",
            moneyType = "digital", openingOn = "2026-10-01", openingMinor = 0, eligible = true,
        ), context("request-atomic-override-account"))
        val rule = RecurrenceRule(
            id = "atomic-override-series", title = "Conta mensal", version = 1,
            kind = RecurrenceKind.MONTHLY, anchorOn = "2026-11-10", interval = 1,
            endOn = "2027-01-10", count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            canceledFrom = null, contractual = false, amountMinor = 5000, direction = Direction.EXPENSE,
            accountId = "atomic-override-cash", categoryId = null, projectId = null,
            lastCompletedOn = null, completedCount = 0, conditionNote = null,
        )
        commands.saveRecurrenceRule(rule, context("request-atomic-override-rule"))
        commands.materializeRecurrenceOccurrence(rule.id, 1, "2026-12-31", context("request-atomic-override-materialize"))
        val before = database.loadBook() ?: error("Livro antes da exceção sintética não foi relido.")
        val beforeRevision = requireNotNull(database.currentRevision())
        val operation = (0 until before.getJSONArray("operations").length())
            .map { before.getJSONArray("operations").getJSONObject(it) }
            .single { it.optString("recurrenceKey") == "${rule.id}:1" }
        val obligation = (0 until before.getJSONArray("obligations").length())
            .map { before.getJSONArray("obligations").getJSONObject(it) }
            .single { it.optString("operationId") == operation.optString("id") }
        check(operation.getLong("amountMinor") == 5000L && operation.optString("expectedOn") == "2026-12-10"
            && obligation.getLong("amountMinor") == 5000L && obligation.optString("plannedOn") == "2026-12-10")

        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        val exceptionId = "atomic-override-exception"
        openRaw().use { raw ->
            raw.execSQL("""CREATE TRIGGER abort_materialized_override BEFORE INSERT ON recurrenceExceptions
                WHEN NEW.id = '$exceptionId' BEGIN SELECT RAISE(ABORT, 'synthetic materialized override failure'); END""".trimIndent())
        }
        val beforeFailureBytes = file.readBytes()
        val failed = try {
            commands.saveRecurrenceException(RecurrenceException(
                id = exceptionId, ruleId = rule.id, position = 1, action = ExceptionAction.OVERRIDE,
                date = "2026-12-15", amountMinor = 7000, title = "Ciclo revisado",
            ), context("request-fail-materialized-override"))
            false
        } catch (_: IOException) { true }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha da exceção.")
            val afterOperation = (0 until after.getJSONArray("operations").length())
                .map { after.getJSONArray("operations").getJSONObject(it) }
                .single { it.optString("id") == operation.optString("id") }
            val afterObligation = (0 until after.getJSONArray("obligations").length())
                .map { after.getJSONArray("obligations").getJSONObject(it) }
                .single { it.optString("id") == obligation.optString("id") }
            val triggerStillInstalled = openRaw().use { raw ->
                raw.rawQuery("SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name = 'abort_materialized_override'", emptyArray()).use { cursor ->
                    check(cursor.moveToFirst()); cursor.getInt(0) == 1
                }
            }
            check(failed && triggerStillInstalled && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString() && database.currentRevision() == beforeRevision
                && afterOperation.getLong("amountMinor") == 5000L && afterOperation.optString("expectedOn") == "2026-12-10"
                && afterObligation.getLong("amountMinor") == 5000L && afterObligation.optString("plannedOn") == "2026-12-10"
                && (0 until after.getJSONArray("recurrenceExceptions").length()).none {
                    after.getJSONArray("recurrenceExceptions").getJSONObject(it).optString("id") == exceptionId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == "request-fail-materialized-override"
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == "request-fail-materialized-override"
                })
        } finally {
            openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_materialized_override") }
        }

        val successRequestId = "request-save-materialized-override"
        proofStage = "materialized-recurrence-override-commit"
        val successContext = context(successRequestId)
        val committed = commands.saveRecurrenceException(RecurrenceException(
            id = exceptionId, ruleId = rule.id, position = 1, action = ExceptionAction.OVERRIDE,
            date = "2026-12-15", amountMinor = 7000, title = "Ciclo revisado",
        ), successContext)
        val persisted = database.loadBook() ?: error("Livro SQLCipher ausente após salvar a exceção.")
        val committedOperation = (0 until persisted.getJSONArray("operations").length())
            .map { persisted.getJSONArray("operations").getJSONObject(it) }
            .single { it.optString("id") == operation.optString("id") }
        val committedObligation = (0 until persisted.getJSONArray("obligations").length())
            .map { persisted.getJSONArray("obligations").getJSONObject(it) }
            .single { it.optString("id") == obligation.optString("id") }
        val committedRevision = database.currentRevision()
        check(committed.toString() == persisted.toString() && committedRevision == beforeRevision + 1
            && committedOperation.getLong("amountMinor") == 7000L
            && committedOperation.optString("expectedOn") == "2026-12-15"
            && committedObligation.getLong("amountMinor") == 7000L
            && committedObligation.optString("plannedOn") == "2026-12-15"
            && (0 until persisted.getJSONArray("recurrenceExceptions").length()).count {
                persisted.getJSONArray("recurrenceExceptions").getJSONObject(it).optString("id") == exceptionId
            } == 1
            && (0 until persisted.getJSONArray("audit").length()).count {
                persisted.getJSONArray("audit").getJSONObject(it).optString("requestId") == successRequestId
            } == 1
            && (0 until persisted.getJSONArray("requests").length()).count {
                persisted.getJSONArray("requests").getJSONObject(it).optString("id") == successRequestId
            } == 1)
        proofStage = "materialized-recurrence-override-retry"
        val retried = commands.saveRecurrenceException(RecurrenceException(
            id = exceptionId, ruleId = rule.id, position = 1, action = ExceptionAction.OVERRIDE,
            date = "2026-12-15", amountMinor = 7000, title = "Ciclo revisado",
        ), successContext)
        check(retried.toString() == persisted.toString() && database.currentRevision() == committedRevision)
    }

    private fun proveStockPurchaseRollback(database: SqlCipherBookDatabase, file: File, rawKey: ByteArray, stockItemId: String) {
        proofStage = "stock-purchase-write-rollback-setup"
        val commands = BookCommandService(database)
        val operationId = "atomic-stock-purchase-proof"
        val lotId = "atomic-stock-lot-proof"
        val requestId = "request-atomic-stock-purchase-proof"
        val operation = OperationInput(
            id = operationId, title = "Compra sintética para rollback", direction = Direction.EXPENSE,
            amountMinor = 2000, nature = Nature.COMMITMENT, occurredOn = "2026-12-05", expectedOn = null,
            accountId = "digital", categoryId = null, projectId = null, cardId = null,
            dueOn = "2026-12-05", installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
        )
        val lot = StockLotInput(lotId, stockItemId, operationId, 1_000_000, 1500, "2026-12-05")
        val context = CommandContext(requestId, "2026-12-05", "2026-12-05T16:16:30.000Z")
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        openRaw().use { db ->
            db.execSQL("""CREATE TRIGGER abort_stock_lot BEFORE INSERT ON stockLots
                WHEN NEW.id = '$lotId' BEGIN SELECT RAISE(ABORT, 'synthetic stock purchase failure'); END""".trimIndent())
        }
        val beforeFailureBytes = file.readBytes()
        proofStage = "stock-purchase-write-rollback-attempt"
        val rejected = try { commands.purchaseStock(operation, lot, context); false } catch (_: IOException) { true }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética.")
            check(rejected && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("operations").length()).none {
                    after.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
                }
                && (0 until after.getJSONArray("obligations").length()).none {
                    after.getJSONArray("obligations").getJSONObject(it).optString("operationId") == operationId
                }
                && (0 until after.getJSONArray("stockLots").length()).none {
                    after.getJSONArray("stockLots").getJSONObject(it).optString("id") == lotId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_stock_lot") }
        }
    }

    private fun proveInvestmentDividendAtomicRollback() {
        proofStage = "investment-dividend-atomic-failure-setup"
        val file = File.createTempFile("dividend-atomic-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val sqlCipherKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ("x'" + sqlCipherKey.joinToString("") { "%02x".format(it) } + "'")
            .toByteArray(Charsets.US_ASCII)
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-10-25", "2026-10-25T16:40:$second.000Z",
        )
        try {
            SqlCipherBookDatabase.open(file, sqlCipherKey).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-10"), null)
                val commands = BookCommandService(database)
                val cash = AccountInput(
                    id = "atomic-dividend-cash", name = "Caixa de provento sintético", kind = "cash",
                    moneyType = "digital", openingOn = "2026-10-01", openingMinor = 0, eligible = true,
                )
                commands.saveAccount(cash, context("request-atomic-dividend-account", "00"))
                val asset = InvestmentAssetInput(
                    id = "atomic-dividend-asset", name = "Ativo sintético", marketUnitPriceMinor = 1200,
                    valuedOn = "2026-10-20", estimatedDividendPerUnitMinor = 125,
                    dividendPeriodMonths = 2, nextDividendOn = "2026-10-20",
                )
                commands.saveInvestmentAsset(asset, context("request-atomic-dividend-asset", "01"))
                commands.recordInvestmentTrade(
                    InvestmentTradeInput(
                        id = "atomic-dividend-buy", assetId = asset.id, kind = InvestmentTradeKind.BUY,
                        quantity = Exact.QUANTITY_SCALE, amountMinor = 1000, costBasisMinor = 0,
                        accountId = cash.id, occurredOn = "2026-10-10",
                    ),
                    context("request-atomic-dividend-buy", "01"),
                )
                val before = database.loadBook() ?: error("Livro SQLCipher do provento não foi relido.")
                val beforeRevision = requireNotNull(database.currentRevision())
                val request = context("request-atomic-dividend-receipt", "02")
                val receipt = InvestmentDividendInput(
                    id = "atomic-dividend-receipt", assetId = asset.id, amountMinor = 275,
                    receivedOn = "2026-10-25", expectedOn = "2026-10-20", accountId = cash.id,
                )
                openRaw().use { raw ->
                    raw.execSQL("""CREATE TRIGGER abort_dividend_audit BEFORE INSERT ON book_audit
                        WHEN NEW.request_id = '${request.requestId}'
                        BEGIN SELECT RAISE(ABORT, 'synthetic dividend audit failure'); END""".trimIndent())
                }
                val beforeFailureBytes = file.readBytes()
                proofStage = "investment-dividend-atomic-failure-attempt"
                val rejected = try { commands.saveInvestmentDividend(receipt, request); false } catch (_: IOException) { true }
                val afterFailure = database.loadBook() ?: error("Livro SQLCipher ausente após falha no provento.")
                check(rejected && file.readBytes().contentEquals(beforeFailureBytes)
                    && afterFailure.toString() == before.toString()
                    && database.currentRevision() == beforeRevision
                    && afterFailure.getJSONArray("investmentDividends").length() == 0
                    && (0 until afterFailure.getJSONArray("requests").length()).none {
                        afterFailure.getJSONArray("requests").getJSONObject(it).optString("id") == request.requestId
                    }
                    && (0 until afterFailure.getJSONArray("audit").length()).none {
                        afterFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == request.requestId
                    })
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_dividend_audit") }

                proofStage = "investment-dividend-atomic-retry"
                val committed = commands.saveInvestmentDividend(receipt, request)
                val persisted = database.loadBook() ?: error("Provento sintético não foi persistido.")
                val committedRevision = database.currentRevision()
                check(committed.toString() == persisted.toString() && committedRevision == beforeRevision + 1
                    && persisted.getJSONArray("investmentDividends").length() == 1
                    && persisted.getJSONArray("investmentDividends").getJSONObject(0).optString("id") == receipt.id
                    && persisted.getJSONArray("audit").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("requestId") == request.requestId } == 1
                    }
                    && persisted.getJSONArray("requests").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == request.requestId } == 1
                    })
                val retried = commands.saveInvestmentDividend(receipt, request)
                check(retried.toString() == persisted.toString() && database.currentRevision() == committedRevision)

                commands.saveMovement(
                    Movement(
                        id = "annual-external-received", title = "Entrada externa sintética",
                        direction = Direction.INCOME, moneyType = MoneyType.DIGITAL, amountMinor = 1000,
                        nature = Nature.REALIZED, occurredOn = "2026-10-05", settledOn = "2026-10-05",
                        flowKind = FlowKind.EXTERNAL, accountId = cash.id,
                    ),
                    context("request-annual-external-received", "03"),
                )
                commands.saveMovement(
                    Movement(
                        id = "annual-external-overdue", title = "Compromisso externo sintético",
                        direction = Direction.INCOME, moneyType = MoneyType.DIGITAL, amountMinor = 2000,
                        nature = Nature.COMMITMENT, expectedOn = "2026-10-20", plannedSettlementOn = "2026-10-20",
                        flowKind = FlowKind.EXTERNAL, accountId = cash.id,
                    ),
                    context("request-annual-external-overdue", "04"),
                )
                commands.saveMovement(
                    Movement(
                        id = "annual-external-forecast", title = "Previsão externa sintética",
                        direction = Direction.INCOME, moneyType = MoneyType.DIGITAL, amountMinor = 3000,
                        nature = Nature.FORECAST, expectedOn = "2026-12-30", plannedSettlementOn = "2026-12-30",
                        flowKind = FlowKind.EXTERNAL, accountId = cash.id,
                    ),
                    context("request-annual-external-forecast", "05"),
                )
                proofStage = "annual-external-income-excludes-investment-dividends"
                val annualBook = database.loadBook()!!
                check(BookFinancialQueries.projectAnnualIncome(annualBook, "2026-10-25") == 6000L)
                check(BookFinancialQueries.projectAnnualIncome(annualBook, "0001-01-01") == 0L)
            }
        } finally {
            sqlCipherKey.fill(0)
            rawKey.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun provePartiallyPaidStockRemainderRollback() {
        proofStage = "stock-remainder-atomic-failure-setup"
        val file = File.createTempFile("stock-remainder-atomic-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ("x'" + key.joinToString("") { "%02x".format(it) } + "'")
            .toByteArray(Charsets.US_ASCII)
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-12-05", "2026-12-05T16:50:$second.000Z",
        )
        val accountId = "atomic-stock-remainder-cash"
        val operationId = "atomic-stock-remainder-operation"
        val lotId = "atomic-stock-remainder-lot"
        val remainderId = "atomic-stock-remainder-settlement"
        val settlementRequest = context("request-atomic-stock-remainder", "04")
        val payment = SettlementInput(
            id = remainderId, obligationId = "$operationId:installment:1", amountMinor = 1200,
            settledOn = "2026-12-05", accountId = accountId, method = SettlementMethod.CASH,
            creditRefundId = null, paymentMethod = PaymentMethod.PIX,
        )
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-12"), null)
                val commands = BookCommandService(database)
                commands.saveAccount(AccountInput(
                    id = accountId, name = "Caixa de estoque sintético", kind = "cash",
                    moneyType = "digital", openingOn = "2026-12-01", openingMinor = 500_000,
                    eligible = true,
                ), context("request-atomic-stock-remainder-account", "00"))
                commands.saveStockItem(
                    StockItemInput("atomic-stock-remainder-item", "Material sintético", "kg"),
                    context("request-atomic-stock-remainder-item", "01"),
                )
                val operation = OperationInput(
                    id = operationId, title = "Compra de estoque parcialmente paga", direction = Direction.EXPENSE,
                    amountMinor = 2000, nature = Nature.COMMITMENT, occurredOn = "2026-12-05",
                    expectedOn = null, accountId = accountId, categoryId = null, projectId = null, cardId = null,
                    dueOn = "2026-12-05", installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.PIX, initialPaidMinor = 800, settledOn = "2026-12-05",
                )
                commands.purchaseStock(
                    operation,
                    StockLotInput(lotId, "atomic-stock-remainder-item", operationId, 1_000_000, 2000, "2026-12-05"),
                    context("request-atomic-stock-remainder-purchase", "02"),
                )
                val before = database.loadBook() ?: error("Livro SQLCipher de estoque ausente.")
                val beforeRevision = requireNotNull(database.currentRevision())
                check(BookFinancialQueries.cashAccountBalance(before, accountId, "2026-12-31") == 499_200L)
                check(before.getJSONArray("settlements").let { rows ->
                    (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == "$operationId:initial:1" } == 1
                })
                openRaw().use { raw ->
                    raw.execSQL("""CREATE TRIGGER abort_stock_remainder BEFORE INSERT ON settlements
                        WHEN NEW.id = '$remainderId'
                        BEGIN SELECT RAISE(ABORT, 'synthetic stock remainder failure'); END""".trimIndent())
                }
                val beforeFailureBytes = file.readBytes()
                proofStage = "stock-remainder-atomic-failure-attempt"
                val rejected = try { commands.settlePayment(payment, settlementRequest); false } catch (_: IOException) { true }
                val afterFailure = database.loadBook() ?: error("Livro SQLCipher ausente após falha no saldo de estoque.")
                check(rejected && file.readBytes().contentEquals(beforeFailureBytes)
                    && afterFailure.toString() == before.toString()
                    && database.currentRevision() == beforeRevision
                    && BookFinancialQueries.cashAccountBalance(afterFailure, accountId, "2026-12-31") == 499_200L
                    && afterFailure.getJSONArray("stockLots").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == lotId } == 1
                    }
                    && afterFailure.getJSONArray("settlements").let { rows ->
                        rows.length() == 1 && rows.getJSONObject(0).optString("id") == "$operationId:initial:1"
                    }
                    && afterFailure.getJSONArray("requests").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("id") == settlementRequest.requestId }
                    }
                    && afterFailure.getJSONArray("audit").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("requestId") == settlementRequest.requestId }
                    })
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_stock_remainder") }

                proofStage = "stock-remainder-atomic-retry"
                val committed = commands.settlePayment(payment, settlementRequest)
                val persisted = database.loadBook() ?: error("Quitação do estoque não foi persistida.")
                val committedRevision = requireNotNull(database.currentRevision())
                check(committed.toString() == persisted.toString() && committedRevision == beforeRevision + 1
                    && BookFinancialQueries.cashAccountBalance(persisted, accountId, "2026-12-31") == 498_000L
                    && persisted.getJSONArray("stockLots").length() == 1
                    && persisted.getJSONArray("settlements").let { rows ->
                        (0 until rows.length()).sumOf { rows.getJSONObject(it).getLong("amountMinor") } == 2000L
                            && (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == remainderId } == 1
                    }
                    && persisted.getJSONArray("audit").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("requestId") == settlementRequest.requestId } == 1
                    }
                    && persisted.getJSONArray("requests").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == settlementRequest.requestId } == 1
                    })
                val retried = commands.settlePayment(payment, settlementRequest)
                check(retried.toString() == persisted.toString() && database.currentRevision() == committedRevision)
            }
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val persisted = reopened.loadBook() ?: error("Livro de estoque não reabriu no SQLCipher.")
                check(BookFinancialQueries.cashAccountBalance(persisted, accountId, "2026-12-31") == 498_000L
                    && persisted.getJSONArray("stockLots").length() == 1
                    && persisted.getJSONArray("settlements").length() == 2
                    && persisted.getJSONArray("settlements").let { rows ->
                        (0 until rows.length()).sumOf { rows.getJSONObject(it).getLong("amountMinor") } == 2000L
                    }
                    && reopened.currentRevision() == 4)
            }
        } finally {
            key.fill(0)
            rawKey.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun proveAccountReserveTransferIsRecordedNormally() {
        proofStage = "account-reserve-transfer-setup"
        val file = File.createTempFile("account-reserve-transfer-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ("x'" + key.joinToString("") { "%02x".format(it) } + "'")
            .toByteArray(Charsets.US_ASCII)
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            noDelete, null,
        )
        var transferAuditTriggerCreated = false
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-10-25", "2026-10-25T16:55:$second.000Z",
        )
        val transferRequest = context("request-account-reserve-transfer", "04")
        fun linkedReserve(book: JSONObject): JSONObject {
            val rows = book.getJSONArray("reserves")
            return (0 until rows.length()).map { rows.getJSONObject(it) }
                .single { it.optString("id") == "account-linked-reserve" }
        }
        val sourceId = "account-reserve-source"
        val destinationId = "account-reserve-destination"
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-10"), null)
                val commands = BookCommandService(database)
                commands.saveAccount(AccountInput(
                    id = sourceId, name = "Banco com reserva sintético", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 500_000, eligible = true,
                ), context("request-account-reserve-source", "00"))
                commands.saveAccount(AccountInput(
                    id = destinationId, name = "Carteira sintética", kind = "cash", moneyType = "physical",
                    openingOn = "2026-10-01", openingMinor = 0, eligible = true,
                ), context("request-account-reserve-destination", "01"))
                commands.setPreferences("device", "30-days", context("request-account-reserve-horizon", "02"))
                commands.saveReserve(
                    ReserveInput("account-linked-reserve", "Reserva vinculada", 300_000, sourceId),
                    context("request-account-linked-reserve", "03"),
                )
                val transfer = TransferInput(
                    "account-linked-reserve-transfer", sourceId, destinationId, 350_000, "2026-10-21",
                )
                openRaw().use { raw ->
                    raw.execSQL("""CREATE TRIGGER abort_account_reserve_transfer_audit BEFORE INSERT ON book_audit
                        WHEN NEW.request_id = '${transferRequest.requestId}'
                        BEGIN SELECT RAISE(ABORT, 'synthetic linked-reserve transfer audit failure'); END""".trimIndent())
                    transferAuditTriggerCreated = true
                }
                val beforeTransfer = database.loadBook() ?: error("Livro SQLCipher antes da transferência ausente.")
                val beforeTransferRevision = requireNotNull(database.currentRevision())
                val beforeTransferBytes = file.readBytes()
                proofStage = "account-reserve-transfer-atomic-failure"
                val rejectedTransfer = try { commands.recordTransfer(transfer, transferRequest); false }
                    catch (_: IOException) { true }
                val afterTransferFailure = database.loadBook() ?: error("Livro SQLCipher ausente após falha de transferência.")
                check(rejectedTransfer && file.readBytes().contentEquals(beforeTransferBytes)
                    && afterTransferFailure.toString() == beforeTransfer.toString()
                    && database.currentRevision() == beforeTransferRevision
                    && afterTransferFailure.getJSONArray("transfers").length() == 0
                    && afterTransferFailure.getJSONArray("reserves").let { rows ->
                        rows.length() == 1 && rows.getJSONObject(0).optLong("amountMinor") == 300_000L
                    }
                    && afterTransferFailure.getJSONArray("audit").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("requestId") == transferRequest.requestId }
                    }
                    && afterTransferFailure.getJSONArray("requests").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("id") == transferRequest.requestId }
                    }
                    && BookFinancialQueries.cashAccountBalance(afterTransferFailure, sourceId, "2026-10-21") == 500_000L
                    && BookFinancialQueries.cashAccountBalance(afterTransferFailure, destinationId, "2026-10-21") == 0L)
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_account_reserve_transfer_audit") }
                transferAuditTriggerCreated = false

                proofStage = "account-reserve-transfer-record"
                val after = commands.recordTransfer(transfer, transferRequest)
                val transferRevision = requireNotNull(database.currentRevision())
                val transferRetry = commands.recordTransfer(transfer, transferRequest)
                check(transferRetry.toString() == after.toString()
                    && database.currentRevision() == transferRevision
                    && transferRevision == beforeTransferRevision + 1)
                val estimate = BookSafeSpendQueries.estimate(after, "2026-10-21", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa segura sintética ausente.")
                val reserve = linkedReserve(after)
                check(after.getJSONArray("transfers").let { rows ->
                    rows.length() == 1 && rows.getJSONObject(0).optString("id") == transfer.id
                }
                    && after.getJSONArray("movements").length() == 0
                    && reserve.optString("accountId") == sourceId && reserve.optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(after, sourceId, "2026-10-21") == 150_000L
                    && BookFinancialQueries.cashAccountBalance(after, destinationId, "2026-10-21") == 350_000L
                    && BookFinancialQueries.cashPosition(after, "2026-10-21") == 500_000L
                    && estimate.protectedMinor == 300_000L && estimate.spendableMinor == 200_000L)

                val operation = OperationInput(
                    id = "account-reserve-destination-expense", title = "Pagamento manual após transferência",
                    direction = Direction.EXPENSE, amountMinor = 10_000, nature = Nature.COMMITMENT,
                    occurredOn = "2026-10-21", expectedOn = null, accountId = destinationId, categoryId = null,
                    projectId = null, cardId = null, dueOn = "2026-10-31", installmentCount = 1,
                    shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PHYSICAL_CASH,
                )
                proofStage = "account-reserve-destination-operation"
                val beforePayment = commands.createOperation(operation, context("request-reserve-destination-expense", "05"))
                val obligation = BookOperationQueries.openObligations(beforePayment)
                    .single { it.operationId == operation.id }
                val payment = SettlementInput(
                    id = "account-reserve-destination-payment", obligationId = obligation.obligationId,
                    amountMinor = 10_000, settledOn = "2026-10-22", accountId = destinationId,
                    method = SettlementMethod.CASH, creditRefundId = null, paymentMethod = PaymentMethod.PHYSICAL_CASH,
                )
                proofStage = "account-reserve-destination-payment"
                val paid = commands.settlePayment(payment, context("request-reserve-destination-payment", "06"))
                val paidEstimate = BookSafeSpendQueries.estimate(paid, "2026-10-22", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa após pagamento sintético ausente.")
                val paidRevision = requireNotNull(database.currentRevision())
                val paymentFlow = BookMovementQueries.cashFlows(paid, "2026-10-31")
                    .single { it.movement.id == "payment:${payment.id}" }
                check(paid.getJSONArray("transfers").length() == 1
                    && paid.getJSONArray("settlements").let { rows ->
                        (0 until rows.length()).count { rows.getJSONObject(it).optString("id") == payment.id } == 1
                    }
                    && paymentFlow.movement.direction == Direction.EXPENSE
                    && paymentFlow.movement.settledOn == "2026-10-22"
                    && linkedReserve(paid).optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(paid, sourceId, "2026-10-22") == 150_000L
                    && BookFinancialQueries.cashAccountBalance(paid, destinationId, "2026-10-22") == 340_000L
                    && BookFinancialQueries.cashPosition(paid, "2026-10-22") == 490_000L
                    && paidEstimate.protectedMinor == 300_000L && paidEstimate.spendableMinor == 190_000L)
                val retried = commands.settlePayment(payment, context("request-reserve-destination-payment", "06"))
                check(retried.toString() == paid.toString() && database.currentRevision() == paidRevision)
            }
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val book = reopened.loadBook() ?: error("Transferência com reserva não reabriu no SQLCipher.")
                val estimate = BookSafeSpendQueries.estimate(book, "2026-10-22", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa segura não foi preservada após reabrir.")
                check(book.getJSONArray("transfers").length() == 1
                    && book.getJSONArray("movements").length() == 0
                    && book.getJSONArray("settlements").length() == 1
                    && book.getJSONArray("settlements").getJSONObject(0).optString("id")
                    == "account-reserve-destination-payment"
                    && linkedReserve(book).optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(book, sourceId, "2026-10-22") == 150_000L
                    && BookFinancialQueries.cashAccountBalance(book, destinationId, "2026-10-22") == 340_000L
                    && BookFinancialQueries.cashPosition(book, "2026-10-22") == 490_000L
                    && estimate.protectedMinor == 300_000L && estimate.spendableMinor == 190_000L
                    && BookMovementQueries.cashFlows(book, "2026-10-31").count {
                        it.movement.id == "payment:account-reserve-destination-payment"
                    } == 1)
            }
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val commands = BookCommandService(reopened)
                val beforeNegativeTransfer = reopened.loadBook()
                    ?: error("Livro SQLCipher ausente antes da transferência que gera saldo negativo.")
                val beforeNegativeTransferRevision = requireNotNull(reopened.currentRevision())
                val negativeTransfer = TransferInput(
                    "account-negative-reserve-transfer", sourceId, destinationId, 150_001, "2026-10-23",
                )
                val negativeTransferContext = context("request-negative-reserve-transfer", "07")
                proofStage = "account-reserve-negative-transfer"
                val afterNegativeTransfer = commands.recordTransfer(negativeTransfer, negativeTransferContext)
                val afterNegativeTransferRevision = requireNotNull(reopened.currentRevision())
                val negativeEstimate = BookSafeSpendQueries.estimate(
                    afterNegativeTransfer, "2026-10-23", SafeSpendScenario.EXPECTED,
                ) ?: error("Estimativa após transferência que gera saldo negativo ausente.")
                val transferRetry = commands.recordTransfer(negativeTransfer, negativeTransferContext)
                check(transferRetry.toString() == afterNegativeTransfer.toString()
                    && afterNegativeTransferRevision == beforeNegativeTransferRevision + 1
                    && reopened.currentRevision() == afterNegativeTransferRevision
                    && beforeNegativeTransfer.getJSONArray("transfers").length() == 1
                    && afterNegativeTransfer.getJSONArray("transfers").length() == 2
                    && linkedReserve(afterNegativeTransfer).optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(afterNegativeTransfer, sourceId, "2026-10-23") == -1L
                    && BookFinancialQueries.cashAccountBalance(afterNegativeTransfer, destinationId, "2026-10-23") == 490_001L
                    && BookFinancialQueries.cashPosition(afterNegativeTransfer, "2026-10-23") == 490_000L
                    && negativeEstimate.protectedMinor == 300_000L && negativeEstimate.spendableMinor == 190_000L)
            }
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val book = reopened.loadBook() ?: error("Saldo negativo não reabriu no SQLCipher.")
                val estimate = BookSafeSpendQueries.estimate(book, "2026-10-23", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa após reabrir o saldo negativo ausente.")
                check(book.getJSONArray("transfers").length() == 2
                    && linkedReserve(book).optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(book, sourceId, "2026-10-23") == -1L
                    && BookFinancialQueries.cashAccountBalance(book, destinationId, "2026-10-23") == 490_001L
                    && BookFinancialQueries.cashPosition(book, "2026-10-23") == 490_000L
                    && estimate.protectedMinor == 300_000L && estimate.spendableMinor == 190_000L)
            }
        } finally {
            if (transferAuditTriggerCreated) {
                runCatching { openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_account_reserve_transfer_audit") } }
            }
            rawKey.fill(0)
            key.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun proveLinkedReserveCashToInvestmentTransfer() {
        proofStage = "linked-reserve-investment-transfer-setup"
        val file = File.createTempFile("cipher-linked-reserve-investment-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-10-25", "2026-10-25T18:30:$second.000Z",
        )
        val cashId = "linked-investment-cash"
        val investmentId = "linked-investment-account"
        val transfer = TransferInput(
            "linked-cash-to-investment", cashId, investmentId, 350_000, "2026-10-21",
        )
        val transferContext = context("request-linked-cash-to-investment", "04")
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-10"), null)
                val commands = BookCommandService(database)
                commands.saveAccount(AccountInput(
                    id = cashId, name = "Banco sintético com reserva", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 500_000, eligible = true,
                ), context("request-linked-investment-cash", "00"))
                commands.saveAccount(AccountInput(
                    id = investmentId, name = "Corretora sintética", kind = "investment", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 0, eligible = false,
                ), context("request-linked-investment-account", "01"))
                commands.setPreferences("device", "30-days", context("request-linked-investment-horizon", "02"))
                commands.saveReserve(
                    ReserveInput("linked-investment-reserve", "Reserva vinculada", 300_000, cashId),
                    context("request-linked-investment-reserve", "03"),
                )
                val before = database.loadBook() ?: error("Livro SQLCipher antes da transferência ausente.")
                val beforeNetWorth = BookFinancialQueries.financialPosition(before, "2026-10-25").netMinor
                val beforeRevision = requireNotNull(database.currentRevision())
                proofStage = "linked-reserve-investment-transfer-record"
                val after = commands.recordTransfer(transfer, transferContext)
                val committedRevision = requireNotNull(database.currentRevision())
                val retry = commands.recordTransfer(transfer, transferContext)
                val estimate = BookSafeSpendQueries.estimate(after, "2026-10-25", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa de disponível ausente após transferir para investimento.")
                val reserve = after.getJSONArray("reserves").getJSONObject(0)
                val position = BookFinancialQueries.financialPosition(after, "2026-10-25")
                check(retry.toString() == after.toString()
                    && database.currentRevision() == committedRevision
                    && committedRevision == beforeRevision + 1
                    && after.getJSONArray("transfers").let { rows ->
                        rows.length() == 1 && rows.getJSONObject(0).optString("id") == transfer.id
                    }
                    && after.getJSONArray("movements").length() == 0
                    && reserve.optString("accountId") == cashId && reserve.optLong("amountMinor") == 300_000L
                    && BookFinancialQueries.cashAccountBalance(after, cashId, "2026-10-25") == 150_000L
                    && BookFinancialQueries.investmentAccountBalance(after, investmentId, "2026-10-25") == 350_000L
                    && position.cashMinor == 150_000L && position.investmentMinor == 350_000L
                    && position.netMinor == beforeNetWorth
                    && estimate.protectedMinor == 300_000L && estimate.spendableMinor == -150_000L)
            }
            proofStage = "linked-reserve-investment-transfer-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val book = reopened.loadBook() ?: error("Transferência para investimento não reabriu no SQLCipher.")
                val estimate = BookSafeSpendQueries.estimate(book, "2026-10-25", SafeSpendScenario.EXPECTED)
                    ?: error("Estimativa não foi preservada após reabrir SQLCipher.")
                val position = BookFinancialQueries.financialPosition(book, "2026-10-25")
                check(book.getJSONArray("transfers").length() == 1
                    && book.getJSONArray("movements").length() == 0
                    && book.getJSONArray("reserves").let { rows ->
                        rows.length() == 1 && rows.getJSONObject(0).optString("accountId") == cashId
                            && rows.getJSONObject(0).optLong("amountMinor") == 300_000L
                    }
                    && BookFinancialQueries.cashAccountBalance(book, cashId, "2026-10-25") == 150_000L
                    && BookFinancialQueries.investmentAccountBalance(book, investmentId, "2026-10-25") == 350_000L
                    && position.cashMinor == 150_000L && position.investmentMinor == 350_000L
                    && position.netMinor == 500_000L
                    && estimate.protectedMinor == 300_000L && estimate.spendableMinor == -150_000L)
            }
        } finally {
            key.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun proveTransferRejectsPerAccountSafeIntegerOverflow() {
        proofStage = "account-transfer-overflow-setup"
        val file = File.createTempFile("cipher-account-transfer-overflow-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val maximum = Exact.MAX_SAFE_INTEGER
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-10-25", "2026-10-25T18:20:$second.000Z",
        )
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-10"), null)
                val commands = BookCommandService(database)
                commands.saveAccount(AccountInput(
                    id = "overflow-source", name = "Origem sintética", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = -1, eligible = true,
                ), context("request-overflow-source", "00"))
                commands.saveAccount(AccountInput(
                    id = "overflow-destination", name = "Destino sintético", kind = "cash", moneyType = "physical",
                    openingOn = "2026-10-01", openingMinor = maximum, eligible = true,
                ), context("request-overflow-destination", "01"))
                commands.saveAccount(AccountInput(
                    id = "underflow-source", name = "Origem negativa sintética", kind = "cash", moneyType = "physical",
                    openingOn = "2026-10-01", openingMinor = -maximum, eligible = true,
                ), context("request-underflow-source", "02"))
                commands.saveAccount(AccountInput(
                    id = "underflow-destination", name = "Destino positivo sintético", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 1, eligible = true,
                ), context("request-underflow-destination", "03"))
                commands.saveAccount(AccountInput(
                    id = "investment-maximum", name = "Investimento máximo sintético", kind = "investment", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = maximum, eligible = false,
                ), context("request-investment-maximum", "04"))
                commands.saveAccount(AccountInput(
                    id = "investment-minimum", name = "Investimento mínimo sintético", kind = "investment", moneyType = "physical",
                    openingOn = "2026-10-01", openingMinor = -maximum, eligible = false,
                ), context("request-investment-minimum", "05"))
                commands.saveAccount(AccountInput(
                    id = "cash-recording", name = "Banco de registro sintético", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 100_000, eligible = true,
                ), context("request-cash-recording", "06"))
                commands.saveAccount(AccountInput(
                    id = "investment-recording", name = "Corretora de registro sintética", kind = "investment", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 50_000, eligible = false,
                ), context("request-investment-recording", "07"))
                val before = database.loadBook() ?: error("Livro de limite não foi carregado.")
                val beforeRevision = requireNotNull(database.currentRevision())
                val beforeBytes = file.readBytes()
                val beforePosition = BookFinancialQueries.financialPosition(before, "2026-10-25")
                check(BookFinancialQueries.cashPosition(before, "2026-10-25") == 100_000L)
                check(beforePosition.investmentMinor == 50_000L && beforePosition.netMinor == 150_000L)
                check(BookFinancialQueries.investmentAccountBalance(before, "investment-maximum", "2026-10-25") == maximum)
                check(BookFinancialQueries.investmentAccountBalance(before, "investment-minimum", "2026-10-25") == -maximum)
                check(BookFinancialQueries.cashAccountBalance(before, "overflow-source", "2026-10-25") == -1L)
                check(BookFinancialQueries.cashAccountBalance(before, "overflow-destination", "2026-10-25") == maximum)
                check(BookFinancialQueries.cashAccountBalance(before, "underflow-source", "2026-10-25") == -maximum)
                check(BookFinancialQueries.cashAccountBalance(before, "underflow-destination", "2026-10-25") == 1L)

                val transferCases = listOf(
                    Triple("overflow-transfer", "overflow-source", "overflow-destination"),
                    Triple("underflow-transfer", "underflow-source", "underflow-destination"),
                    Triple("investment-overflow-transfer", "overflow-source", "investment-maximum"),
                    Triple("investment-underflow-transfer", "investment-minimum", "underflow-destination"),
                )
                for ((index, case) in transferCases.withIndex()) {
                    proofStage = when (index) {
                        0 -> "account-transfer-overflow-rejected-atomically"
                        1 -> "account-transfer-underflow-rejected-atomically"
                        2 -> "investment-transfer-overflow-rejected-atomically"
                        else -> "investment-transfer-underflow-rejected-atomically"
                    }
                    val request = context("request-${case.first}", (8 + index).toString().padStart(2, '0'))
                    val rejected = try {
                        commands.recordTransfer(TransferInput(case.first, case.second, case.third, 2, "2026-10-25"), request)
                        false
                    } catch (_: IllegalArgumentException) { true }
                    val after = database.loadBook() ?: error("Livro SQLCipher ausente após a rejeição.")
                    check(rejected && after.toString() == before.toString()
                        && database.currentRevision() == beforeRevision
                        && file.readBytes().contentEquals(beforeBytes)
                        && after.getJSONArray("transfers").length() == 0
                        && (0 until after.getJSONArray("audit").length()).none {
                            after.getJSONArray("audit").getJSONObject(it).optString("requestId") == request.requestId
                        }
                        && (0 until after.getJSONArray("requests").length()).none {
                            after.getJSONArray("requests").getJSONObject(it).optString("id") == request.requestId
                        })
                }

                proofStage = "cash-investment-transfer-record"
                val transfer = TransferInput(
                    "cash-investment-recorded", "cash-recording", "investment-recording", 25_000, "2026-10-25",
                )
                val request = context("request-cash-investment-recorded", "12")
                val after = commands.recordTransfer(transfer, request)
                val afterRevision = requireNotNull(database.currentRevision())
                val retried = commands.recordTransfer(transfer, request)
                val afterPosition = BookFinancialQueries.financialPosition(after, "2026-10-25")
                check(afterRevision == beforeRevision + 1
                    && database.currentRevision() == afterRevision
                    && retried.toString() == after.toString()
                    && after.getJSONArray("transfers").length() == 1
                    && after.getJSONArray("movements").length() == 0
                    && BookFinancialQueries.cashAccountBalance(after, "cash-recording", "2026-10-25") == 75_000L
                    && BookFinancialQueries.investmentAccountBalance(after, "investment-recording", "2026-10-25") == 75_000L
                    && BookFinancialQueries.cashPosition(after, "2026-10-25") == 75_000L
                    && afterPosition.investmentMinor == 75_000L && afterPosition.netMinor == beforePosition.netMinor)

                proofStage = "investment-cash-transfer-record"
                val returnTransfer = TransferInput(
                    "investment-cash-recorded", "investment-recording", "cash-recording", 10_000, "2026-10-25",
                )
                val returnRequest = context("request-investment-cash-recorded", "13")
                val returned = commands.recordTransfer(returnTransfer, returnRequest)
                val returnedRevision = requireNotNull(database.currentRevision())
                val returnRetry = commands.recordTransfer(returnTransfer, returnRequest)
                val returnedPosition = BookFinancialQueries.financialPosition(returned, "2026-10-25")
                check(returnedRevision == beforeRevision + 2
                    && database.currentRevision() == returnedRevision
                    && returnRetry.toString() == returned.toString()
                    && returned.getJSONArray("transfers").length() == 2
                    && returned.getJSONArray("movements").length() == 0
                    && BookFinancialQueries.cashAccountBalance(returned, "cash-recording", "2026-10-25") == 85_000L
                    && BookFinancialQueries.investmentAccountBalance(returned, "investment-recording", "2026-10-25") == 65_000L
                    && BookFinancialQueries.cashPosition(returned, "2026-10-25") == 85_000L
                    && returnedPosition.investmentMinor == 65_000L
                    && returnedPosition.netMinor == beforePosition.netMinor)
            }
            proofStage = "account-cross-kind-transfer-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val book = reopened.loadBook() ?: error("Livro de limite não reabriu no SQLCipher.")
                check(reopened.currentRevision() == 10
                    && book.getJSONArray("transfers").length() == 2
                    && BookFinancialQueries.cashAccountBalance(book, "overflow-source", "2026-10-25") == -1L
                    && BookFinancialQueries.cashAccountBalance(book, "overflow-destination", "2026-10-25") == maximum
                    && BookFinancialQueries.cashAccountBalance(book, "underflow-source", "2026-10-25") == -maximum
                    && BookFinancialQueries.cashAccountBalance(book, "underflow-destination", "2026-10-25") == 1L
                    && BookFinancialQueries.investmentAccountBalance(book, "investment-maximum", "2026-10-25") == maximum
                    && BookFinancialQueries.investmentAccountBalance(book, "investment-minimum", "2026-10-25") == -maximum
                    && BookFinancialQueries.cashAccountBalance(book, "cash-recording", "2026-10-25") == 85_000L
                    && BookFinancialQueries.investmentAccountBalance(book, "investment-recording", "2026-10-25") == 65_000L
                    && BookFinancialQueries.cashPosition(book, "2026-10-25") == 85_000L
                    && BookFinancialQueries.financialPosition(book, "2026-10-25").investmentMinor == 65_000L
                    && BookFinancialQueries.financialPosition(book, "2026-10-25").netMinor == 150_000L)
            }
        } finally {
            key.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun proveBiometricEnvelopeParsing() {
        proofStage = "biometric-envelope-parser"
        val valid = """{"version":1,"iv":"AAAAAAAAAAAAAAAA","ciphertext":"AAAAAAAAAAAAAAAAAAAAAA=="}"""
        val parsed = BiometricKeyWrapper.parseWrapper(valid)
        check(parsed.getInt("version") == 1 && parsed.getString("iv") == "AAAAAAAAAAAAAAAA")
        val invalid = listOf(
            valid.replace("\"version\":1", "\"version\":1.0"),
            valid.replace("\"version\":1", "\"version\":1e0"),
            valid.replace("\"version\":1", "\"version\":2"),
            valid.replace("\"version\":1", "\"version\":\"1\""),
            valid.replace("\"iv\":\"AAAAAAAAAAAAAAAA\"", "\"iv\":\"AAAAAAAAAAAAAAAA\",\"iv\":\"BBBBBBBBBBBBBBBB\""),
            valid.replace("\"ciphertext\":", "\"extra\":0,\"ciphertext\":"),
            "$valid trailing",
            valid + " ".repeat(1024),
        )
        check(invalid.all { value ->
            try { BiometricKeyWrapper.parseWrapper(value); false } catch (_: Exception) { true }
        })
    }

    private fun proveMaximumSafeRefundBoundary(baseContext: CommandContext) {
        proofStage = "partial-refund-safe-integer-boundary"
        val totalMinor = Exact.MAX_SAFE_INTEGER
        val firstMinor = totalMinor / 2
        val secondMinor = totalMinor - firstMinor
        fun context(requestId: String, second: String) = baseContext.copy(
            requestId = requestId, recordedAt = "2026-12-05T16:15:$second.000Z",
        )
        val file = File.createTempFile("refund-boundary-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-12"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = "max-refund-boundary-cash", name = "Conta sem saldo sintética",
                    kind = "cash", moneyType = "digital", openingOn = "2026-12-01", openingMinor = 0,
                    eligible = true,
                )
                commands.saveAccount(account, context("request-max-refund-boundary-account", "09"))
                val card = CardInput("max-refund-boundary-card", "Cartão de limite sintético")
                commands.saveCard(card, context("request-max-refund-boundary-card", "10"))
                val operation = OperationInput(
                    id = "max-refund-boundary-operation", title = "Compra sintética no limite exato",
                    direction = Direction.EXPENSE, amountMinor = totalMinor, nature = Nature.COMMITMENT,
                    occurredOn = "2026-12-05", expectedOn = null, accountId = account.id,
                    categoryId = null, projectId = null, cardId = card.id, dueOn = "2026-12-20",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.CREDIT_CARD,
                )
                val cashBefore = BookFinancialQueries.cashPosition(database.loadBook()!!, "2026-12-05")
                var book = commands.createOperation(operation, context("request-max-refund-boundary-operation", "11"))
                check(BookInvoiceQueries.summary(book, card.id, "2026-12", "2026-12-05").payableMinor == totalMinor)

                val first = RefundInput(
                    id = "max-refund-boundary-a", operationId = operation.id, amountMinor = firstMinor,
                    status = RefundStatus.PENDING, plannedOn = "2026-12-05", receivedOn = null,
                    destination = RefundDestination.CARD, accountId = null, cardId = card.id, reason = "Parcial exato A",
                )
                val second = first.copy(
                    id = "max-refund-boundary-b", amountMinor = secondMinor, reason = "Parcial exato B",
                )
                book = commands.requestRefund(first, context("request-max-refund-boundary-a", "12"))
                book = commands.requestRefund(second, context("request-max-refund-boundary-b", "13"))
                check(firstMinor + secondMinor == totalMinor
                    && BookInvoiceQueries.summary(book, card.id, "2026-12", "2026-12-05").payableMinor == totalMinor
                    && BookFinancialQueries.cashPosition(book, "2026-12-05") == cashBefore)

                val auditCount = book.getJSONArray("audit").length()
                val requestCount = book.getJSONArray("requests").length()
                val pendingExcessRejected = try {
                    commands.requestRefund(first.copy(id = "max-refund-boundary-excess", amountMinor = 1),
                        context("request-max-refund-boundary-excess", "14"))
                    false
                } catch (_: Exception) { true }
                var after = database.loadBook()!!
                check(pendingExcessRejected
                    && after.getJSONArray("refunds").length() == book.getJSONArray("refunds").length()
                    && after.getJSONArray("audit").length() == auditCount
                    && after.getJSONArray("requests").length() == requestCount
                    && BookFinancialQueries.cashPosition(after, "2026-12-05") == cashBefore)

                book = commands.receiveRefund(first.id, "2026-12-05", context("request-receive-max-refund-boundary-a", "15"))
                check(BookInvoiceQueries.summary(book, card.id, "2026-12", "2026-12-05").payableMinor == secondMinor)
                book = commands.receiveRefund(second.id, "2026-12-05", context("request-receive-max-refund-boundary-b", "16"))
                val invoice = BookInvoiceQueries.summary(book, card.id, "2026-12", "2026-12-05")
                check(invoice.creditMinor == totalMinor && invoice.payableMinor == 0L
                    && BookFinancialQueries.cashPosition(book, "2026-12-05") == cashBefore)

                val receivedAuditCount = book.getJSONArray("audit").length()
                val receivedRequestCount = book.getJSONArray("requests").length()
                val receivedExcessRejected = try {
                    commands.requestRefund(first.copy(id = "max-refund-boundary-after-receipt", amountMinor = 1),
                        context("request-max-refund-boundary-after-receipt", "17"))
                    false
                } catch (_: Exception) { true }
                after = database.loadBook()!!
                check(receivedExcessRejected
                    && after.getJSONArray("audit").length() == receivedAuditCount
                    && after.getJSONArray("requests").length() == receivedRequestCount
                    && BookInvoiceQueries.summary(after, card.id, "2026-12", "2026-12-05").payableMinor == 0L
                    && BookFinancialQueries.cashPosition(after, "2026-12-05") == cashBefore)
            }
        } finally {
            key.fill(0)
            listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveImportedMovementBatch(
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "import-equal-value-sales-batch"
        val context = baseContext.copy(
            requestId = "request-import-equal-value-sales", recordedAt = "2026-12-05T16:13:12.000Z",
        )
        fun sale(id: String) = Movement(
            id = id, title = id, direction = Direction.INCOME, moneyType = MoneyType.DIGITAL,
            amountMinor = 500, nature = Nature.REALIZED, occurredOn = "2026-10-20",
            settledOn = "2026-10-21", paymentMethod = PaymentMethod.PIX, flowKind = FlowKind.EXTERNAL,
        )
        val batch = listOf(sale("batch-sale-a"), sale("batch-sale-b"))
        val before = database.loadBook()!!
        val imported = commands.importMovements(batch, context)
        val rows = imported.getJSONArray("movements")
        val saved = (0 until rows.length()).map { rows.getJSONObject(it) }
            .filter { it.optString("id") in setOf("batch-sale-a", "batch-sale-b") }
        val importAudit = imported.getJSONArray("audit").getJSONObject(imported.getJSONArray("audit").length() - 1)
        check(saved.size == 2 && saved.map { it.optString("id") }.toSet() == setOf("batch-sale-a", "batch-sale-b")
            && saved.all {
                it.optString("title") == it.optString("id") && it.optLong("amountMinor") == 500L
                    && it.optString("occurredOn") == "2026-10-20" && it.optString("settledOn") == "2026-10-21"
            }
            && importAudit.optString("kind") == "import-movements"
            && (0 until importAudit.getJSONArray("changes").length()).count {
                importAudit.getJSONArray("changes").getJSONObject(it).optString("table") == "movements"
            } == 2)

        val auditCount = imported.getJSONArray("audit").length()
        val requestCount = imported.getJSONArray("requests").length()
        val retry = commands.importMovements(batch, context)
        check(retry.getJSONArray("audit").length() == auditCount
            && retry.getJSONArray("requests").length() == requestCount)

        val beforeReject = database.loadBook()!!.toString()
        val duplicateRejected = try {
            commands.importMovements(listOf(sale("batch-sale-c"), sale("batch-sale-a")), context.copy(
                requestId = "request-import-duplicate-batch", recordedAt = "2026-12-05T16:13:13.000Z",
            )); false
        } catch (_: Exception) { true }
        val afterDuplicate = database.loadBook()!!
        check(duplicateRejected && afterDuplicate.toString() == beforeReject
            && (0 until afterDuplicate.getJSONArray("movements").length()).none {
                afterDuplicate.getJSONArray("movements").getJSONObject(it).optString("id") == "batch-sale-c"
            })

        val oversizedRejected = try {
            commands.importMovements((0..10_000).map { sale("batch-over-limit-$it") }, context.copy(
                requestId = "request-import-over-limit", recordedAt = "2026-12-05T16:13:14.000Z",
            )); false
        } catch (_: Exception) { true }
        check(oversizedRejected && database.loadBook()!!.toString() == beforeReject
            && database.loadBook()!!.getJSONArray("movements").length() == before.getJSONArray("movements").length() + 2)
    }

    private fun proveRecurrenceCancellationPreviewQuery() {
        proofStage = "recurrence-cancellation-preview-query"
        val previewRuleId = "recurrence-preview-query-proof"
        val previewOperations = JSONArray()
        val previewObligations = JSONArray()
        val previewSettlements = JSONArray()
        for (position in 1L..3L) {
            val operationId = "preview-operation-$position"
            val obligationId = "preview-obligation-$position"
            previewOperations.put(JSONObject()
                .put("id", operationId)
                .put("recurrenceKey", "$previewRuleId:$position")
                .put("title", "Previsão sintética")
                .put("nature", "forecast")
                .put("direction", "expense")
                .put("accountId", "digital"))
            previewObligations.put(JSONObject()
                .put("id", obligationId)
                .put("operationId", operationId)
                .put("position", 1)
                .put("amountMinor", 100)
                .put("dueOn", "2026-10-01")
                .put("plannedOn", "2026-10-01")
                .put("status", "open"))
            if (position == 1L || position == 2L) {
                previewSettlements.put(JSONObject()
                    .put("id", "preview-settlement-$position")
                    .put("obligationId", obligationId)
                    .put("amountMinor", if (position == 1L) 100 else 40))
            }
        }
        val previewBook = JSONObject()
            .put("operations", previewOperations)
            .put("obligations", previewObligations)
            .put("settlements", previewSettlements)
            .put("movements", JSONArray())
            .put("recurrenceExceptions", JSONArray())
        val previewRule = JSONObject()
            .put("id", previewRuleId)
            .put("simpleTemplate", JSONObject())
            .put("count", 5)
            .put("contractual", false)
        val preview = BookRecurrenceQueries.cancellationPreview(
            previewBook, previewRule, RecurrenceCancellationScope.PENDING, 0,
        )
        check(preview.forecastCount == 3
            && preview.commitmentCount == 0
            && preview.fullyPaid == 1
            && preview.partiallyPaid == 1
            && preview.virtualCount == 1
            && !preview.virtualSelected)
    }

    private fun proveOperationDetailsQueries() {
        proofStage = "operation-details-query-refund-eligibility"
        val operations = JSONArray()
            .put(JSONObject()
                .put("id", "summary-cash-operation")
                .put("title", "Compra em dinheiro sintética")
                .put("nature", "commitment")
                .put("direction", "expense")
                .put("amountMinor", 10000)
                .put("accountId", "digital"))
            .put(JSONObject()
                .put("id", "summary-card-operation")
                .put("title", "Compra no cartão sintética")
                .put("nature", "commitment")
                .put("direction", "expense")
                .put("amountMinor", 20000)
                .put("accountId", "digital")
                .put("cardId", "synthetic-card"))
            .put(JSONObject()
                .put("id", "summary-max-operation")
                .put("title", "Compra no limite seguro sintética")
                .put("nature", "commitment")
                .put("direction", "expense")
                .put("amountMinor", 9_007_199_254_740_991L)
                .put("accountId", "digital"))
        val obligations = JSONArray()
            .put(JSONObject()
                .put("id", "summary-cash-obligation")
                .put("operationId", "summary-cash-operation")
                .put("position", 1)
                .put("amountMinor", 10000)
                .put("dueOn", "2026-10-01")
                .put("plannedOn", "2026-10-01")
                .put("status", "open"))
            .put(JSONObject()
                .put("id", "summary-card-obligation")
                .put("operationId", "summary-card-operation")
                .put("position", 1)
                .put("amountMinor", 20000)
                .put("dueOn", "2026-10-01")
                .put("plannedOn", "2026-10-01")
                .put("status", "open"))
            .put(JSONObject()
                .put("id", "summary-max-obligation")
                .put("operationId", "summary-max-operation")
                .put("position", 1)
                .put("amountMinor", 9_007_199_254_740_991L)
                .put("dueOn", "2026-10-01")
                .put("plannedOn", "2026-10-01")
                .put("status", "open"))
        val settlements = JSONArray()
            .put(JSONObject().put("id", "summary-cash-payment-a").put("obligationId", "summary-cash-obligation").put("amountMinor", 3000))
            .put(JSONObject().put("id", "summary-cash-payment-b").put("obligationId", "summary-cash-obligation").put("amountMinor", 3000))
            .put(JSONObject().put("id", "summary-card-payment").put("obligationId", "summary-card-obligation").put("amountMinor", 1000))
            .put(JSONObject().put("id", "summary-max-payment-a").put("obligationId", "summary-max-obligation").put("amountMinor", 9_007_199_254_740_990L))
            .put(JSONObject().put("id", "summary-max-payment-b").put("obligationId", "summary-max-obligation").put("amountMinor", 1))
        val refunds = JSONArray()
            .put(JSONObject().put("id", "summary-cash-refund-pending-a").put("operationId", "summary-cash-operation").put("amountMinor", 4000).put("status", "pending"))
            .put(JSONObject().put("id", "summary-cash-refund-pending-b").put("operationId", "summary-cash-operation").put("amountMinor", 2000).put("status", "pending"))
            .put(JSONObject().put("id", "summary-cash-refund-cancelled").put("operationId", "summary-cash-operation").put("amountMinor", 2500).put("status", "cancelled"))
            .put(JSONObject().put("id", "summary-card-refund-received").put("operationId", "summary-card-operation").put("amountMinor", 12000).put("status", "received"))
            .put(JSONObject().put("id", "summary-card-refund-pending").put("operationId", "summary-card-operation").put("amountMinor", 7999).put("status", "pending"))
            .put(JSONObject().put("id", "summary-card-refund-cancelled").put("operationId", "summary-card-operation").put("amountMinor", 5000).put("status", "cancelled"))
        val book = JSONObject()
            .put("operations", operations)
            .put("obligations", obligations)
            .put("settlements", settlements)
            .put("refunds", refunds)
        val summaries = BookOperationQueries.operationDetails(book)
        val cash = summaries.getValue("summary-cash-operation")
        val card = summaries.getValue("summary-card-operation")
        check(cash.paidMinor == 6000L
            && cash.refundedMinor == 6000L
            && cash.refundEligibleMinor == 6000L
            && !cash.mayRequestRefund
            && cash.openRemainingMinor == 4000L
            && cash.settlements.map { it.optString("id") } == listOf("summary-cash-payment-a", "summary-cash-payment-b"))
        check(card.paidMinor == 1000L
            && card.refundedMinor == 19999L
            && card.refundEligibleMinor == 20000L
            && card.mayRequestRefund
            && card.openRemainingMinor == 19000L)
        val maximum = summaries.getValue("summary-max-operation")
        check(maximum.paidMinor == 9_007_199_254_740_991L
            && maximum.refundEligibleMinor == 9_007_199_254_740_991L
            && maximum.openRemainingMinor == 0L)
    }

    private fun proveSafeAggregateCommitGuards(store: SqlCipherBookDatabase, maximum: Long) {
        proofStage = "safe-financial-aggregate-command-guards"
        val commands = BookCommandService(store)
        var contextIndex = 0
        fun context(id: String): CommandContext {
            val seconds = (contextIndex++).toString().padStart(2, '0')
            return CommandContext(id, "2026-10-31", "2026-10-31T12:00:${seconds}.000Z")
        }
        fun reset() = store.restoreBook(EmptyBookFactory.create("2026-10"), store.currentRevision())

        reset()
        commands.saveAccount(AccountInput("safe-cash", "Caixa limite", kind = "cash", moneyType = "digital",
            openingOn = "2026-10-01", openingMinor = maximum - 1, eligible = true), context("safe-cash"))
        commands.saveAccount(AccountInput("safe-investment", "Investimento limite", kind = "investment", moneyType = "digital",
            openingOn = "2026-10-01", openingMinor = 1, eligible = false), context("safe-investment"))
        val positiveBook = store.loadBook() ?: error("Livro positivo de limite não foi relido.")
        check(BookFinancialQueries.financialPosition(positiveBook, "2026-10-31").netMinor == maximum)
        val positiveSnapshot = positiveBook.toString()
        val positiveRevision = store.currentRevision()
        val positiveOverflowRejected = try {
            commands.saveAccount(AccountInput("overflow-cash", "Caixa excedente", kind = "cash", moneyType = "digital",
                openingOn = "2026-10-01", openingMinor = 1, eligible = true), context("overflow-cash")); false
        } catch (_: Exception) { true }
        val afterPositiveReject = store.loadBook() ?: error("Livro após rejeição positiva não foi relido.")
        check(positiveOverflowRejected && afterPositiveReject.toString() == positiveSnapshot
            && store.currentRevision() == positiveRevision)

        reset()
        commands.saveAccount(AccountInput("debt-cash", "Caixa negativo", kind = "cash", moneyType = "digital",
            openingOn = "2026-10-01", openingMinor = -1, eligible = true), context("debt-cash"))
        fun debtOperation(id: String, amountMinor: Long) = OperationInput(
            id = id, title = id, direction = Direction.EXPENSE, amountMinor = amountMinor,
            nature = Nature.COMMITMENT, occurredOn = "2026-10-01", expectedOn = null,
            accountId = "debt-cash", categoryId = null, projectId = null, cardId = null,
            dueOn = "2026-11-10", installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
        )
        commands.createOperation(debtOperation("safe-debt", maximum - 1), context("safe-debt"))
        val negativeBook = store.loadBook() ?: error("Livro negativo de limite não foi relido.")
        check(BookFinancialQueries.financialPosition(negativeBook, "2026-10-31").netMinor == -maximum)
        val negativeSnapshot = negativeBook.toString()
        val negativeRevision = store.currentRevision()
        val negativeOverflowRejected = try {
            commands.createOperation(debtOperation("overflow-debt", 1), context("overflow-debt")); false
        } catch (_: Exception) { true }
        val afterNegativeReject = store.loadBook() ?: error("Livro após rejeição negativa não foi relido.")
        check(negativeOverflowRejected && afterNegativeReject.toString() == negativeSnapshot
            && store.currentRevision() == negativeRevision)

        fun seedCashBoundaryWithOffsettingObligations() {
            reset()
            commands.saveAccount(AccountInput("cash-route-boundary", "Caixa no limite", kind = "cash",
                moneyType = "digital", openingOn = "2026-10-01", openingMinor = maximum, eligible = true),
                context("cash-route-boundary-account"))
            fun operation(id: String, direction: Direction, amountMinor: Long) = OperationInput(
                id = id, title = id, direction = direction, amountMinor = amountMinor, nature = Nature.COMMITMENT,
                occurredOn = "2026-10-01", expectedOn = null, accountId = "cash-route-boundary",
                categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-10",
                installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            )
            commands.createOperation(operation("cash-route-boundary-debt", Direction.EXPENSE, maximum),
                context("cash-route-boundary-debt"))
            commands.createOperation(operation("cash-route-boundary-receivable", Direction.INCOME, 1),
                context("cash-route-boundary-receivable"))
            val seeded = store.loadBook() ?: error("Livro sintético de limite não foi relido.")
            check(BookFinancialQueries.financialPosition(seeded, "2026-10-31").netMinor == 1L)
            BookFinancialQueries.assertSafeAmounts(seeded, "2026-10-31")
        }

        seedCashBoundaryWithOffsettingObligations()
        val beforeMovement = store.loadBook() ?: error("Livro antes do movimento de limite não foi relido.")
        val beforeMovementRevision = store.currentRevision()
        val movementFailure = runCatching {
            commands.saveMovement(Movement(
                id = "cash-route-boundary-movement", title = "Entrada acima do caixa consolidado",
                direction = Direction.INCOME, moneyType = MoneyType.DIGITAL, amountMinor = 1,
                nature = Nature.REALIZED, occurredOn = "2026-10-31", settledOn = "2026-10-31",
                flowKind = FlowKind.EXTERNAL, accountId = "cash-route-boundary",
            ), context("cash-route-boundary-movement"))
        }.exceptionOrNull()
        val afterMovement = store.loadBook() ?: error("Livro após rejeitar movimento de limite não foi relido.")
        check(movementFailure?.message == "A movimentação não passou pela validação financeira do livro."
            && afterMovement.toString() == beforeMovement.toString()
            && store.currentRevision() == beforeMovementRevision)

        val seeded = store.loadBook() ?: error("Livro antes da liquidação de limite não foi relido.")
        val receivable = (0 until seeded.getJSONArray("obligations").length())
            .map { seeded.getJSONArray("obligations").getJSONObject(it) }
            .single { it.optString("operationId") == "cash-route-boundary-receivable" }
        val beforeSettlement = seeded.toString()
        val beforeSettlementRevision = store.currentRevision()
        val settlementFailure = runCatching {
            commands.settlePayment(SettlementInput(
                id = "cash-route-boundary-settlement", obligationId = receivable.getString("id"),
                amountMinor = 1, settledOn = "2026-10-31", accountId = "cash-route-boundary",
                method = SettlementMethod.CASH, creditRefundId = null,
            ), context("cash-route-boundary-settlement"))
        }.exceptionOrNull()
        val afterSettlement = store.loadBook() ?: error("Livro após rejeitar liquidação de limite não foi relido.")
        check(settlementFailure?.message == "O pagamento não passou pela validação financeira do livro."
            && afterSettlement.toString() == beforeSettlement
            && store.currentRevision() == beforeSettlementRevision)

        proveBoundedSimpleRecurrenceCashHorizon(store, maximum)
    }

    private fun proveBoundedSimpleRecurrenceCashHorizon(store: SqlCipherBookDatabase, maximum: Long) {
        proofStage = "bounded-simple-recurrence-full-cash-horizon"
        store.restoreBook(EmptyBookFactory.create("2026-10"), store.currentRevision())
        val commands = BookCommandService(store)
        var index = 0
        fun context(requestId: String): CommandContext {
            val second = (index++).toString().padStart(2, '0')
            return CommandContext(requestId, "2026-10-31", "2026-10-31T12:00:$second.000Z")
        }

        commands.saveMovement(Movement(
            id = "future-offset", title = "Saída futura", direction = Direction.EXPENSE,
            moneyType = MoneyType.DIGITAL, amountMinor = maximum, nature = Nature.FORECAST,
            expectedOn = "2026-11-01", plannedSettlementOn = "2026-11-01",
        ), context("future-offset"))
        val before = store.loadBook() ?: error("Livro antes da série limitada não foi relido.")
        val beforeRevision = store.currentRevision()
        val rejected = runCatching {
            commands.saveMovementSeries(Movement(
                id = "future-income", title = "Entrada recorrente", direction = Direction.INCOME,
                moneyType = MoneyType.DIGITAL, amountMinor = maximum, nature = Nature.REALIZED,
                occurredOn = "2026-10-01", settledOn = "2026-10-01",
            ), "2029-09", "future-income-series", context("future-income-series"))
        }.exceptionOrNull()
        val after = store.loadBook() ?: error("Livro após rejeitar a série limitada não foi relido.")
        check(rejected?.message == "A movimentação não passou pela validação financeira do livro."
            && after.toString() == before.toString()
            && store.currentRevision() == beforeRevision)
    }

    private fun proveVaultRejectsUnsafeAggregateImport() {
        proofStage = "vault-reject-unsafe-aggregate-import"
        val unsafeBook = EmptyBookFactory.create("2026-10")
            .put("accounts", JSONArray()
                .put(JSONObject().put("id", "unsafe-import-cash").put("name", "Caixa sintético")
                    .put("currency", "BRL").put("kind", "cash").put("moneyType", "digital")
                    .put("openingOn", "2026-10-01").put("openingMinor", Exact.MAX_SAFE_INTEGER).put("eligible", true))
                .put(JSONObject().put("id", "unsafe-import-investment").put("name", "Investimento sintético")
                    .put("currency", "BRL").put("kind", "investment").put("moneyType", "digital")
                    .put("openingOn", "2026-10-01").put("openingMinor", 1).put("eligible", false)))
        BookStructureChecks.check(unsafeBook)
        val vault = VaultService(this)
        check(!vault.hasProfile())
        val rejected = try {
            vault.createProfileFromBackup("Perfil sintético inválido", freshPassword(), "2026-12", unsafeBook).close()
            false
        } catch (_: IllegalArgumentException) { true }
        check(rejected && !vault.hasProfile()
            && !getDatabasePath(SqlCipherBookDatabase.DATABASE_NAME).exists())
    }

    private fun proveFinancialQueryIntegerBoundaries(sqlCipherKey: ByteArray) {
        proofStage = "financial-query-safe-integer-boundaries"
        val maximum = Exact.MAX_SAFE_INTEGER

        fun movement(id: String, direction: Direction, amountMinor: Long, date: String = "2026-10-01") = JSONObject()
            .put("id", id)
            .put("title", id)
            .put("currency", "BRL")
            .put("direction", direction.name.lowercase())
            .put("moneyType", "digital")
            .put("amountMinor", amountMinor)
            .put("nature", "realized")
            .put("occurredOn", date)
            .put("expectedOn", date)
            .put("settledOn", date)
            .put("plannedSettlementOn", JSONObject.NULL)
            .put("cardId", JSONObject.NULL)
            .put("projectId", JSONObject.NULL)
            .put("categoryId", JSONObject.NULL)

        fun account(id: String, openingMinor: Long) = JSONObject()
            .put("id", id)
            .put("name", id)
            .put("currency", "BRL")
            .put("kind", "cash")
            .put("moneyType", "digital")
            .put("openingOn", "2026-10-01")
            .put("openingMinor", openingMinor)
            .put("eligible", true)

        fun investmentAccount(id: String, openingMinor: Long) = account(id, openingMinor)
            .put("kind", "investment")
            .put("eligible", false)

        fun operation(id: String, accountId: String, amountMinor: Long) = JSONObject()
            .put("id", id)
            .put("title", id)
            .put("currency", "BRL")
            .put("direction", "expense")
            .put("amountMinor", amountMinor)
            .put("nature", "commitment")
            .put("occurredOn", "2026-10-01")
            .put("expectedOn", JSONObject.NULL)
            .put("accountId", accountId)
            .put("categoryId", JSONObject.NULL)
            .put("projectId", JSONObject.NULL)
            .put("cardId", JSONObject.NULL)
            .put("planId", JSONObject.NULL)
            .put("recurrenceKey", JSONObject.NULL)
            .put("baselineAmountMinor", amountMinor)

        fun obligation(id: String, operationId: String, amountMinor: Long) = JSONObject()
            .put("id", id)
            .put("operationId", operationId)
            .put("position", 1)
            .put("amountMinor", amountMinor)
            .put("dueOn", "2026-11-10")
            .put("plannedOn", "2026-11-10")
            .put("status", "open")

        val file = File.createTempFile("cipher-proof-financial-boundary-", ".db", cacheDir)
        check(file.delete())
        var database: SqlCipherBookDatabase? = null
        try {
            val store = SqlCipherBookDatabase.open(file, sqlCipherKey)
            database = store
            fun persist(
                movements: JSONArray,
                accounts: JSONArray = JSONArray(),
                operations: JSONArray = JSONArray(),
                obligations: JSONArray = JSONArray(),
            ): JSONObject {
                val book = EmptyBookFactory.create("2026-10")
                    .put("movements", movements)
                    .put("accounts", accounts)
                    .put("operations", operations)
                    .put("obligations", obligations)
                BookStructureChecks.check(book)
                store.restoreBook(book, store.currentRevision())
                return store.loadBook() ?: error("Livro financeiro limite não foi relido do SQLCipher.")
            }

            val exactBoundary = persist(JSONArray()
                .put(movement("cash-limit-a", Direction.INCOME, maximum - 1))
                .put(movement("cash-limit-b", Direction.INCOME, 1)))
            val exactPosition = BookFinancialQueries.cashPosition(exactBoundary, "2026-10-31")
            val exactSummary = BookFinancialQueries.historicalMonthSummary(exactBoundary, "2026-10")
            check(exactPosition == maximum && exactSummary?.inflowMinor == maximum
                && exactSummary.closingBalanceMinor == maximum)

            val balancedBoundary = persist(JSONArray()
                .put(movement("cash-limit-income", Direction.INCOME, maximum))
                .put(movement("cash-limit-expense", Direction.EXPENSE, maximum)))
            val balancedSummary = BookFinancialQueries.historicalMonthSummary(balancedBoundary, "2026-10")
            check(balancedSummary?.inflowMinor == maximum && balancedSummary.outflowMinor == maximum
                && balancedSummary.closingBalanceMinor == 0L && balancedSummary.lowestBalanceMinor == 0L)

            val negativeBoundary = persist(JSONArray()
                .put(movement("cash-negative-limit", Direction.EXPENSE, maximum)))
            val negativeSummary = BookFinancialQueries.historicalMonthSummary(negativeBoundary, "2026-10")
            check(negativeSummary?.outflowMinor == maximum && negativeSummary.closingBalanceMinor == -maximum
                && negativeSummary.lowestBalanceMinor == -maximum)

            val positiveAccountBoundary = persist(JSONArray(), JSONArray()
                .put(account("cash-positive-aggregate-a", maximum - 1))
                .put(account("cash-positive-aggregate-b", 1)))
            val positiveAccountSummary = BookFinancialQueries.historicalMonthSummary(positiveAccountBoundary, "2026-10")
            check(BookFinancialQueries.cashPosition(positiveAccountBoundary, "2026-10-31") == maximum
                && positiveAccountSummary?.closingBalanceMinor == maximum)
            val negativeAccountBoundary = persist(JSONArray(), JSONArray()
                .put(account("cash-negative-aggregate-a", -(maximum - 1)))
                .put(account("cash-negative-aggregate-b", -1)))
            val negativeAccountSummary = BookFinancialQueries.historicalMonthSummary(negativeAccountBoundary, "2026-10")
            check(BookFinancialQueries.cashPosition(negativeAccountBoundary, "2026-10-31") == -maximum
                && negativeAccountSummary?.closingBalanceMinor == -maximum)

            val positiveNetBoundary = persist(JSONArray(), JSONArray()
                .put(account("net-positive-cash", maximum - 1))
                .put(investmentAccount("net-positive-investment", 1)))
            BookFinancialQueries.assertSafeAmounts(positiveNetBoundary, "2026-10-31")
            val positiveNet = BookFinancialQueries.financialPosition(positiveNetBoundary, "2026-10-31")
            check(positiveNet.cashMinor == maximum - 1 && positiveNet.investmentMinor == 1L
                && positiveNet.netMinor == maximum)
            val positiveNetOverflow = persist(JSONArray(), JSONArray()
                .put(account("net-positive-overflow-cash", maximum))
                .put(investmentAccount("net-positive-overflow-investment", 1)))
            val positiveNetRejected = try { BookFinancialQueries.assertSafeAmounts(positiveNetOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }

            val negativeNetBoundary = persist(
                JSONArray(),
                JSONArray().put(account("net-negative-cash", -1)),
                JSONArray().put(operation("net-negative-debt", "net-negative-cash", maximum - 1)),
                JSONArray().put(obligation("net-negative-obligation", "net-negative-debt", maximum - 1)),
            )
            BookFinancialQueries.assertSafeAmounts(negativeNetBoundary, "2026-10-31")
            val negativeNet = BookFinancialQueries.financialPosition(negativeNetBoundary, "2026-10-31")
            check(negativeNet.cashMinor == -1L && negativeNet.debtMinor == maximum - 1
                && negativeNet.netMinor == -maximum)
            val negativeNetOverflow = persist(
                JSONArray(),
                JSONArray().put(account("net-negative-overflow-cash", -1)),
                JSONArray().put(operation("net-negative-overflow-debt", "net-negative-overflow-cash", maximum)),
                JSONArray().put(obligation("net-negative-overflow-obligation", "net-negative-overflow-debt", maximum)),
            )
            val negativeNetRejected = try { BookFinancialQueries.assertSafeAmounts(negativeNetOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }

            val positiveAccountOverflow = persist(JSONArray(), JSONArray()
                .put(account("cash-positive-overflow-a", maximum - 1))
                .put(account("cash-positive-overflow-b", 1))
                .put(account("cash-positive-overflow-c", 1)))
            val positiveAccountCashRejected = try { BookFinancialQueries.cashPosition(positiveAccountOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }
            val positiveAccountMonthRejected = try { BookFinancialQueries.historicalMonthSummary(positiveAccountOverflow, "2026-10"); false }
                catch (_: Exception) { true }
            val negativeAccountOverflow = persist(JSONArray(), JSONArray()
                .put(account("cash-negative-overflow-a", -(maximum - 1)))
                .put(account("cash-negative-overflow-b", -1))
                .put(account("cash-negative-overflow-c", -1)))
            val negativeAccountCashRejected = try { BookFinancialQueries.cashPosition(negativeAccountOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }
            val negativeAccountMonthRejected = try { BookFinancialQueries.historicalMonthSummary(negativeAccountOverflow, "2026-10"); false }
                catch (_: Exception) { true }

            val positiveClosingOverflow = persist(
                JSONArray().put(movement("cash-positive-closing-overflow", Direction.INCOME, maximum)),
                JSONArray().put(account("opening-positive-cent", 1)),
            )
            val positiveClosingRejected = try { BookFinancialQueries.historicalMonthSummary(positiveClosingOverflow, "2026-10"); false }
                catch (_: Exception) { true }
            val negativeClosingOverflow = persist(
                JSONArray().put(movement("cash-negative-closing-overflow", Direction.EXPENSE, maximum)),
                JSONArray().put(account("opening-negative-cent", -1)),
            )
            val negativeClosingRejected = try { BookFinancialQueries.historicalMonthSummary(negativeClosingOverflow, "2026-10"); false }
                catch (_: Exception) { true }

            val dailyOverflow = persist(JSONArray()
                .put(movement("cash-daily-overflow-a", Direction.INCOME, maximum))
                .put(movement("cash-daily-overflow-b", Direction.INCOME, 1)))
            val dailyRejected = try { BookFinancialQueries.cashPosition(dailyOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }
            val monthlyOverflow = persist(JSONArray()
                .put(movement("cash-monthly-overflow-a", Direction.INCOME, maximum, "2026-10-01"))
                .put(movement("cash-monthly-overflow-b", Direction.INCOME, 1, "2026-10-02")))
            val monthlyRejected = try { BookFinancialQueries.historicalMonthSummary(monthlyOverflow, "2026-10"); false }
                catch (_: Exception) { true }
            val dailyNegativeOverflow = persist(JSONArray()
                .put(movement("cash-daily-negative-overflow-a", Direction.EXPENSE, maximum))
                .put(movement("cash-daily-negative-overflow-b", Direction.EXPENSE, 1)))
            val dailyNegativeRejected = try { BookFinancialQueries.cashPosition(dailyNegativeOverflow, "2026-10-31"); false }
                catch (_: Exception) { true }
            val monthlyNegativeOverflow = persist(JSONArray()
                .put(movement("cash-monthly-negative-overflow-a", Direction.EXPENSE, maximum, "2026-10-01"))
                .put(movement("cash-monthly-negative-overflow-b", Direction.EXPENSE, 1, "2026-10-02")))
            val monthlyNegativeRejected = try { BookFinancialQueries.historicalMonthSummary(monthlyNegativeOverflow, "2026-10"); false }
                catch (_: Exception) { true }
            check(dailyRejected && monthlyRejected && dailyNegativeRejected && monthlyNegativeRejected
                && positiveClosingRejected && negativeClosingRejected
                && positiveAccountCashRejected && positiveAccountMonthRejected
                && negativeAccountCashRejected && negativeAccountMonthRejected
                && positiveNetRejected && negativeNetRejected)
            proveSafeAggregateCommitGuards(store, maximum)
        } finally {
            database?.close()
            listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveOperationCommandCommit(
        file: File,
        random: ByteArray,
        key: ByteArray,
        open: (ByteArray) -> SQLiteDatabase,
    ) {
        proofStage = "operation-command-commit"
        SqlCipherBookDatabase.open(file, random).use { operationDb ->
            val commands = BookCommandService(operationDb)
            val initialFlows = BookMovementQueries.cashFlows(operationDb.loadBook() ?: error("Livro sintético ausente."), "2027-01-31")
            val pendingFixtureRefund = initialFlows.single { it.movement.id == "refund:synthetic-refund-pending" }.movement
            val receivedFixtureRefund = initialFlows.single { it.movement.id == "refund:synthetic-refund-received" }.movement
            val fixtureCashPayment = initialFlows.single { it.movement.id == "payment:synthetic-cash:initial:1" }.movement
            val fixtureCardObligation = initialFlows.single { it.movement.id == "obligation:synthetic-card:installment:1" }.movement
            check(pendingFixtureRefund.nature == Nature.COMMITMENT && pendingFixtureRefund.settledOn == null
                && pendingFixtureRefund.plannedSettlementOn == "2026-10-27" && pendingFixtureRefund.amountMinor == 1000L)
            check(receivedFixtureRefund.nature == Nature.REALIZED && receivedFixtureRefund.direction == Direction.INCOME
                && receivedFixtureRefund.settledOn == "2026-10-22" && receivedFixtureRefund.amountMinor == 2000L)
            check(fixtureCashPayment.nature == Nature.REALIZED && fixtureCashPayment.settledOn == "2026-10-20"
                && fixtureCashPayment.amountMinor == 5000L)
            check(fixtureCardObligation.amountMinor == 7500L && fixtureCardObligation.plannedSettlementOn == "2026-11-10")
            val projectedSeries = initialFlows.filter { it.movement.recurrenceKey?.startsWith("synthetic-series:") == true }
                .sortedBy { it.movement.recurrenceKey }
            check(initialFlows.size == 24)
            check(projectedSeries.map { it.movement.recurrenceKey } == listOf("synthetic-series:0", "synthetic-series:2"))
            check(projectedSeries.map { it.movement.expectedOn } == listOf("2026-11-02", "2027-01-02"))
            check(projectedSeries.all { it.movement.amountMinor == 2500L && it.movement.nature == Nature.FORECAST })
            proveInclusiveSeriesEndDate(operationDb)
            proofStage = "project-flow-query"
            val foodProjectFlow = BookProjectQueries.cashFlow(operationDb.loadBook()!!, "food", "2027-01-31")
            check(foodProjectFlow.realizedExpenseMinor == 48500L && foodProjectFlow.forecastExpenseMinor == 42000L)
            check(foodProjectFlow.realizedIncomeMinor == 0L && foodProjectFlow.commitmentIncomeMinor == 0L
                && foodProjectFlow.commitmentExpenseMinor == 0L && foodProjectFlow.forecastIncomeMinor == 0L)
            val octoberSummary = BookFinancialQueries.historicalMonthSummary(operationDb.loadBook()!!, "2026-10")
            check(octoberSummary?.openingBalanceMinor == 350000L && octoberSummary.inflowMinor == 422000L
                && octoberSummary.outflowMinor == 235150L && octoberSummary.closingBalanceMinor == 536850L)
            check(octoberSummary.lowestBalanceMinor == 350000L && octoberSummary.lowestBalanceOn == "2026-10-01"
                && octoberSummary.lowestBalanceTime == null)
            check(BookFinancialQueries.historicalMonthSummary(operationDb.loadBook()!!, "2026-09") == null)
            val projectedMonths = BookFinancialQueries.projectCashMonths(operationDb.loadBook()!!, "2026-10-25", "2026-12")
            check(projectedMonths.map { it.openingBalanceMinor } == listOf(350000L, 466350L, 629200L))
            check(projectedMonths.map { it.inflowMinor } == listOf(428000L, 420000L, 0L))
            check(projectedMonths.map { it.outflowMinor } == listOf(311650L, 257150L, 0L))
            check(projectedMonths.map { it.closingBalanceMinor } == listOf(466350L, 629200L, 629200L))
            check(projectedMonths.map { it.lowestBalanceMinor } == listOf(350000L, 463850L, 629200L))
            check(projectedMonths.map { it.lowestBalanceOn } == listOf("2026-10-01", "2026-11-02", "2026-12-01"))
            val octoberList = MovementListQueries.forMonth(operationDb.loadBook()!!, "2026-10")
            check(octoberList.any { it.movement.id == "demo-salary" && it.editable })
            check(octoberList.any { it.movement.id == "refund:synthetic-refund-pending" && !it.editable })

            proofStage = "movement-filter-entity-ids"
            val persistedFilterBook = operationDb.loadBook() ?: error("Livro sintético ausente.")
            val filterRows = MovementListQueries.forDateRange(persistedFilterBook, "2026-10-01", "2026-11-30")
            val digitalRows = MovementListQueries.applyFilters(
                filterRows,
                MovementListFilter(account = MovementListSelection.Id("digital")),
            )
            check(digitalRows.any { it.movement.id == "demo-salary" })
            check(digitalRows.none { it.movement.id == "demo-pharmacy" })
            val foodRows = MovementListQueries.applyFilters(
                filterRows,
                MovementListFilter(category = MovementListSelection.Id("food")),
            )
            check(foodRows.any { it.movement.id == "demo-market" })
            check(foodRows.none { it.movement.id == "demo-salary" })
            val foodProjectRows = MovementListQueries.applyFilters(
                filterRows,
                MovementListFilter(project = MovementListSelection.Id("food")),
            )
            check(foodProjectRows.any { it.movement.id == "demo-market" })
            val cardProjectRows = MovementListQueries.applyFilters(
                filterRows,
                MovementListFilter(
                    account = MovementListSelection.Id("digital"),
                    card = MovementListSelection.Id("demo-card"),
                    category = MovementListSelection.Id("food"),
                    project = MovementListSelection.Id("printer-3d"),
                ),
            )
            check(cardProjectRows.single().movement.id == "obligation:synthetic-card:installment:1")
            val absentIdRows = MovementListQueries.applyFilters(
                filterRows,
                MovementListFilter(account = MovementListSelection.Id("missing-account")),
            )
            check(absentIdRows.isEmpty())

            proofStage = "transfer-command-commit"
            val beforeCash = BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05")
            val beforeDigital = BookFinancialQueries.cashAccountBalance(operationDb.loadBook()!!, "digital", "2026-12-05")
            val beforePhysical = BookFinancialQueries.cashAccountBalance(operationDb.loadBook()!!, "physical", "2026-12-05")
            check(beforeCash == 536850L && beforeDigital == 527600L && beforePhysical == 9250L)
            val transfer = TransferInput("transfer-command-proof", "digital", "physical", 1000, "2026-12-05")
            val transferContext = CommandContext("request-transfer-proof", "2026-12-05", "2026-12-05T16:12:00.000Z")
            val afterTransfer = commands.recordTransfer(transfer, transferContext)
            check(afterTransfer.getJSONArray("transfers").length() == 2)
            check(BookFinancialQueries.cashPosition(afterTransfer, "2026-12-05") == beforeCash)
            check(BookFinancialQueries.cashAccountBalance(afterTransfer, "digital", "2026-12-05") == beforeDigital - 1000)
            check(BookFinancialQueries.cashAccountBalance(afterTransfer, "physical", "2026-12-05") == beforePhysical + 1000)
            val transferAuditCount = afterTransfer.getJSONArray("audit").length()
            val repeatedTransfer = commands.recordTransfer(transfer, transferContext)
            check(repeatedTransfer.getJSONArray("audit").length() == transferAuditCount)
            val sameAccountRejected = try {
                commands.recordTransfer(transfer.copy(id = "invalid-same-account", toAccountId = "digital"),
                    transferContext.copy(requestId = "request-invalid-transfer", recordedAt = "2026-12-05T16:12:01.000Z")); false
            } catch (_: Exception) { true }
            check(sameAccountRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == transferAuditCount)

            proofStage = "reserve-command-commit"
            val reserve = ReserveInput("reserve-command-proof", "Reserva sintética", 1000, "digital")
            val reserveContext = CommandContext("request-reserve-proof", "2026-12-05", "2026-12-05T16:12:02.000Z")
            val afterReserve = commands.saveReserve(reserve, reserveContext)
            check(afterReserve.getJSONArray("reserves").length() == 2)
            check(BookFinancialQueries.cashPosition(afterReserve, "2026-12-05") == beforeCash)
            check(BookFinancialQueries.cashAccountBalance(afterReserve, "digital", "2026-12-05") == beforeDigital - 1000)
            val reserveAuditCount = afterReserve.getJSONArray("audit").length()
            val repeatedReserve = commands.saveReserve(reserve, reserveContext)
            check(repeatedReserve.getJSONArray("audit").length() == reserveAuditCount)
            val reserveOverBalanceRejected = try {
                commands.saveReserve(ReserveInput("reserve-over-balance-proof", "Reserva excedente", 600000, "digital"),
                    reserveContext.copy(requestId = "request-reserve-over-balance", recordedAt = "2026-12-05T16:12:03.000Z")); false
            } catch (_: Exception) { true }
            check(reserveOverBalanceRejected && operationDb.loadBook()!!.getJSONArray("reserves").length() == 2
                && operationDb.loadBook()!!.getJSONArray("audit").length() == reserveAuditCount)

            proofStage = "project-command-commit"
            val cashBeforeProject = BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05")
            val projectContext = CommandContext("request-project-proof", "2026-12-05", "2026-12-05T16:12:06.000Z")
            val project = ProjectInput("project-command-proof", "Projeto sintético", "Agrupamento de prova.", "2026-10-01")
            val afterProject = commands.saveProject(project, projectContext)
            check(afterProject.getJSONArray("projects").length() == 3)
            check(BookFinancialQueries.cashPosition(afterProject, "2026-12-05") == cashBeforeProject)
            val projectAuditCount = afterProject.getJSONArray("audit").length()
            val repeatedProject = commands.saveProject(project, projectContext)
            check(repeatedProject.getJSONArray("audit").length() == projectAuditCount)
            val projectMovement = Movement(
                id = "project-flow-proof", title = "Receita do projeto sintético", direction = Direction.INCOME,
                moneyType = MoneyType.DIGITAL, amountMinor = 1234, nature = Nature.REALIZED,
                occurredOn = "2026-12-04", settledOn = "2026-12-04", paymentMethod = PaymentMethod.PIX,
                projectId = project.id, flowKind = FlowKind.EXTERNAL, accountId = "digital", categoryId = "legacy-project-category",
            )
            val afterProjectMovement = commands.saveMovement(projectMovement,
                projectContext.copy(requestId = "request-project-flow", recordedAt = "2026-12-05T16:12:07.000Z"))
            check(BookProjectQueries.cashFlow(afterProjectMovement, project.id, "2026-12-31").realizedIncomeMinor == 1234L)
            val cashAfterProjectMovement = BookFinancialQueries.cashPosition(afterProjectMovement, "2026-12-05")
            val projectFlowAuditCount = afterProjectMovement.getJSONArray("audit").length()
            val outsideVigencyRejected = try {
                commands.saveMovement(projectMovement.copy(id = "project-outside-vigency", occurredOn = "2026-09-30", settledOn = "2026-09-30"),
                    projectContext.copy(requestId = "request-project-outside-vigency", recordedAt = "2026-12-05T16:12:08.000Z")); false
            } catch (_: Exception) { true }
            check(outsideVigencyRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == projectFlowAuditCount)
            val duplicateProjectRejected = try {
                commands.saveProject(project.copy(id = "project-duplicate-proof", name = "  PROJETO SINTÉTICO  "),
                    projectContext.copy(requestId = "request-project-duplicate", recordedAt = "2026-12-05T16:12:09.000Z")); false
            } catch (_: Exception) { true }
            check(duplicateProjectRejected && operationDb.loadBook()!!.getJSONArray("projects").length() == 3
                && operationDb.loadBook()!!.getJSONArray("audit").length() == projectFlowAuditCount)
            val prematureCloseRejected = try {
                commands.closeProject(project.id, "2026-09-30",
                    projectContext.copy(requestId = "request-project-premature-close", recordedAt = "2026-12-05T16:12:10.000Z")); false
            } catch (_: Exception) { true }
            check(prematureCloseRejected && operationDb.loadBook()!!.getJSONArray("projects").getJSONObject(2).isNull("closedOn"))
            val closedProject = commands.closeProject(project.id, "2026-12-05",
                projectContext.copy(requestId = "request-project-close", recordedAt = "2026-12-05T16:12:11.000Z"))
            check(closedProject.getJSONArray("projects").getJSONObject(2).getString("closedOn") == "2026-12-05")
            check(BookProjectQueries.cashFlow(closedProject, project.id, "2026-12-31").realizedIncomeMinor == 1234L)
            val closeAuditCount = closedProject.getJSONArray("audit").length()
            val repeatedClose = commands.closeProject(project.id, "2026-12-05",
                projectContext.copy(requestId = "request-project-close", recordedAt = "2026-12-05T16:12:11.000Z"))
            check(repeatedClose.getJSONArray("audit").length() == closeAuditCount)
            val recloseRejected = try {
                commands.closeProject(project.id, "2026-12-05",
                    projectContext.copy(requestId = "request-project-reclose", recordedAt = "2026-12-05T16:12:12.000Z")); false
            } catch (_: Exception) { true }
            check(recloseRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == closeAuditCount)
            val editProjectInput = ProjectEditInput(project.id, "Projeto sintético revisado", "Descrição revisada.")
            val afterProjectEdit = commands.editProject(editProjectInput,
                projectContext.copy(requestId = "request-project-edit", recordedAt = "2026-12-05T16:12:37.000Z"))
            val editedProject = (0 until afterProjectEdit.getJSONArray("projects").length())
                .map { afterProjectEdit.getJSONArray("projects").getJSONObject(it) }
                .single { it.getString("id") == project.id }
            check(editedProject.getString("name") == editProjectInput.name
                && editedProject.getString("description") == editProjectInput.description
                && editedProject.getString("effectiveFrom") == project.effectiveFrom
                && editedProject.getString("closedOn") == "2026-12-05"
                && BookProjectQueries.cashFlow(afterProjectEdit, project.id, "2026-12-31").realizedIncomeMinor == 1234L
                && BookFinancialQueries.cashPosition(afterProjectEdit, "2026-12-05") == cashAfterProjectMovement)
            val projectEditAuditCount = afterProjectEdit.getJSONArray("audit").length()
            val repeatedProjectEdit = commands.editProject(editProjectInput,
                projectContext.copy(requestId = "request-project-edit", recordedAt = "2026-12-05T16:12:37.000Z"))
            check(repeatedProjectEdit.getJSONArray("audit").length() == projectEditAuditCount)
            val duplicateProjectNameRejected = try {
                commands.editProject(editProjectInput.copy(name = "Alimentação"),
                    projectContext.copy(requestId = "request-project-duplicate-edit", recordedAt = "2026-12-05T16:12:38.000Z")); false
            } catch (_: Exception) { true }
            check(duplicateProjectNameRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == projectEditAuditCount)

            proofStage = "account-command-commit"
            val accountContext = CommandContext("request-account-proof", "2026-12-05", "2026-12-05T16:12:04.000Z")
            val extraAccount = AccountInput("account-command-proof", "  Conta sintética nova  ", kind = "cash", moneyType = "digital",
                openingOn = "2026-10-01", openingMinor = 0, eligible = true)
            val afterAccount = commands.saveAccount(extraAccount, accountContext)
            check(afterAccount.getJSONArray("accounts").length() == 4
                && afterAccount.getJSONArray("accounts").getJSONObject(3).getString("name") == extraAccount.name)
            check(BookFinancialQueries.cashPosition(afterAccount, "2026-12-05") == cashAfterProjectMovement)
            val accountAuditCount = afterAccount.getJSONArray("audit").length()
            val accountTypeChangeRejected = try {
                commands.saveAccount(extraAccount.copy(kind = "investment", eligible = false),
                    accountContext.copy(requestId = "request-account-type-change", recordedAt = "2026-12-05T16:12:05.000Z")); false
            } catch (_: Exception) { true }
            check(accountTypeChangeRejected && operationDb.loadBook()!!.getJSONArray("accounts").length() == 4
                && operationDb.loadBook()!!.getJSONArray("audit").length() == accountAuditCount)

            proofStage = "stock-item-command"
            val stockContext = CommandContext("request-stock-item", "2026-12-05", "2026-12-05T16:12:13.000Z")
            val stockItem = StockItemInput("stock-command-proof", "  Filamento sintético  ", "g")
            val afterStockItem = commands.saveStockItem(stockItem, stockContext)
            check(BookStockQueries.positions(afterStockItem).single { it.id == stockItem.id }.quantity == 0L
                && (0 until afterStockItem.getJSONArray("stockItems").length()).map { afterStockItem.getJSONArray("stockItems").getJSONObject(it) }
                    .single { it.optString("id") == stockItem.id }.optString("name") == stockItem.name)
            val itemAuditCount = afterStockItem.getJSONArray("audit").length()
            val repeatedStockItem = commands.saveStockItem(stockItem, stockContext)
            check(repeatedStockItem.getJSONArray("audit").length() == itemAuditCount)
            proofStage = "stock-purchase-command"
            val stockOperationId = "operation-stock-command-proof"
            val stockOperation = OperationInput(
                id = stockOperationId, title = "Compra fictícia de filamento", direction = Direction.EXPENSE,
                amountMinor = 2000, nature = Nature.COMMITMENT, occurredOn = "2026-12-05", expectedOn = null,
                accountId = "digital", categoryId = null, projectId = null, cardId = null, dueOn = "2026-12-05",
                installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            )
            val lot = StockLotInput("lot-stock-command-proof", stockItem.id, stockOperationId, 2_500_000, 1500, "2026-12-05")
            val purchaseContext = stockContext.copy(requestId = "request-stock-purchase", recordedAt = "2026-12-05T16:12:14.000Z")
            proofStage = "stock-purchase-execute"
            val afterStockPurchase = commands.purchaseStock(stockOperation, lot, purchaseContext)
            proofStage = "stock-purchase-query"
            val purchasedPosition = BookStockQueries.positions(afterStockPurchase).single { it.id == stockItem.id }
            check(purchasedPosition.quantity == 2_500_000L && purchasedPosition.purchasedMinor == 1500L)
            proofStage = "stock-purchase-cash"
            check(BookFinancialQueries.cashPosition(afterStockPurchase, "2026-12-05") == cashAfterProjectMovement)
            val purchaseAuditCount = afterStockPurchase.getJSONArray("audit").length()
            proofStage = "stock-purchase-retry"
            val repeatedStockPurchase = commands.purchaseStock(stockOperation, lot, purchaseContext)
            check(repeatedStockPurchase.getJSONArray("audit").length() == purchaseAuditCount
                && BookStockQueries.positions(repeatedStockPurchase).single { it.id == stockItem.id }.quantity == 2_500_000L)
            val stockUsesBeforeProof = afterStockPurchase.getJSONArray("stockUses").length()
            proofStage = "stock-use-command"
            val consumed = StockUseInput("stock-use-command-proof", stockItem.id, 1_250_000, "2026-12-05", null, "consumption")
            val afterStockUse = commands.consumeStock(consumed,
                stockContext.copy(requestId = "request-stock-use", recordedAt = "2026-12-05T16:12:15.000Z"))
            val loss = StockUseInput("stock-loss-command-proof", stockItem.id, 250_000, "2026-12-05", null, "loss")
            val afterStockLoss = commands.consumeStock(loss,
                stockContext.copy(requestId = "request-stock-loss", recordedAt = "2026-12-05T16:12:16.000Z"))
            val usedPosition = BookStockQueries.positions(afterStockLoss).single { it.id == stockItem.id }
            check(usedPosition.quantity == 1_000_000L && usedPosition.consumedQuantity == 1_250_000L
                && usedPosition.lostQuantity == 250_000L)
            val useAuditCount = afterStockLoss.getJSONArray("audit").length()
            proofStage = "stock-overflow-rejection"
            val stockOverflowRejected = try {
                commands.consumeStock(StockUseInput("stock-use-overflow-proof", stockItem.id, 1_000_001, "2026-12-05", null, "consumption"),
                    stockContext.copy(requestId = "request-stock-overflow", recordedAt = "2026-12-05T16:12:17.000Z")); false
            } catch (_: Exception) { true }
            check(stockOverflowRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == useAuditCount
                && operationDb.loadBook()!!.getJSONArray("stockUses").length() == stockUsesBeforeProof + 2)
            proofStage = "stock-unit-rejection"
            val stockUnitChangeRejected = try {
                commands.saveStockItem(stockItem.copy(unit = "kg"),
                    stockContext.copy(requestId = "request-stock-unit-change", recordedAt = "2026-12-05T16:12:18.000Z")); false
            } catch (_: Exception) { true }
            check(stockUnitChangeRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == useAuditCount)
            proofStage = "stock-purchase-rollback"
            val invalidStockOperation = stockOperation.copy(id = "operation-stock-invalid-proof", title = "Compra inválida")
            val invalidStockLot = StockLotInput("lot-stock-invalid-proof", stockItem.id, invalidStockOperation.id, 1_000_000, 2500, "2026-12-05")
            val invalidStockPurchaseRejected = try {
                commands.purchaseStock(invalidStockOperation, invalidStockLot,
                    stockContext.copy(requestId = "request-stock-invalid-purchase", recordedAt = "2026-12-05T16:12:19.000Z")); false
            } catch (_: Exception) { true }
            val bookAfterInvalidStockPurchase = operationDb.loadBook()!!
            check(invalidStockPurchaseRejected && (0 until bookAfterInvalidStockPurchase.getJSONArray("operations").length()).none {
                bookAfterInvalidStockPurchase.getJSONArray("operations").getJSONObject(it).optString("id") == invalidStockOperation.id
            } && bookAfterInvalidStockPurchase.getJSONArray("audit").length() == useAuditCount)
            proveStockPurchaseRollback(operationDb, file, key, stockItem.id)
            proofStage = "production-cost-command"
            val costContext = stockContext.copy(requestId = "request-production-cost-proof", recordedAt = "2026-12-05T16:12:20.000Z")
            val productionCost = ProductionCostInput("production-cost-command-proof", "  Custo calculado fora do app  ", "printer-3d", "synthetic-sale", 700, "2026-12-05")
            val cashBeforeCost = BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05")
            val afterProductionCost = commands.saveProductionCost(productionCost, costContext)
            check(BookFinancialQueries.cashPosition(afterProductionCost, "2026-12-05") == cashBeforeCost
                && (0 until afterProductionCost.getJSONArray("productionCosts").length()).any {
                    val cost = afterProductionCost.getJSONArray("productionCosts").getJSONObject(it)
                    cost.optString("id") == productionCost.id && cost.optString("title") == productionCost.title
                })
            val productionCostAuditCount = afterProductionCost.getJSONArray("audit").length()
            val repeatedProductionCost = commands.saveProductionCost(productionCost, costContext)
            check(repeatedProductionCost.getJSONArray("audit").length() == productionCostAuditCount)

            val operationContext = CommandContext("request-operation-proof", "2026-12-05", "2026-12-05T16:10:00.000Z")
            open(key).use { rawDb -> proveOperationWriteRollback(rawDb, operationDb, commands, operationContext) }
            val operation = OperationInput(
                id = "operation-installment-proof", title = "Parcelamento fictício", direction = Direction.EXPENSE,
                amountMinor = 10001, nature = Nature.COMMITMENT, occurredOn = "2026-01-20", expectedOn = "2026-01-31",
                accountId = "digital", categoryId = "food", projectId = "printer-3d", cardId = null,
                dueOn = "2026-01-31", installmentCount = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                paymentMethod = PaymentMethod.PIX, initialPaidMinor = 4000, settledOn = "2026-02-02", settledTime = "09:12",
            )
            val afterOperation = commands.createOperation(operation, operationContext)
            val savedOperation = afterOperation.getJSONArray("operations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == operation.id }
            }
            val savedObligations = afterOperation.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.getString("operationId") == operation.id }
                    .sortedBy { it.getInt("position") }
            }
            val savedSettlements = afterOperation.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.getString("id").startsWith("${operation.id}:initial:") }
            }
            check(savedOperation.getLong("amountMinor") == 10001L && savedOperation.getLong("baselineAmountMinor") == 10001L)
            check(savedObligations.map { it.getLong("amountMinor") } == listOf(3334L, 3334L, 3333L))
            check(savedObligations.map { it.getString("dueOn") } == listOf("2026-01-31", "2026-02-28", "2026-03-31"))
            check(savedSettlements.map { it.getLong("amountMinor") } == listOf(3334L, 666L))
            check(savedSettlements.all { it.getString("settledOn") == "2026-02-02" && it.getString("settledTime") == "09:12" })
            proofStage = "open-obligation-query"
            val openInstallments = BookOperationQueries.openObligations(afterOperation).filter { it.operationId == operation.id }
            check(openInstallments.map { it.position } == listOf(2, 3))
            check(openInstallments.map { it.paidMinor } == listOf(666L, 0L))
            check(openInstallments.map { it.remainingMinor } == listOf(2668L, 3333L))

            val auditCount = afterOperation.getJSONArray("audit").length()
            val requestCount = afterOperation.getJSONArray("requests").length()
            val duplicateOperation = commands.createOperation(operation, operationContext)
            check(duplicateOperation.getJSONArray("audit").length() == auditCount && duplicateOperation.getJSONArray("requests").length() == requestCount)
            val mismatchedRetryRejected = try {
                commands.createOperation(operation.copy(amountMinor = 10002), operationContext); false
            } catch (_: Exception) { true }
            check(mismatchedRetryRejected)

            proofStage = "operation-command-reject"
            val excessiveInitialPaymentRejected = try {
                commands.createOperation(operation.copy(id = "operation-invalid-payment-proof", initialPaidMinor = 10002),
                    operationContext.copy(requestId = "request-invalid-payment-proof", recordedAt = "2026-12-05T16:10:01.000Z")); false
            } catch (_: Exception) { true }
            val skippedShortMonthRejected = try {
                commands.createOperation(operation.copy(id = "operation-skipped-month-proof", amountMinor = 1000,
                    installmentCount = 2, shortMonthPolicy = ShortMonthPolicy.SKIP, initialPaidMinor = null,
                    settledOn = null, settledTime = null),
                    operationContext.copy(requestId = "request-skipped-month-proof", recordedAt = "2026-12-05T16:10:02.000Z")); false
            } catch (_: Exception) { true }
            val afterRejects = commands.createOperation(operation, operationContext)
            check(excessiveInitialPaymentRejected && skippedShortMonthRejected)
            check(afterRejects.getJSONArray("audit").length() == auditCount && afterRejects.getJSONArray("requests").length() == requestCount)

            proofStage = "operation-revision-preserves-history"
            val revisedOperationInput = operation.copy(title = "  Parcelamento revisado  ", amountMinor = 10002)
            val revisionContext = operationContext.copy(requestId = "request-operation-revision-proof",
                recordedAt = "2026-12-05T16:10:03.000Z")
            val afterOperationRevision = commands.reviseOperation(revisedOperationInput, revisionContext)
            val revisedOperation = afterOperationRevision.getJSONArray("operations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == operation.id }
            }
            val revisedObligations = afterOperationRevision.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optString("operationId") == operation.id }
                    .sortedBy { it.optInt("position") }
            }
            check(revisedOperation.optString("title") == revisedOperationInput.title
                && revisedOperation.getLong("amountMinor") == 10002L
                && revisedOperation.getLong("baselineAmountMinor") == 10001L)
            check(revisedObligations.map { it.getLong("amountMinor") } == listOf(3334L, 3334L, 3334L)
                && revisedObligations.map { it.optString("dueOn") } == savedObligations.map { it.optString("dueOn") })
            check(afterOperationRevision.getJSONArray("settlements").length() == afterOperation.getJSONArray("settlements").length())
            val revisionAuditCount = afterOperationRevision.getJSONArray("audit").length()
            val duplicateRevision = commands.reviseOperation(revisedOperationInput, revisionContext)
            check(duplicateRevision.getJSONArray("audit").length() == revisionAuditCount)
            val revisionBelowPaidRejected = try {
                commands.reviseOperation(revisedOperationInput.copy(amountMinor = 9999),
                    revisionContext.copy(requestId = "request-operation-revision-below-paid-proof", recordedAt = "2026-12-05T16:10:04.000Z")); false
            } catch (_: Exception) { true }
            check(revisionBelowPaidRejected && commands.reviseOperation(revisedOperationInput, revisionContext)
                .getJSONArray("audit").length() == revisionAuditCount)

            proofStage = "operation-metadata-edit-preserves-obligations"
            val metadataContext = operationContext.copy(
                requestId = "request-operation-metadata-edit-proof", recordedAt = "2026-12-05T16:10:04.100Z",
            )
            val beforeMetadataEdit = operationDb.loadBook() ?: error("Livro sintético ausente antes da edição de metadados.")
            val obligationsBeforeMetadataEdit = beforeMetadataEdit.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId") == operation.id }
                    .sortedBy { it.optInt("position") }
                    .map { listOf(it.getString("id"), it.getLong("amountMinor"), it.getString("dueOn"), it.getString("plannedOn"), it.getString("status")) }
            }
            val settlementsBeforeMetadataEdit = beforeMetadataEdit.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { settlement -> obligationsBeforeMetadataEdit.any { it.first() == settlement.optString("obligationId") } }
                    .map { listOf(it.getString("id"), it.getString("obligationId"), it.getLong("amountMinor"), it.getString("settledOn"), it.optString("accountId")) }
            }
            val cashBeforeMetadataEdit = BookFinancialQueries.cashPosition(beforeMetadataEdit, "2026-12-05")
            val afterMetadataEdit = commands.editOperation(
                operationId = operation.id,
                title = "  Metadados revisados  ",
                categoryId = null,
                projectId = null,
                occurredOn = "2026-01-25",
                context = metadataContext,
            )
            val editedMetadataOperation = afterMetadataEdit.getJSONArray("operations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == operation.id }
            }
            val obligationsAfterMetadataEdit = afterMetadataEdit.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId") == operation.id }
                    .sortedBy { it.optInt("position") }
                    .map { listOf(it.getString("id"), it.getLong("amountMinor"), it.getString("dueOn"), it.getString("plannedOn"), it.getString("status")) }
            }
            val settlementsAfterMetadataEdit = afterMetadataEdit.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { settlement -> obligationsBeforeMetadataEdit.any { it.first() == settlement.optString("obligationId") } }
                    .map { listOf(it.getString("id"), it.getString("obligationId"), it.getLong("amountMinor"), it.getString("settledOn"), it.optString("accountId")) }
            }
            check(editedMetadataOperation.getString("title") == "  Metadados revisados  "
                && editedMetadataOperation.getString("occurredOn") == "2026-01-25"
                && editedMetadataOperation.isNull("categoryId") && editedMetadataOperation.isNull("projectId")
                && editedMetadataOperation.getLong("amountMinor") == revisedOperationInput.amountMinor
                && editedMetadataOperation.getLong("baselineAmountMinor") == operation.amountMinor
                && editedMetadataOperation.getString("expectedOn") == revisedOperationInput.expectedOn
                && editedMetadataOperation.getString("accountId") == revisedOperationInput.accountId
                && obligationsAfterMetadataEdit == obligationsBeforeMetadataEdit
                && settlementsAfterMetadataEdit == settlementsBeforeMetadataEdit
                && BookFinancialQueries.cashPosition(afterMetadataEdit, "2026-12-05") == cashBeforeMetadataEdit)
            val metadataEditAuditCount = afterMetadataEdit.getJSONArray("audit").length()
            val metadataEditRetry = commands.editOperation(
                operation.id, "  Metadados revisados  ", null, null, "2026-01-25", metadataContext,
            )
            check(metadataEditRetry.getJSONArray("audit").length() == metadataEditAuditCount)
            val futureMetadataDateRejected = try {
                commands.editOperation(
                    operation.id, "Data futura inválida", null, null, "2026-12-06",
                    metadataContext.copy(requestId = "request-operation-metadata-future-proof", recordedAt = "2026-12-05T16:10:04.200Z"),
                ); false
            } catch (_: Exception) { true }
            check(futureMetadataDateRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == metadataEditAuditCount)

            proofStage = "obligation-reschedule-waive"
            val rescheduleContext = operationContext.copy(requestId = "request-reschedule-proof", recordedAt = "2026-12-05T16:10:05.000Z")
            val beforeReschedulePaymentCount = operationDb.loadBook()!!.getJSONArray("settlements").length()
            val afterReschedule = commands.rescheduleObligation(revisedObligations.last().getString("id"), "2026-04-03", rescheduleContext)
            val rescheduled = afterReschedule.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == revisedObligations.last().getString("id") }
            }
            check(rescheduled.optString("dueOn") == "2026-03-31" && rescheduled.optString("plannedOn") == "2026-04-03")
            val pendingObligationIds = revisedObligations.drop(1).map { it.getString("id") }
            val missingLegalReleaseRejected = try {
                commands.waiveObligations(pendingObligationIds, false,
                    rescheduleContext.copy(requestId = "request-waive-unconfirmed-proof", recordedAt = "2026-12-05T16:10:06.000Z")); false
            } catch (_: Exception) { true }
            check(missingLegalReleaseRejected && commands.rescheduleObligation(revisedObligations.last().getString("id"), "2026-04-03", rescheduleContext)
                .getJSONArray("settlements").length() == beforeReschedulePaymentCount)
            val afterWaive = commands.waiveObligations(pendingObligationIds, true,
                rescheduleContext.copy(requestId = "request-waive-confirmed-proof", recordedAt = "2026-12-05T16:10:07.000Z"))
            val waived = afterWaive.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optString("id") in pendingObligationIds }
            }
            val partialSettlementRetained = afterWaive.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("obligationId") == revisedObligations[1].getString("id") }
            }
            check(waived.size == 2 && waived.all { it.optString("status") == "waived" }
                && partialSettlementRetained.getLong("amountMinor") == 666L
                && afterWaive.getJSONArray("settlements").length() == beforeReschedulePaymentCount)

            proofStage = "composite-operation-cancel-preserves-four-paid-installments"
            val twelvePartOperation = OperationInput(
                id = "operation-twelve-parts-cancel-proof", title = "Operação sintética de doze parcelas",
                direction = Direction.EXPENSE, amountMinor = 12000, nature = Nature.COMMITMENT,
                occurredOn = null, expectedOn = "2026-01-31", accountId = "digital", categoryId = null,
                projectId = null, cardId = null, dueOn = "2026-01-31", installmentCount = 12,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
                initialPaidMinor = 4000, settledOn = "2026-02-02",
            )
            val twelvePartContext = operationContext.copy(requestId = "request-twelve-parts-create-proof",
                recordedAt = "2026-12-05T16:10:08.000Z")
            val beforeCompositeCancel = commands.createOperation(twelvePartOperation, twelvePartContext)
            val beforeCompositeSettlements = beforeCompositeCancel.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("obligationId").startsWith("${twelvePartOperation.id}:installment:") }
            }
            check(beforeCompositeSettlements.size == 4
                && beforeCompositeSettlements.map { it.optLong("amountMinor") }.sum() == 4000L)
            val compositeAuditCount = beforeCompositeCancel.getJSONArray("audit").length()
            val missingOperationReleaseRejected = try {
                commands.cancelOperation(twelvePartOperation.id, false,
                    operationContext.copy(requestId = "request-twelve-parts-unconfirmed-proof", recordedAt = "2026-12-05T16:10:09.000Z")); false
            } catch (_: Exception) { true }
            check(missingOperationReleaseRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == compositeAuditCount)
            val compositeCancelContext = operationContext.copy(requestId = "request-twelve-parts-cancel-proof",
                recordedAt = "2026-12-05T16:10:10.000Z")
            val afterCompositeCancel = commands.cancelOperation(twelvePartOperation.id, true, compositeCancelContext)
            val canceledTwelvePartObligations = afterCompositeCancel.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId") == twelvePartOperation.id }
            }
            val retainedTwelvePartPayments = afterCompositeCancel.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("obligationId").startsWith("${twelvePartOperation.id}:installment:") }
            }
            check(canceledTwelvePartObligations.size == 12
                && canceledTwelvePartObligations.take(4).all { it.optString("status") == "open" }
                && canceledTwelvePartObligations.drop(4).all { it.optString("status") == "waived" }
                && retainedTwelvePartPayments.map { it.optString("id") to it.optLong("amountMinor") }
                    == beforeCompositeSettlements.map { it.optString("id") to it.optLong("amountMinor") }
                && afterCompositeCancel.getJSONArray("audit").length() == compositeAuditCount + 1)
            val retriedCompositeCancel = commands.cancelOperation(twelvePartOperation.id, true, compositeCancelContext)
            check(retriedCompositeCancel.getJSONArray("audit").length() == compositeAuditCount + 1
                && retriedCompositeCancel.getJSONArray("settlements").length() == afterCompositeCancel.getJSONArray("settlements").length())
            val secondCompositeCancelRejected = try {
                commands.cancelOperation(twelvePartOperation.id, true,
                    compositeCancelContext.copy(requestId = "request-twelve-parts-cancel-again-proof", recordedAt = "2026-12-05T16:10:11.000Z")); false
            } catch (_: Exception) { true }
            check(secondCompositeCancelRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == compositeAuditCount + 1)

            proveRecurrenceCancellationPreviewQuery()
            proveOperationDetailsQueries()
            proveFinancialQueryIntegerBoundaries(random)

            proofStage = "recurrence-scope-pending-preserves-settlements-and-active-rule"
            val pendingScopeRule = RecurrenceRule(
                id = "recurrence-pending-scope-proof", title = "Previsão recorrente sintética", version = 1,
                kind = RecurrenceKind.MONTHLY, anchorOn = "2026-10-01", interval = 1, count = 4,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 2000,
                direction = Direction.EXPENSE, accountId = "digital",
            )
            val recurrenceScopeContext = operationContext.copy(requestId = "request-pending-scope-rule-proof",
                recordedAt = "2026-12-05T16:10:12.000Z")
            var pendingScopeBook = commands.saveRecurrenceRule(pendingScopeRule, recurrenceScopeContext)
            val plannedDates = listOf("2026-10-01", "2026-11-01", "2026-12-01")
            plannedDates.forEachIndexed { index, through ->
                pendingScopeBook = commands.materializeRecurrenceOccurrence(pendingScopeRule.id, index.toLong(), through,
                    recurrenceScopeContext.copy(requestId = "request-pending-scope-materialize-$index",
                        recordedAt = "2026-12-05T16:10:${(13 + index).toString().padStart(2, '0')}.000Z"))
            }
            val fullyPaidPendingId = "occurrence:${pendingScopeRule.id}:0:installment:1"
            val partlyPaidPendingId = "occurrence:${pendingScopeRule.id}:1:installment:1"
            pendingScopeBook = commands.settlePayment(SettlementInput(
                id = "settlement-pending-scope-full-proof", obligationId = fullyPaidPendingId,
                amountMinor = 2000, settledOn = "2026-12-04", accountId = "digital", method = SettlementMethod.CASH,
                creditRefundId = null, paymentMethod = PaymentMethod.PIX,
            ), recurrenceScopeContext.copy(requestId = "request-pending-scope-full-payment-proof", recordedAt = "2026-12-05T16:10:16.000Z"))
            pendingScopeBook = commands.settlePayment(SettlementInput(
                id = "settlement-pending-scope-partial-proof", obligationId = partlyPaidPendingId,
                amountMinor = 500, settledOn = "2026-12-04", accountId = "digital", method = SettlementMethod.CASH,
                creditRefundId = null, paymentMethod = PaymentMethod.PIX,
            ), recurrenceScopeContext.copy(requestId = "request-pending-scope-partial-payment-proof", recordedAt = "2026-12-05T16:10:17.000Z"))
            val pendingScopeAuditCount = pendingScopeBook.getJSONArray("audit").length()
            val pendingScopeCancelContext = recurrenceScopeContext.copy(requestId = "request-pending-scope-cancel-proof",
                recordedAt = "2026-12-05T16:10:18.000Z")
            val afterPendingScope = commands.cancelRecurrence(pendingScopeRule.id, RecurrenceScope.PENDING, 0, null, false, pendingScopeCancelContext)
            val pendingScopeObligations = afterPendingScope.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId").startsWith("occurrence:${pendingScopeRule.id}:") }
                    .sortedBy { it.optString("operationId") }
            }
            val pendingScopeRuleRow = afterPendingScope.getJSONArray("recurrenceRules").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == pendingScopeRule.id }
            }
            val preservedScopeSettlements = afterPendingScope.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("id").startsWith("settlement-pending-scope-") }
            }
            val pendingScopeFlows = BookMovementQueries.cashFlows(afterPendingScope, "2027-01-31").map { it.movement }
            check(pendingScopeObligations.size == 3 && pendingScopeObligations[0].optString("status") == "open"
                && pendingScopeObligations.drop(1).all { it.optString("status") == "cancelled-forecast" }
                && preservedScopeSettlements.map { it.optString("id") }.toSet() == setOf("settlement-pending-scope-full-proof", "settlement-pending-scope-partial-proof")
                && pendingScopeRuleRow.isNull("canceledFrom")
                && pendingScopeFlows.any { it.recurrenceKey == "${pendingScopeRule.id}:3" }
                && pendingScopeFlows.none { it.id == "obligation:occurrence:${pendingScopeRule.id}:1:installment:1" }
                && pendingScopeFlows.none { it.id == "obligation:occurrence:${pendingScopeRule.id}:2:installment:1" })
            val pendingScopeRetried = commands.cancelRecurrence(pendingScopeRule.id, RecurrenceScope.PENDING, 0, null, false, pendingScopeCancelContext)
            check(pendingScopeRetried.getJSONArray("audit").length() == pendingScopeAuditCount + 1)

            proofStage = "recurrence-scope-this-and-future-preserve-exception"
            val rangeScopeRule = pendingScopeRule.copy(id = "recurrence-range-scope-proof", title = "Série de alcance sintética")
            val rangeScopeContext = recurrenceScopeContext.copy(requestId = "request-range-scope-rule-proof", recordedAt = "2026-12-05T16:10:19.000Z")
            commands.saveRecurrenceRule(rangeScopeRule, rangeScopeContext)
            val afterThisScope = commands.cancelRecurrence(rangeScopeRule.id, RecurrenceScope.THIS, 1, "2026-11-01", false,
                rangeScopeContext.copy(requestId = "request-range-scope-this-proof", recordedAt = "2026-12-05T16:10:20.000Z"))
            val afterFutureScope = commands.cancelRecurrence(rangeScopeRule.id, RecurrenceScope.FUTURE, 2, "2026-12-01", false,
                rangeScopeContext.copy(requestId = "request-range-scope-future-proof", recordedAt = "2026-12-05T16:10:21.000Z"))
            val rangeScopeRows = BookMovementQueries.cashFlows(afterFutureScope, "2027-01-31").map { it.movement }
                .filter { it.recurrenceKey?.startsWith("${rangeScopeRule.id}:") == true }
            val savedSkip = afterFutureScope.getJSONArray("recurrenceExceptions").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == "${rangeScopeRule.id}:exception:1" }
            }
            val savedRangeRule = afterFutureScope.getJSONArray("recurrenceRules").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == rangeScopeRule.id }
            }
            check(afterThisScope.getJSONArray("recurrenceExceptions").length() > 0
                && savedSkip.optString("action") == "skip" && savedRangeRule.optString("canceledFrom") == "2026-12-01"
                && rangeScopeRows.map { it.recurrenceKey } == listOf("${rangeScopeRule.id}:0"))

            proofStage = "recurrence-scope-contract-requires-confirmation-and-preserves-partial-payment"
            val contractualScopeRule = pendingScopeRule.copy(
                id = "recurrence-contract-scope-proof", title = "Compromisso recorrente sintético", count = 2, contractual = true,
            )
            val contractualScopeContext = recurrenceScopeContext.copy(requestId = "request-contract-scope-rule-proof",
                recordedAt = "2026-12-05T16:10:22.000Z")
            commands.saveRecurrenceRule(contractualScopeRule, contractualScopeContext)
            commands.materializeRecurrenceOccurrence(contractualScopeRule.id, 0, "2026-10-01",
                contractualScopeContext.copy(requestId = "request-contract-scope-first-proof", recordedAt = "2026-12-05T16:10:23.000Z"))
            commands.materializeRecurrenceOccurrence(contractualScopeRule.id, 1, "2026-11-01",
                contractualScopeContext.copy(requestId = "request-contract-scope-second-proof", recordedAt = "2026-12-05T16:10:24.000Z"))
            val contractualObligation = "occurrence:${contractualScopeRule.id}:0:installment:1"
            val contractualPaid = commands.settlePayment(SettlementInput(
                id = "settlement-contract-scope-partial-proof", obligationId = contractualObligation,
                amountMinor = 500, settledOn = "2026-12-04", accountId = "digital", method = SettlementMethod.CASH,
                creditRefundId = null, paymentMethod = PaymentMethod.PIX,
            ), contractualScopeContext.copy(requestId = "request-contract-scope-partial-proof", recordedAt = "2026-12-05T16:10:25.000Z"))
            val contractualBeforeCancelAudit = contractualPaid.getJSONArray("audit").length()
            val contractualReleaseRequired = try {
                commands.cancelRecurrence(contractualScopeRule.id, RecurrenceScope.RULE, 0, null, false,
                    contractualScopeContext.copy(requestId = "request-contract-scope-unconfirmed-proof", recordedAt = "2026-12-05T16:10:26.000Z")); false
            } catch (_: Exception) { true }
            val contractualAfterCancel = commands.cancelRecurrence(contractualScopeRule.id, RecurrenceScope.RULE, 0, null, true,
                contractualScopeContext.copy(requestId = "request-contract-scope-cancel-proof", recordedAt = "2026-12-05T16:10:27.000Z"))
            val contractualRows = contractualAfterCancel.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId").startsWith("occurrence:${contractualScopeRule.id}:") }
            }
            check(contractualReleaseRequired && operationDb.loadBook()!!.getJSONArray("audit").length() == contractualBeforeCancelAudit + 1
                && contractualRows.size == 2 && contractualRows.all { it.optString("status") == "waived" }
                && contractualAfterCancel.getJSONArray("settlements").let { rows ->
                    (0 until rows.length()).any { rows.getJSONObject(it).optString("id") == "settlement-contract-scope-partial-proof" }
                }
                && contractualAfterCancel.getJSONArray("recurrenceRules").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == contractualScopeRule.id }
                        .optString("canceledFrom") == contractualScopeRule.anchorOn
                })

            open(key).use { rawDb -> proveSettlementWriteRollback(file, rawDb, operationDb, commands, operationContext) }
            open(key).use { rawDb -> proveOperationCancelWriteRollback(file, rawDb, operationDb, commands, operationContext) }
            proofStage = "settlement-command-commit"
            val settlementContext = operationContext.copy(requestId = "request-settlement-proof", recordedAt = "2026-12-05T16:11:00.000Z")
            val settlement = SettlementInput(
                id = "synthetic-cash-final-payment-proof", obligationId = "synthetic-cash:installment:1",
                amountMinor = 1000, settledOn = "2026-10-25", accountId = "digital", method = SettlementMethod.CASH,
                creditRefundId = null, paymentMethod = PaymentMethod.PIX,
            )
            val afterSettlement = commands.settlePayment(settlement, settlementContext)
            val savedSettlement = afterSettlement.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == settlement.id }
            }
            check(savedSettlement.getLong("amountMinor") == 1000L && savedSettlement.getString("settledOn") == "2026-10-25")
            val settledAuditCount = afterSettlement.getJSONArray("audit").length()
            val settledRequestCount = afterSettlement.getJSONArray("requests").length()
            val duplicateSettlement = commands.settlePayment(settlement, settlementContext)
            check(duplicateSettlement.getJSONArray("audit").length() == settledAuditCount
                && duplicateSettlement.getJSONArray("requests").length() == settledRequestCount)

            proofStage = "settlement-command-reject"
            val overpaymentRejected = try {
                commands.settlePayment(settlement.copy(id = "synthetic-cash-overpay-proof", amountMinor = 1),
                    settlementContext.copy(requestId = "request-cash-overpay-proof", recordedAt = "2026-12-05T16:11:01.000Z")); false
            } catch (_: Exception) { true }
            val exhaustedCardCreditRejected = try {
                commands.settlePayment(SettlementInput(
                    id = "synthetic-card-excess-credit-proof", obligationId = "synthetic-card:installment:1",
                    amountMinor = 1, settledOn = "2026-10-25", accountId = null, method = SettlementMethod.CARD_CREDIT,
                    creditRefundId = "synthetic-card-credit",
                ), settlementContext.copy(requestId = "request-card-excess-credit-proof", recordedAt = "2026-12-05T16:11:02.000Z")); false
            } catch (_: Exception) { true }
            val afterSettlementRejects = commands.settlePayment(settlement, settlementContext)
            check(overpaymentRejected && exhaustedCardCreditRejected)
            check(afterSettlementRejects.getJSONArray("audit").length() == settledAuditCount
                && afterSettlementRejects.getJSONArray("requests").length() == settledRequestCount)

            proveSettlementDateInvariants(commands, operationDb, operationContext)

            proofStage = "settlement-correction-commit"
            val correctedSettlement = settlement.copy(amountMinor = 900, settledOn = "2026-10-26")
            val correctionContext = operationContext.copy(requestId = "request-correction-proof",
                recordedAt = "2026-12-05T16:11:03.000Z", reason = "Correção sintética de valor e data")
            val afterCorrection = commands.correctSettlement(correctedSettlement, correctionContext)
            val savedCorrection = afterCorrection.getJSONArray("settlements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == settlement.id }
            }
            check(savedCorrection.getString("obligationId") == settlement.obligationId
                && savedCorrection.getString("method") == "cash" && savedCorrection.getLong("amountMinor") == 900L
                && savedCorrection.getString("settledOn") == "2026-10-26")
            val correctionAudit = afterCorrection.getJSONArray("audit").getJSONObject(afterCorrection.getJSONArray("audit").length() - 1)
            val settlementChange = correctionAudit.getJSONArray("changes").let { changes ->
                (0 until changes.length()).map { changes.getJSONObject(it) }
                    .single { it.optString("table") == "settlements" && it.optString("id") == settlement.id }
            }
            check(correctionAudit.getString("kind") == "correct-settlement"
                && correctionAudit.getString("reason") == correctionContext.reason
                && settlementChange.getJSONObject("before").getLong("amountMinor") == 1000L
                && settlementChange.getJSONObject("after").getLong("amountMinor") == 900L)
            val correctedAuditCount = afterCorrection.getJSONArray("audit").length()
            val correctedRequestCount = afterCorrection.getJSONArray("requests").length()
            val duplicateCorrection = commands.correctSettlement(correctedSettlement, correctionContext)
            check(duplicateCorrection.getJSONArray("audit").length() == correctedAuditCount
                && duplicateCorrection.getJSONArray("requests").length() == correctedRequestCount)

            proofStage = "settlement-correction-reject"
            val correctionExcessRejected = try {
                commands.correctSettlement(correctedSettlement.copy(amountMinor = 1001),
                    correctionContext.copy(requestId = "request-correction-excess-proof", recordedAt = "2026-12-05T16:11:04.000Z")); false
            } catch (_: Exception) { true }
            val correctionLinkChangeRejected = try {
                commands.correctSettlement(correctedSettlement.copy(obligationId = "synthetic-cash:installment:2"),
                    correctionContext.copy(requestId = "request-correction-link-proof", recordedAt = "2026-12-05T16:11:05.000Z")); false
            } catch (_: Exception) { true }
            val correctionWithoutReasonRejected = try {
                commands.correctSettlement(correctedSettlement,
                    correctionContext.copy(requestId = "request-correction-no-reason-proof", recordedAt = "2026-12-05T16:11:06.000Z", reason = null)); false
            } catch (_: Exception) { true }
            val afterCorrectionRejects = commands.correctSettlement(correctedSettlement, correctionContext)
            check(correctionExcessRejected && correctionLinkChangeRejected && correctionWithoutReasonRejected)
            check(afterCorrectionRejects.getJSONArray("audit").length() == correctedAuditCount
                && afterCorrectionRejects.getJSONArray("requests").length() == correctedRequestCount)

            proofStage = "refund-cancel-pending"
            val refundCancelCashBefore = BookFinancialQueries.cashPosition(afterCorrectionRejects, "2026-12-05")
            val pendingCancelledRefundFlow = BookMovementQueries.cashFlows(afterCorrectionRejects, "2026-12-31")
                .single { it.movement.id == "refund:synthetic-refund-pending" }
            check(pendingCancelledRefundFlow.movement.nature == Nature.COMMITMENT
                && pendingCancelledRefundFlow.movement.settledOn == null)
            val cancelPendingContext = operationContext.copy(requestId = "request-cancel-refund-proof",
                recordedAt = "2026-12-05T16:11:07.000Z")
            val afterRefundCancel = commands.cancelRefund("synthetic-refund-pending", cancelPendingContext)
            val cancelledRefund = afterRefundCancel.getJSONArray("refunds").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == "synthetic-refund-pending" }
            }
            check(cancelledRefund.getString("status") == "cancelled" && cancelledRefund.isNull("receivedOn"))
            val refundCancelCashAfter = BookFinancialQueries.cashPosition(afterRefundCancel, "2026-12-05")
            check(refundCancelCashAfter == refundCancelCashBefore) {
                "Cancelling a pending refund changed realized cash from $refundCancelCashBefore to $refundCancelCashAfter."
            }
            check(BookMovementQueries.cashFlows(afterRefundCancel, "2026-12-31")
                .none { it.movement.id == "refund:synthetic-refund-pending" })
            val refundCancelAuditCount = afterRefundCancel.getJSONArray("audit").length()
            val refundCancelRequestCount = afterRefundCancel.getJSONArray("requests").length()
            val duplicateRefundCancel = commands.cancelRefund("synthetic-refund-pending", cancelPendingContext)
            check(duplicateRefundCancel.getJSONArray("audit").length() == refundCancelAuditCount
                && duplicateRefundCancel.getJSONArray("requests").length() == refundCancelRequestCount)

            proofStage = "refund-request-receive"
            val refund = RefundInput(
                id = "synthetic-refund-new-proof", operationId = "synthetic-cash", amountMinor = 500,
                status = RefundStatus.PENDING, plannedOn = "2026-11-15", receivedOn = null,
                destination = RefundDestination.ACCOUNT, accountId = "digital", cardId = null,
                reason = "Reembolso sintético",
            )
            val requestRefundContext = operationContext.copy(requestId = "request-refund-proof",
                recordedAt = "2026-12-05T16:11:08.000Z")
            val afterRefundRequest = commands.requestRefund(refund, requestRefundContext)
            val pendingRefund = afterRefundRequest.getJSONArray("refunds").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == refund.id }
            }
            check(pendingRefund.getString("status") == "pending" && pendingRefund.isNull("receivedOn"))
            val pendingRefundFlow = BookMovementQueries.cashFlows(afterRefundRequest, "2026-10-31").single { it.movement.id == "refund:${refund.id}" }
            check(pendingRefundFlow.movement.nature == Nature.COMMITMENT && pendingRefundFlow.movement.settledOn == null
                && pendingRefundFlow.movement.plannedSettlementOn == refund.plannedOn)
            val receiveRefundContext = operationContext.copy(requestId = "request-receive-refund-proof",
                recordedAt = "2026-12-05T16:11:09.000Z")
            val afterRefundReceive = commands.receiveRefund(refund.id, "2026-10-28", receiveRefundContext)
            val receivedRefund = afterRefundReceive.getJSONArray("refunds").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == refund.id }
            }
            check(receivedRefund.getString("status") == "received" && receivedRefund.getString("receivedOn") == "2026-10-28")
            val receivedRefundFlow = BookMovementQueries.cashFlows(afterRefundReceive, "2026-10-31").single { it.movement.id == "refund:${refund.id}" }
            check(receivedRefundFlow.movement.nature == Nature.REALIZED
                && receivedRefundFlow.movement.settledOn == "2026-10-28"
                && receivedRefundFlow.movement.plannedSettlementOn == null)
            val refundAuditCount = afterRefundReceive.getJSONArray("audit").length()
            val refundRequestCount = afterRefundReceive.getJSONArray("requests").length()
            val duplicateRefundReceive = commands.receiveRefund(refund.id, "2026-10-28", receiveRefundContext)
            check(duplicateRefundReceive.getJSONArray("audit").length() == refundAuditCount
                && duplicateRefundReceive.getJSONArray("requests").length() == refundRequestCount)

            proofStage = "refund-command-reject"
            val repeatedReceiveRejected = try {
                commands.receiveRefund(refund.id, "2026-10-29",
                    receiveRefundContext.copy(requestId = "request-repeat-receive-refund-proof", recordedAt = "2026-12-05T16:11:10.000Z")); false
            } catch (_: Exception) { true }
            val cancelReceivedRejected = try {
                commands.cancelRefund(refund.id,
                    receiveRefundContext.copy(requestId = "request-cancel-received-refund-proof", recordedAt = "2026-12-05T16:11:11.000Z")); false
            } catch (_: Exception) { true }
            val refundOverLimitRejected = try {
                commands.requestRefund(refund.copy(id = "synthetic-refund-over-limit-proof", amountMinor = 3401),
                    requestRefundContext.copy(requestId = "request-refund-over-limit-proof", recordedAt = "2026-12-05T16:11:12.000Z")); false
            } catch (_: Exception) { true }
            val afterRefundRejects = commands.receiveRefund(refund.id, "2026-10-28", receiveRefundContext)
            check(repeatedReceiveRejected && cancelReceivedRejected && refundOverLimitRejected)
            check(afterRefundRejects.getJSONArray("audit").length() == refundAuditCount
                && afterRefundRejects.getJSONArray("requests").length() == refundRequestCount)

            proofStage = "budget-spending-sources"
            val budgetContext = CommandContext("request-budget-spend", "2026-12-05", "2026-12-05T16:12:21.000Z")
            val budgetMovement = Movement(
                id = "budget-spend-proof", title = "Despesa efetiva do orçamento", direction = Direction.EXPENSE,
                moneyType = MoneyType.DIGITAL, amountMinor = 3000, nature = Nature.REALIZED,
                occurredOn = "2026-12-05", settledOn = "2026-12-05", paymentMethod = PaymentMethod.PIX,
                flowKind = FlowKind.EXTERNAL, accountId = "digital", categoryId = "food",
            )
            commands.saveMovement(budgetMovement, budgetContext)
            val budgetOperation = OperationInput(
                id = "budget-operation-proof", title = "Compra classificada no orçamento", direction = Direction.EXPENSE,
                amountMinor = 2500, nature = Nature.COMMITMENT, occurredOn = "2026-12-05", expectedOn = null,
                accountId = "digital", categoryId = "food", projectId = null, cardId = null, dueOn = "2026-12-05",
                installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            )
            val afterBudgetSpending = commands.createOperation(budgetOperation,
                budgetContext.copy(requestId = "request-budget-operation", recordedAt = "2026-12-05T16:12:22.000Z"))
            val budgetCashBefore = BookFinancialQueries.cashPosition(afterBudgetSpending, "2026-12-05")
            val budget = BudgetInput("monthly-budget-proof", "food", "2026-12", 5000, 5000)
            val budgetCountBefore = afterBudgetSpending.getJSONArray("budgets").length()
            val afterBudget = commands.saveBudget(budget, budgetContext.copy(requestId = "request-save-budget", recordedAt = "2026-12-05T16:12:23.000Z"))
            val budgetSummary = BookBudgetQueries.summary(afterBudget, budget.id)
            check(afterBudget.getJSONArray("budgets").length() == budgetCountBefore + 1
                && budgetSummary.baselineMinor == 5000L && budgetSummary.plannedMinor == 5000L
                && budgetSummary.spentMinor == 5500L && budgetSummary.deviationMinor == 500L
                && budgetSummary.deviationBasisPoints == 1000L
                && BookFinancialQueries.cashPosition(afterBudget, "2026-12-05") == budgetCashBefore)
            val budgetAuditCount = afterBudget.getJSONArray("audit").length()
            val repeatedBudget = commands.saveBudget(budget,
                budgetContext.copy(requestId = "request-save-budget", recordedAt = "2026-12-05T16:12:23.000Z"))
            check(repeatedBudget.getJSONArray("audit").length() == budgetAuditCount)
            proofStage = "budget-revision"
            val revisedBudget = commands.saveBudget(budget.copy(amountMinor = 6000),
                budgetContext.copy(requestId = "request-revise-budget", recordedAt = "2026-12-05T16:12:24.000Z"))
            val revisedSummary = BookBudgetQueries.summary(revisedBudget, budget.id)
            check(revisedSummary.baselineMinor == 5000L && revisedSummary.plannedMinor == 6000L
                && revisedSummary.spentMinor == 5500L && revisedSummary.deviationMinor == -500L
                && revisedSummary.deviationBasisPoints == -833L)
            proofStage = "budget-zero-boundary"
            val zeroBudget = BudgetInput("zero-month-budget-proof", "food", "2026-11", 0, 0)
            val afterZeroBudget = commands.saveBudget(zeroBudget,
                budgetContext.copy(requestId = "request-zero-budget", recordedAt = "2026-12-05T16:12:25.000Z"))
            val zeroSummary = BookBudgetQueries.summary(afterZeroBudget, zeroBudget.id)
            check(zeroSummary.baselineMinor == 0L && zeroSummary.plannedMinor == 0L && zeroSummary.deviationBasisPoints == null
                && BookFinancialQueries.cashPosition(afterZeroBudget, "2026-12-05") == budgetCashBefore)
            val revisedBudgetAuditCount = afterZeroBudget.getJSONArray("audit").length()
            val duplicateBudgetRejected = try {
                commands.saveBudget(budget.copy(id = "duplicate-month-budget-proof"),
                    budgetContext.copy(requestId = "request-duplicate-budget", recordedAt = "2026-12-05T16:12:26.000Z")); false
            } catch (_: Exception) { true }
            val negativeBudgetRejected = try {
                commands.saveBudget(budget.copy(amountMinor = -1),
                    budgetContext.copy(requestId = "request-negative-budget", recordedAt = "2026-12-05T16:12:27.000Z")); false
            } catch (_: Exception) { true }
            val invalidMonthBudgetRejected = try {
                commands.saveBudget(budget.copy(id = "invalid-month-budget-proof", month = "2026-13"),
                    budgetContext.copy(requestId = "request-invalid-month-budget", recordedAt = "2026-12-05T16:12:28.000Z")); false
            } catch (_: Exception) { true }
            val missingCategoryBudgetRejected = try {
                commands.saveBudget(zeroBudget.copy(id = "missing-category-budget-proof", categoryId = "missing-category"),
                    budgetContext.copy(requestId = "request-missing-category-budget", recordedAt = "2026-12-05T16:12:29.000Z")); false
            } catch (_: Exception) { true }
            val unsafeBudgetRejected = try {
                commands.saveBudget(zeroBudget.copy(id = "unsafe-budget-proof", amountMinor = br.com.myfinance.domain.Exact.MAX_SAFE_INTEGER + 1),
                    budgetContext.copy(requestId = "request-unsafe-budget", recordedAt = "2026-12-05T16:12:30.000Z")); false
            } catch (_: Exception) { true }
            val afterBudgetRejects = operationDb.loadBook()!!
            check(duplicateBudgetRejected && negativeBudgetRejected && invalidMonthBudgetRejected
                && missingCategoryBudgetRejected && unsafeBudgetRejected
                && afterBudgetRejects.getJSONArray("budgets").length() == budgetCountBefore + 2
                && afterBudgetRejects.getJSONArray("audit").length() == revisedBudgetAuditCount)

            proofStage = "investment-account-and-asset"
            val investmentContext = CommandContext("request-investment-account", "2026-12-05", "2026-12-05T16:12:31.000Z")
            val investmentBeforeAccount = BookFinancialQueries.financialPosition(afterBudgetRejects, "2026-12-05").investmentMinor
            val investmentAccount = AccountInput(
                id = "investment-account-proof", name = "Conta de investimento sintética", kind = "investment",
                moneyType = "digital", openingOn = "2026-10-01", openingMinor = 20000, eligible = false,
            )
            val afterInvestmentAccount = commands.saveAccount(investmentAccount, investmentContext)
            val asset = InvestmentAssetInput("investment-asset-proof", "  Ativo sintético  ", 6000, "2026-12-05")
            val afterInvestmentAsset = commands.saveInvestmentAsset(asset,
                investmentContext.copy(requestId = "request-investment-asset", recordedAt = "2026-12-05T16:12:32.000Z"))
            check(BookInvestmentQueries.position(afterInvestmentAsset, asset.id).quantity == 0L
                && BookFinancialQueries.financialPosition(afterInvestmentAsset, "2026-12-05").investmentMinor == investmentBeforeAccount + 20000L
                && (0 until afterInvestmentAsset.getJSONArray("assets").length()).map { afterInvestmentAsset.getJSONArray("assets").getJSONObject(it) }
                    .single { it.optString("id") == asset.id }.optString("name") == asset.name)
            val assetAuditCount = afterInvestmentAsset.getJSONArray("audit").length()
            val assetRequestCount = afterInvestmentAsset.getJSONArray("requests").length()
            val negativeMarketPriceRejected = try {
                commands.saveInvestmentAsset(asset.copy(id = "investment-asset-negative-proof", marketUnitPriceMinor = -1),
                    investmentContext.copy(requestId = "request-investment-asset-negative", recordedAt = "2026-12-05T16:12:32.100Z")); false
            } catch (_: Exception) { true }
            val futureAssetValuationRejected = try {
                commands.saveInvestmentAsset(asset.copy(id = "investment-asset-future-proof", valuedOn = "2026-12-06"),
                    investmentContext.copy(requestId = "request-investment-asset-future", recordedAt = "2026-12-05T16:12:32.200Z")); false
            } catch (_: Exception) { true }
            val afterAssetRejects = operationDb.loadBook()!!
            check(negativeMarketPriceRejected && futureAssetValuationRejected
                && afterAssetRejects.getJSONArray("assets").length() == afterInvestmentAsset.getJSONArray("assets").length()
                && afterAssetRejects.getJSONArray("audit").length() == assetAuditCount
                && afterAssetRejects.getJSONArray("requests").length() == assetRequestCount)

            proofStage = "investment-buy-and-query"
            val buy = InvestmentTradeInput(
                id = "investment-buy-proof", assetId = asset.id, kind = InvestmentTradeKind.BUY,
                quantity = 2_000_000, amountMinor = 10000, costBasisMinor = 0,
                accountId = investmentAccount.id, occurredOn = "2026-12-03",
            )
            val cashBeforeInvestment = BookFinancialQueries.cashPosition(afterInvestmentAsset, "2026-12-05")
            val afterBuy = commands.recordInvestmentTrade(buy,
                investmentContext.copy(requestId = "request-investment-buy", recordedAt = "2026-12-05T16:12:33.000Z"))
            val boughtPosition = BookInvestmentQueries.position(afterBuy, asset.id)
            check(boughtPosition.quantity == 2_000_000L && boughtPosition.costMinor == 10000L
                && boughtPosition.marketMinor == 12000L && boughtPosition.unrealizedGainMinor == 2000L
                && BookFinancialQueries.cashPosition(afterBuy, "2026-12-05") == cashBeforeInvestment)
            val investmentAuditCount = afterBuy.getJSONArray("audit").length()
            val repeatedBuy = commands.recordInvestmentTrade(buy,
                investmentContext.copy(requestId = "request-investment-buy", recordedAt = "2026-12-05T16:12:33.000Z"))
            check(repeatedBuy.getJSONArray("audit").length() == investmentAuditCount)

            proofStage = "investment-partial-sale"
            val sale = InvestmentTradeInput(
                id = "investment-sale-proof", assetId = asset.id, kind = InvestmentTradeKind.SELL,
                quantity = 500_000, amountMinor = 4000, costBasisMinor = 2500,
                accountId = investmentAccount.id, occurredOn = "2026-12-04",
            )
            val afterSale = commands.recordInvestmentTrade(sale,
                investmentContext.copy(requestId = "request-investment-sale", recordedAt = "2026-12-05T16:12:34.000Z"))
            val soldPosition = BookInvestmentQueries.position(afterSale, asset.id)
            val positionSummary = BookFinancialQueries.financialPosition(afterSale, "2026-12-05")
            check(soldPosition.quantity == 1_500_000L && soldPosition.costMinor == 7500L
                && soldPosition.marketMinor == 9000L && soldPosition.realizedGainMinor == 1500L
                && soldPosition.unrealizedGainMinor == 1500L && positionSummary.investmentMinor == investmentBeforeAccount + 23000L
                && positionSummary.cashMinor == cashBeforeInvestment)
            val investmentTradeCount = afterSale.getJSONArray("trades").length()
            val investmentFinalAuditCount = afterSale.getJSONArray("audit").length()
            val oversellRejected = try {
                commands.recordInvestmentTrade(sale.copy(id = "investment-oversell-proof", quantity = 1_500_001),
                    investmentContext.copy(requestId = "request-investment-oversell", recordedAt = "2026-12-05T16:12:35.000Z")); false
            } catch (_: Exception) { true }
            val fullSaleCostMismatchRejected = try {
                commands.recordInvestmentTrade(sale.copy(id = "investment-cost-mismatch-proof", quantity = 1_500_000, costBasisMinor = 7499),
                    investmentContext.copy(requestId = "request-investment-cost-mismatch", recordedAt = "2026-12-05T16:12:36.000Z")); false
            } catch (_: Exception) { true }
            val afterInvestmentRejects = operationDb.loadBook()!!
            check(oversellRejected && fullSaleCostMismatchRejected
                && afterInvestmentRejects.getJSONArray("trades").length() == investmentTradeCount
                && afterInvestmentRejects.getJSONArray("audit").length() == investmentFinalAuditCount)

            proofStage = "category-card-plan-tool-commands"
            val featureCommands = BookCommandService(operationDb)
            val featureAccount = (0 until afterInvestmentRejects.getJSONArray("accounts").length())
                .map { afterInvestmentRejects.getJSONArray("accounts").getJSONObject(it) }
                .first { it.optString("kind") == "cash" }
            val featureCategory = CategoryInput("feature-category-proof", "  Categoria sintética  ", "custom")
            val categoryContext = CommandContext("request-feature-category-proof", "2026-12-05", "2026-12-05T16:13:00.000Z")
            val afterCategory = featureCommands.saveCategory(featureCategory, categoryContext)
            check(afterCategory.getJSONArray("categories").getJSONObject(afterCategory.getJSONArray("categories").length() - 1).let {
                it.getString("id") == featureCategory.id && it.getString("name") == featureCategory.name
            })
            val categoryAuditCount = afterCategory.getJSONArray("audit").length()
            val categoryRequestCount = afterCategory.getJSONArray("requests").length()
            val invalidCategoryTypeRejected = try {
                featureCommands.saveCategory(featureCategory.copy(id = "feature-invalid-category-type", type = "unknown"),
                    categoryContext.copy(requestId = "request-feature-invalid-category-type", recordedAt = "2026-12-05T16:13:00.100Z")); false
            } catch (_: Exception) { true }
            val blankCategoryNameRejected = try {
                featureCommands.saveCategory(featureCategory.copy(id = "feature-blank-category-name", name = " "),
                    categoryContext.copy(requestId = "request-feature-blank-category", recordedAt = "2026-12-05T16:13:00.200Z")); false
            } catch (_: Exception) { true }
            val afterCategoryRejects = operationDb.loadBook()!!
            check(invalidCategoryTypeRejected && blankCategoryNameRejected
                && afterCategoryRejects.getJSONArray("categories").length() == afterCategory.getJSONArray("categories").length()
                && afterCategoryRejects.getJSONArray("audit").length() == categoryAuditCount
                && afterCategoryRejects.getJSONArray("requests").length() == categoryRequestCount)
            val card = CardInput("feature-card-proof", "  Cartão sintético  ")
            val afterCard = featureCommands.saveCard(card, categoryContext.copy(requestId = "request-feature-card-proof", recordedAt = "2026-12-05T16:13:01.000Z"))
            check(afterCard.getJSONArray("cards").getJSONObject(afterCard.getJSONArray("cards").length() - 1).let {
                it.getString("id") == card.id && it.getString("name") == card.name
            })
            val cardAuditCount = afterCard.getJSONArray("audit").length()
            val cardRequestCount = afterCard.getJSONArray("requests").length()
            val blankCardNameRejected = try {
                featureCommands.saveCard(card.copy(id = "feature-blank-card-name", name = "  "),
                    categoryContext.copy(requestId = "request-feature-blank-card", recordedAt = "2026-12-05T16:13:01.050Z")); false
            } catch (_: Exception) { true }
            val afterCardRejects = operationDb.loadBook()!!
            check(blankCardNameRejected
                && afterCardRejects.getJSONArray("cards").length() == afterCard.getJSONArray("cards").length()
                && afterCardRejects.getJSONArray("audit").length() == cardAuditCount
                && afterCardRejects.getJSONArray("requests").length() == cardRequestCount)

            proofStage = "invoice-credit-cash-idempotency"
            val invoiceAccount = (0 until afterCard.getJSONArray("accounts").length())
                .map { afterCard.getJSONArray("accounts").getJSONObject(it) }
                .first { it.optString("kind") == "cash" && it.optString("moneyType") == "digital" }
            val invoiceCard = CardInput("invoice-proof-card", "Cartão de fatura sintético")
            val invoiceCardContext = categoryContext.copy(
                requestId = "request-invoice-card-proof", recordedAt = "2026-12-05T16:13:01.100Z",
            )
            val afterInvoiceCard = featureCommands.saveCard(invoiceCard, invoiceCardContext)
            val invoiceBaselineCash = BookFinancialQueries.cashPosition(afterInvoiceCard, "2026-12-05")
            open(key).use { rawDb ->
                proveInvoicePaymentWriteRollback(
                    file, rawDb, operationDb, featureCommands, invoiceCard.id,
                    invoiceAccount.getString("id"), categoryContext,
                )
            }
            val invoicePurchase = OperationInput(
                id = "invoice-proof-purchase", title = "Compra sintética no cartão", direction = Direction.EXPENSE,
                amountMinor = 10_000, nature = Nature.COMMITMENT, occurredOn = "2026-12-05", expectedOn = null,
                accountId = invoiceAccount.getString("id"), categoryId = null, projectId = null,
                cardId = invoiceCard.id, dueOn = "2026-12-20", installmentCount = 1,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.CREDIT_CARD,
            )
            val invoicePurchaseContext = categoryContext.copy(
                requestId = "request-invoice-purchase-proof", recordedAt = "2026-12-05T16:13:01.200Z",
            )
            val afterInvoicePurchase = featureCommands.createOperation(invoicePurchase, invoicePurchaseContext)
            check(BookFinancialQueries.cashPosition(afterInvoicePurchase, "2026-12-05") == invoiceBaselineCash)
            val invoiceBeforeCredit = BookInvoiceQueries.summary(afterInvoicePurchase, invoiceCard.id, "2026-12", "2026-12-05")
            check(invoiceBeforeCredit.remainingMinor == 10_000L && invoiceBeforeCredit.payableMinor == 10_000L)

            val invoiceRefund = RefundInput(
                id = "invoice-proof-refund", operationId = invoicePurchase.id, amountMinor = 3_000,
                status = RefundStatus.PENDING, plannedOn = "2026-12-05", receivedOn = null,
                destination = RefundDestination.CARD, accountId = null, cardId = invoiceCard.id,
                reason = "Crédito sintético de teste",
            )
            val invoiceRefundContext = categoryContext.copy(
                requestId = "request-invoice-refund-proof", recordedAt = "2026-12-05T16:13:01.300Z",
            )
            val afterInvoiceRefundRequest = featureCommands.requestRefund(invoiceRefund, invoiceRefundContext)
            check(BookInvoiceQueries.summary(afterInvoiceRefundRequest, invoiceCard.id, "2026-12", "2026-12-05").creditMinor == 0L
                && BookFinancialQueries.cashPosition(afterInvoiceRefundRequest, "2026-12-05") == invoiceBaselineCash)
            val invoiceRefundReceiveContext = categoryContext.copy(
                requestId = "request-invoice-refund-receive-proof", recordedAt = "2026-12-05T16:13:01.400Z",
            )
            val afterInvoiceRefundReceive = featureCommands.receiveRefund(invoiceRefund.id, "2026-12-05", invoiceRefundReceiveContext)
            val invoiceAfterCredit = BookInvoiceQueries.summary(afterInvoiceRefundReceive, invoiceCard.id, "2026-12", "2026-12-05")
            check(invoiceAfterCredit.creditMinor == 3_000L && invoiceAfterCredit.payableMinor == 7_000L
                && BookFinancialQueries.cashPosition(afterInvoiceRefundReceive, "2026-12-05") == invoiceBaselineCash)

            val firstInvoicePayment = InvoicePaymentInput(
                cardId = invoiceCard.id, month = "2026-12", amountMinor = 4_000,
                accountId = invoiceAccount.getString("id"), settledOn = "2026-12-05", paymentMethod = PaymentMethod.PIX,
            )
            val firstInvoicePaymentContext = categoryContext.copy(
                requestId = "request-invoice-partial-payment-proof", recordedAt = "2026-12-05T16:13:01.500Z",
            )
            val afterPartialInvoicePayment = featureCommands.payInvoice(firstInvoicePayment, firstInvoicePaymentContext)
            val partialInvoiceSummary = BookInvoiceQueries.summary(afterPartialInvoicePayment, invoiceCard.id, "2026-12", "2026-12-05")
            val invoiceObligationSettlements = (0 until afterPartialInvoicePayment.getJSONArray("settlements").length())
                .map { afterPartialInvoicePayment.getJSONArray("settlements").getJSONObject(it) }
                .filter { it.optString("obligationId") == "${invoicePurchase.id}:installment:1" }
            check(partialInvoiceSummary.remainingMinor == 3_000L && partialInvoiceSummary.creditMinor == 0L
                && partialInvoiceSummary.payableMinor == 3_000L && invoiceObligationSettlements.size == 2
                && invoiceObligationSettlements.any { it.optString("method") == "card-credit"
                    && it.optString("creditRefundId") == invoiceRefund.id && it.isNull("accountId")
                    && it.optLong("amountMinor") == 3_000L }
                && invoiceObligationSettlements.any { it.optString("method") == "cash"
                    && it.optString("accountId") == invoiceAccount.getString("id")
                    && it.optLong("amountMinor") == 4_000L }
                && BookFinancialQueries.cashPosition(afterPartialInvoicePayment, "2026-12-05") == invoiceBaselineCash - 4_000L)
            val partialPaymentAuditCount = afterPartialInvoicePayment.getJSONArray("audit").length()
            val partialPaymentSettlementCount = afterPartialInvoicePayment.getJSONArray("settlements").length()
            val partialInvoiceRetry = featureCommands.payInvoice(firstInvoicePayment, firstInvoicePaymentContext)
            check(partialInvoiceRetry.getJSONArray("audit").length() == partialPaymentAuditCount
                && partialInvoiceRetry.getJSONArray("settlements").length() == partialPaymentSettlementCount
                && BookFinancialQueries.cashPosition(partialInvoiceRetry, "2026-12-05") == invoiceBaselineCash - 4_000L)
            val excessiveInvoicePaymentRejected = try {
                featureCommands.payInvoice(firstInvoicePayment.copy(amountMinor = 3_001),
                    categoryContext.copy(requestId = "request-invoice-overpayment-proof", recordedAt = "2026-12-05T16:13:01.600Z"))
                false
            } catch (_: Exception) { true }
            val afterInvoiceOverpaymentReject = operationDb.loadBook()!!
            check(excessiveInvoicePaymentRejected
                && afterInvoiceOverpaymentReject.getJSONArray("audit").length() == partialPaymentAuditCount
                && afterInvoiceOverpaymentReject.getJSONArray("settlements").length() == partialPaymentSettlementCount
                && BookFinancialQueries.cashPosition(afterInvoiceOverpaymentReject, "2026-12-05") == invoiceBaselineCash - 4_000L)
            val finalInvoicePayment = featureCommands.payInvoice(
                firstInvoicePayment.copy(amountMinor = 3_000),
                categoryContext.copy(requestId = "request-invoice-final-payment-proof", recordedAt = "2026-12-05T16:13:01.700Z"),
            )
            val paidInvoiceSummary = BookInvoiceQueries.summary(finalInvoicePayment, invoiceCard.id, "2026-12", "2026-12-05")
            check(paidInvoiceSummary.remainingMinor == 0L && paidInvoiceSummary.payableMinor == 0L
                && BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05") == invoiceBaselineCash - 7_000L)

            val plan = AcquisitionPlanInput("feature-plan-proof", "  Aquisição sintética  ", 4500, 4200, "  Intenção sem caixa  ", null)
            val planContext = categoryContext.copy(requestId = "request-feature-plan-proof", recordedAt = "2026-12-05T16:13:02.000Z")
            val cashBeforePlan = BookFinancialQueries.cashPosition(finalInvoicePayment, "2026-12-05")
            val afterPlan = featureCommands.saveAcquisitionPlan(plan, planContext)
            check(BookFinancialQueries.cashPosition(afterPlan, "2026-12-05") == cashBeforePlan
                && (0 until afterPlan.getJSONArray("plans").length()).map { afterPlan.getJSONArray("plans").getJSONObject(it) }
                    .single { it.optString("id") == plan.id }.let {
                        it.optString("title") == plan.title && it.optString("notes") == plan.notes
                    })
            val planAuditCount = afterPlan.getJSONArray("audit").length()
            val planRequestCount = afterPlan.getJSONArray("requests").length()
            val planRetry = featureCommands.saveAcquisitionPlan(plan, planContext)
            val negativePlanEstimateRejected = try {
                featureCommands.saveAcquisitionPlan(plan.copy(id = "feature-negative-plan-proof", estimatedMinor = -1),
                    planContext.copy(requestId = "request-feature-negative-plan", recordedAt = "2026-12-05T16:13:02.100Z")); false
            } catch (_: Exception) { true }
            val missingPlanProjectRejected = try {
                featureCommands.saveAcquisitionPlan(plan.copy(id = "feature-missing-project-plan-proof", projectId = "missing-project"),
                    planContext.copy(requestId = "request-feature-missing-project-plan", recordedAt = "2026-12-05T16:13:02.200Z")); false
            } catch (_: Exception) { true }
            val afterPlanRejects = operationDb.loadBook()!!
            check(planRetry.getJSONArray("audit").length() == planAuditCount
                && negativePlanEstimateRejected && missingPlanProjectRejected
                && afterPlanRejects.getJSONArray("plans").length() == afterPlan.getJSONArray("plans").length()
                && afterPlanRejects.getJSONArray("audit").length() == planAuditCount
                && afterPlanRejects.getJSONArray("requests").length() == planRequestCount)
            val paymentMethod = if (featureAccount.optString("moneyType") == "physical") PaymentMethod.PHYSICAL_CASH else PaymentMethod.PIX
            val plannedOperation = OperationInput(
                id = "feature-plan-operation-proof", title = "Compra sintética", direction = Direction.EXPENSE,
                amountMinor = 4000, nature = Nature.COMMITMENT, occurredOn = null, expectedOn = null,
                accountId = featureAccount.getString("id"), categoryId = featureCategory.id, projectId = null,
                cardId = null, dueOn = "2026-12-20", installmentCount = 2,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = paymentMethod,
            )
            val conversionContext = categoryContext.copy(requestId = "request-feature-conversion-proof", recordedAt = "2026-12-05T16:13:03.000Z")
            val converted = featureCommands.convertPlan(plan.id, plannedOperation, conversionContext)
            val convertedAuditCount = converted.getJSONArray("audit").length()
            val conversionRetry = featureCommands.convertPlan(plan.id, plannedOperation, conversionContext)
            check(conversionRetry.getJSONArray("audit").length() == convertedAuditCount)
            check(converted.getJSONArray("operations").getJSONObject(converted.getJSONArray("operations").length() - 1).getString("planId") == plan.id)
            check(converted.getJSONArray("plans").getJSONObject(converted.getJSONArray("plans").length() - 1).getString("convertedOperationId") == plannedOperation.id)
            val duplicateConversionRejected = try {
                featureCommands.convertPlan(plan.id, plannedOperation.copy(id = "feature-second-operation-proof"),
                    conversionContext.copy(requestId = "request-feature-second-conversion-proof", recordedAt = "2026-12-05T16:13:04.000Z")); false
            } catch (_: Exception) { true }
            check(duplicateConversionRejected)

            val tool = ToolInput("feature-tool-proof", "  Ferramenta sintética  ", plannedOperation.id, 501, 100, 0)
            val afterTool = featureCommands.saveTool(tool,
                categoryContext.copy(requestId = "request-feature-tool-proof", recordedAt = "2026-12-05T16:13:05.000Z"))
            check(BookToolQueries.rows(afterTool).single { it.id == tool.id }.costPerUseMinor == null
                && (0 until afterTool.getJSONArray("tools").length()).map { afterTool.getJSONArray("tools").getJSONObject(it) }
                    .single { it.optString("id") == tool.id }.optString("name") == tool.name)
            val toolAuditCount = afterTool.getJSONArray("audit").length()
            val toolRequestCount = afterTool.getJSONArray("requests").length()
            val excessiveResidualRejected = try {
                featureCommands.saveTool(tool.copy(id = "feature-tool-excessive-residual", residualMinor = 4502),
                    categoryContext.copy(requestId = "request-feature-tool-residual", recordedAt = "2026-12-05T16:13:05.100Z")); false
            } catch (_: Exception) { true }
            val negativeToolUsesRejected = try {
                featureCommands.saveTool(tool.copy(id = "feature-tool-negative-uses", uses = -1),
                    categoryContext.copy(requestId = "request-feature-tool-negative-uses", recordedAt = "2026-12-05T16:13:05.200Z")); false
            } catch (_: Exception) { true }
            val afterToolRejects = operationDb.loadBook()!!
            check(excessiveResidualRejected && negativeToolUsesRejected
                && afterToolRejects.getJSONArray("tools").length() == afterTool.getJSONArray("tools").length()
                && afterToolRejects.getJSONArray("audit").length() == toolAuditCount
                && afterToolRejects.getJSONArray("requests").length() == toolRequestCount)
            val useContext = categoryContext.copy(requestId = "request-feature-tool-use-proof", recordedAt = "2026-12-05T16:13:06.000Z")
            val afterUse = featureCommands.recordToolUse(tool.id, 2, useContext)
            val featureUseAuditCount = afterUse.getJSONArray("audit").length()
            val useRetry = featureCommands.recordToolUse(tool.id, 2, useContext)
            check(useRetry.getJSONArray("audit").length() == featureUseAuditCount
                && BookToolQueries.rows(useRetry).single { it.id == tool.id }.costPerUseMinor == 2200L)
            val featureUseRequestCount = afterUse.getJSONArray("requests").length()
            val zeroToolUseRejected = try {
                featureCommands.recordToolUse(tool.id, 0,
                    useContext.copy(requestId = "request-feature-tool-zero-use", recordedAt = "2026-12-05T16:13:06.100Z")); false
            } catch (_: Exception) { true }
            val missingToolUseRejected = try {
                featureCommands.recordToolUse("missing-tool", 1,
                    useContext.copy(requestId = "request-feature-missing-tool-use", recordedAt = "2026-12-05T16:13:06.200Z")); false
            } catch (_: Exception) { true }
            val afterToolUseRejects = operationDb.loadBook()!!
            check(zeroToolUseRejected && missingToolUseRejected
                && BookToolQueries.rows(afterToolUseRejects).single { it.id == tool.id }.costPerUseMinor == 2200L
                && afterToolUseRejects.getJSONArray("audit").length() == featureUseAuditCount
                && afterToolUseRejects.getJSONArray("requests").length() == featureUseRequestCount)

            proofStage = "preferences-and-cushion-commands"
            val afterCushion = featureCommands.setCushion(1200,
                categoryContext.copy(requestId = "request-feature-cushion-proof", recordedAt = "2026-12-05T16:13:07.000Z"))
            val cushionAuditCount = afterCushion.getJSONArray("audit").length()
            val cushionRequestCount = afterCushion.getJSONArray("requests").length()
            val negativeCushionRejected = try {
                featureCommands.setCushion(-1,
                    categoryContext.copy(requestId = "request-feature-negative-cushion", recordedAt = "2026-12-05T16:13:07.100Z")); false
            } catch (_: Exception) { true }
            val unsafeCushionRejected = try {
                featureCommands.setCushion(Long.MAX_VALUE,
                    categoryContext.copy(requestId = "request-feature-unsafe-cushion", recordedAt = "2026-12-05T16:13:07.200Z")); false
            } catch (_: Exception) { true }
            val afterCushionRejects = operationDb.loadBook()!!
            check(negativeCushionRejected && unsafeCushionRejected
                && afterCushionRejects.getLong("cushionMinor") == 1200L
                && afterCushionRejects.getJSONArray("audit").length() == cushionAuditCount
                && afterCushionRejects.getJSONArray("requests").length() == cushionRequestCount)
            val afterProfileName = featureCommands.setProfileName("Perfil sintético",
                categoryContext.copy(requestId = "request-feature-profile-name-proof", recordedAt = "2026-12-05T16:13:08.000Z"))
            val profileNameAuditCount = afterProfileName.getJSONArray("audit").length()
            val profileNameRequestCount = afterProfileName.getJSONArray("requests").length()
            val tooLongProfileNameRejected = try {
                featureCommands.setProfileName("x".repeat(51),
                    categoryContext.copy(requestId = "request-feature-long-profile-name", recordedAt = "2026-12-05T16:13:08.100Z")); false
            } catch (_: Exception) { true }
            val controlProfileNameRejected = try {
                featureCommands.setProfileName("Perfil\ninválido",
                    categoryContext.copy(requestId = "request-feature-control-profile-name", recordedAt = "2026-12-05T16:13:08.200Z")); false
            } catch (_: Exception) { true }
            val afterProfileNameRejects = operationDb.loadBook()!!
            check(tooLongProfileNameRejected && controlProfileNameRejected
                && (0 until afterProfileNameRejects.getJSONArray("preferences").length()).map {
                    afterProfileNameRejects.getJSONArray("preferences").getJSONObject(it)
                }.any { it.optString("id") == "profile-name" && it.optString("value") == "Perfil sintético" }
                && afterProfileNameRejects.getJSONArray("audit").length() == profileNameAuditCount
                && afterProfileNameRejects.getJSONArray("requests").length() == profileNameRequestCount)
            val configured = featureCommands.setPreferences("America/Sao_Paulo", "30-days",
                categoryContext.copy(requestId = "request-feature-preferences-proof", recordedAt = "2026-12-05T16:13:09.000Z"))
            check(afterCushion.getLong("cushionMinor") == 1200L
                && (0 until afterProfileName.getJSONArray("preferences").length()).map { afterProfileName.getJSONArray("preferences").getJSONObject(it) }
                    .any { it.optString("id") == "profile-name" && it.optString("value") == "Perfil sintético" }
                && (0 until configured.getJSONArray("preferences").length()).map { configured.getJSONArray("preferences").getJSONObject(it) }
                    .any { it.optString("id") == "safe-horizon" && it.optString("value") == "30-days" })
            val preferenceAuditCount = configured.getJSONArray("audit").length()
            val preferenceRequestCount = configured.getJSONArray("requests").length()
            val invalidTimeZoneRejected = try {
                featureCommands.setPreferences("Mars/Olympus", "30-days",
                    categoryContext.copy(requestId = "request-feature-invalid-time-zone", recordedAt = "2026-12-05T16:13:09.100Z")); false
            } catch (_: Exception) { true }
            val invalidSafeHorizonRejected = try {
                featureCommands.setPreferences("America/Sao_Paulo", "365-days",
                    categoryContext.copy(requestId = "request-feature-invalid-horizon", recordedAt = "2026-12-05T16:13:09.200Z")); false
            } catch (_: Exception) { true }
            val afterPreferenceRejects = operationDb.loadBook()!!
            check(invalidTimeZoneRejected && invalidSafeHorizonRejected
                && (0 until afterPreferenceRejects.getJSONArray("preferences").length()).map {
                    afterPreferenceRejects.getJSONArray("preferences").getJSONObject(it)
                }.any { it.optString("id") == "time-zone" && it.optString("value") == "America/Sao_Paulo" }
                && (0 until afterPreferenceRejects.getJSONArray("preferences").length()).map {
                    afterPreferenceRejects.getJSONArray("preferences").getJSONObject(it)
                }.any { it.optString("id") == "safe-horizon" && it.optString("value") == "30-days" }
                && afterPreferenceRejects.getJSONArray("audit").length() == preferenceAuditCount
                && afterPreferenceRejects.getJSONArray("requests").length() == preferenceRequestCount)

            proofStage = "csv-preview-import-export"
            val csvSeed = Movement(
                id = "csv-seed-proof", title = "=SOMA(1;1)\nlinha com ; e \"aspas\"", direction = Direction.EXPENSE,
                moneyType = if (featureAccount.optString("moneyType") == "physical") MoneyType.PHYSICAL else MoneyType.DIGITAL,
                amountMinor = 250, nature = Nature.REALIZED, occurredOn = "2026-12-04", settledOn = "2026-12-05",
                paymentMethod = paymentMethod, flowKind = FlowKind.EXTERNAL, accountId = featureAccount.getString("id"),
                categoryId = featureCategory.id,
            )
            val exportedCsv = MovementCsv.export(listOf(csvSeed)).replace("\"csv-seed-proof\"", "\"csv-import-proof\"")
            val csvBook = configured
            val preview = MovementCsv.preview(exportedCsv, csvBook, "2026-12-05")
            check(preview.records.single().title == csvSeed.title && preview.duplicateIds.isEmpty()
                && preview.records.single().occurredTime == null && preview.records.single().settledTime == null)
            check(exportedCsv.contains("\"'=SOMA(1;1)\nlinha com ; e \"\"aspas\"\"\""))
            val importContext = categoryContext.copy(requestId = "request-feature-csv-import-proof", recordedAt = "2026-12-05T16:13:10.000Z")
            val afterImport = featureCommands.importMovements(preview.records, importContext)
            val persistedCsvMovement = afterImport.getJSONArray("movements").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == "csv-import-proof" }
            }
            check(persistedCsvMovement.isNull("occurredTime") && persistedCsvMovement.isNull("settledTime"))
            val importedAuditCount = afterImport.getJSONArray("audit").length()
            val duplicatePreview = MovementCsv.preview(exportedCsv, afterImport, "2026-12-05")
            check(duplicatePreview.duplicateIds == listOf("csv-import-proof"))
            val importRetry = featureCommands.importMovements(preview.records, importContext)
            check(importRetry.getJSONArray("audit").length() == importedAuditCount)
            val overwriteRejected = try {
                featureCommands.importMovements(
                    listOf(preview.records.single().copy(title = "Título que não deve substituir")),
                    importContext.copy(requestId = "request-feature-csv-overwrite-proof", recordedAt = "2026-12-05T16:13:11.000Z"),
                ); false
            } catch (_: Exception) { true }
            val afterOverwriteReject = operationDb.loadBook()!!
            check(overwriteRejected
                && afterOverwriteReject.getJSONArray("movements").getJSONObject(afterOverwriteReject.getJSONArray("movements").length() - 1).getString("title") == csvSeed.title
                && afterOverwriteReject.getJSONArray("audit").length() == importedAuditCount)
            val badCsvRejected = try { MovementCsv.preview("wrong;header\n1;2", afterImport, "2026-12-05"); false } catch (_: Exception) { true }
            val repeatedIdRejected = try { MovementCsv.preview(exportedCsv + "\r\n" + exportedCsv.substringAfter("\n"), afterImport, "2026-12-05"); false } catch (_: Exception) { true }
            val missingAccountRejected = try {
                MovementCsv.preview(exportedCsv.replace(featureAccount.getString("id"), "missing-account-proof"), afterImport, "2026-12-05"); false
            } catch (_: Exception) { true }
            val futureDateRejected = try {
                MovementCsv.preview(exportedCsv.replace("2026-12-04", "2026-12-06"), afterImport, "2026-12-05"); false
            } catch (_: Exception) { true }
            val oversizedFileRejected = try { MovementCsv.parse("x".repeat(2 * 1024 * 1024 + 1)); false } catch (_: Exception) { true }
            val oversizedCellRejected = try { MovementCsv.parse("x".repeat(4001)); false } catch (_: Exception) { true }
            val tooManyRowsRejected = try { MovementCsv.parse("row\n".repeat(10_002)); false } catch (_: Exception) { true }
            check(badCsvRejected && repeatedIdRejected && missingAccountRejected && futureDateRejected
                && oversizedFileRejected && oversizedCellRejected && tooManyRowsRejected)
            proveImportedMovementBatch(operationDb, featureCommands, categoryContext)

            proofStage = "forecast-confirmation-preserves-baseline-and-payment-history"
            val forecastInput = operation.copy(
                id = "operation-forecast-confirm-proof", title = "Previsão sintética a confirmar",
                amountMinor = 10001, nature = Nature.FORECAST, occurredOn = null, initialPaidMinor = 1200,
            )
            val forecastCreateContext = operationContext.copy(requestId = "request-forecast-create-proof",
                recordedAt = "2026-12-05T16:14:00.000Z")
            val beforeForecastConfirmation = commands.createOperation(forecastInput, forecastCreateContext)
            val forecastObligations = beforeForecastConfirmation.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId") == forecastInput.id }
                    .sortedBy { it.optInt("position") }
            }
            val forecastPaymentsBefore = beforeForecastConfirmation.getJSONArray("settlements").length()
            val forecastAuditBefore = beforeForecastConfirmation.getJSONArray("audit").length()
            val forecastCashBefore = BookFinancialQueries.cashPosition(beforeForecastConfirmation, "2026-12-05")
            val belowHistoryRejected = try {
                commands.confirmOperation(
                    OperationConfirmationInput(forecastInput.id, 2999, "2026-10-25"),
                    operationContext.copy(requestId = "request-forecast-below-paid-proof", recordedAt = "2026-12-05T16:14:01.000Z"),
                ); false
            } catch (_: Exception) { true }
            check(belowHistoryRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == forecastAuditBefore
                && operationDb.loadBook()!!.getJSONArray("settlements").length() == forecastPaymentsBefore)
            val confirmationContext = operationContext.copy(requestId = "request-forecast-confirm-proof",
                recordedAt = "2026-12-05T16:14:02.000Z")
            val confirmation = OperationConfirmationInput(forecastInput.id, 10501, "2026-10-25")
            val afterForecastConfirmation = commands.confirmOperation(confirmation, confirmationContext)
            val confirmedForecast = afterForecastConfirmation.getJSONArray("operations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == forecastInput.id }
            }
            val confirmedObligations = afterForecastConfirmation.getJSONArray("obligations").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }
                    .filter { it.optString("operationId") == forecastInput.id }
                    .sortedBy { it.optInt("position") }
            }
            check(confirmedForecast.optString("nature") == "commitment"
                && confirmedForecast.optLong("amountMinor") == 10501L
                && confirmedForecast.optLong("baselineAmountMinor") == 10001L
                && confirmedForecast.optString("occurredOn") == "2026-10-25")
            check(confirmedObligations.map { it.optLong("amountMinor") } == listOf(3501L, 3500L, 3500L)
                && confirmedObligations.map { it.optString("id") } == forecastObligations.map { it.optString("id") }
                && confirmedObligations.map { it.optString("dueOn") } == forecastObligations.map { it.optString("dueOn") })
            check(afterForecastConfirmation.getJSONArray("settlements").length() == forecastPaymentsBefore
                && BookFinancialQueries.cashPosition(afterForecastConfirmation, "2026-12-05") == forecastCashBefore)
            val confirmationAuditCount = afterForecastConfirmation.getJSONArray("audit").length()
            check(commands.confirmOperation(confirmation, confirmationContext).getJSONArray("audit").length() == confirmationAuditCount)
            val confirmingTwiceRejected = try {
                commands.confirmOperation(confirmation, confirmationContext.copy(
                    requestId = "request-forecast-confirm-twice-proof", recordedAt = "2026-12-05T16:14:03.000Z",
                )); false
            } catch (_: Exception) { true }
            check(confirmingTwiceRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == confirmationAuditCount)

            proofStage = "partial-refund-generated-sequences"
            var refundFuzzState = 0x72656675L
            fun nextRefundFuzz(bound: Int): Int {
                refundFuzzState = (refundFuzzState * 1664525L + 1013904223L) and 0xffff_ffffL
                return (refundFuzzState % bound.toLong()).toInt()
            }
            var generatedReceivedMinor = 0L
            var generatedPendingMinor = 0L
            var generatedCancelledCount = 0
            repeat(24) { caseIndex ->
                val totalMinor = 100L + nextRefundFuzz(100_000)
                val partCount = 2 + nextRefundFuzz(4)
                val operationId = "refund-property-operation-$caseIndex"
                val operationContext = categoryContext.copy(
                    requestId = "request-$operationId", recordedAt = "2026-12-05T16:15:00.000Z",
                )
                val operation = OperationInput(
                    id = operationId, title = "Compra de cartão sintética $caseIndex", direction = Direction.EXPENSE,
                    amountMinor = totalMinor, nature = Nature.COMMITMENT, occurredOn = "2026-12-05", expectedOn = null,
                    accountId = invoiceAccount.getString("id"), categoryId = null, projectId = null, cardId = invoiceCard.id,
                    dueOn = "2027-01-20", installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.CREDIT_CARD,
                )
                val cashBeforeGeneratedRefunds = BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05")
                var current = featureCommands.createOperation(operation, operationContext)
                check(BookFinancialQueries.cashPosition(current, "2026-12-05") == cashBeforeGeneratedRefunds)

                var remainingMinor = totalMinor
                val generatedParts = mutableListOf<Long>()
                repeat(partCount) { partIndex ->
                    val minimumForRemainingParts = (partCount - partIndex - 1).toLong()
                    val partMinor = if (partIndex == partCount - 1) remainingMinor
                        else 1L + nextRefundFuzz((remainingMinor - minimumForRemainingParts).toInt())
                    generatedParts += partMinor
                    remainingMinor -= partMinor
                }
                check(remainingMinor == 0L && generatedParts.all { it > 0L } && generatedParts.sum() == totalMinor)

                generatedParts.forEachIndexed { partIndex, partMinor ->
                    val refundId = "$operationId-refund-$partIndex"
                    val refund = RefundInput(
                        id = refundId, operationId = operationId, amountMinor = partMinor,
                        status = RefundStatus.PENDING, plannedOn = "2026-12-05", receivedOn = null,
                        destination = RefundDestination.CARD, accountId = null, cardId = invoiceCard.id,
                        reason = "Parte sintética gerada $partIndex",
                    )
                    val requestContext = categoryContext.copy(
                        requestId = "request-$refundId", recordedAt = "2026-12-05T16:15:01.000Z",
                    )
                    current = featureCommands.requestRefund(refund, requestContext)
                    if (partIndex % 3 == 0) {
                        current = featureCommands.cancelRefund(refundId,
                            requestContext.copy(requestId = "request-cancel-$refundId"))
                        generatedCancelledCount += 1
                        val replacementId = "$refundId-replacement"
                        val replacement = refund.copy(id = replacementId, reason = "Reposição sintética $partIndex")
                        val replacementContext = requestContext.copy(requestId = "request-$replacementId")
                        current = featureCommands.requestRefund(replacement, replacementContext)
                        if ((caseIndex + partIndex) % 2 == 0) {
                            current = featureCommands.receiveRefund(replacementId, "2026-12-05",
                                replacementContext.copy(requestId = "request-receive-$replacementId"))
                            generatedReceivedMinor += partMinor
                        } else generatedPendingMinor += partMinor
                    } else if ((caseIndex + partIndex) % 2 == 0) {
                        current = featureCommands.receiveRefund(refundId, "2026-12-05",
                            requestContext.copy(requestId = "request-receive-$refundId"))
                        generatedReceivedMinor += partMinor
                    } else generatedPendingMinor += partMinor
                }
                val operationRefunds = (0 until current.getJSONArray("refunds").length())
                    .map { current.getJSONArray("refunds").getJSONObject(it) }
                    .filter { it.optString("operationId") == operationId }
                val activeRefunds = operationRefunds.filter { it.optString("status") != "cancelled" }
                val receivedMinor = activeRefunds.filter { it.optString("status") == "received" }.sumOf { it.getLong("amountMinor") }
                val pendingMinor = activeRefunds.filter { it.optString("status") == "pending" }.sumOf { it.getLong("amountMinor") }
                check(activeRefunds.sumOf { it.getLong("amountMinor") } == totalMinor
                    && receivedMinor + pendingMinor == totalMinor
                    && operationRefunds.any { it.optString("status") == "cancelled" })
                check(BookFinancialQueries.cashPosition(current, "2026-12-05") == cashBeforeGeneratedRefunds)

                val auditBeforeExcess = current.getJSONArray("audit").length()
                val requestCountBeforeExcess = current.getJSONArray("requests").length()
                val excessRejected = try {
                    featureCommands.requestRefund(
                        RefundInput(
                            id = "$operationId-refund-excess", operationId = operationId, amountMinor = 1,
                            status = RefundStatus.PENDING, plannedOn = "2026-12-05", receivedOn = null,
                            destination = RefundDestination.CARD, accountId = null, cardId = invoiceCard.id,
                            reason = "Excesso sintético",
                        ),
                        categoryContext.copy(requestId = "request-$operationId-refund-excess", recordedAt = "2026-12-05T16:15:02.000Z"),
                    ); false
                } catch (_: Exception) { true }
                val afterExcess = operationDb.loadBook()!!
                check(excessRejected
                    && afterExcess.getJSONArray("refunds").length() == current.getJSONArray("refunds").length()
                    && afterExcess.getJSONArray("audit").length() == auditBeforeExcess
                    && afterExcess.getJSONArray("requests").length() == requestCountBeforeExcess
                    && BookFinancialQueries.cashPosition(afterExcess, "2026-12-05") == cashBeforeGeneratedRefunds)
            }
            check(generatedReceivedMinor > 0 && generatedPendingMinor > 0 && generatedCancelledCount > 0)

            proveMaximumSafeRefundBoundary(categoryContext)
        }
    }

    private fun proveInvestmentDividendForecastLifecycle(session: VaultService.VaultSession) {
        proofStage = "investment-dividend-forecast-not-cash"
        val dividendOpeningOn = "${session.snapshot().getString("openingMonth")}-01"
        val dividendAccount = AccountInput(
            id = "dividend-cash-proof", name = "Conta de recebimento sintética", kind = "cash",
            moneyType = "digital", openingOn = dividendOpeningOn, openingMinor = 0, eligible = true,
        )
        val dividendAccountBook = session.saveAccount(dividendAccount, CommandContext(
            "request-dividend-account", "2026-12-05", "2026-12-05T16:00:03.500Z",
        ))
        val assetId = "investment-dividend-asset"
        val assetBook = session.saveInvestmentAsset(InvestmentAssetInput(
            id = assetId, name = "FII sintético", marketUnitPriceMinor = 5_000, valuedOn = "2026-12-05",
            estimatedDividendPerUnitMinor = 125, dividendPeriodMonths = 1, nextDividendOn = "2026-12-10",
        ), CommandContext("request-dividend-asset", "2026-12-05", "2026-12-05T16:00:04.000Z"))
        val tradeBook = session.recordInvestmentTrade(InvestmentTradeInput(
            id = "investment-dividend-buy", assetId = assetId, kind = InvestmentTradeKind.BUY,
            quantity = 2_000_000, amountMinor = 10_000, costBasisMinor = 0,
            accountId = dividendAccount.id, occurredOn = "2026-12-05",
        ), CommandContext("request-dividend-buy", "2026-12-05", "2026-12-05T16:00:05.000Z"))
        val beforeFlows = BookMovementQueries.cashFlows(tradeBook, "2027-02-28").map { it.movement }
            .filter { it.flowKind == FlowKind.INVESTMENT_DIVIDEND }
        check(beforeFlows.map { it.expectedOn to it.amountMinor } == listOf(
            "2026-12-10" to 250L, "2027-01-10" to 250L, "2027-02-10" to 250L,
        ))
        val cashBeforeReceipt = BookFinancialQueries.cashPosition(tradeBook, "2026-12-11")
        val positionBeforeReceipt = BookInvestmentQueries.position(tradeBook, assetId)
        check(BookFinancialQueries.cashPosition(tradeBook, "2026-12-09") == cashBeforeReceipt)

        val received = session.saveInvestmentDividend(InvestmentDividendInput(
            id = "investment-dividend-receipt", assetId = assetId, amountMinor = 275,
            receivedOn = "2026-12-12", expectedOn = "2026-12-10", accountId = dividendAccount.id,
        ), CommandContext("request-dividend-received", "2026-12-12", "2026-12-12T16:00:00.000Z"))
        val receivedFlows = BookMovementQueries.cashFlows(received, "2027-02-28").map { it.movement }
            .filter { it.flowKind == FlowKind.INVESTMENT_DIVIDEND }
        val linkedReceipt = receivedFlows.single { it.nature == Nature.REALIZED }
        check(linkedReceipt.amountMinor == 275L && linkedReceipt.expectedOn == "2026-12-10" && linkedReceipt.settledOn == "2026-12-12")
        check(receivedFlows.none { it.nature == Nature.FORECAST && it.expectedOn == "2026-12-10" }
            && receivedFlows.count { it.nature == Nature.FORECAST } == 2)
        check(BookFinancialQueries.cashPosition(received, "2026-12-11") == BookFinancialQueries.cashPosition(tradeBook, "2026-12-11")
            && BookFinancialQueries.cashPosition(received, "2026-12-12") == BookFinancialQueries.cashPosition(tradeBook, "2026-12-12") + 275L
            && BookInvestmentQueries.position(received, assetId) == positionBeforeReceipt)
    }

    private fun operation(book: JSONObject, id: String): JSONObject =
        (0 until book.getJSONArray("operations").length())
            .map { book.getJSONArray("operations").getJSONObject(it) }
            .single { it.optString("id") == id }

    private fun proveEligibleSafeSpendHorizon() {
        val accounts = JSONArray()
            .put(JSONObject().put("id", "eligible-cash").put("name", "Caixa elegível")
                .put("kind", "cash").put("moneyType", "digital").put("openingMinor", 1_000).put("eligible", true))
            .put(JSONObject().put("id", "excluded-cash").put("name", "Caixa excluído")
                .put("kind", "cash").put("moneyType", "digital").put("openingMinor", 50_000).put("eligible", false))
            .put(JSONObject().put("id", "investment").put("name", "Investimento ilíquido")
                .put("kind", "investment").put("moneyType", "digital").put("openingMinor", 1_000_000).put("eligible", false))

        fun movement(id: String, date: String, amountMinor: Long, accountId: String?, flowKind: String?, direction: String = "income"): JSONObject =
            JSONObject().put("id", id).put("title", id).put("currency", "BRL").put("direction", direction)
                .put("moneyType", "digital").put("amountMinor", amountMinor).put("nature", "forecast")
                .put("occurredOn", JSONObject.NULL).put("expectedOn", date).put("plannedSettlementOn", date)
                .put("settledOn", JSONObject.NULL).put("accountId", accountId ?: JSONObject.NULL)
                .put("flowKind", flowKind ?: JSONObject.NULL)

        val movements = JSONArray()
            .put(movement("unassigned-investment-income", "2026-10-26", 90_000, null, "investment"))
            .put(movement("excluded-cash-income", "2026-10-27", 80_000, "excluded-cash", "external"))
            .put(movement("eligible-income", "2026-11-03", 4_000, "eligible-cash", "external"))
            .put(movement("excluded-cash-income-later", "2026-11-03", 70_000, "excluded-cash", "external"))
            .put(movement("eligible-expense-on-income-day", "2026-11-03", 2_000, "eligible-cash", "external", "expense"))

        val book = JSONObject().put("openingMonth", "2026-10").put("cushionMinor", 0)
            .put("accounts", accounts).put("movements", movements).put("baselineMovements", JSONArray())
            .put("operations", JSONArray()).put("obligations", JSONArray()).put("settlements", JSONArray())
            .put("refunds", JSONArray()).put("cards", JSONArray()).put("transfers", JSONArray())
            .put("assets", JSONArray()).put("trades", JSONArray()).put("recurrenceRules", JSONArray())
            .put("recurrenceExceptions", JSONArray())
            .put("preferences", JSONArray().put(JSONObject().put("id", "safe-horizon").put("value", "next-income")))
            .put("reserves", JSONArray()
                .put(JSONObject().put("id", "eligible-reserve").put("accountId", "eligible-cash").put("amountMinor", 250))
                .put(JSONObject().put("id", "excluded-reserve").put("accountId", "excluded-cash").put("amountMinor", 20_000)))

        val conservative = BookSafeSpendQueries.estimate(book, "2026-10-25", SafeSpendScenario.CONSERVATIVE)
            ?: error("A entrada elegível deve definir o horizonte do disponível seguro.")
        val expected = BookSafeSpendQueries.estimate(book, "2026-10-25", SafeSpendScenario.EXPECTED)
            ?: error("A entrada elegível deve definir o horizonte do disponível seguro.")
        check(conservative.horizonDate == "2026-11-03" && expected.horizonDate == "2026-11-03")
        check(conservative.spendableMinor == -1_250L && expected.spendableMinor == 750L)

        val noEligibleIncome = JSONObject(book.toString())
        val remainingMovements = noEligibleIncome.getJSONArray("movements")
        for (index in remainingMovements.length() - 1 downTo 0) {
            if (remainingMovements.getJSONObject(index).getString("id") == "eligible-income") remainingMovements.remove(index)
        }
        check(BookMovementQueries.nextEligibleIncomeDate(noEligibleIncome, "2026-10-25", setOf("eligible-cash")) == null)
        check(BookSafeSpendQueries.estimate(noEligibleIncome, "2026-10-25", SafeSpendScenario.CONSERVATIVE) == null)

        val dividendOnly = JSONObject(noEligibleIncome.toString())
        dividendOnly.getJSONArray("assets").put(JSONObject()
            .put("id", "safe-horizon-dividend-asset").put("name", "Ativo sintético")
            .put("marketUnitPriceMinor", 1_000).put("valuedOn", "2026-10-20")
            .put("estimatedDividendPerUnitMinor", 500).put("dividendPeriodMonths", 1).put("nextDividendOn", "2026-10-26"))
        dividendOnly.getJSONArray("trades").put(JSONObject()
            .put("id", "safe-horizon-dividend-buy").put("assetId", "safe-horizon-dividend-asset")
            .put("kind", "buy").put("quantity", 2_000_000).put("amountMinor", 2_000)
            .put("costBasisMinor", 0).put("accountId", "investment").put("occurredOn", "2026-10-20"))
        val projectedDividends = BookMovementQueries.cashFlows(dividendOnly, "2026-12-31").map { it.movement }
            .filter { it.flowKind == FlowKind.INVESTMENT_DIVIDEND && it.nature == Nature.FORECAST }
        check(projectedDividends.map { it.plannedSettlementOn } == listOf("2026-10-26", "2026-11-26", "2026-12-26"))
        check(BookMovementQueries.nextEligibleIncomeDate(dividendOnly, "2026-10-25", setOf("eligible-cash")) == null)
        check(BookSafeSpendQueries.estimate(dividendOnly, "2026-10-25", SafeSpendScenario.EXPECTED) == null)
    }

    private fun provePreV4BackupRestore(store: SqlCipherBookDatabase) {
        proofStage = "backup-pre-v4-normalization"
        val originalBook = store.loadBook() ?: error("Livro SQLCipher não foi carregado antes da prova do backup legado.")
        val legacyBook = EmptyBookFactory.create(originalBook.getString("openingMonth"))
        legacyBook.remove("investmentDividends")
        val legacyAsset = JSONObject().put("id", "pre-v4-asset").put("name", "Ativo legado")
            .put("marketUnitPriceMinor", 1_200).put("valuedOn", "2026-12-01")
        legacyBook.put("assets", JSONArray().put(legacyAsset))
        val legacyExpected = JSONObject(legacyBook.toString()).put("investmentDividends", JSONArray())
        val encryptPassword = freshPassword()
        val decryptPassword = encryptPassword.copyOf()
        val plaintext = legacyBook.toString().toByteArray(Charsets.UTF_8)
        val envelope = try { LegacyEnvelope.seal(plaintext, "backup", encryptPassword) }
            finally { plaintext.fill(0); encryptPassword.fill('\u0000') }
        val authenticatedLegacy = try { LegacyBookBackup.decrypt(envelope, decryptPassword) }
            finally { decryptPassword.fill('\u0000') }
        check(authenticatedLegacy.getJSONArray("investmentDividends").length() == 0)
        store.restoreBook(authenticatedLegacy, store.currentRevision())
        val restoredLegacy = store.loadBook() ?: error("Backup anterior à v4 não foi aberto.")
        LegacySchemaProof.verifyBookJson(restoredLegacy, legacyExpected)
        val restoredLegacyAsset = restoredLegacy.getJSONArray("assets").getJSONObject(0)
        check(!restoredLegacyAsset.has("estimatedDividendPerUnitMinor") && !restoredLegacyAsset.has("dividendPeriodMonths")
            && !restoredLegacyAsset.has("nextDividendOn"))
        store.restoreBook(originalBook, store.currentRevision())
        val restoredOriginal = store.loadBook() ?: error("Livro original não foi restaurado após a prova do backup legado.")
        LegacySchemaProof.verifyBookJson(restoredOriginal, originalBook)
    }

    private fun prove() {
        proofStage = "money-parser"
        check(Money.parseBrlToMinor("10,50") == 1050L)
        check(Money.parseBrlToMinor("0,00") == null)
        check(Money.parseBrlToMinor("-10,50") == null)
        check(Money.parseBrlToMinor("-10,50", allowNegative = true) == -1050L)
        check(Money.parseBrlToMinor("0,00", allowZero = true) == 0L)
        check(Money.parseBrlToMinor("-0,00", allowNegative = true, allowZero = true) == 0L)
        check(Money.parseBrlToMinor("90.071.992.547.409,91", allowZero = true) != null)
        check(Money.parseBrlToMinor("90.071.992.547.409,92", allowZero = true) == null)
        proveBiometricEnvelopeParsing()
        proofStage = "cipher-version-missing-fails-closed"
        proveMissingCipherVersionGate()
        proofStage = "cipher-open"
        System.loadLibrary("sqlcipher")
        val file = File.createTempFile("cipher-proof-", ".db", cacheDir)
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val wrong = ByteArray(32).also(SecureRandom()::nextBytes)
        fun rawKey(bytes: ByteArray): ByteArray = ("x'" + bytes.joinToString("") { "%02x".format(it) } + "'").toByteArray(Charsets.US_ASCII)
        val key = rawKey(random); val wrongKey = rawKey(wrong)
        proofStage = "typescript-kotlin-command-parity"
        CommandParityProof.run(this, random) { proofStage = it }
        // A wrong key must never trigger SQLCipher's default corruption handler, which may delete a database.
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun openFile(target: File, password: ByteArray): SQLiteDatabase = SQLiteDatabase.openDatabase(target.path, password, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, noDelete, null)
        fun open(password: ByteArray): SQLiteDatabase = openFile(file, password)
        fun scalar(db: SQLiteDatabase, query: String): String = db.rawQuery(query, emptyArray()).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        var proofCompleted = false
        try {
            proofStage = "schema-fixture"
            val fixture = assets.open("legacy-schema-proof.json").bufferedReader().use { it.readText() }
            open(key).use { db ->
                check(scalar(db, "PRAGMA cipher_version").isNotBlank())
                db.execSQL("PRAGMA foreign_keys = ON")
                check(scalar(db, "PRAGMA foreign_keys") == "1")
                db.execSQL("CREATE TABLE proof (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("INSERT INTO proof VALUES (?, ?)", arrayOf<Any>(1, "ficticio"))
                db.beginTransaction()
                try { db.execSQL("INSERT INTO proof VALUES (?, ?)", arrayOf<Any>(2, "rollback")) } finally { db.endTransaction() }
                check(scalar(db, "SELECT count(*) FROM proof") == "1")
            }
            check(!file.readBytes().take(16).toByteArray().contentEquals("SQLite format 3\u0000".toByteArray()))
            proofStage = "plaintext-sqlite-fails-closed-without-deletion"
            provePlaintextSqliteRejected(random)
            val rejected = try { open(wrongKey).use { scalar(it, "SELECT count(*) FROM sqlite_master") }; false } catch (_: Exception) { true }
            check(rejected && file.exists())
            val noKeyRejected = try { open(byteArrayOf()).use { scalar(it, "SELECT count(*) FROM sqlite_master") }; false } catch (_: Exception) { true }
            check(noKeyRejected && file.exists())
            open(key).use { db ->
                check(scalar(db, "PRAGMA integrity_check") == "ok")
                check(scalar(db, "SELECT value FROM proof WHERE id = 1") == "ficticio")
                check(scalar(db, "SELECT count(*) FROM proof") == "1")
                LegacySchemaProof.verify(db, fixture)
            }
            open(key).use { db ->
                db.execSQL("PRAGMA foreign_keys = ON")
                LegacySchemaProof.verifySaved(db, fixture)
                db.execSQL("DROP TABLE investmentDividends")
                db.execSQL("PRAGMA user_version = 1")
                db.execSQL("CREATE TRIGGER abort_v2_update BEFORE UPDATE ON categories BEGIN SELECT RAISE(ABORT, 'synthetic migration failure'); END")
            }
            val v2BeforeFailure = file.readBytes()
            proofStage = "v2-open-attempt"
            val v2Failure = try { SqlCipherBookDatabase.open(file, random).close(); null } catch (error: Throwable) { error }
            proofStage = if (v2Failure == null) "v2-did-not-fail" else "v2-failure-type"
            check(v2Failure is IOException && file.exists())
            proofStage = "v2-rollback-preserved"
            check(file.readBytes().contentEquals(v2BeforeFailure))
            proofStage = "v2-persisted-check"
            open(key).use { db ->
                check(scalar(db, "PRAGMA user_version") == "1")
                proofStage = "v2-category-check"
                val legacyCategory = db.rawQuery("SELECT payload FROM categories WHERE id = 'legacy-project-category'", emptyArray()).use { cursor ->
                    check(cursor.moveToFirst()); JSONObject(cursor.getString(0))
                }
                check(!legacyCategory.has("type"))
                db.execSQL("DROP TRIGGER abort_v2_update")
            }
            proofStage = "v2-migration-open"
            SqlCipherBookDatabase.open(file, random).use { check(it.schemaVersion == 4) }
            proofStage = "v2-migration-compare"
            open(key).use { db ->
                LegacySchemaProof.verifyMigrated(db, fixture) { proofStage = it }
                proofStage = "v3-rollback-setup"
                db.execSQL("DROP TABLE investmentDividends")
                db.execSQL("PRAGMA user_version = 2")
                val oldProjects = mutableListOf<Pair<String, String>>()
                db.rawQuery("SELECT id, payload FROM projects ORDER BY rowid", emptyArray()).use { cursor ->
                    while (cursor.moveToNext()) oldProjects += cursor.getString(0) to cursor.getString(1)
                }
                for ((id, payload) in oldProjects) {
                    val project = JSONObject(payload)
                    project.remove("effectiveFrom"); project.remove("closedOn")
                    db.execSQL("UPDATE projects SET payload = ? WHERE id = ?", arrayOf<Any>(project.toString(), id))
                }
                db.execSQL("CREATE TRIGGER abort_v3_update BEFORE UPDATE ON projects BEGIN SELECT RAISE(ABORT, 'synthetic migration failure'); END")
            }
            val v3BeforeFailure = file.readBytes()
            proofStage = "v3-rollback-check"
            val rejectedV3 = try { SqlCipherBookDatabase.open(file, random).close(); false } catch (_: IOException) { true }
            check(rejectedV3 && file.exists())
            proofStage = "v3-rollback-preserved"
            check(file.readBytes().contentEquals(v3BeforeFailure))
            open(key).use { db ->
                check(scalar(db, "PRAGMA user_version") == "2")
                db.rawQuery("SELECT payload FROM projects", emptyArray()).use { cursor ->
                    while (cursor.moveToNext()) {
                        val project = JSONObject(cursor.getString(0))
                        check(!project.has("effectiveFrom") && !project.has("closedOn"))
                    }
                }
                db.execSQL("DROP TRIGGER abort_v3_update")
            }
            proofStage = "v3-migration"
            SqlCipherBookDatabase.open(file, random).use { check(it.schemaVersion == 4) }
            proofStage = "v4-rollback-setup"
            open(key).use { db ->
                LegacySchemaProof.verifyMigrated(db, fixture)
                db.execSQL("PRAGMA user_version = 3")
            }
            val v4BeforeFailure = file.readBytes()
            proofStage = "v4-rollback-check"
            val rejectedV4 = try { SqlCipherBookDatabase.open(file, random).close(); false } catch (_: IOException) { true }
            check(rejectedV4 && file.exists() && file.readBytes().contentEquals(v4BeforeFailure))
            open(key).use { db ->
                check(scalar(db, "PRAGMA user_version") == "3")
                check(scalar(db, "SELECT count(*) FROM movements") == JSONObject(fixture).getJSONObject("migratedBook")
                    .getJSONArray("movements").length().toString())
                db.execSQL("DROP TABLE investmentDividends")
            }
            proofStage = "v4-migration-retry"
            SqlCipherBookDatabase.open(file, random).use { check(it.schemaVersion == 4) }
            open(key).use { db -> LegacySchemaProof.verifyMigrated(db, fixture) }
            proofStage = "future-version-setup"
            open(key).use { db ->
                LegacySchemaProof.verifyMigrated(db, fixture) { proofStage = it }
                db.execSQL("PRAGMA user_version = 5")
                val rejectedFuture = try { LegacySnapshotReader.read(db); false } catch (_: IllegalArgumentException) { true }
                check(rejectedFuture)
            }
            val futureVersionBytes = file.readBytes()
            proofStage = "future-version-production-open"
            val rejectedProductionFuture = try { SqlCipherBookDatabase.open(file, random).close(); false } catch (_: IOException) { true }
            check(rejectedProductionFuture)
            proofStage = "future-version-preserved"
            check(file.exists() && file.readBytes().contentEquals(futureVersionBytes))
            open(key).use { db ->
                check(scalar(db, "PRAGMA user_version") == "5")
                check(scalar(db, "PRAGMA integrity_check") == "ok")
                db.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { check(!it.moveToFirst()) }
                db.execSQL("PRAGMA user_version = 4")
                LegacySchemaProof.verifyMigrated(db, fixture)
            }
            proveV1MigrationRollback(random, key)
            proofStage = "wrong-key-check"
            val rejectedProductionWrongKey = try { SqlCipherBookDatabase.open(file, wrong).close(); false } catch (_: IOException) { true }
            check(rejectedProductionWrongKey && file.exists())
            val rejectedProductionNoKey = try { SqlCipherBookDatabase.open(file, byteArrayOf()).close(); false } catch (_: IllegalArgumentException) { true }
            check(rejectedProductionNoKey && file.exists())

            proofStage = "backup-book-load"
            val book = JSONObject(fixture).getJSONObject("book")
            proofStage = "safe-spend-query"
            val safeConservative = BookSafeSpendQueries.estimate(book, "2026-10-23", SafeSpendScenario.CONSERVATIVE)
                ?: error("A fixture sintética deve conter entrada prevista no horizonte escolhido.")
            val safeExpected = BookSafeSpendQueries.estimate(book, "2026-10-23", SafeSpendScenario.EXPECTED)
                ?: error("A fixture sintética deve conter entrada prevista no horizonte escolhido.")
            check(safeConservative.horizonDate == "2026-10-27"
                && safeExpected.spendableMinor >= safeConservative.spendableMinor)
            proofStage = "safe-spend-eligible-horizon"
            proveEligibleSafeSpendHorizon()
            proofStage = "backup-encrypt"
            val encryptionPassword = freshPassword()
            val decryptionPassword = encryptionPassword.copyOf()
            val envelope = try { LegacyBookBackup.encrypt(JSONObject(book.toString()), encryptionPassword) }
                finally { encryptionPassword.fill('\u0000') }
            proofStage = "backup-decrypt"
            val restored = try { LegacyBookBackup.decrypt(envelope, decryptionPassword) }
                finally { decryptionPassword.fill('\u0000') }
            proofStage = "backup-compare"
            LegacySchemaProof.verifyBookJson(restored, book)

            proofStage = "backup-reject-wrong-password"
            val wrongPasswordRejected = try { LegacyBookBackup.decrypt(envelope, freshPassword()); false } catch (_: Exception) { true }
            check(wrongPasswordRejected)

            proofStage = "backup-reject-tampered"
            val tagStart = envelope.indexOf("\"tag\":\"") + 7
            check(tagStart >= 7)
            val changedTag = if (envelope[tagStart] == '0') '1' else '0'
            val tampered = envelope.replaceRange(tagStart, tagStart + 1, changedTag.toString())
            val tamperedRejected = try { LegacyBookBackup.decrypt(tampered, freshPassword()); false } catch (_: Exception) { true }
            check(tamperedRejected)

            proofStage = "backup-reject-format"
            val unknownVersionRejected = try { LegacyBookBackup.decrypt(envelope.replaceFirst("\"version\":1", "\"version\":99"), freshPassword()); false } catch (_: Exception) { true }
            val truncatedRejected = try { LegacyBookBackup.decrypt(envelope.dropLast(1), freshPassword()); false } catch (_: Exception) { true }
            val duplicateKeyRejected = try { LegacyBookBackup.decrypt(envelope.replaceFirst("{", "{\"format\":\"myfinance\","), freshPassword()); false } catch (_: Exception) { true }
            val deeplyNestedJson = "[".repeat(65) + "0" + "]".repeat(65)
            val excessiveNestingRejected = try {
                LegacyBookBackup.decode(deeplyNestedJson.toByteArray(Charsets.UTF_8))
                false
            } catch (_: IllegalArgumentException) { true }
            check(unknownVersionRejected && truncatedRejected && duplicateKeyRejected && excessiveNestingRejected)

            proofStage = "backup-restore-rollback"
            val store = SqlCipherBookDatabase.open(file, random)
            try {
                provePreV4BackupRestore(store)
                proofStage = "backup-restore-rollback"
                val expectedRevision = store.currentRevision()
                open(key).use { db -> db.execSQL("CREATE TRIGGER abort_restore BEFORE INSERT ON movements BEGIN SELECT RAISE(ABORT, 'synthetic restore failure'); END") }
                val restoreFailed = try { store.restoreBook(restored, expectedRevision); false } catch (_: Exception) { true }
                check(restoreFailed && store.currentRevision() == expectedRevision)
                open(key).use { db -> LegacySchemaProof.verifyRestored(db, JSONObject(fixture).getJSONObject("migratedBook")) }
                open(key).use { db -> db.execSQL("DROP TRIGGER abort_restore") }

                proofStage = "backup-restore-stale-revision"
                val staleRevisionRejected = try { store.restoreBook(restored, (store.currentRevision() ?: 0) + 1); false } catch (_: Exception) { true }
                check(staleRevisionRejected)

                proofStage = "backup-restore-commit"
                store.restoreBook(restored, store.currentRevision())
            } finally { store.close() }
            open(key).use { db -> LegacySchemaProof.verifyRestored(db, book) }

            proveOperationCommandCommit(file, random, key) { password -> open(password) }

            SqlCipherBookDatabase.open(file, random).use { operationDb ->
                proveRecurrenceCancellationRollback(operationDb, file, key)
                proveRecurrenceMaterializationRollback(operationDb, file, key)
                proveMaterializedRecurrenceOverrideRollback(operationDb, file, key)
            }
            proveInvestmentDividendAtomicRollback()
            provePartiallyPaidStockRemainderRollback()
            proveAccountReserveTransferIsRecordedNormally()
            proveLinkedReserveCashToInvestmentTransfer()
            proveTransferRejectsPerAccountSafeIntegerOverflow()
            proveCustomerSaleReturn()
            proveUnreceivedSaleCancellation()
            provePartiallyReceivedSaleCancellation()
            provePendingRefundCancellationRollback()
            proveRefundEligibilityAfterPaymentCorrection()
            proveNextEligibleIncomeWithMovedOverride()
            proveNextEligibleIncomeAtCalendarBoundary()
            provePersistedLongRecurrenceBoundary()

            proveVaultRejectsUnsafeAggregateImport()
            proofStage = "vault-profile-create"
            val vault = VaultService(this)
            val localPassword = freshPassword()
            val unlockPassword = localPassword.copyOf()
            val session = vault.createProfile("Perfil fictício", localPassword, "2026-10", "2026-12")
            session.close()
            proofStage = "vault-profile-reopen"
            val reopenedSession = vault.unlock(unlockPassword, "2026-12")
            try {
                val empty = reopenedSession.snapshot()
                check(empty.getJSONArray("movements").length() == 0 && empty.getJSONArray("accounts").length() == 0)
                check(empty.getString("openingMonth") == "2026-10")

                proofStage = "movement-command-commit"
                val simple = Movement(
                    id = "movement-command-proof", title = "Movimento fictício", direction = Direction.EXPENSE,
                    moneyType = MoneyType.DIGITAL, amountMinor = 1250, nature = Nature.REALIZED,
                    occurredOn = "2026-09-12", settledOn = "2026-09-14",
                )
                val simpleContext = CommandContext("request-simple-proof", "2026-12-05", "2026-12-05T16:00:00.000Z")
                val afterSimple = reopenedSession.saveMovement(simple, simpleContext)
                check(afterSimple.getJSONArray("movements").length() == 1)
                check(afterSimple.getString("openingMonth") == "2026-09")
                val savedSimple = afterSimple.getJSONArray("movements").getJSONObject(0)
                check(savedSimple.getString("occurredOn") == "2026-09-12" && savedSimple.getString("settledOn") == "2026-09-14")
                val duplicate = reopenedSession.saveMovement(simple, simpleContext)
                check(duplicate.getJSONArray("audit").length() == 1 && duplicate.getJSONArray("requests").length() == 1)
                val mismatchedRetry = try {
                    reopenedSession.saveMovement(simple.copy(amountMinor = 1251), simpleContext); false
                } catch (_: Exception) { true }
                check(mismatchedRetry)

                proofStage = "movement-command-reject"
                val badMovementRejected = try {
                    reopenedSession.saveMovement(simple.copy(id = "movement-invalid-proof", amountMinor = 0),
                        simpleContext.copy(requestId = "request-invalid-proof", recordedAt = "2026-12-05T16:00:02.000Z")); false
                } catch (_: Exception) { true }
                check(badMovementRejected && reopenedSession.snapshot().getJSONArray("audit").length() == 1)

                proofStage = "forecast-reconciliation-preserves-baseline-and-posts-cash-once"
                val forecast = Movement(
                    id = "movement-forecast-reconciliation-proof", title = "Compra prevista",
                    direction = Direction.EXPENSE, moneyType = MoneyType.DIGITAL, amountMinor = 60_000,
                    nature = Nature.FORECAST, expectedOn = "2026-12-04", plannedSettlementOn = "2026-12-05",
                )
                val forecastSaveContext = CommandContext(
                    "request-forecast-reconciliation-save", "2026-12-05", "2026-12-05T16:00:02.500Z",
                )
                val savedForecast = reopenedSession.saveMovement(forecast, forecastSaveContext)
                val forecastFlows = BookMovementQueries.cashFlows(savedForecast, "2026-12-31").map { it.movement }
                    .filter { it.id == forecast.id }
                val cashBeforeReconciliation = BookFinancialQueries.cashPosition(savedForecast, "2026-12-05")
                check(forecastFlows.size == 1 && forecastFlows.single().nature == Nature.FORECAST
                    && forecastFlows.single().amountMinor == 60_000L
                    && cashBeforeReconciliation == BookFinancialQueries.cashPosition(afterSimple, "2026-12-05"))

                val realized = forecast.copy(
                    title = "Compra realizada", amountMinor = 63_600, nature = Nature.REALIZED,
                    occurredOn = "2026-12-04", expectedOn = null, settledOn = "2026-12-05", plannedSettlementOn = null,
                )
                val reconciled = reopenedSession.saveMovement(realized, forecastSaveContext.copy(
                    requestId = "request-forecast-reconciliation-realize", recordedAt = "2026-12-05T16:00:03.000Z",
                ))
                val reconciledRows = (0 until reconciled.getJSONArray("movements").length())
                    .map { reconciled.getJSONArray("movements").getJSONObject(it) }
                    .filter { it.optString("id") == forecast.id }
                val reconciledFlows = BookMovementQueries.cashFlows(reconciled, "2026-12-31").map { it.movement }
                    .filter { it.id == forecast.id }
                val reconciliationAudit = (0 until reconciled.getJSONArray("audit").length())
                    .map { reconciled.getJSONArray("audit").getJSONObject(it) }
                    .single { it.optString("requestId") == "request-forecast-reconciliation-realize" }
                val movementChange = (0 until reconciliationAudit.getJSONArray("changes").length())
                    .map { reconciliationAudit.getJSONArray("changes").getJSONObject(it) }
                    .single { it.optString("table") == "movements" && it.optString("id") == forecast.id }
                check(reconciledRows.size == 1 && reconciledRows.single().optString("nature") == "realized"
                    && reconciledRows.single().optLong("amountMinor") == 63_600L
                    && reconciledFlows.size == 1 && reconciledFlows.single().nature == Nature.REALIZED
                    && reconciledFlows.single().amountMinor == 63_600L
                    && BookFinancialQueries.cashPosition(reconciled, "2026-12-05") == cashBeforeReconciliation - 63_600L
                    && movementChange.getJSONObject("before").optLong("amountMinor") == 60_000L
                    && movementChange.getJSONObject("before").optString("nature") == "forecast"
                    && movementChange.getJSONObject("after").optLong("amountMinor") == 63_600L
                    && movementChange.getJSONObject("after").optString("nature") == "realized")

                proofStage = "movement-series-commit"
                val monthly = Movement(
                    id = "movement-series-proof", title = "Série fictícia", direction = Direction.EXPENSE,
                    moneyType = MoneyType.DIGITAL, amountMinor = 3000, nature = Nature.REALIZED,
                    occurredOn = "2026-01-31", settledOn = "2026-02-02",
                )
                val afterSeries = reopenedSession.saveMovementSeries(monthly, "2026-03", "rule-series-proof",
                    CommandContext("request-series-proof", "2026-12-05", "2026-12-05T16:00:03.000Z"))
                check(afterSeries.getJSONArray("recurrenceRules").length() == 1)
                check(afterSeries.getJSONArray("recurrenceRules").getJSONObject(0).getLong("count") == 3L)
                val firstSeriesOccurrence = (0 until afterSeries.getJSONArray("movements").length())
                    .map { afterSeries.getJSONArray("movements").getJSONObject(it) }
                    .single { it.optString("recurrenceKey") == "rule-series-proof:0" }
                check(firstSeriesOccurrence.getString("id") == "movement-series-proof")
                val forecasts = Recurrences.simpleForecasts(
                    RecurrenceRule("rule-series-proof", "Série fictícia", 1, RecurrenceKind.MONTHLY,
                        "2026-01-31", 1, count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                        contractual = false, amountMinor = 3000, direction = Direction.EXPENSE, simpleTemplate = monthly),
                    emptyList(), setOf("rule-series-proof:0"), "2026-12-31",
                )
                check(forecasts.map { it.expectedOn } == listOf("2026-02-28", "2026-03-31"))
                proofStage = "monthly-series-cash-flow-query"
                val derivedSeries = BookMovementQueries.cashFlows(afterSeries, "2026-12-31").map { it.movement }
                    .filter { it.recurrenceKey?.startsWith("rule-series-proof:") == true }
                check(derivedSeries.map { it.recurrenceKey } == listOf("rule-series-proof:0", "rule-series-proof:1", "rule-series-proof:2"))
                check(derivedSeries.drop(1).map { it.expectedOn } == listOf("2026-02-28", "2026-03-31"))
                check(derivedSeries.drop(1).map { it.plannedSettlementOn } == listOf("2026-03-02", "2026-04-02"))
                proofStage = "simple-series-cancel-all-pending"
                val simplePendingRuleId = "rule-simple-pending-proof"
                val simplePendingContext = CommandContext("request-simple-pending-series-proof", "2026-12-05", "2026-12-05T16:00:04.000Z")
                val simplePendingSeries = reopenedSession.saveMovementSeries(
                    monthly.copy(id = "movement-simple-pending-proof"), "2026-03", simplePendingRuleId, simplePendingContext,
                )
                val simplePendingCancelContext = simplePendingContext.copy(
                    requestId = "request-simple-pending-cancel-proof", recordedAt = "2026-12-05T16:00:04.500Z",
                )
                val afterSimplePendingCancel = reopenedSession.cancelRecurrence(
                    simplePendingRuleId, RecurrenceScope.PENDING, 0, null, false, simplePendingCancelContext,
                )
                val simplePendingFlows = BookMovementQueries.cashFlows(afterSimplePendingCancel, "2026-12-31").map { it.movement }
                    .filter { it.recurrenceKey?.startsWith("$simplePendingRuleId:") == true }
                val simplePendingExceptions = afterSimplePendingCancel.getJSONArray("recurrenceExceptions").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }
                        .filter { it.optString("ruleId") == simplePendingRuleId }
                }
                val simplePendingRule = afterSimplePendingCancel.getJSONArray("recurrenceRules").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == simplePendingRuleId }
                }
                check(simplePendingFlows.map { it.recurrenceKey } == listOf("$simplePendingRuleId:0")
                    && simplePendingExceptions.map { it.optLong("position") to it.optString("action") }
                        .toSet() == setOf(1L to "skip", 2L to "skip")
                    && simplePendingRule.isNull("canceledFrom"))
                check(reopenedSession.cancelRecurrence(
                    simplePendingRuleId, RecurrenceScope.PENDING, 0, null, false, simplePendingCancelContext,
                ).getJSONArray("audit").length() == afterSimplePendingCancel.getJSONArray("audit").length())

                proofStage = "recurrence-single-occurrence-skip"
                val recurrenceActionContext = CommandContext("request-recurrence-skip-proof", "2026-12-05", "2026-12-05T16:00:05.000Z")
                val skippedBook = reopenedSession.saveRecurrenceException(
                    RecurrenceException("rule-series-proof:exception:1", "rule-series-proof", 1, ExceptionAction.SKIP), recurrenceActionContext,
                )
                val skippedSeries = BookMovementQueries.cashFlows(skippedBook, "2026-12-31").map { it.movement }
                    .filter { it.recurrenceKey?.startsWith("rule-series-proof:") == true }
                check(skippedSeries.map { it.recurrenceKey } == listOf("rule-series-proof:0", "rule-series-proof:2"))
                val skipAuditCount = skippedBook.getJSONArray("audit").length()
                check(reopenedSession.saveRecurrenceException(
                    RecurrenceException("rule-series-proof:exception:1", "rule-series-proof", 1, ExceptionAction.SKIP), recurrenceActionContext,
                ).getJSONArray("audit").length() == skipAuditCount)
                val firstOccurrenceSkipRejected = try {
                    reopenedSession.saveRecurrenceException(
                        RecurrenceException("rule-series-proof:exception:0", "rule-series-proof", 0, ExceptionAction.SKIP),
                        recurrenceActionContext.copy(requestId = "request-recurrence-first-skip-proof", recordedAt = "2026-12-05T16:00:06.000Z"),
                    ); false
                } catch (_: Exception) { true }
                check(firstOccurrenceSkipRejected && reopenedSession.snapshot().getJSONArray("audit").length() == skipAuditCount)

                proofStage = "recurrence-single-occurrence-override"
                val overrideContext = recurrenceActionContext.copy(requestId = "request-recurrence-override-proof", recordedAt = "2026-12-05T16:00:07.000Z")
                val override = RecurrenceException("rule-series-proof:exception:2", "rule-series-proof", 2, ExceptionAction.OVERRIDE,
                    date = "2026-03-29", amountMinor = 3500, title = "Exceção sintética")
                val overriddenBook = reopenedSession.saveRecurrenceException(override, overrideContext)
                val overriddenOccurrence = BookMovementQueries.cashFlows(overriddenBook, "2026-12-31").map { it.movement }
                    .single { it.recurrenceKey == "rule-series-proof:2" }
                check(overriddenOccurrence.title == "Exceção sintética" && overriddenOccurrence.amountMinor == 3500L
                    && overriddenOccurrence.expectedOn == "2026-03-29" && overriddenOccurrence.plannedSettlementOn == "2026-04-02")
                proveOccurrenceOverrideStability(skippedBook, overriddenBook, "rule-series-proof")
                val overrideAuditCount = overriddenBook.getJSONArray("audit").length()
                check(reopenedSession.saveRecurrenceException(override, overrideContext).getJSONArray("audit").length() == overrideAuditCount)

                proofStage = "recurrence-cancel-from-occurrence"
                val cancelledFuture = reopenedSession.cancelSimpleRecurrence("rule-series-proof", RecurrenceScope.FUTURE, 2,
                    recurrenceActionContext.copy(requestId = "request-recurrence-cancel-future-proof", recordedAt = "2026-12-05T16:00:08.000Z"))
                val cancelledRule = cancelledFuture.getJSONArray("recurrenceRules").getJSONObject(0)
                val remainingSeries = BookMovementQueries.cashFlows(cancelledFuture, "2026-12-31").map { it.movement }
                    .filter { it.recurrenceKey?.startsWith("rule-series-proof:") == true }
                check(cancelledRule.optString("canceledFrom") == "2026-03-31"
                    && remainingSeries.map { it.recurrenceKey } == listOf("rule-series-proof:0"))

                proofStage = "recurrence-after-completion-and-condition"
                val recurrenceOpeningOn = "${reopenedSession.snapshot().getString("openingMonth")}-01"
                val recurrenceAccount = AccountInput(
                    id = "recurrence-proof-account", name = "Conta da recorrência sintética",
                    kind = "cash", moneyType = "digital", openingOn = recurrenceOpeningOn, openingMinor = 0, eligible = true,
                )
                reopenedSession.saveAccount(recurrenceAccount,
                    recurrenceActionContext.copy(requestId = "request-recurrence-account-proof", recordedAt = "2026-12-05T16:00:09.000Z"))
                val completionRule = RecurrenceRule(
                    id = "after-completion-proof", title = "Revisão após uso", version = 1,
                    kind = RecurrenceKind.AFTER_COMPLETION, anchorOn = "2026-10-15", interval = 6,
                    endOn = null, count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    canceledFrom = null, contractual = false, amountMinor = 2300,
                    direction = Direction.INCOME, accountId = recurrenceAccount.id, categoryId = null, projectId = null,
                    lastCompletedOn = null, completedCount = 0, conditionNote = null,
                )
                val completionContext = recurrenceActionContext.copy(
                    requestId = "request-after-completion-rule", recordedAt = "2026-12-05T16:00:10.000Z",
                )
                val afterCompletionRule = proveRecurrenceSaveIdempotency(reopenedSession, completionRule, completionContext)
                proveSimpleRecurrenceRuleReattachment(random)
                val initialCompletionForecasts = BookMovementQueries.cashFlows(afterCompletionRule, "2026-12-31")
                    .map { it.movement }.filter { it.recurrenceKey?.startsWith("after-completion-proof:") == true }
                check(initialCompletionForecasts.map { it.recurrenceKey to it.expectedOn } == listOf("after-completion-proof:0" to "2026-10-15"))
                val completeContext = recurrenceActionContext.copy(
                    requestId = "request-after-completion-done", recordedAt = "2026-12-05T16:00:11.000Z",
                )
                val completedCycle = reopenedSession.completeRecurrence(completionRule.id, "2026-12-05", completeContext)
                val completedRuleRow = completedCycle.getJSONArray("recurrenceRules").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == completionRule.id }
                }
                check(completedRuleRow.getString("lastCompletedOn") == "2026-12-05" && completedRuleRow.getLong("completedCount") == 1L)
                check(reopenedSession.completeRecurrence(completionRule.id, "2026-12-05", completeContext).getJSONArray("audit").length()
                    == completedCycle.getJSONArray("audit").length())
                val nextCompletion = BookMovementQueries.cashFlows(completedCycle, "2027-06-30").map { it.movement }
                    .single { it.recurrenceKey == "after-completion-proof:1" }
                check(nextCompletion.expectedOn == "2027-06-05" && nextCompletion.nature == Nature.FORECAST)
                val isolatedIncomeBook = JSONObject(completedCycle.toString())
                    .put("movements", JSONArray()).put("operations", JSONArray()).put("obligations", JSONArray())
                    .put("settlements", JSONArray()).put("refunds", JSONArray()).put("transfers", JSONArray()).put("trades", JSONArray())
                    .put("recurrenceRules", JSONArray().put(completedRuleRow)).put("recurrenceExceptions", JSONArray())
                check(BookMovementQueries.nextEligibleIncomeDate(
                    isolatedIncomeBook, "2026-12-06", setOf(recurrenceAccount.id),
                ) == "2027-06-05")
                val materializeContext = recurrenceActionContext.copy(
                    requestId = "request-after-completion-materialize", recordedAt = "2026-12-05T16:00:12.000Z",
                )
                val materializedCycle = reopenedSession.materializeRecurrenceOccurrence(
                    completionRule.id, 1, "2027-06-30", materializeContext,
                )
                val materializedOperation = materializedCycle.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("recurrenceKey") == "after-completion-proof:1" }
                }
                check(materializedOperation.getString("nature") == "forecast" && materializedOperation.getLong("amountMinor") == 2300L)
                val linkedForecast = BookMovementQueries.cashFlows(materializedCycle, "2027-06-30")
                    .single { it.movement.recurrenceKey == "after-completion-proof:1" }
                check(linkedForecast.movement.expectedOn == "2027-06-05" && linkedForecast.movement.amountMinor == 2300L)
                val materializedAuditCount = materializedCycle.getJSONArray("audit").length()
                check(reopenedSession.materializeRecurrenceOccurrence(completionRule.id, 1, "2027-06-30", materializeContext)
                    .getJSONArray("audit").length() == materializedAuditCount)

                val intervalRule = completionRule.copy(
                    id = "interval-days-proof", title = "Filtro fictício", kind = RecurrenceKind.INTERVAL,
                    anchorOn = "2026-12-05", interval = 15, count = 3, direction = Direction.EXPENSE,
                    lastCompletedOn = null, completedCount = 0, conditionNote = null,
                )
                val intervalContext = recurrenceActionContext.copy(
                    requestId = "request-interval-days-rule", recordedAt = "2026-12-05T16:00:13.000Z",
                )
                val withInterval = reopenedSession.saveRecurrenceRule(intervalRule, intervalContext)
                val intervalForecasts = BookMovementQueries.cashFlows(withInterval, "2027-01-31")
                    .map { it.movement }.filter { it.recurrenceKey?.startsWith("interval-days-proof:") == true }
                    .sortedBy { it.expectedOn }
                check(intervalForecasts.map { it.recurrenceKey to it.expectedOn } == listOf(
                    "interval-days-proof:0" to "2026-12-05",
                    "interval-days-proof:1" to "2026-12-20",
                    "interval-days-proof:2" to "2027-01-04",
                ))
                check(Recurrences.nextOccurrence(intervalRule, emptyList(), "2026-12-18")?.let { it.key to it.date }
                    == ("interval-days-proof:1" to "2026-12-20"))

                val conditionRule = completionRule.copy(
                    id = "condition-proof", title = "Estoque baixo", kind = RecurrenceKind.CONDITION,
                    anchorOn = "2026-12-05", interval = 1, count = null, direction = Direction.EXPENSE,
                    conditionNote = "Sugerir compra quando o estoque ficar abaixo de 2 unidades",
                )
                val conditionContext = recurrenceActionContext.copy(
                    requestId = "request-condition-rule", recordedAt = "2026-12-05T16:00:14.000Z",
                )
                val withCondition = reopenedSession.saveRecurrenceRule(conditionRule, conditionContext)
                check(BookMovementQueries.cashFlows(withCondition, "2027-12-31").none {
                    it.movement.recurrenceKey?.startsWith("condition-proof:") == true
                })
                check(Recurrences.nextOccurrence(
                    conditionRule, emptyList(), "2026-12-05",
                ) == null)
                val beforeInvalidCondition = withCondition.getJSONArray("audit").length()
                val missingConditionRejected = try {
                    reopenedSession.saveRecurrenceRule(conditionRule.copy(id = "condition-empty-proof", conditionNote = null),
                        conditionContext.copy(requestId = "request-condition-empty", recordedAt = "2026-12-05T16:00:15.000Z")); false
                } catch (_: Exception) { true }
                check(missingConditionRejected && reopenedSession.snapshot().getJSONArray("audit").length() == beforeInvalidCondition)

                val invalidSeriesRejected = try {
                    reopenedSession.saveMovementSeries(monthly.copy(id = "movement-too-long-proof"), "2029-02", "rule-too-long-proof",
                        CommandContext("request-too-long-proof", "2026-12-05", "2026-12-05T16:00:09.000Z")); false
                } catch (_: Exception) { true }
                check(invalidSeriesRejected && reopenedSession.snapshot().getJSONArray("audit").length() == beforeInvalidCondition)

                proofStage = "recurrence-revision-commit"
                val revisionRule = RecurrenceRule(
                    id = "revision-series-proof", title = "Série antes da revisão", version = 1,
                    kind = RecurrenceKind.MONTHLY, anchorOn = "2026-11-05", interval = 1,
                    endOn = null, count = 4, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    canceledFrom = null, contractual = false, amountMinor = 6000,
                    direction = Direction.EXPENSE, accountId = recurrenceAccount.id, categoryId = null, projectId = null,
                )
                val revisionRuleContext = CommandContext(
                    "request-revision-rule-proof", "2026-12-05", "2026-12-05T16:00:20.000Z",
                )
                reopenedSession.saveRecurrenceRule(revisionRule, revisionRuleContext)
                val revisionFirst = reopenedSession.materializeRecurrenceOccurrence(
                    revisionRule.id, 0, "2026-11-30",
                    revisionRuleContext.copy(requestId = "request-revision-first-proof", recordedAt = "2026-12-05T16:00:21.000Z"),
                )
                val firstRevisionOperationId = "occurrence:${revisionRule.id}:0"
                val firstRevisionObligationId = "$firstRevisionOperationId:installment:1"
                check(revisionFirst.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.any { it.optString("id") == firstRevisionOperationId }
                })
                reopenedSession.settlePayment(
                    SettlementInput(
                        id = "revision-first-payment-proof", obligationId = firstRevisionObligationId,
                        amountMinor = 1000, settledOn = "2026-12-05", accountId = recurrenceAccount.id,
                        method = SettlementMethod.CASH, creditRefundId = null, paymentMethod = PaymentMethod.PIX,
                    ),
                    revisionRuleContext.copy(requestId = "request-revision-first-payment-proof", recordedAt = "2026-12-05T16:00:22.000Z"),
                )
                reopenedSession.materializeRecurrenceOccurrence(
                    revisionRule.id, 1, "2026-12-31",
                    revisionRuleContext.copy(requestId = "request-revision-second-proof", recordedAt = "2026-12-05T16:00:23.000Z"),
                )
                val revisionBefore = reopenedSession.snapshot()
                val revisionBeforeCash = BookFinancialQueries.cashPosition(revisionBefore, "2026-12-05")
                val secondRevisionOperationId = "occurrence:${revisionRule.id}:1"
                val secondRevisionObligationId = "$secondRevisionOperationId:installment:1"
                val revisionContext = CommandContext(
                    "request-revise-series-proof", "2026-12-05", "2026-12-05T16:00:24.000Z",
                )
                val revisedSeries = reopenedSession.reviseRecurrence(
                    revisionRule.id, 0, 7500, "Série depois da revisão", revisionContext,
                )
                val revisedRuleRow = revisedSeries.getJSONArray("recurrenceRules").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == revisionRule.id }
                }
                val savedRevision = revisedRuleRow.getJSONArray("revisions").getJSONObject(0)
                val revisedFirstOperation = revisedSeries.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == firstRevisionOperationId }
                }
                val revisedSecondOperation = revisedSeries.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == secondRevisionOperationId }
                }
                val revisedSecondObligation = revisedSeries.getJSONArray("obligations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == secondRevisionObligationId }
                }
                check(revisedRuleRow.getLong("version") == 2L && revisedRuleRow.getJSONArray("revisions").length() == 1
                    && savedRevision.getLong("fromPosition") == 0L && savedRevision.getLong("amountMinor") == 7500L)
                check(revisedFirstOperation.getString("title") == revisionRule.title
                    && revisedFirstOperation.getLong("amountMinor") == revisionRule.amountMinor
                    && revisedFirstOperation.getLong("baselineAmountMinor") == revisionRule.amountMinor
                    && revisedSecondOperation.getString("title") == "Série depois da revisão"
                    && revisedSecondOperation.getLong("amountMinor") == 7500L
                    && revisedSecondOperation.getLong("baselineAmountMinor") == revisionRule.amountMinor
                    && revisedSecondObligation.getLong("amountMinor") == 7500L
                    && revisedSecondObligation.getString("dueOn") == "2026-12-05"
                    && revisedSeries.getJSONArray("settlements").let { rows ->
                        (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == "revision-first-payment-proof" }
                            .getLong("amountMinor") == 1000L
                    }
                    && BookFinancialQueries.cashPosition(revisedSeries, "2026-12-05") == revisionBeforeCash)
                val revisedFuture = BookMovementQueries.cashFlows(revisedSeries, "2027-01-31")
                    .single { it.movement.recurrenceKey == "${revisionRule.id}:2" }.movement
                check(revisedFuture.title == "Série depois da revisão · recorrência" && revisedFuture.amountMinor == 7500L)
                val revisedAuditCount = revisedSeries.getJSONArray("audit").length()
                val retryRevision = reopenedSession.reviseRecurrence(
                    revisionRule.id, 0, 7500, "Série depois da revisão", revisionContext,
                )
                check(retryRevision.getJSONArray("audit").length() == revisedAuditCount
                    && retryRevision.getJSONArray("requests").length() == revisedSeries.getJSONArray("requests").length())
                val invalidRevisionRejected = try {
                    reopenedSession.reviseRecurrence(
                        revisionRule.id, 0, -1, "Valor inválido",
                        revisionContext.copy(requestId = "request-invalid-series-revision", recordedAt = "2026-12-05T16:00:25.000Z"),
                    ); false
                } catch (_: Exception) { true }
                check(invalidRevisionRejected && reopenedSession.snapshot().getJSONArray("audit").length() == revisedAuditCount)

                proofStage = "recurrence-exception-paid-occurrence-rejected"
                val beforePaidException = reopenedSession.snapshot()
                val paidOccurrenceOverrideRejected = try {
                    reopenedSession.saveRecurrenceException(
                        RecurrenceException(
                            id = "${revisionRule.id}:exception:0", ruleId = revisionRule.id, position = 0,
                            action = ExceptionAction.OVERRIDE, date = "2026-11-10", amountMinor = 5000,
                            title = "Tentativa de reescrita de pagamento",
                        ),
                        revisionContext.copy(
                            requestId = "request-paid-recurrence-exception-rejected",
                            recordedAt = "2026-12-05T16:00:25.500Z",
                        ),
                    ); false
                } catch (_: Exception) { true }
                check(paidOccurrenceOverrideRejected && beforePaidException.toString() == reopenedSession.snapshot().toString())

                proofStage = "recurrence-simple-revision-guard"
                val simpleRevisionMovement = Movement(
                    id = "simple-revision-guard-movement", title = "Série simples protegida", direction = Direction.EXPENSE,
                    moneyType = MoneyType.DIGITAL, amountMinor = 2000, nature = Nature.FORECAST,
                    expectedOn = "2026-12-15", plannedSettlementOn = "2026-12-15", paymentMethod = PaymentMethod.PIX,
                    flowKind = FlowKind.EXTERNAL, accountId = recurrenceAccount.id,
                )
                val simpleRevisionContext = CommandContext(
                    "request-simple-revision-series-proof", "2026-12-05", "2026-12-05T16:00:26.000Z",
                )
                reopenedSession.saveMovementSeries(simpleRevisionMovement, "2027-01", "simple-revision-guard-series", simpleRevisionContext)
                val beforeSimpleRevisionReject = reopenedSession.snapshot().getJSONArray("audit").length()
                val materializedSimpleTemplateReject = try {
                    reopenedSession.reviseRecurrence(
                        "simple-revision-guard-series", 0, 2500, "Revisão insegura",
                        simpleRevisionContext.copy(requestId = "request-simple-revision-guard", recordedAt = "2026-12-05T16:00:27.000Z"),
                    ); false
                } catch (_: Exception) { true }
                check(materializedSimpleTemplateReject && reopenedSession.snapshot().getJSONArray("audit").length() == beforeSimpleRevisionReject)

                proofStage = "promote-forecast-movement"
                val promoteForecast = Movement(
                    id = "promote-forecast-proof", title = "Previsão promovida", direction = Direction.EXPENSE,
                    moneyType = MoneyType.DIGITAL, amountMinor = 2500, nature = Nature.FORECAST,
                    expectedOn = "2026-12-20", plannedSettlementOn = "2026-12-21", paymentMethod = PaymentMethod.PIX,
                    flowKind = FlowKind.EXTERNAL,
                )
                val promoteForecastContext = CommandContext(
                    "request-promote-forecast-save", "2026-12-05", "2026-12-05T16:00:28.000Z",
                )
                reopenedSession.saveMovement(promoteForecast, promoteForecastContext)
                val forecastCashBeforePromotion = BookFinancialQueries.cashPosition(reopenedSession.snapshot(), "2026-12-05")
                val promotedForecast = reopenedSession.promoteMovement(
                    promoteForecast.id,
                    promoteForecastContext.copy(requestId = "request-promote-forecast", recordedAt = "2026-12-05T16:00:29.000Z"),
                )
                val promotedForecastOperation = promotedForecast.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == promoteForecast.id }
                }
                val promotedForecastObligation = promotedForecast.getJSONArray("obligations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("operationId") == promoteForecast.id }
                }
                check(promotedForecast.getJSONArray("movements").let { rows ->
                    (0 until rows.length()).none { rows.getJSONObject(it).optString("id") == promoteForecast.id }
                } && promotedForecastOperation.getString("nature") == "forecast"
                    && promotedForecastOperation.getString("accountId") == recurrenceAccount.id
                    && promotedForecastOperation.getLong("baselineAmountMinor") == 2500L
                    && promotedForecastObligation.getString("plannedOn") == "2026-12-21"
                    && promotedForecast.getJSONArray("settlements").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("obligationId") == promotedForecastObligation.optString("id") }
                    }
                    && BookMovementQueries.cashFlows(promotedForecast, "2026-12-31").count { it.operationId == promoteForecast.id } == 1
                    && BookFinancialQueries.cashPosition(promotedForecast, "2026-12-05") == forecastCashBeforePromotion)
                val promotedForecastAuditCount = promotedForecast.getJSONArray("audit").length()
                check(reopenedSession.promoteMovement(
                    promoteForecast.id,
                    promoteForecastContext.copy(requestId = "request-promote-forecast", recordedAt = "2026-12-05T16:00:29.000Z"),
                ).getJSONArray("audit").length() == promotedForecastAuditCount)

                proofStage = "promote-realized-movement"
                val promoteRealized = Movement(
                    id = "promote-realized-proof", title = "Fato promovido", direction = Direction.EXPENSE,
                    moneyType = MoneyType.DIGITAL, amountMinor = 5000, nature = Nature.REALIZED,
                    occurredOn = "2026-12-04", settledOn = "2026-12-05", paymentMethod = PaymentMethod.PIX,
                    flowKind = FlowKind.EXTERNAL, accountId = recurrenceAccount.id,
                )
                val promoteRealizedContext = CommandContext(
                    "request-promote-realized-save", "2026-12-05", "2026-12-05T16:00:30.000Z",
                )
                reopenedSession.saveMovement(promoteRealized, promoteRealizedContext)
                val realizedCashBeforePromotion = BookFinancialQueries.cashPosition(reopenedSession.snapshot(), "2026-12-05")
                val promotedRealized = reopenedSession.promoteMovement(
                    promoteRealized.id,
                    promoteRealizedContext.copy(requestId = "request-promote-realized", recordedAt = "2026-12-05T16:00:31.000Z"),
                )
                val promotedRealizedOperation = promotedRealized.getJSONArray("operations").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == promoteRealized.id }
                }
                val promotedInitialPayment = promotedRealized.getJSONArray("settlements").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == "${promoteRealized.id}:initial:1" }
                }
                check(promotedRealizedOperation.getString("nature") == "commitment"
                    && promotedRealizedOperation.getLong("amountMinor") == promoteRealized.amountMinor
                    && promotedRealizedOperation.getLong("baselineAmountMinor") == promoteRealized.amountMinor
                    && promotedInitialPayment.getString("settledOn") == promoteRealized.settledOn
                    && promotedInitialPayment.getString("method") == "cash"
                    && promotedInitialPayment.getLong("amountMinor") == promoteRealized.amountMinor
                    && promotedRealized.getJSONArray("movements").let { rows ->
                        (0 until rows.length()).none { rows.getJSONObject(it).optString("id") == promoteRealized.id }
                    }
                    && BookMovementQueries.cashFlows(promotedRealized, "2026-12-31").count { it.operationId == promoteRealized.id } == 1
                    && BookFinancialQueries.cashPosition(promotedRealized, "2026-12-05") == realizedCashBeforePromotion)
                val promotedRealizedAuditCount = promotedRealized.getJSONArray("audit").length()
                val recurringPromotionRejected = try {
                    reopenedSession.promoteMovement(
                        simpleRevisionMovement.id,
                        promoteRealizedContext.copy(requestId = "request-promote-series-reject", recordedAt = "2026-12-05T16:00:32.000Z"),
                    ); false
                } catch (_: Exception) { true }
                check(recurringPromotionRejected && reopenedSession.snapshot().getJSONArray("audit").length() == promotedRealizedAuditCount)

                proveInvestmentDividendForecastLifecycle(reopenedSession)

                proofStage = "vault-authorized-payload-retroactive-reopen"
                val authorizedProfilePayload = reopenedSession.profilePayloadCopy()
                reopenedSession.close()
                val reopenedFromAuthorizedPayload = vault.unlockFromBiometricPayload(authorizedProfilePayload, "2026-12")
                try {
                    val retroactiveBook = reopenedFromAuthorizedPayload.snapshot()
                    check(reopenedFromAuthorizedPayload.profileOpeningMonth == "2026-10")
                    check(retroactiveBook.getString("openingMonth") < reopenedFromAuthorizedPayload.profileOpeningMonth)
                } finally {
                    reopenedFromAuthorizedPayload.close()
                    authorizedProfilePayload.fill(0)
                }
            } finally { reopenedSession.close() }
            proofStage = "vault-wrong-password"
            val rejectedVaultPassword = try { vault.unlock(freshPassword(), "2026-12").close(); false } catch (_: Exception) { true }
            check(rejectedVaultPassword)

            proofStage = "vault-reset-for-backup-restore-proof"
            check(getSharedPreferences("myfinance-vault-v1", MODE_PRIVATE).edit().clear().commit())
            SQLiteDatabase.deleteDatabase(getDatabasePath(SqlCipherBookDatabase.DATABASE_NAME))
            File(filesDir, "myfinance-initial-book.pending.mfb").delete()
            File(filesDir, "myfinance-initial-book.pending.mfb.tmp").delete()

            proofStage = "vault-create-from-authenticated-backup"
            val restoredLocalPassword = freshPassword()
            val reauthenticatePassword = restoredLocalPassword.copyOf()
            val restoreRecoveryPassword = freshPassword()
            val restoreDecryptionPassword = restoreRecoveryPassword.copyOf()
            val backupForRestore = LegacyBookBackup.encrypt(JSONObject(book.toString()), restoreRecoveryPassword)
            val imported = LegacyBookBackup.decrypt(backupForRestore, restoreDecryptionPassword)
            val restoredSession = vault.createProfileFromBackup("Perfil restaurado fictício", restoredLocalPassword, "2026-12", imported)
            try {
                val importedSnapshot = restoredSession.snapshot()
                proofStage = "vault-restore-content-compare"
                LegacySchemaProof.verifyBookJson(importedSnapshot, book)

                proofStage = "vault-export-requires-local-password"
                val badReauthenticationPassword = freshPassword()
                val badExportRecoveryPassword = freshPassword()
                val wrongLocalPasswordRejected = try {
                    restoredSession.encryptBackup(badReauthenticationPassword, badExportRecoveryPassword); false
                } catch (_: Exception) { true }
                check(wrongLocalPasswordRejected && badReauthenticationPassword.all { it == '\u0000' }
                    && badExportRecoveryPassword.all { it == '\u0000' })

                val samePassword = freshPassword()
                val sameRecoveryPassword = samePassword.copyOf()
                val reusedPasswordRejected = try {
                    restoredSession.encryptBackup(samePassword, sameRecoveryPassword); false
                } catch (_: IllegalArgumentException) { true }
                check(reusedPasswordRejected && samePassword.all { it == '\u0000' }
                    && sameRecoveryPassword.all { it == '\u0000' })

                proofStage = "vault-export-encrypted-backup"
                val exportRecoveryPassword = freshPassword()
                val exportDecryptionPassword = exportRecoveryPassword.copyOf()
                val exportedBackup = restoredSession.encryptBackup(reauthenticatePassword, exportRecoveryPassword)
                val exportedBook = LegacyBookBackup.decrypt(exportedBackup, exportDecryptionPassword)
                LegacySchemaProof.verifyBookJson(exportedBook, book)

                proofStage = "vault-existing-profile-not-overwritten"
                val duplicateCreatePassword = freshPassword()
                val duplicateCreateRejected = try {
                    vault.createProfileFromBackup("Outro perfil", duplicateCreatePassword, "2026-12", imported).close(); false
                } catch (_: IllegalStateException) { true }
                check(duplicateCreateRejected && duplicateCreatePassword.all { it == '\u0000' })
                LegacySchemaProof.verifyBookJson(restoredSession.snapshot(), book)
            } finally { restoredSession.close() }
            proofCompleted = true
        } finally {
            key.fill(0); wrongKey.fill(0); random.fill(0); wrong.fill(0)
            SQLiteDatabase.deleteDatabase(file)
            if (proofCompleted) proofStage = "vault-test-data-cleanup"
            check(getSharedPreferences("myfinance-vault-v1", MODE_PRIVATE).edit().clear().commit())
            val vaultDatabase = getDatabasePath(SqlCipherBookDatabase.DATABASE_NAME)
            SQLiteDatabase.deleteDatabase(vaultDatabase)
            File(filesDir, "myfinance-initial-book.pending.mfb").delete()
            File(filesDir, "myfinance-initial-book.pending.mfb.tmp").delete()
            check(!vaultDatabase.exists())
        }
    }

    private fun proveMissingCipherVersionGate() {
        val rejected = try { requireSqlCipherVersion(""); false } catch (_: IllegalStateException) { true }
        check(rejected)
    }

    private fun provePlaintextSqliteRejected(key: ByteArray) {
        val plaintextFile = File.createTempFile("plaintext-proof-", ".db", cacheDir)
        try {
            PlatformSQLiteDatabase.openOrCreateDatabase(plaintextFile.path, null).use { plainDb ->
                plainDb.execSQL("CREATE TABLE plaintext_probe (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                plainDb.execSQL("INSERT INTO plaintext_probe VALUES (1, 'sentinela fictícia')")
            }
            val plaintextBytes = plaintextFile.readBytes()
            val plaintextRejected = try { SqlCipherBookDatabase.open(plaintextFile, key).close(); false }
                catch (_: IOException) { true }
            check(plaintextRejected && plaintextFile.readBytes().contentEquals(plaintextBytes))
            PlatformSQLiteDatabase.openDatabase(
                plaintextFile.path, null, PlatformSQLiteDatabase.OPEN_READONLY,
            ).use { plainDb ->
                plainDb.rawQuery("SELECT value FROM plaintext_probe WHERE id = 1", null).use { cursor ->
                    check(cursor.moveToFirst() && cursor.getString(0) == "sentinela fictícia")
                }
            }
        } finally {
            plaintextFile.delete()
        }
    }

    private fun proveOperationWriteRollback(
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "operation-write-rollback"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val operationId = "atomic-operation-write-failure-proof"
        val requestId = "request-atomic-operation-write-failure-proof"
        rawDb.execSQL("""CREATE TRIGGER fail_synthetic_obligation_insert BEFORE INSERT ON obligations
            WHEN NEW.id = 'atomic-operation-write-failure-proof:installment:1'
            BEGIN SELECT RAISE(ABORT, 'synthetic operation write failure'); END""".trimIndent())
        val writeFailed = try {
            commands.createOperation(
                OperationInput(
                    id = operationId, title = "Falha atômica sintética", direction = Direction.EXPENSE,
                    amountMinor = 1234, nature = Nature.COMMITMENT, occurredOn = "2026-12-04",
                    expectedOn = null, accountId = "digital", categoryId = "food", projectId = null,
                    cardId = null, dueOn = "2026-12-20", installmentCount = 1,
                    shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
                ),
                baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:09:59.000Z"),
            )
            false
        } catch (_: IOException) {
            true
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS fail_synthetic_obligation_insert")
        }
        val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética.")
        check(writeFailed && after.toString() == before.toString()
            && database.currentRevision() == beforeRevision
            && (0 until after.getJSONArray("operations").length()).none {
                after.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
            }
            && (0 until after.getJSONArray("obligations").length()).none {
                after.getJSONArray("obligations").getJSONObject(it).optString("operationId") == operationId
            }
            && (0 until after.getJSONArray("requests").length()).none {
                after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
            })
    }

    private fun proveSettlementWriteRollback(
        file: File,
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "settlement-write-rollback"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val settlementId = "synthetic-settlement-write-failure-proof"
        val requestId = "request-synthetic-settlement-write-failure-proof"
        val obligationId = "synthetic-cash:installment:1"
        check(BookOperationQueries.openObligations(before).any { it.obligationId == obligationId && it.remainingMinor >= 1000L })
        rawDb.execSQL("""CREATE TRIGGER abort_settlement_insert BEFORE INSERT ON settlements
            WHEN NEW.id = '$settlementId' BEGIN SELECT RAISE(ABORT, 'synthetic settlement write failure'); END""".trimIndent())
        val beforeFailureBytes = file.readBytes()
        val writeFailed = try {
            commands.settlePayment(
                SettlementInput(
                    id = settlementId, obligationId = obligationId, amountMinor = 1000,
                    settledOn = "2026-10-25", accountId = "digital", method = SettlementMethod.CASH,
                    creditRefundId = null, paymentMethod = PaymentMethod.PIX,
                ),
                baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:10:59.000Z"),
            )
            false
        } catch (_: IOException) {
            true
        }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética de pagamento.")
            check(writeFailed && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("settlements").length()).none {
                    after.getJSONArray("settlements").getJSONObject(it).optString("id") == settlementId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS abort_settlement_insert")
        }
        proveImportBatchWriteRollback(file, rawDb, database, commands, baseContext)
    }

    private fun proveImportBatchWriteRollback(
        file: File,
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "import-batch-write-rollback"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val requestId = "request-synthetic-import-batch-failure-proof"
        val ids = listOf("atomic-import-a", "atomic-import-b", "atomic-import-c")
        val movements = ids.mapIndexed { index, id ->
            Movement(
                id = id, title = "Venda distinta ${index + 1}", direction = Direction.EXPENSE,
                moneyType = MoneyType.DIGITAL, amountMinor = 1234, nature = Nature.REALIZED,
                occurredOn = "2026-12-04", settledOn = "2026-12-04", flowKind = FlowKind.EXTERNAL,
                accountId = "digital",
            )
        }
        rawDb.execSQL("""CREATE TRIGGER abort_last_import BEFORE INSERT ON movements
            WHEN NEW.id = 'atomic-import-c' BEGIN SELECT RAISE(ABORT, 'synthetic last import failure'); END""".trimIndent())
        val beforeFailureBytes = file.readBytes()
        val writeFailed = try {
            commands.importMovements(
                movements,
                baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:10:59.500Z"),
            )
            false
        } catch (_: IOException) {
            true
        }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética de importação.")
            check(writeFailed && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("movements").length()).none {
                    after.getJSONArray("movements").getJSONObject(it).optString("id") in ids
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS abort_last_import")
        }
        proveImportAuditWriteRollback(file, rawDb, database, commands, baseContext)
    }

    private fun proveImportAuditWriteRollback(
        file: File,
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "import-audit-write-rollback"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val requestId = "request-synthetic-import-audit-failure-proof"
        val ids = listOf("atomic-audit-import-a", "atomic-audit-import-b", "atomic-audit-import-c")
        val movements = ids.mapIndexed { index, id ->
            Movement(
                id = id, title = "Importação sintética ${index + 1}", direction = Direction.EXPENSE,
                moneyType = MoneyType.DIGITAL, amountMinor = 1234, nature = Nature.REALIZED,
                occurredOn = "2026-12-04", settledOn = "2026-12-04", flowKind = FlowKind.EXTERNAL,
                accountId = "digital",
            )
        }
        rawDb.execSQL("""CREATE TRIGGER abort_import_audit BEFORE INSERT ON book_audit
            WHEN NEW.request_id = '$requestId' BEGIN SELECT RAISE(ABORT, 'synthetic import audit failure'); END""".trimIndent())
        val beforeFailureBytes = file.readBytes()
        val writeFailed = try {
            commands.importMovements(
                movements,
                baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:10:59.600Z"),
            )
            false
        } catch (_: IOException) {
            true
        }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética na auditoria da importação.")
            check(writeFailed && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("movements").length()).none {
                    after.getJSONArray("movements").getJSONObject(it).optString("id") in ids
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS abort_import_audit")
        }
        proveSqlCipherStaleRevisionRejected(file, database, commands, baseContext)
    }

    private fun proveSqlCipherStaleRevisionRejected(
        file: File,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "sqlcipher-stale-revision-rejection"
        val staleBook = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val staleRevision = database.currentRevision() ?: error("Revisão SQLCipher sintética ausente.")
        val newerBook = commands.setCushion(
            staleBook.getLong("cushionMinor") + 1,
            baseContext.copy(requestId = "request-synthetic-newer-revision-proof", recordedAt = "2026-12-05T16:10:59.700Z"),
        )
        val committedBook = database.loadBook() ?: error("Livro SQLCipher ausente após a revisão mais nova.")
        val committedRevision = database.currentRevision()
        val committedBytes = file.readBytes()
        val staleWriteRejected = try {
            database.restoreBook(staleBook, staleRevision)
            false
        } catch (_: IOException) {
            true
        }
        val after = database.loadBook() ?: error("Livro SQLCipher ausente após recusa da revisão antiga.")
        check(staleWriteRejected && newerBook.toString() == committedBook.toString()
            && committedBook.toString() == after.toString()
            && file.readBytes().contentEquals(committedBytes)
            && database.currentRevision() == committedRevision
            && committedRevision == staleRevision + 1)
        proveMaximumImportBatchBoundary(database, commands, baseContext)
    }

    private fun proveMaximumImportBatchBoundary(
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "maximum-import-batch-boundary"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision() ?: error("Revisão SQLCipher sintética ausente.")
        val movements = (0 until 10_000).map { index ->
            Movement(
                id = "maximum-import-sale-$index", title = "Venda sintética", direction = Direction.INCOME,
                moneyType = MoneyType.DIGITAL, amountMinor = 500, nature = Nature.REALIZED,
                occurredOn = "2026-12-04", settledOn = "2026-12-04", paymentMethod = PaymentMethod.PIX,
                flowKind = FlowKind.EXTERNAL, accountId = "digital",
            )
        }
        val requestId = "request-maximum-import-batch-proof"
        val imported = commands.importMovements(
            movements,
            baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:10:59.800Z"),
        )
        val newRows = (0 until imported.getJSONArray("movements").length()).map {
            imported.getJSONArray("movements").getJSONObject(it)
        }.filter { it.optString("id").startsWith("maximum-import-sale-") }
        val newIds = newRows.map { it.getString("id") }.toSet()
        val audit = imported.getJSONArray("audit")
        val requests = imported.getJSONArray("requests")
        check(imported.getJSONArray("movements").length() == before.getJSONArray("movements").length() + 10_000
            && newRows.size == 10_000 && newIds.size == 10_000
            && newRows.all {
                it.getLong("amountMinor") == 500L && it.getString("occurredOn") == "2026-12-04"
                    && it.getString("settledOn") == "2026-12-04"
            }
            && audit.length() == before.getJSONArray("audit").length() + 1
            && audit.getJSONObject(audit.length() - 1).optString("requestId") == requestId
            && requests.length() == before.getJSONArray("requests").length() + 1
            && requests.getJSONObject(requests.length() - 1).optString("id") == requestId
            && database.currentRevision() == beforeRevision + 1)
        database.restoreBook(before, database.currentRevision())
        check(database.loadBook()?.toString() == before.toString())
        proveMaximumInstallmentCommandBoundary(database, commands, baseContext)
    }

    private fun proveMaximumInstallmentCommandBoundary(
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "maximum-installment-command-boundary"
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision() ?: error("Revisão SQLCipher sintética ausente.")
        val input = OperationInput(
            id = "maximum-installment-operation", title = "Parcelamento sintético no limite",
            direction = Direction.EXPENSE, amountMinor = 1200, nature = Nature.COMMITMENT,
            occurredOn = null, expectedOn = null, accountId = "digital", categoryId = null,
            projectId = null, cardId = null, dueOn = "2026-12-31", installmentCount = 1200,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
        )
        val context = baseContext.copy(
            requestId = "request-maximum-installment-command-proof",
            recordedAt = "2026-12-05T16:11:00.000Z",
        )
        val created = commands.createOperation(input, context)
        val operationRows = (0 until created.getJSONArray("obligations").length())
            .map { created.getJSONArray("obligations").getJSONObject(it) }
            .filter { it.optString("operationId") == input.id }
            .sortedBy { it.getInt("position") }
        val first = operationRows.firstOrNull() ?: error("Parcelamento máximo não criou parcelas.")
        val last = operationRows.last()
        check(operationRows.size == 1200
            && first.getInt("position") == 1 && first.getLong("amountMinor") == 1L
            && first.getString("dueOn") == "2026-12-31"
            && last.getInt("position") == 1200 && last.getLong("amountMinor") == 1L
            && last.getString("dueOn") == "2126-11-30"
            && operationRows.sumOf { it.getLong("amountMinor") } == input.amountMinor)

        val revisionAfterCreate = database.currentRevision() ?: error("Revisão SQLCipher ausente após parcelamento máximo.")
        val retry = commands.createOperation(input, context)
        check(retry.toString() == created.toString()
            && database.currentRevision() == revisionAfterCreate)

        val beforeReject = database.loadBook() ?: error("Livro SQLCipher ausente antes da rejeição do limite.")
        val overLimitRejected = try {
            commands.createOperation(input.copy(
                id = "over-limit-installment-operation", amountMinor = 1201, installmentCount = 1201,
            ), context.copy(
                requestId = "request-over-limit-installment-command-proof",
                recordedAt = "2026-12-05T16:11:00.001Z",
            ))
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        val afterReject = database.loadBook() ?: error("Livro SQLCipher ausente após rejeição do limite.")
        check(overLimitRejected && afterReject.toString() == beforeReject.toString()
            && database.currentRevision() == revisionAfterCreate)

        database.restoreBook(before, database.currentRevision())
        check(database.loadBook()?.toString() == before.toString()
            && database.currentRevision() == beforeRevision)
    }

    private fun proveInvoicePaymentWriteRollback(
        file: File,
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        cardId: String,
        accountId: String,
        baseContext: CommandContext,
    ) {
        proofStage = "invoice-payment-write-rollback-setup"
        val firstOperation = OperationInput(
            id = "atomic-invoice-a", title = "Fatura atômica A", direction = Direction.EXPENSE,
            amountMinor = 5000, nature = Nature.COMMITMENT, occurredOn = "2026-10-20", expectedOn = null,
            accountId = accountId, categoryId = null, projectId = null, cardId = cardId,
            dueOn = "2026-11-10", installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            paymentMethod = PaymentMethod.CREDIT_CARD,
        )
        val secondOperation = firstOperation.copy(id = "atomic-invoice-b", title = "Fatura atômica B")
        commands.createOperation(firstOperation, baseContext.copy(
            requestId = "request-atomic-invoice-a", recordedAt = "2026-12-05T16:13:01.050Z",
        ))
        commands.createOperation(secondOperation, baseContext.copy(
            requestId = "request-atomic-invoice-b", recordedAt = "2026-12-05T16:13:01.060Z",
        ))
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val invoice = BookInvoiceQueries.summary(before, cardId, "2026-11", "2026-12-05")
        val expectedObligations = listOf("atomic-invoice-a:installment:1", "atomic-invoice-b:installment:1")
        check(invoice.payableMinor == 10_000L && invoice.obligations.map { it.id } == expectedObligations)

        val requestId = "request-atomic-invoice-payment"
        val failingSettlementId = "$requestId:cash:atomic-invoice-b:installment:1"
        rawDb.execSQL("""CREATE TRIGGER abort_second_invoice_settlement BEFORE INSERT ON settlements
            WHEN NEW.id = '$failingSettlementId' BEGIN SELECT RAISE(ABORT, 'synthetic second invoice settlement failure'); END""".trimIndent())
        val beforeFailureBytes = file.readBytes()
        val writeFailed = try {
            commands.payInvoice(
                InvoicePaymentInput(
                    cardId = cardId, month = "2026-11", amountMinor = 7000, accountId = accountId,
                    settledOn = "2026-12-05", paymentMethod = PaymentMethod.PIX,
                ),
                baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:13:01.070Z"),
            )
            false
        } catch (_: IOException) {
            true
        }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética de pagamento de fatura.")
            check(writeFailed && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("settlements").length()).none {
                    after.getJSONArray("settlements").getJSONObject(it).optString("id").startsWith("$requestId:")
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS abort_second_invoice_settlement")
        }
    }

    private fun proveOperationCancelWriteRollback(
        file: File,
        rawDb: SQLiteDatabase,
        database: SqlCipherBookDatabase,
        commands: BookCommandService,
        baseContext: CommandContext,
    ) {
        proofStage = "operation-cancel-write-rollback-setup"
        val operationId = "atomic-waiver-operation"
        commands.createOperation(
            OperationInput(
                id = operationId, title = "Parcelamento sintético para rollback", direction = Direction.EXPENSE,
                amountMinor = 12_000, nature = Nature.COMMITMENT, occurredOn = "2026-01-20",
                expectedOn = "2026-01-31", accountId = "digital", categoryId = null, projectId = null,
                cardId = null, dueOn = "2026-01-31", installmentCount = 12,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
                initialPaidMinor = 4_000, settledOn = "2026-02-02",
            ),
            baseContext.copy(requestId = "request-atomic-waiver-create", recordedAt = "2026-12-05T16:10:59.100Z"),
        )
        val before = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val beforeRevision = database.currentRevision()
        val obligations = (0 until before.getJSONArray("obligations").length())
            .map { before.getJSONArray("obligations").getJSONObject(it) }
            .filter { it.optString("operationId") == operationId }
        val operationObligationIds = obligations.map { it.optString("id") }.toSet()
        val paidCount = (0 until before.getJSONArray("settlements").length()).count {
            before.getJSONArray("settlements").getJSONObject(it).optString("obligationId") in operationObligationIds
        }
        val pending = BookOperationQueries.openObligations(before).filter { it.operationId == operationId }
        check(obligations.size == 12 && paidCount == 4 && pending.map { it.position } == (5..12).toList())

        val requestId = "request-atomic-waiver-cancel"
        rawDb.execSQL("""CREATE TRIGGER abort_last_batch_waiver BEFORE INSERT ON obligations
            WHEN NEW.id = '$operationId:installment:12' BEGIN SELECT RAISE(ABORT, 'synthetic batch waiver failure'); END""".trimIndent())
        val beforeFailureBytes = file.readBytes()
        val writeFailed = try {
            commands.cancelOperation(
                operationId, legalReleaseConfirmed = true,
                context = baseContext.copy(requestId = requestId, recordedAt = "2026-12-05T16:10:59.110Z"),
            )
            false
        } catch (_: IOException) {
            true
        }
        try {
            val after = database.loadBook() ?: error("Livro SQLCipher ausente após falha sintética de cancelamento.")
            val afterPending = BookOperationQueries.openObligations(after).filter { it.operationId == operationId }
            check(writeFailed && file.readBytes().contentEquals(beforeFailureBytes)
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && afterPending.map { it.position } == (5..12).toList()
                && (0 until after.getJSONArray("settlements").length()).count {
                    after.getJSONArray("settlements").getJSONObject(it).optString("obligationId") in operationObligationIds
                } == 4
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                })
        } finally {
            rawDb.execSQL("DROP TRIGGER IF EXISTS abort_last_batch_waiver")
        }
    }

    private fun proveInclusiveSeriesEndDate(database: SqlCipherBookDatabase) {
        proofStage = "inclusive-series-end-date"
        val book = database.loadBook() ?: error("Livro SQLCipher sintético ausente.")
        val rule = book.getJSONArray("recurrenceRules").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.optString("id") == "synthetic-series" }
        }
        val throughFebruary = BookMovementQueries.cashFlows(book, "2027-02-28").map { it.movement }
            .filter { it.recurrenceKey?.startsWith("synthetic-series:") == true }
            .sortedBy { it.recurrenceKey }
        check(rule.getString("endOn") == "2027-01-02" && rule.getLong("count") == 3L
            && throughFebruary.map { it.recurrenceKey } == listOf("synthetic-series:0", "synthetic-series:2")
            && throughFebruary.map { it.expectedOn } == listOf("2026-11-02", "2027-01-02")
            && throughFebruary.all { it.nature == Nature.FORECAST && it.expectedOn!! <= rule.getString("endOn") })
    }

    private fun proveOccurrenceOverrideStability(beforeOverride: JSONObject, afterOverride: JSONObject, ruleId: String) {
        proofStage = "recurrence-override-regeneration"
        fun occurrences(book: JSONObject) = BookMovementQueries.cashFlows(book, "2027-04-30").map { it.movement }
            .filter { it.recurrenceKey?.startsWith("$ruleId:") == true }.sortedBy { it.recurrenceKey }
        val original = occurrences(beforeOverride)
        val overridden = occurrences(afterOverride)
        val regenerated = occurrences(afterOverride)
        val originalFirst = original.single { it.recurrenceKey == "$ruleId:0" }
        val overriddenFirst = overridden.single { it.recurrenceKey == "$ruleId:0" }
        val changedOccurrence = overridden.single { it.recurrenceKey == "$ruleId:2" }
        val keys = listOf("$ruleId:0", "$ruleId:2")
        check(original.map { it.recurrenceKey } == keys && overridden.map { it.recurrenceKey } == keys
            && regenerated.map { it.recurrenceKey } == keys && keys.toSet().size == regenerated.size
            && originalFirst == overriddenFirst
            && changedOccurrence.title == "Exceção sintética" && changedOccurrence.amountMinor == 3500L
            && changedOccurrence.expectedOn == "2026-03-29"
            && regenerated == overridden
            && (0 until afterOverride.getJSONArray("operations").length()).none {
                afterOverride.getJSONArray("operations").getJSONObject(it).optString("recurrenceKey").startsWith("$ruleId:")
            })
    }

    private fun proveSettlementDateInvariants(
        commands: BookCommandService,
        database: SqlCipherBookDatabase,
        baseContext: CommandContext,
    ) {
        proofStage = "settlement-date-invariants"

        val lateOperation = OperationInput(
            id = "operation-late-settlement-proof", title = "Pagamento atrasado sintético",
            direction = Direction.EXPENSE, amountMinor = 1000, nature = Nature.COMMITMENT,
            occurredOn = "2026-10-10", expectedOn = null, accountId = "digital", categoryId = "food",
            projectId = null, cardId = null, dueOn = "2026-10-20", installmentCount = 1,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
        )
        val lateContext = baseContext.copy(requestId = "request-late-operation-proof", recordedAt = "2026-12-05T16:11:13.000Z")
        val beforeLatePayment = commands.createOperation(lateOperation, lateContext)
        val lateObligation = BookOperationQueries.openObligations(beforeLatePayment).single { it.operationId == lateOperation.id }
        val overdueFlow = BookMovementQueries.cashFlows(beforeLatePayment, "2026-10-24")
            .single { it.obligationId == lateObligation.obligationId }
        val lateCashBefore = BookFinancialQueries.cashPosition(beforeLatePayment, "2026-10-24")
        check(lateObligation.dueOn == "2026-10-20" && lateObligation.remainingMinor == 1000L
            && overdueFlow.movement.nature == Nature.COMMITMENT
            && overdueFlow.movement.plannedSettlementOn == lateObligation.dueOn
            && overdueFlow.movement.amountMinor == lateObligation.remainingMinor)

        val lateSettlement = SettlementInput(
            id = "settlement-late-date-proof", obligationId = lateObligation.obligationId, amountMinor = 1000,
            settledOn = "2026-10-25", accountId = "digital", method = SettlementMethod.CASH,
            creditRefundId = null, paymentMethod = PaymentMethod.PIX,
        )
        val afterLatePayment = commands.settlePayment(lateSettlement,
            lateContext.copy(requestId = "request-late-settlement-proof", recordedAt = "2026-12-05T16:11:14.000Z"))
        val savedLateOperation = afterLatePayment.getJSONArray("operations").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == lateOperation.id }
        }
        val savedLateObligation = afterLatePayment.getJSONArray("obligations").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == lateObligation.obligationId }
        }
        val latePaymentFlow = BookMovementQueries.cashFlows(afterLatePayment, "2026-10-31")
            .single { it.movement.id == "payment:${lateSettlement.id}" }
        check(savedLateOperation.getString("occurredOn") == "2026-10-10"
            && savedLateObligation.getString("dueOn") == "2026-10-20"
            && latePaymentFlow.movement.nature == Nature.REALIZED
            && latePaymentFlow.movement.settledOn == "2026-10-25"
            && BookFinancialQueries.cashPosition(afterLatePayment, "2026-10-24") == lateCashBefore
            && BookFinancialQueries.cashPosition(afterLatePayment, "2026-10-25")
            == BookFinancialQueries.cashPosition(beforeLatePayment, "2026-10-25") - 1000L
            && BookOperationQueries.openObligations(afterLatePayment).none { it.obligationId == lateObligation.obligationId })

        val earlyOperation = OperationInput(
            id = "operation-early-settlement-proof", title = "Pagamento antecipado sintético",
            direction = Direction.EXPENSE, amountMinor = 2500, nature = Nature.COMMITMENT,
            occurredOn = "2026-11-03", expectedOn = null, accountId = "digital", categoryId = "food",
            projectId = null, cardId = null, dueOn = "2026-11-30", installmentCount = 1,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
        )
        val earlyContext = baseContext.copy(requestId = "request-early-operation-proof", recordedAt = "2026-12-05T16:11:15.000Z")
        val beforeEarlyPayment = commands.createOperation(earlyOperation, earlyContext)
        val earlyObligation = BookOperationQueries.openObligations(beforeEarlyPayment).single { it.operationId == earlyOperation.id }
        val cashBeforeEarlyPayment = BookFinancialQueries.cashPosition(beforeEarlyPayment, "2026-11-10")
        val earlySettlement = SettlementInput(
            id = "settlement-early-date-proof", obligationId = earlyObligation.obligationId, amountMinor = 2500,
            settledOn = "2026-11-10", accountId = "digital", method = SettlementMethod.CASH,
            creditRefundId = null, paymentMethod = PaymentMethod.PIX,
        )
        val afterEarlyPayment = commands.settlePayment(earlySettlement,
            earlyContext.copy(requestId = "request-early-settlement-proof", recordedAt = "2026-12-05T16:11:16.000Z"))
        val savedEarlyOperation = afterEarlyPayment.getJSONArray("operations").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == earlyOperation.id }
        }
        val savedEarlyObligation = afterEarlyPayment.getJSONArray("obligations").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == earlyObligation.obligationId }
        }
        val earlyPaymentFlow = BookMovementQueries.cashFlows(afterEarlyPayment, "2026-11-30")
            .single { it.movement.id == "payment:${earlySettlement.id}" }
        check(savedEarlyOperation.getString("occurredOn") == "2026-11-03"
            && savedEarlyObligation.getString("dueOn") == "2026-11-30"
            && earlySettlement.settledOn < savedEarlyObligation.getString("dueOn")
            && earlyPaymentFlow.movement.nature == Nature.REALIZED
            && earlyPaymentFlow.movement.settledOn == "2026-11-10"
            && BookFinancialQueries.cashPosition(afterEarlyPayment, "2026-11-09")
            == BookFinancialQueries.cashPosition(beforeEarlyPayment, "2026-11-09")
            && BookFinancialQueries.cashPosition(afterEarlyPayment, "2026-11-10") == cashBeforeEarlyPayment - 2500L
            && BookOperationQueries.openObligations(afterEarlyPayment).none { it.obligationId == earlyObligation.obligationId })

        proveCorrectedPaymentRefund(commands, database, baseContext)
    }

    private fun proveCorrectedPaymentRefund(
        commands: BookCommandService,
        database: SqlCipherBookDatabase,
        baseContext: CommandContext,
    ) {
        proofStage = "corrected-early-payment-refund-setup"
        fun realizedAccountFlow(book: JSONObject, accountId: String, through: String): Long =
            BookMovementQueries.cashFlows(book, through).asSequence().map { it.movement }
                .filter { it.accountId == accountId && it.nature == Nature.REALIZED
                    && it.settledOn != null && it.settledOn <= through }
                .fold(0L) { total, movement ->
                    val signed = if (movement.direction == Direction.INCOME) movement.amountMinor else -movement.amountMinor
                    Math.addExact(total, signed)
                }
        val operation = OperationInput(
            id = "operation-ct050-refund-proof", title = "Compra sintética CT-050",
            direction = Direction.EXPENSE, amountMinor = 25000, nature = Nature.COMMITMENT,
            occurredOn = "2026-11-03", expectedOn = null, accountId = "digital", categoryId = "food",
            projectId = null, cardId = null, dueOn = "2026-11-30", installmentCount = 1,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY, paymentMethod = PaymentMethod.PIX,
        )
        val created = commands.createOperation(operation, baseContext.copy(
            requestId = "request-ct050-create-operation", recordedAt = "2026-12-05T16:18:30.000Z",
        ))
        val obligation = BookOperationQueries.openObligations(created).single { it.operationId == operation.id }
        val baselineBeforePayment = BookFinancialQueries.cashPosition(created, "2026-11-09")
        val paymentOnDue = SettlementInput(
            id = "settlement-ct050-payment", obligationId = obligation.obligationId, amountMinor = 25000,
            settledOn = "2026-11-30", accountId = "digital", method = SettlementMethod.CASH,
            creditRefundId = null, paymentMethod = PaymentMethod.PIX,
        )
        val settledOnDue = commands.settlePayment(paymentOnDue, baseContext.copy(
            requestId = "request-ct050-settle-on-due", recordedAt = "2026-12-05T16:18:31.000Z",
        ))
        check(BookFinancialQueries.cashPosition(settledOnDue, "2026-11-29")
            == BookFinancialQueries.cashPosition(created, "2026-11-29")
            && BookFinancialQueries.cashPosition(settledOnDue, "2026-11-30")
            == BookFinancialQueries.cashPosition(created, "2026-11-30") - 25000L)

        proofStage = "corrected-early-payment-refund-correction"
        val correctedContext = baseContext.copy(
            requestId = "request-ct050-correct-payment", recordedAt = "2026-12-05T16:18:32.000Z",
            reason = "Data de pagamento corrigida para a data efetiva.",
        )
        val corrected = commands.correctSettlement(paymentOnDue.copy(settledOn = "2026-11-10"), correctedContext)
        val correctionAudit = corrected.getJSONArray("audit").getJSONObject(corrected.getJSONArray("audit").length() - 1)
        val correctedPaymentChange = correctionAudit.getJSONArray("changes").let { changes ->
            (0 until changes.length()).map { changes.getJSONObject(it) }
                .single { it.optString("table") == "settlements" && it.optString("id") == paymentOnDue.id }
        }
        val correctedPaymentFlow = BookMovementQueries.cashFlows(corrected, "2026-11-30")
            .single { it.movement.id == "payment:${paymentOnDue.id}" }
        val correctedCashAtDue = BookFinancialQueries.cashPosition(corrected, "2026-11-30")
        val createdCashAtDue = BookFinancialQueries.cashPosition(created, "2026-11-30")
        check(correctionAudit.getString("kind") == "correct-settlement"
            && correctionAudit.getString("reason") == correctedContext.reason
            && correctedPaymentChange.getJSONObject("before").optString("settledOn") == "2026-11-30"
            && correctedPaymentChange.getJSONObject("after").optString("settledOn") == "2026-11-10"
            && correctedPaymentFlow.movement.nature == Nature.REALIZED
            && correctedPaymentFlow.movement.settledOn == "2026-11-10"
            && BookFinancialQueries.cashPosition(corrected, "2026-11-09") == baselineBeforePayment
            && BookFinancialQueries.cashPosition(corrected, "2026-11-10")
            == BookFinancialQueries.cashPosition(created, "2026-11-10") - 25000L
            && correctedCashAtDue == createdCashAtDue - 25000L) {
            "CT-050 cash-at-due corrected=$correctedCashAtDue before=$createdCashAtDue"
        }

        val refund = RefundInput(
            id = "refund-ct050-partial", operationId = operation.id, amountMinor = 10000,
            status = RefundStatus.PENDING, plannedOn = "2026-11-15", receivedOn = null,
            destination = RefundDestination.ACCOUNT, accountId = "physical", cardId = null,
            reason = "Devolução parcial sintética CT-050",
        )
        val pending = commands.requestRefund(refund, baseContext.copy(
            requestId = "request-ct050-refund-pending", recordedAt = "2026-12-05T16:18:33.000Z",
        ))
        val pendingRefundFlow = BookMovementQueries.cashFlows(pending, "2026-11-30")
            .single { it.movement.id == "refund:${refund.id}" }.movement
        check(BookFinancialQueries.cashPosition(pending, "2026-11-19")
            == BookFinancialQueries.cashPosition(created, "2026-11-19") - 25000L
            && pendingRefundFlow.accountId == "physical"
            && pendingRefundFlow.nature == Nature.COMMITMENT
            && realizedAccountFlow(pending, "digital", "2026-11-30")
            == realizedAccountFlow(created, "digital", "2026-11-30") - 25000L
            && realizedAccountFlow(pending, "physical", "2026-11-30")
            == realizedAccountFlow(created, "physical", "2026-11-30"))

        proofStage = "corrected-early-payment-refund-receipt"
        val receivedContext = baseContext.copy(
            requestId = "request-ct050-refund-received", recordedAt = "2026-12-05T16:18:34.000Z",
        )
        val received = commands.receiveRefund(refund.id, "2026-11-20", receivedContext)
        val persisted = checkNotNull(database.loadBook()) { "CT-050 book disappeared after receiving refund" }
        val savedOperation = (0 until persisted.getJSONArray("operations").length())
            .map { persisted.getJSONArray("operations").getJSONObject(it) }.single { it.optString("id") == operation.id }
        val savedObligation = (0 until persisted.getJSONArray("obligations").length())
            .map { persisted.getJSONArray("obligations").getJSONObject(it) }.single { it.optString("id") == obligation.obligationId }
        val savedPayment = (0 until persisted.getJSONArray("settlements").length())
            .map { persisted.getJSONArray("settlements").getJSONObject(it) }.single { it.optString("id") == paymentOnDue.id }
        val savedRefund = (0 until persisted.getJSONArray("refunds").length())
            .map { persisted.getJSONArray("refunds").getJSONObject(it) }.single { it.optString("id") == refund.id }
        val refundFlow = BookMovementQueries.cashFlows(persisted, "2026-11-30")
            .single { it.movement.id == "refund:${refund.id}" }
        check(received.toString() == persisted.toString()) { "CT-050 receipt result differs from the SQLCipher book." }
        check(savedOperation.optString("occurredOn") == "2026-11-03" && savedOperation.getLong("amountMinor") == 25000L
            && savedObligation.optString("dueOn") == "2026-11-30"
            && savedPayment.optString("settledOn") == "2026-11-10" && savedPayment.getLong("amountMinor") == 25000L) {
            "CT-050 receipt changed the source operation, due date or original payment."
        }
        check(savedRefund.optString("status") == "received" && savedRefund.optString("receivedOn") == "2026-11-20"
            && savedRefund.optString("accountId") == "physical"
            && refundFlow.movement.accountId == "physical"
            && refundFlow.movement.nature == Nature.REALIZED && refundFlow.movement.settledOn == "2026-11-20") {
            "CT-050 receipt did not persist the selected destination account and effective date."
        }
        val digitalBalanceBeforeReceipt = realizedAccountFlow(pending, "digital", "2026-11-20")
        val digitalBalanceAfterReceipt = realizedAccountFlow(persisted, "digital", "2026-11-20")
        val physicalBalanceBeforeReceipt = realizedAccountFlow(pending, "physical", "2026-11-20")
        val physicalBalanceAfterReceipt = realizedAccountFlow(persisted, "physical", "2026-11-20")
        check(digitalBalanceAfterReceipt == digitalBalanceBeforeReceipt
            && realizedAccountFlow(persisted, "physical", "2026-11-19")
            == realizedAccountFlow(pending, "physical", "2026-11-19")
            && physicalBalanceAfterReceipt == physicalBalanceBeforeReceipt + 10000L) {
            "CT-050 account routing mismatch: digital $digitalBalanceBeforeReceipt->$digitalBalanceAfterReceipt; " +
                "physical $physicalBalanceBeforeReceipt->$physicalBalanceAfterReceipt."
        }
        val cashBeforeReceive = BookFinancialQueries.cashPosition(created, "2026-11-20")
        val cashBeforeReceiptDay = BookFinancialQueries.cashPosition(created, "2026-11-19")
        val cashAfterReceiptDay = BookFinancialQueries.cashPosition(persisted, "2026-11-20")
        val cashAtDueDate = BookFinancialQueries.cashPosition(persisted, "2026-11-30")
        check(BookFinancialQueries.cashPosition(persisted, "2026-11-19") == cashBeforeReceiptDay - 25000L
            && cashAfterReceiptDay == cashBeforeReceive - 15000L
            && cashAtDueDate == BookFinancialQueries.cashPosition(created, "2026-11-30") - 15000L) {
            "CT-050 consolidated cash dates mismatch: before=$cashBeforeReceive; received=$cashAfterReceiptDay; due=$cashAtDueDate."
        }
        val revisionAfterReceipt = checkNotNull(database.currentRevision()) { "CT-050 revision disappeared after receiving refund" }
        val retried = commands.receiveRefund(refund.id, "2026-11-20", receivedContext)
        check(retried.toString() == persisted.toString() && database.currentRevision() == revisionAfterReceipt)
    }

    private fun proveCustomerSaleReturn() {
        proofStage = "customer-sale-return-setup"
        val file = File.createTempFile("customer-return-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da devolução." }
        val sqlCipherKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ByteArray(67).also { encoded ->
            val hex = "0123456789abcdef"
            encoded[0] = 'x'.code.toByte()
            encoded[1] = '\''.code.toByte()
            for (index in sqlCipherKey.indices) {
                val value = sqlCipherKey[index].toInt() and 0xff
                encoded[2 + index * 2] = hex[value ushr 4].code.toByte()
                encoded[3 + index * 2] = hex[value and 0x0f].code.toByte()
            }
            encoded[66] = '\''.code.toByte()
        }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> }, null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file, File("${file.path}-journal"), File("${file.path}-wal"), File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-12-01", "2026-12-01T10:00:$second.000Z",
        )
        var committedSnapshot = ""
        var triggerCreated = false
        try {
            SqlCipherBookDatabase.open(file, sqlCipherKey).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-11"), null)
                val commands = BookCommandService(database)
                val saleAccount = AccountInput(
                    id = "ct223-sale-account", name = "Conta da venda CT-223", kind = "cash",
                    moneyType = "digital", openingOn = "2026-11-01", openingMinor = 10000, eligible = true,
                )
                val returnAccount = AccountInput(
                    id = "ct223-return-account", name = "Conta da devolução CT-223", kind = "cash",
                    moneyType = "physical", openingOn = "2026-11-01", openingMinor = 40000, eligible = true,
                )
                commands.saveAccount(saleAccount, context("ct223-save-sale-account", "00"))
                commands.saveAccount(returnAccount, context("ct223-save-return-account", "01"))
                val sale = OperationInput(
                    id = "ct223-customer-sale", title = "Venda sintética CT-223",
                    direction = Direction.INCOME, amountMinor = 20000, nature = Nature.COMMITMENT,
                    occurredOn = "2026-11-10", expectedOn = "2026-11-10", accountId = saleAccount.id,
                    categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-10",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.PIX, initialPaidMinor = 20000, settledOn = "2026-11-10",
                )
                val created = commands.createOperation(sale, context("ct223-create-sale", "02"))
                check(BookFinancialQueries.cashAccountBalance(created, saleAccount.id, "2026-11-10") == 30000L
                    && BookFinancialQueries.cashAccountBalance(created, returnAccount.id, "2026-11-10") == 40000L)

                val refund = RefundInput(
                    id = "ct223-customer-return", operationId = sale.id, amountMinor = 5000,
                    status = RefundStatus.PENDING, plannedOn = "2026-11-15", receivedOn = null,
                    destination = RefundDestination.ACCOUNT, accountId = returnAccount.id, cardId = null,
                    reason = "Devolução sintética CT-223",
                )
                val pending = commands.requestRefund(refund, context("ct223-request-return", "03"))
                val pendingFlow = BookMovementQueries.cashFlows(pending, "2026-11-30")
                    .single { it.movement.id == "refund:${refund.id}" }.movement
                check(pendingFlow.direction == Direction.EXPENSE && pendingFlow.nature == Nature.COMMITMENT
                    && pendingFlow.accountId == returnAccount.id
                    && BookFinancialQueries.cashAccountBalance(pending, saleAccount.id, "2026-11-19") == 30000L
                    && BookFinancialQueries.cashAccountBalance(pending, returnAccount.id, "2026-11-19") == 40000L
                    && BookFinancialQueries.cashPosition(pending, "2026-11-19") == 70000L) {
                    "CT-223 pending return changed settled cash or used the sale account."
                }

                proofStage = "customer-sale-return-audit-rollback-setup"
                val receiptContext = context("ct224-receive-return-audit-failure", "04")
                val pendingSnapshot = checkNotNull(database.loadBook()) { "CT-224 pending return book disappeared." }
                val pendingRevision = database.currentRevision()
                openRaw().use { raw ->
                    raw.execSQL(
                        """CREATE TRIGGER abort_ct224_return_audit BEFORE INSERT ON book_audit
                            WHEN NEW.request_id = '${receiptContext.requestId}'
                            BEGIN SELECT RAISE(ABORT, 'synthetic sale return audit failure'); END""".trimIndent(),
                    )
                }
                triggerCreated = true
                val beforeFailureFiles = encryptedFileSnapshot()
                proofStage = "customer-sale-return-audit-rollback-attempt"
                val rejected = try {
                    commands.receiveRefund(refund.id, "2026-11-20", receiptContext)
                    false
                } catch (_: IOException) {
                    true
                }
                val afterFailure = checkNotNull(database.loadBook()) { "CT-224 SQLCipher book disappeared after audit failure." }
                val afterFailureFiles = encryptedFileSnapshot()
                val bytesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                    && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
                check(rejected && bytesUnchanged && afterFailure.toString() == pendingSnapshot.toString()
                    && database.currentRevision() == pendingRevision
                    && afterFailure.getJSONArray("refunds").getJSONObject(0).optString("status") == "pending"
                    && BookFinancialQueries.cashAccountBalance(afterFailure, saleAccount.id, "2026-11-20") == 30000L
                    && BookFinancialQueries.cashAccountBalance(afterFailure, returnAccount.id, "2026-11-20") == 40000L
                    && (0 until afterFailure.getJSONArray("audit").length()).none {
                        afterFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == receiptContext.requestId
                    }
                    && (0 until afterFailure.getJSONArray("requests").length()).none {
                        afterFailure.getJSONArray("requests").getJSONObject(it).optString("id") == receiptContext.requestId
                    }) {
                    "CT-224 failed audit changed the sale return, account balances, SQLCipher bytes, audit or revision."
                }
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct224_return_audit") }
                triggerCreated = false

                proofStage = "customer-sale-return-audit-rollback-retry"
                val received = commands.receiveRefund(refund.id, "2026-11-20", receiptContext)
                val persisted = checkNotNull(database.loadBook()) { "CT-223 book disappeared after receiving sale return." }
                val savedSale = (0 until persisted.getJSONArray("operations").length())
                    .map { persisted.getJSONArray("operations").getJSONObject(it) }
                    .single { it.optString("id") == sale.id }
                val savedRefund = (0 until persisted.getJSONArray("refunds").length())
                    .map { persisted.getJSONArray("refunds").getJSONObject(it) }
                    .single { it.optString("id") == refund.id }
                val receivedFlow = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .single { it.movement.id == "refund:${refund.id}" }.movement
                check(received.toString() == persisted.toString()
                    && savedSale.optString("direction") == "income"
                    && persisted.getJSONArray("settlements").length() == 1
                    && savedRefund.optString("status") == "received"
                    && savedRefund.optString("receivedOn") == "2026-11-20"
                    && savedRefund.optString("accountId") == returnAccount.id
                    && receivedFlow.direction == Direction.EXPENSE && receivedFlow.nature == Nature.REALIZED
                    && receivedFlow.settledOn == "2026-11-20" && receivedFlow.accountId == returnAccount.id
                    && BookFinancialQueries.cashAccountBalance(persisted, saleAccount.id, "2026-11-20") == 30000L
                    && BookFinancialQueries.cashAccountBalance(persisted, returnAccount.id, "2026-11-19") == 40000L
                    && BookFinancialQueries.cashAccountBalance(persisted, returnAccount.id, "2026-11-20") == 35000L
                    && BookFinancialQueries.cashPosition(persisted, "2026-11-20") == 65000L) {
                    "CT-223 sale return did not persist as an expense in the selected account and effective date."
                }
                val revisionAfterReceipt = requireNotNull(database.currentRevision())
                val retried = commands.receiveRefund(refund.id, "2026-11-20", receiptContext)
                check(retried.toString() == persisted.toString()
                    && database.currentRevision() == revisionAfterReceipt) {
                    "CT-223 identical receipt retry duplicated the return."
                }
                committedSnapshot = persisted.toString()
            }

            proofStage = "customer-sale-return-reopen"
            SqlCipherBookDatabase.open(file, sqlCipherKey).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-223 SQLCipher book disappeared after reopen." }
                check(restored.toString() == committedSnapshot
                    && BookFinancialQueries.cashAccountBalance(restored, "ct223-sale-account", "2026-11-30") == 30000L
                    && BookFinancialQueries.cashAccountBalance(restored, "ct223-return-account", "2026-11-30") == 35000L) {
                    "CT-223 sale return or account balances changed after SQLCipher reopen."
                }
            }
        } finally {
            if (triggerCreated) runCatching { openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct224_return_audit") } }
            rawKey.fill(0)
            sqlCipherKey.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveUnreceivedSaleCancellation() {
        proofStage = "unreceived-sale-cancellation-setup"
        val file = File.createTempFile("unreceived-sale-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da venda pendente." }
        val sqlCipherKey = ByteArray(32).also(SecureRandom()::nextBytes)
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-12-01", "2026-12-01T11:00:$second.000Z",
        )
        var committedSnapshot = ""
        try {
            SqlCipherBookDatabase.open(file, sqlCipherKey).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-11"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = "ct225-cash", name = "Conta CT-225", kind = "cash", moneyType = "digital",
                    openingOn = "2026-11-01", openingMinor = 30000, eligible = true,
                )
                commands.saveAccount(account, context("ct225-save-account", "00"))
                val sale = OperationInput(
                    id = "ct225-unreceived-sale", title = "Venda sintética ainda não recebida CT-225",
                    direction = Direction.INCOME, amountMinor = 20000, nature = Nature.COMMITMENT,
                    occurredOn = "2026-11-10", expectedOn = "2026-11-25", accountId = account.id,
                    categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-25",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                )
                val created = commands.createOperation(sale, context("ct225-create-sale", "01"))
                val obligation = BookOperationQueries.openObligations(created).single { it.operationId == sale.id }
                val pendingFlow = BookMovementQueries.cashFlows(created, "2026-11-30")
                    .single { it.obligationId == obligation.obligationId }.movement
                val cashBefore = BookFinancialQueries.cashPosition(created, "2026-11-30")
                check(pendingFlow.direction == Direction.INCOME && pendingFlow.nature == Nature.COMMITMENT
                    && pendingFlow.plannedSettlementOn == "2026-11-25"
                    && cashBefore == 30000L
                    && BookFinancialQueries.cashAccountBalance(created, account.id, "2026-11-30") == 30000L)

                val rejectedContext = context("ct225-cancel-unconfirmed", "02")
                val auditBefore = created.getJSONArray("audit").length()
                val unconfirmedRejected = try {
                    commands.cancelOperation(sale.id, false, rejectedContext)
                    false
                } catch (_: Exception) {
                    true
                }
                val afterRejected = checkNotNull(database.loadBook()) { "CT-225 book disappeared after unconfirmed cancellation." }
                check(unconfirmedRejected && afterRejected.toString() == created.toString()
                    && database.currentRevision() == created.getJSONArray("audit").length()
                    && afterRejected.getJSONArray("audit").length() == auditBefore) {
                    "CT-225 cancellation without confirmation changed the SQLCipher book."
                }

                val cancelContext = context("ct225-cancel-sale", "03")
                val cancelled = commands.cancelOperation(sale.id, true, cancelContext)
                val persisted = checkNotNull(database.loadBook()) { "CT-225 cancelled receivable was not saved." }
                val savedSale = (0 until persisted.getJSONArray("operations").length())
                    .map { persisted.getJSONArray("operations").getJSONObject(it) }.single { it.optString("id") == sale.id }
                val savedObligation = (0 until persisted.getJSONArray("obligations").length())
                    .map { persisted.getJSONArray("obligations").getJSONObject(it) }
                    .single { it.optString("id") == obligation.obligationId }
                val remainingFlows = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .filter { it.obligationId == obligation.obligationId }
                val revisionAfterCancel = database.currentRevision()
                val retried = commands.cancelOperation(sale.id, true, cancelContext)
                check(cancelled.toString() == persisted.toString()
                    && savedSale.optString("direction") == "income" && savedSale.optString("occurredOn") == "2026-11-10"
                    && savedObligation.optString("status") == "waived" && remainingFlows.isEmpty()
                    && persisted.getJSONArray("settlements").length() == 0
                    && persisted.getJSONArray("refunds").length() == 0
                    && BookFinancialQueries.cashPosition(persisted, "2026-11-30") == cashBefore
                    && BookFinancialQueries.cashAccountBalance(persisted, account.id, "2026-11-30") == 30000L
                    && retried.toString() == persisted.toString()
                    && database.currentRevision() == revisionAfterCancel) {
                    "CT-225 cancelled an unreceived sale with an invented cash outflow or duplicate audit."
                }
                committedSnapshot = persisted.toString()
            }

            proofStage = "unreceived-sale-cancellation-reopen"
            SqlCipherBookDatabase.open(file, sqlCipherKey).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-225 SQLCipher book disappeared after reopen." }
                check(restored.toString() == committedSnapshot
                    && BookFinancialQueries.cashAccountBalance(restored, "ct225-cash", "2026-11-30") == 30000L
                    && BookMovementQueries.cashFlows(restored, "2026-11-30").none {
                        it.obligationId == "ct225-unreceived-sale:installment:1"
                    }) { "CT-225 cancellation or cash position changed after SQLCipher reopen." }
            }
        } finally {
            sqlCipherKey.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun provePartiallyReceivedSaleCancellation() {
        proofStage = "partial-sale-cancellation-setup"
        val file = File.createTempFile("partial-sale-cancel-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da venda parcial." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ByteArray(67).also { encoded ->
            val hex = "0123456789abcdef"
            encoded[0] = 'x'.code.toByte()
            encoded[1] = '\''.code.toByte()
            for (index in key.indices) {
                val value = key[index].toInt() and 0xff
                encoded[2 + index * 2] = hex[value ushr 4].code.toByte()
                encoded[3 + index * 2] = hex[value and 0x0f].code.toByte()
            }
            encoded[66] = '\''.code.toByte()
        }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> }, null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file, File("${file.path}-journal"), File("${file.path}-wal"), File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }
        var committedSnapshot = ""
        var triggerCreated = false
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-11"), null)
                val commands = BookCommandService(database)
                val context = { requestId: String, second: String ->
                    CommandContext(requestId, "2026-12-01", "2026-12-01T12:00:$second.000Z")
                }
                val account = AccountInput(
                    id = "ct227-cash", name = "Conta CT-227", kind = "cash", moneyType = "digital",
                    openingOn = "2026-11-01", openingMinor = 30000, eligible = true,
                )
                commands.saveAccount(account, context("ct227-save-account", "00"))
                val sale = OperationInput(
                    id = "ct227-partially-received-sale", title = "Venda parcialmente recebida CT-227",
                    direction = Direction.INCOME, amountMinor = 20000, nature = Nature.COMMITMENT,
                    occurredOn = "2026-11-10", expectedOn = "2026-11-25", accountId = account.id,
                    categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-25",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    initialPaidMinor = 8000, settledOn = "2026-11-20",
                )
                val created = commands.createOperation(sale, context("ct227-create-sale", "01"))
                val obligation = BookOperationQueries.openObligations(created).single { it.operationId == sale.id }
                val originalSettlements = created.getJSONArray("settlements").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it).toString() }.filter {
                        JSONObject(it).optString("obligationId") == obligation.obligationId
                    }
                }
                check(obligation.remainingMinor == 12000L && originalSettlements.size == 1
                    && JSONObject(originalSettlements.single()).optLong("amountMinor") == 8000L
                    && BookFinancialQueries.cashAccountBalance(created, account.id, "2026-11-19") == 30000L
                    && BookFinancialQueries.cashAccountBalance(created, account.id, "2026-11-25") == 38000L) {
                    "CT-227 setup did not create a partially paid receivable with the expected cash history."
                }
                val rejectedContext = context("ct227-cancel-unconfirmed", "02")
                val unconfirmedRejected = try {
                    commands.cancelOperation(sale.id, false, rejectedContext); false
                } catch (_: Exception) { true }
                val afterRejected = checkNotNull(database.loadBook()) { "CT-227 book disappeared after rejected cancellation." }
                check(unconfirmedRejected && afterRejected.toString() == created.toString()) {
                    "CT-227 cancellation without confirmation changed the partially paid sale."
                }

                val cancelContext = context("ct227-cancel-remainder", "03")
                val revisionBeforeCancel = checkNotNull(database.currentRevision())
                openRaw().use { raw ->
                    raw.execSQL(
                        """CREATE TRIGGER abort_ct228_partial_sale_cancel_audit BEFORE INSERT ON book_audit
                            WHEN NEW.request_id = '${cancelContext.requestId}'
                            BEGIN SELECT RAISE(ABORT, 'synthetic partial sale cancellation audit failure'); END""".trimIndent(),
                    )
                }
                triggerCreated = true
                val beforeFailureFiles = encryptedFileSnapshot()
                proofStage = "partial-sale-cancellation-audit-rollback"
                val cancellationRejected = try {
                    commands.cancelOperation(sale.id, true, cancelContext)
                    false
                } catch (_: IOException) {
                    true
                }
                val afterFailure = checkNotNull(database.loadBook()) { "CT-228 SQLCipher book disappeared after audit failure." }
                val afterFailureFiles = encryptedFileSnapshot()
                val bytesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                    && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
                check(cancellationRejected && bytesUnchanged && afterFailure.toString() == created.toString()
                    && database.currentRevision() == revisionBeforeCancel
                    && (0 until afterFailure.getJSONArray("audit").length()).none {
                        afterFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == cancelContext.requestId
                    }
                    && (0 until afterFailure.getJSONArray("requests").length()).none {
                        afterFailure.getJSONArray("requests").getJSONObject(it).optString("id") == cancelContext.requestId
                    }) {
                    "CT-228 failed audit changed the partial sale, cash, SQLCipher bytes, audit, requests or revision."
                }
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct228_partial_sale_cancel_audit") }
                triggerCreated = false

                proofStage = "partial-sale-cancellation-audit-retry"
                val cancelled = commands.cancelOperation(sale.id, true, cancelContext)
                val persisted = checkNotNull(database.loadBook()) { "CT-227 cancelled remainder was not saved." }
                val savedObligation = (0 until persisted.getJSONArray("obligations").length())
                    .map { persisted.getJSONArray("obligations").getJSONObject(it) }
                    .single { it.optString("id") == obligation.obligationId }
                val remainingFlows = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .filter { it.obligationId == obligation.obligationId }
                val revisionAfterCancel = database.currentRevision()
                val retried = commands.cancelOperation(sale.id, true, cancelContext)
                check(cancelled.toString() == persisted.toString()
                    && savedObligation.optString("status") == "waived"
                    && persisted.getJSONArray("settlements").length() == 1
                    && persisted.getJSONArray("settlements").getJSONObject(0).optLong("amountMinor") == 8000L
                    && persisted.getJSONArray("refunds").length() == 0
                    && remainingFlows.size == 1 && remainingFlows.single().movement.nature == Nature.REALIZED
                    && remainingFlows.single().movement.amountMinor == 8000L
                    && remainingFlows.single().movement.settledOn == "2026-11-20"
                    && BookFinancialQueries.cashAccountBalance(persisted, account.id, "2026-11-25") == 38000L
                    && retried.toString() == persisted.toString()
                    && database.currentRevision() == revisionAfterCancel) {
                    "CT-227 cancellation removed an actual receipt or retained the unpaid projection."
                }
                committedSnapshot = persisted.toString()
            }
            proofStage = "partial-sale-cancellation-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-227 SQLCipher book disappeared after reopen." }
                val rows = BookMovementQueries.cashFlows(restored, "2026-11-30")
                    .filter { it.obligationId == "ct227-partially-received-sale:installment:1" }
                check(restored.toString() == committedSnapshot
                    && rows.size == 1 && rows.single().movement.amountMinor == 8000L
                    && BookFinancialQueries.cashAccountBalance(restored, "ct227-cash", "2026-11-25") == 38000L) {
                    "CT-227 partial receipt or cancelled remainder changed after SQLCipher reopen."
                }
            }

            proofStage = "partial-sale-return-after-cancellation"
            val returnInput = RefundInput(
                id = "ct229-customer-return", operationId = "ct227-partially-received-sale", amountMinor = 8000,
                status = RefundStatus.PENDING, plannedOn = "2026-11-26", receivedOn = null,
                destination = RefundDestination.ACCOUNT, accountId = "ct227-cash", cardId = null,
                reason = "Devolução após cancelamento parcial",
            )
            val returnContext = CommandContext("ct229-request-return", "2026-12-01", "2026-12-01T13:00:00.000Z")
            val receiveContext = CommandContext("ct229-receive-return", "2026-12-01", "2026-12-01T13:00:01.000Z")
            var returnedSnapshot = ""
            SqlCipherBookDatabase.open(file, key).use { database ->
                val commands = BookCommandService(database)
                val beforeExcess = checkNotNull(database.loadBook()) { "CT-229 cancelled sale disappeared before limit check." }
                val revisionBeforeExcess = database.currentRevision()
                val bytesBeforeExcess = encryptedFileSnapshot()
                val excessContext = CommandContext("ct229-over-request", "2026-12-01", "2026-12-01T13:00:00.500Z")
                val excessiveRefundRejected = try {
                    commands.requestRefund(returnInput.copy(id = "ct229-over-refund", amountMinor = 8001), excessContext)
                    false
                } catch (_: IllegalArgumentException) {
                    true
                }
                val afterExcess = checkNotNull(database.loadBook()) { "CT-229 sale disappeared after the rejected over-refund." }
                val bytesAfterExcess = encryptedFileSnapshot()
                val excessBytesUnchanged = bytesBeforeExcess.keys == bytesAfterExcess.keys
                    && bytesBeforeExcess.all { (name, bytes) -> bytes.contentEquals(bytesAfterExcess[name]) }
                check(excessiveRefundRejected && excessBytesUnchanged && afterExcess.toString() == beforeExcess.toString()
                    && database.currentRevision() == revisionBeforeExcess
                    && (0 until afterExcess.getJSONArray("audit").length()).none {
                        afterExcess.getJSONArray("audit").getJSONObject(it).optString("requestId") == excessContext.requestId
                    }
                    && (0 until afterExcess.getJSONArray("requests").length()).none {
                        afterExcess.getJSONArray("requests").getJSONObject(it).optString("id") == excessContext.requestId
                    }) {
                    "CT-229 over-refund of one cent changed the cancelled sale, audit, request, revision or SQLCipher bytes."
                }

                val requested = commands.requestRefund(returnInput, returnContext)
                val pendingFlow = BookMovementQueries.cashFlows(requested, "2026-11-30")
                    .single { it.movement.id == "refund:${returnInput.id}" }.movement
                check(pendingFlow.direction == Direction.EXPENSE && pendingFlow.nature == Nature.COMMITMENT
                    && pendingFlow.amountMinor == 8000L
                    && BookFinancialQueries.cashAccountBalance(requested, "ct227-cash", "2026-11-27") == 38000L) {
                    "CT-229 pending sale return changed settled cash or lost eligibility after cancellation."
                }
                val received = commands.receiveRefund(returnInput.id, "2026-11-28", receiveContext)
                val persisted = checkNotNull(database.loadBook()) { "CT-229 return after cancellation was not saved." }
                val receivedFlow = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .single { it.movement.id == "refund:${returnInput.id}" }.movement
                val obligation = persisted.getJSONArray("obligations").getJSONObject(0)
                val revisionAfterReceipt = database.currentRevision()
                val retried = commands.receiveRefund(returnInput.id, "2026-11-28", receiveContext)
                check(received.toString() == persisted.toString()
                    && receivedFlow.direction == Direction.EXPENSE && receivedFlow.nature == Nature.REALIZED
                    && receivedFlow.settledOn == "2026-11-28" && receivedFlow.amountMinor == 8000L
                    && obligation.optString("status") == "waived"
                    && persisted.getJSONArray("settlements").length() == 1
                    && persisted.getJSONArray("refunds").getJSONObject(0).optString("status") == "received"
                    && BookFinancialQueries.cashAccountBalance(persisted, "ct227-cash", "2026-11-27") == 38000L
                    && BookFinancialQueries.cashAccountBalance(persisted, "ct227-cash", "2026-11-28") == 30000L
                    && retried.toString() == persisted.toString()
                    && database.currentRevision() == revisionAfterReceipt) {
                    "CT-229 explicit return after cancelling the unpaid remainder changed history or cash twice."
                }
                returnedSnapshot = persisted.toString()
            }
            proofStage = "partial-sale-return-after-cancellation-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-229 returned sale disappeared after reopen." }
                check(restored.toString() == returnedSnapshot
                    && BookFinancialQueries.cashAccountBalance(restored, "ct227-cash", "2026-11-28") == 30000L
                    && restored.getJSONArray("settlements").length() == 1
                    && restored.getJSONArray("refunds").getJSONObject(0).optString("status") == "received") {
                    "CT-229 explicit sale return or cancelled remainder changed after SQLCipher reopen."
                }
            }
        } finally {
            if (triggerCreated) runCatching { openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct228_partial_sale_cancel_audit") } }
            rawKey.fill(0)
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun provePendingRefundCancellationRollback() {
        proofStage = "pending-refund-cancellation-setup"
        val file = File.createTempFile("pending-refund-cancel-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético do reembolso pendente." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ByteArray(67).also { encoded ->
            val hex = "0123456789abcdef"
            encoded[0] = 'x'.code.toByte()
            encoded[1] = '\''.code.toByte()
            for (index in key.indices) {
                val value = key[index].toInt() and 0xff
                encoded[2 + index * 2] = hex[value ushr 4].code.toByte()
                encoded[3 + index * 2] = hex[value and 0x0f].code.toByte()
            }
            encoded[66] = '\''.code.toByte()
        }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> }, null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file, File("${file.path}-journal"), File("${file.path}-wal"), File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }
        fun context(requestId: String, second: String) = CommandContext(
            requestId, "2026-12-01", "2026-12-01T14:00:$second.000Z",
        )
        var triggerCreated = false
        var committedSnapshot = ""
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-11"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = "ct231-refund-cash", name = "Conta CT-231", kind = "cash",
                    moneyType = "digital", openingOn = "2026-11-01", openingMinor = 30000, eligible = true,
                )
                commands.saveAccount(account, context("ct231-save-account", "00"))
                val purchase = OperationInput(
                    id = "ct231-paid-purchase", title = "Compra paga CT-231", direction = Direction.EXPENSE,
                    amountMinor = 5000, nature = Nature.COMMITMENT, occurredOn = "2026-11-10", expectedOn = null,
                    accountId = account.id, categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-10",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.PIX, initialPaidMinor = 5000, settledOn = "2026-11-10",
                )
                val purchased = commands.createOperation(purchase, context("ct231-create-purchase", "01"))
                val refund = RefundInput(
                    id = "ct231-pending-refund", operationId = purchase.id, amountMinor = 2000,
                    status = RefundStatus.PENDING, plannedOn = "2026-11-15", receivedOn = null,
                    destination = RefundDestination.ACCOUNT, accountId = account.id, cardId = null,
                    reason = "Reembolso ainda não recebido",
                )
                val pending = commands.requestRefund(refund, context("ct231-request-refund", "02"))
                val pendingFlow = BookMovementQueries.cashFlows(pending, "2026-11-30")
                    .single { it.movement.id == "refund:${refund.id}" }.movement
                check(pendingFlow.nature == Nature.COMMITMENT && pendingFlow.direction == Direction.INCOME
                    && pendingFlow.plannedSettlementOn == refund.plannedOn
                    && BookFinancialQueries.cashAccountBalance(pending, account.id, "2026-11-14") == 25000L
                    && BookFinancialQueries.cashAccountBalance(pending, account.id, "2026-11-30") == 25000L) {
                    "CT-231 pending refund changed cash before receipt."
                }

                val cancelContext = context("ct231-cancel-refund", "03")
                val pendingSnapshot = checkNotNull(database.loadBook()) { "CT-231 pending refund book disappeared." }
                val revisionBeforeCancel = database.currentRevision()
                openRaw().use { raw ->
                    raw.execSQL(
                        """CREATE TRIGGER abort_ct231_refund_cancel_audit BEFORE INSERT ON book_audit
                            WHEN NEW.request_id = '${cancelContext.requestId}'
                            BEGIN SELECT RAISE(ABORT, 'synthetic pending refund cancellation audit failure'); END""".trimIndent(),
                    )
                }
                triggerCreated = true
                val beforeFailureFiles = encryptedFileSnapshot()
                proofStage = "pending-refund-cancellation-audit-rollback"
                val rejected = try {
                    commands.cancelRefund(refund.id, cancelContext)
                    false
                } catch (_: IOException) {
                    true
                }
                val afterFailure = checkNotNull(database.loadBook()) { "CT-231 book disappeared after audit failure." }
                val afterFailureFiles = encryptedFileSnapshot()
                val bytesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                    && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
                check(rejected && bytesUnchanged && afterFailure.toString() == pendingSnapshot.toString()
                    && database.currentRevision() == revisionBeforeCancel
                    && afterFailure.getJSONArray("refunds").getJSONObject(0).optString("status") == "pending"
                    && (0 until afterFailure.getJSONArray("audit").length()).none {
                        afterFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == cancelContext.requestId
                    }
                    && (0 until afterFailure.getJSONArray("requests").length()).none {
                        afterFailure.getJSONArray("requests").getJSONObject(it).optString("id") == cancelContext.requestId
                    }) {
                    "CT-231 failed audit changed the pending refund, cash, SQLCipher bytes, audit, requests or revision."
                }
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct231_refund_cancel_audit") }
                triggerCreated = false

                proofStage = "pending-refund-cancellation-commit"
                val cancelled = commands.cancelRefund(refund.id, cancelContext)
                val persisted = checkNotNull(database.loadBook()) { "CT-231 cancelled refund was not saved." }
                val refundRow = persisted.getJSONArray("refunds").getJSONObject(0)
                val cancelFlows = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .filter { it.movement.id == "refund:${refund.id}" }
                val revisionAfterCancel = database.currentRevision()
                val retry = commands.cancelRefund(refund.id, cancelContext)
                check(cancelled.toString() == persisted.toString() && refundRow.optString("status") == "cancelled"
                    && refundRow.isNull("receivedOn") && cancelFlows.isEmpty()
                    && BookFinancialQueries.cashAccountBalance(persisted, account.id, "2026-11-30") == 25000L
                    && retry.toString() == persisted.toString() && database.currentRevision() == revisionAfterCancel) {
                    "CT-231 cancellation invented cash, retained the forecast or duplicated its audit on retry."
                }
                committedSnapshot = persisted.toString()
            }

            proofStage = "pending-refund-cancellation-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-231 SQLCipher book disappeared after reopen." }
                check(restored.toString() == committedSnapshot
                    && restored.getJSONArray("refunds").getJSONObject(0).optString("status") == "cancelled"
                    && BookFinancialQueries.cashAccountBalance(restored, "ct231-refund-cash", "2026-11-30") == 25000L
                    && BookMovementQueries.cashFlows(restored, "2026-11-30").none {
                        it.movement.id == "refund:ct231-pending-refund"
                    }) { "CT-231 cancelled refund or cash changed after SQLCipher reopen." }
            }

            proofStage = "pending-refund-replacement-limit"
            var receivedSnapshot = ""
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val commands = BookCommandService(reopened)
                val replacement = RefundInput(
                    id = "ct231-replacement-refund", operationId = "ct231-paid-purchase", amountMinor = 5000,
                    status = RefundStatus.PENDING, plannedOn = "2026-11-15", receivedOn = null,
                    destination = RefundDestination.ACCOUNT, accountId = "ct231-refund-cash", cardId = null,
                    reason = "Substituição sintética após cancelar a previsão anterior",
                )
                val requested = commands.requestRefund(replacement, context("ct231-replacement-request", "04"))
                check(requested.getJSONArray("refunds").length() == 2
                    && requested.getJSONArray("refunds").getJSONObject(0).optString("status") == "cancelled"
                    && requested.getJSONArray("refunds").getJSONObject(1).optLong("amountMinor") == 5000L
                    && BookFinancialQueries.cashAccountBalance(requested, "ct231-refund-cash", "2026-11-30") == 25000L) {
                    "CT-231 cancelled refund did not release its eligibility or the replacement changed cash."
                }
                val beforeExcess = checkNotNull(reopened.loadBook()) { "CT-231 replacement book disappeared." }
                val revisionBeforeExcess = reopened.currentRevision()
                val bytesBeforeExcess = encryptedFileSnapshot()
                val excessiveRequestRejected = try {
                    commands.requestRefund(replacement.copy(id = "ct231-one-cent-over", amountMinor = 1),
                        context("ct231-one-cent-over-request", "05"))
                    false
                } catch (_: IllegalArgumentException) {
                    true
                }
                val afterExcess = checkNotNull(reopened.loadBook()) { "CT-231 book disappeared after over-limit rejection." }
                val bytesAfterExcess = encryptedFileSnapshot()
                val excessBytesUnchanged = bytesBeforeExcess.keys == bytesAfterExcess.keys
                    && bytesBeforeExcess.all { (name, bytes) -> bytes.contentEquals(bytesAfterExcess[name]) }
                check(excessiveRequestRejected && excessBytesUnchanged && afterExcess.toString() == beforeExcess.toString()
                    && reopened.currentRevision() == revisionBeforeExcess) {
                    "CT-231 one-cent over-refund changed the replacement, SQLCipher bytes or revision."
                }

                val receiveContext = context("ct231-receive-replacement", "06")
                val received = commands.receiveRefund(replacement.id, "2026-11-20", receiveContext)
                val persisted = checkNotNull(reopened.loadBook()) { "CT-231 replacement receipt was not saved." }
                val receivedFlow = BookMovementQueries.cashFlows(persisted, "2026-11-30")
                    .single { it.movement.id == "refund:${replacement.id}" }.movement
                val revisionAfterReceipt = reopened.currentRevision()
                val retry = commands.receiveRefund(replacement.id, "2026-11-20", receiveContext)
                check(received.toString() == persisted.toString()
                    && receivedFlow.nature == Nature.REALIZED && receivedFlow.settledOn == "2026-11-20"
                    && BookFinancialQueries.cashAccountBalance(persisted, "ct231-refund-cash", "2026-11-19") == 25000L
                    && BookFinancialQueries.cashAccountBalance(persisted, "ct231-refund-cash", "2026-11-20") == 30000L
                    && retry.toString() == persisted.toString() && reopened.currentRevision() == revisionAfterReceipt) {
                    "CT-231 replacement refund was not received exactly once on its effective date."
                }
                receivedSnapshot = persisted.toString()
            }
            proofStage = "pending-refund-replacement-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-231 replacement disappeared after reopen." }
                check(restored.toString() == receivedSnapshot
                    && restored.getJSONArray("refunds").getJSONObject(0).optString("status") == "cancelled"
                    && restored.getJSONArray("refunds").getJSONObject(1).optString("status") == "received"
                    && BookFinancialQueries.cashAccountBalance(restored, "ct231-refund-cash", "2026-11-20") == 30000L) {
                    "CT-231 replacement refund or cash changed after the final SQLCipher reopen."
                }
            }
        } finally {
            if (triggerCreated) runCatching { openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct231_refund_cancel_audit") } }
            rawKey.fill(0)
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveRefundEligibilityAfterPaymentCorrection() {
        proofStage = "refund-payment-correction-setup"
        val file = File.createTempFile("refund-correction-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da correção de pagamento." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val rawKey = ByteArray(67).also { encoded ->
            val hex = "0123456789abcdef"
            encoded[0] = 'x'.code.toByte()
            encoded[1] = '\''.code.toByte()
            for (index in key.indices) {
                val value = key[index].toInt() and 0xff
                encoded[2 + index * 2] = hex[value ushr 4].code.toByte()
                encoded[3 + index * 2] = hex[value and 0x0f].code.toByte()
            }
            encoded[66] = '\''.code.toByte()
        }
        fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path, rawKey, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> }, null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file, File("${file.path}-journal"), File("${file.path}-wal"), File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }
        fun context(requestId: String, second: String, reason: String? = null) = CommandContext(
            requestId, "2026-12-01", "2026-12-01T15:00:$second.000Z", reason,
        )
        var committedSnapshot = ""
        var auditTriggerCreated = false
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-10"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = "ct238-cash", name = "Conta sintética CT-238", kind = "cash",
                    moneyType = "digital", openingOn = "2026-10-01", openingMinor = 500000, eligible = true,
                )
                commands.saveAccount(account, context("ct238-save-account", "00"))
                val operation = OperationInput(
                    id = "ct238-paid-operation", title = "Compra sintética CT-238", direction = Direction.EXPENSE,
                    amountMinor = 10000, nature = Nature.COMMITMENT, occurredOn = "2026-10-20", expectedOn = null,
                    accountId = account.id, categoryId = null, projectId = null, cardId = null, dueOn = "2026-11-10",
                    installmentCount = 1, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    paymentMethod = PaymentMethod.PIX,
                )
                val created = commands.createOperation(operation, context("ct238-create-operation", "01"))
                val obligation = BookOperationQueries.openObligations(created).single { it.operationId == operation.id }
                val payment = SettlementInput(
                    id = "ct238-payment", obligationId = obligation.obligationId, amountMinor = 10000,
                    settledOn = "2026-10-28", accountId = account.id, method = SettlementMethod.CASH,
                    creditRefundId = null, paymentMethod = PaymentMethod.PIX,
                )
                commands.settlePayment(payment, context("ct238-settle", "02"))
                val firstRefund = RefundInput(
                    id = "ct238-received-refund", operationId = operation.id, amountMinor = 4000,
                    status = RefundStatus.PENDING, plannedOn = "2026-10-31", receivedOn = null,
                    destination = RefundDestination.ACCOUNT, accountId = account.id, cardId = null,
                    reason = "Devolução parcial sintética",
                )
                commands.requestRefund(firstRefund, context("ct238-request-received", "03"))
                commands.receiveRefund(firstRefund.id, "2026-10-31", context("ct238-receive-first", "04"))
                val pendingRefund = firstRefund.copy(id = "ct238-pending-refund", amountMinor = 5000)
                commands.requestRefund(pendingRefund, context("ct238-request-pending", "05"))

                proofStage = "refund-payment-correction-reject-over-limit"
                val beforeInvalidCorrection = checkNotNull(database.loadBook())
                val revisionBeforeInvalidCorrection = database.currentRevision()
                val correctionReason = "Correção de valor após conferência"
                val invalidCorrectionRejected = try {
                    commands.correctSettlement(payment.copy(amountMinor = 8000), context(
                        "ct238-reject-correction", "06", correctionReason,
                    ))
                    false
                } catch (_: IllegalArgumentException) {
                    true
                }
                val afterInvalidCorrection = checkNotNull(database.loadBook())
                check(invalidCorrectionRejected && afterInvalidCorrection.toString() == beforeInvalidCorrection.toString()
                    && database.currentRevision() == revisionBeforeInvalidCorrection) {
                    "CT-238 correction below active received and pending refunds changed SQLCipher state."
                }

                commands.cancelRefund(pendingRefund.id, context("ct238-cancel-pending", "07"))
                proofStage = "refund-correction-audit-rollback"
                val correctionContext = context("ct240-correction-retry", "08", correctionReason)
                val beforeCorrectionFailure = checkNotNull(database.loadBook())
                val revisionBeforeCorrectionFailure = database.currentRevision()
                openRaw().use { raw ->
                    raw.execSQL(
                        """CREATE TRIGGER abort_ct240_correction_audit BEFORE INSERT ON book_audit
                            WHEN NEW.request_id = '${correctionContext.requestId}'
                            BEGIN SELECT RAISE(ABORT, 'synthetic correction audit failure'); END""".trimIndent(),
                    )
                }
                auditTriggerCreated = true
                val beforeCorrectionFailureFiles = encryptedFileSnapshot()
                val failedCorrectionRejected = try {
                    commands.correctSettlement(payment.copy(amountMinor = 8000), correctionContext)
                    false
                } catch (_: IOException) {
                    true
                }
                val afterCorrectionFailure = checkNotNull(database.loadBook())
                val afterCorrectionFailureFiles = encryptedFileSnapshot()
                val correctionFailureBytesUnchanged = beforeCorrectionFailureFiles.keys == afterCorrectionFailureFiles.keys
                    && beforeCorrectionFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterCorrectionFailureFiles[name]) }
                check(failedCorrectionRejected && correctionFailureBytesUnchanged
                    && afterCorrectionFailure.toString() == beforeCorrectionFailure.toString()
                    && database.currentRevision() == revisionBeforeCorrectionFailure
                    && (0 until afterCorrectionFailure.getJSONArray("audit").length()).none {
                        afterCorrectionFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == correctionContext.requestId
                    }
                    && (0 until afterCorrectionFailure.getJSONArray("requests").length()).none {
                        afterCorrectionFailure.getJSONArray("requests").getJSONObject(it).optString("id") == correctionContext.requestId
                    }) {
                    "CT-240 failed correction audit changed the payment, refunds, bytes, revision, audit or request."
                }
                openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct240_correction_audit") }
                auditTriggerCreated = false

                val corrected = commands.correctSettlement(payment.copy(amountMinor = 8000), correctionContext)
                val correctionAudit = corrected.getJSONArray("audit").let { audit ->
                    (0 until audit.length()).map { audit.getJSONObject(it) }
                        .single { it.optString("requestId") == "ct240-correction-retry" }
                }
                check(correctionAudit.optString("kind") == "correct-settlement"
                    && correctionAudit.optString("reason") == correctionReason
                    && BookFinancialQueries.cashAccountBalance(corrected, account.id, "2026-10-28") == 492000L
                    && corrected.getJSONArray("operations").getJSONObject(0).optString("occurredOn") == "2026-10-20"
                    && corrected.getJSONArray("obligations").getJSONObject(0).optString("dueOn") == "2026-11-10") {
                    "CT-238 accepted correction changed the fact, due date, audit reason or effective cash."
                }

                val replacement = firstRefund.copy(id = "ct238-replacement-refund", amountMinor = 4000)
                commands.requestRefund(replacement, context("ct238-request-replacement", "09"))
                proofStage = "refund-payment-correction-reject-excess"
                val beforeExcess = checkNotNull(database.loadBook())
                val revisionBeforeExcess = database.currentRevision()
                val excessRejected = try {
                    commands.requestRefund(replacement.copy(id = "ct238-one-cent-over", amountMinor = 1),
                        context("ct238-reject-excess", "10"))
                    false
                } catch (_: IllegalArgumentException) {
                    true
                }
                check(excessRejected && database.loadBook()?.toString() == beforeExcess.toString()
                    && database.currentRevision() == revisionBeforeExcess) {
                    "CT-238 one-cent excess refund changed SQLCipher state."
                }

                proofStage = "refund-payment-correction-receive"
                val receiptContext = context("ct238-receive-replacement", "11")
                val received = commands.receiveRefund(replacement.id, "2026-11-10", receiptContext)
                val revisionAfterReceipt = database.currentRevision()
                val retry = commands.receiveRefund(replacement.id, "2026-11-10", receiptContext)
                val finalBook = checkNotNull(database.loadBook())
                check(received.toString() == finalBook.toString() && retry.toString() == finalBook.toString()
                    && database.currentRevision() == revisionAfterReceipt
                    && BookFinancialQueries.cashAccountBalance(finalBook, account.id, "2026-10-27") == 500000L
                    && BookFinancialQueries.cashAccountBalance(finalBook, account.id, "2026-10-28") == 492000L
                    && BookFinancialQueries.cashAccountBalance(finalBook, account.id, "2026-10-31") == 496000L
                    && BookFinancialQueries.cashAccountBalance(finalBook, account.id, "2026-11-09") == 496000L
                    && BookFinancialQueries.cashAccountBalance(finalBook, account.id, "2026-11-10") == 500000L
                    && finalBook.getJSONArray("refunds").getJSONObject(0).optString("status") == "received"
                    && finalBook.getJSONArray("refunds").getJSONObject(1).optString("status") == "cancelled"
                    && finalBook.getJSONArray("refunds").getJSONObject(2).optString("status") == "received") {
                    "CT-238 refund receipt did not preserve the corrected eligible total and cash dates."
                }
                committedSnapshot = finalBook.toString()
            }

            proofStage = "refund-payment-correction-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook())
                check(restored.toString() == committedSnapshot
                    && BookFinancialQueries.cashAccountBalance(restored, "ct238-cash", "2026-11-10") == 500000L) {
                    "CT-238 correction and refund sequence changed after SQLCipher reopen."
                }
            }
        } finally {
            if (auditTriggerCreated) runCatching { openRaw().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct240_correction_audit") } }
            rawKey.fill(0)
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveNextEligibleIncomeWithMovedOverride() {
        proofStage = "next-eligible-income-moved-override-setup"
        val file = File.createTempFile("next-income-override-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da recorrência." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val context = { requestId: String, second: String ->
            CommandContext(requestId, "2026-06-15", "2026-06-15T15:00:$second.000Z")
        }
        var savedSnapshot = ""
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-06"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = "ct232-income-account", name = "Conta de entrada CT-232", kind = "cash",
                    moneyType = "digital", openingOn = "2026-06-01", openingMinor = 10000, eligible = true,
                )
                commands.saveAccount(account, context("ct232-save-account", "00"))
                val rule = RecurrenceRule(
                    id = "ct232-monthly-income", title = "Entrada recorrente CT-232", version = 1,
                    kind = RecurrenceKind.MONTHLY, anchorOn = "2026-06-01", interval = 1,
                    endOn = null, count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                    canceledFrom = null, contractual = false, amountMinor = 2500, direction = Direction.INCOME,
                    accountId = account.id, categoryId = null, projectId = null,
                    lastCompletedOn = null, completedCount = 0, conditionNote = null,
                )
                commands.saveRecurrenceRule(rule, context("ct232-save-rule", "01"))
                commands.saveRecurrenceException(
                    RecurrenceException(
                        id = "ct232-delay-first-cycle", ruleId = rule.id, position = 0,
                        action = ExceptionAction.OVERRIDE, date = "2026-08-01",
                    ),
                    context("ct232-delay-first-cycle", "02"),
                )
                val book = checkNotNull(database.loadBook()) { "CT-232 recurrence book disappeared." }
                val next = BookMovementQueries.nextEligibleIncomeDate(book, "2026-06-15", setOf(account.id))
                check(next == "2026-07-01") {
                    "CT-232 expected July 1 before the moved August 1 occurrence, got $next."
                }
                savedSnapshot = book.toString()
            }

            proofStage = "next-eligible-income-moved-override-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-232 SQLCipher recurrence disappeared after reopen." }
                val next = BookMovementQueries.nextEligibleIncomeDate(restored, "2026-06-15", setOf("ct232-income-account"))
                check(restored.toString() == savedSnapshot && next == "2026-07-01") {
                    "CT-232 next eligible income changed after SQLCipher reopen: $next."
                }
            }
        } finally {
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun proveNextEligibleIncomeAtCalendarBoundary() {
        proofStage = "next-eligible-income-calendar-boundary-setup"
        val file = File.createTempFile("next-income-boundary-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético do limite civil." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val date = "9999-12-31"
        val today = "2026-06-15"
        val accountId = "ct233-boundary-account"
        val context = { requestId: String, second: String ->
            CommandContext(requestId, today, "$today" + "T15:01:$second.000Z")
        }
        var savedSnapshot = ""
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-06"), null)
                val commands = BookCommandService(database)
                val account = AccountInput(
                    id = accountId, name = "Conta limite CT-233", kind = "cash", moneyType = "digital",
                    openingOn = "2026-06-01", openingMinor = 0, eligible = true,
                )
                commands.saveAccount(account, context("ct233-save-account", "00"))
                val rules = listOf(
                    RecurrenceRule(
                        id = "ct233-monthly-boundary", title = "Entrada mensal limite CT-233", version = 1,
                        kind = RecurrenceKind.MONTHLY, anchorOn = date, interval = 1, endOn = null, count = null,
                        shortMonthPolicy = ShortMonthPolicy.LAST_DAY, canceledFrom = null, contractual = false,
                        amountMinor = 1, direction = Direction.INCOME, accountId = accountId,
                    ),
                    RecurrenceRule(
                        id = "ct233-interval-boundary", title = "Entrada diária limite CT-233", version = 1,
                        kind = RecurrenceKind.INTERVAL, anchorOn = date, interval = 1, endOn = null, count = null,
                        shortMonthPolicy = ShortMonthPolicy.LAST_DAY, canceledFrom = null, contractual = false,
                        amountMinor = 1, direction = Direction.INCOME, accountId = accountId,
                    ),
                )
                rules.forEachIndexed { index, rule ->
                    commands.saveRecurrenceRule(rule, context("ct233-save-rule-$index", "0${index + 1}"))
                }
                val initial = checkNotNull(database.loadBook()) { "CT-233 recurrence book disappeared after creation." }
                check(BookMovementQueries.nextEligibleIncomeDate(initial, date, setOf(accountId)) == date) {
                    "CT-233 lost a valid recurrence on the last supported civil date."
                }

                rules.forEachIndexed { index, rule ->
                    commands.saveRecurrenceException(
                        RecurrenceException("${rule.id}-last-cycle-skip", rule.id, 0, ExceptionAction.SKIP),
                        context("ct233-skip-first-$index", "1${index}"),
                    )
                    commands.saveRecurrenceException(
                        RecurrenceException("${rule.id}-out-of-range-override", rule.id, 1,
                            ExceptionAction.OVERRIDE, date = date),
                        context("ct233-override-out-of-range-$index", "2${index}"),
                    )
                }
                val book = checkNotNull(database.loadBook()) { "CT-233 recurrence book disappeared after exceptions." }
                check(BookMovementQueries.nextEligibleIncomeDate(book, date, setOf(accountId)) == null) {
                    "CT-233 projected an occurrence after the supported civil calendar."
                }
                savedSnapshot = book.toString()
            }

            proofStage = "next-eligible-income-calendar-boundary-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-233 SQLCipher recurrence disappeared after reopen." }
                check(restored.toString() == savedSnapshot
                    && BookMovementQueries.nextEligibleIncomeDate(restored, date, setOf(accountId)) == null) {
                    "CT-233 boundary recurrence changed after SQLCipher reopen."
                }
            }
        } finally {
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun provePersistedLongRecurrenceBoundary() {
        proofStage = "persisted-long-recurrence-boundary-setup"
        val file = File.createTempFile("long-recurrence-boundary-proof-", ".db", cacheDir)
        check(file.delete()) { "Não foi possível preparar o banco SQLCipher sintético da série longa." }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val today = "2026-06-15"
        val lastDate = "9999-12-01"
        val rule = RecurrenceRule(
            id = "ct235-long-monthly", title = "Mensal longo CT-235", version = 1,
            kind = RecurrenceKind.MONTHLY, anchorOn = "0001-01-01", interval = 1,
            endOn = null, count = null, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            canceledFrom = null, contractual = false, amountMinor = 1, direction = Direction.INCOME,
            accountId = "ct235-long-account",
        )
        val completedAtCalendarEnd = RecurrenceRule(
            id = "ct236-completed-calendar-end", title = "Conclusão no limite civil CT-236", version = 1,
            kind = RecurrenceKind.AFTER_COMPLETION, anchorOn = "9999-12-31", interval = 1,
            endOn = null, count = null, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            canceledFrom = null, contractual = false, amountMinor = 1, direction = Direction.INCOME,
            accountId = "ct235-long-account", completedCount = 1, lastCompletedOn = "9999-12-31",
        )
        val outOfRangeOverride = RecurrenceException(
            id = "ct235-long-out-of-range", ruleId = rule.id, position = 119_988,
            action = ExceptionAction.OVERRIDE, date = lastDate,
        )
        val skipLast = RecurrenceException(
            id = "ct235-long-skip-last", ruleId = rule.id, position = 119_987,
            action = ExceptionAction.SKIP,
        )
        fun context(requestId: String, second: String) =
            CommandContext(requestId, today, "${today}T15:02:$second.000Z")
        fun storedExceptions(book: JSONObject): List<RecurrenceException> {
            val rows = book.getJSONArray("recurrenceExceptions")
            return (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                RecurrenceException(
                    id = row.getString("id"), ruleId = row.getString("ruleId"),
                    position = row.getLong("position"),
                    action = ExceptionAction.valueOf(row.getString("action").uppercase(java.util.Locale.ROOT)),
                    date = row.optString("date").takeIf { !row.isNull("date") },
                    amountMinor = if (row.isNull("amountMinor")) null else row.getLong("amountMinor"),
                    title = row.optString("title").takeIf { !row.isNull("title") },
                )
            }.filter { it.ruleId == rule.id }
        }
        fun checkStoredRule(book: JSONObject) {
            val rows = book.getJSONArray("recurrenceRules")
            val row = (0 until rows.length()).map(rows::getJSONObject).single { it.optString("id") == rule.id }
            check(row.optString("anchorOn") == "0001-01-01" && row.optLong("interval") == 1L
                && row.isNull("count") && row.optString("kind") == "monthly") {
                "CT-235 SQLCipher rule did not preserve the long monthly recurrence fields."
            }
        }
        fun checkStoredCompletedRule(book: JSONObject) {
            val rows = book.getJSONArray("recurrenceRules")
            val row = (0 until rows.length()).map(rows::getJSONObject)
                .single { it.optString("id") == completedAtCalendarEnd.id }
            check(row.optString("anchorOn") == "9999-12-31"
                && row.optString("kind") == "after-completion"
                && row.optLong("completedCount") == 1L
                && row.optString("lastCompletedOn") == "9999-12-31") {
                "CT-236 SQLCipher did not preserve the completed recurrence at the calendar boundary."
            }
        }
        var savedSnapshot = ""
        try {
            SqlCipherBookDatabase.open(file, key).use { database ->
                database.restoreBook(EmptyBookFactory.create("2026-06"), null)
                val commands = BookCommandService(database)
                commands.saveAccount(
                    AccountInput(
                        id = "ct235-long-account", name = "Conta série longa CT-235", kind = "cash",
                        moneyType = "digital", openingOn = "2026-06-01", openingMinor = 0, eligible = true,
                    ),
                    context("ct235-long-save-account", "00"),
                )
                commands.saveRecurrenceRule(rule, context("ct235-long-save-rule", "01"))
                val initial = checkNotNull(database.loadBook()) { "CT-235 SQLCipher rule disappeared after creation." }
                checkStoredRule(initial)
                val finalCycle = Recurrences.nextOccurrence(rule, emptyList(), lastDate)
                check(finalCycle?.position == 119_987L && finalCycle.date == lastDate
                    && Recurrences.nextOccurrence(rule, emptyList(), "9999-12-02") == null) {
                    "CT-235 did not find exactly the last supported monthly cycle: $finalCycle."
                }

                proofStage = "persisted-long-recurrence-out-of-range-override"
                commands.saveRecurrenceException(outOfRangeOverride, context("ct235-long-save-override", "02"))
                val afterOverride = checkNotNull(database.loadBook()) { "CT-235 SQLCipher book disappeared after override." }
                checkStoredRule(afterOverride)
                val loadedOverride = storedExceptions(afterOverride)
                check(loadedOverride.singleOrNull()?.position == 119_988L
                    && Recurrences.nextOccurrence(rule, loadedOverride, lastDate)?.date == lastDate) {
                    "CT-235 out-of-range exception changed the last valid monthly occurrence."
                }

                proofStage = "persisted-long-recurrence-skip-last-cycle"
                commands.saveRecurrenceException(skipLast, context("ct235-long-save-skip", "03"))
                val afterSkip = checkNotNull(database.loadBook()) { "CT-235 SQLCipher book disappeared after skip." }
                checkStoredRule(afterSkip)
                val loadedExceptions = storedExceptions(afterSkip)
                check(loadedExceptions.size == 2
                    && loadedExceptions.map { it.position }.toSet() == setOf(119_987L, 119_988L)
                    && Recurrences.nextOccurrence(rule, loadedExceptions, lastDate) == null) {
                    "CT-235 skipping the last valid long-series cycle left a SQLCipher occurrence."
                }

                proofStage = "persisted-completion-at-calendar-end"
                commands.saveRecurrenceRule(
                    completedAtCalendarEnd,
                    context("ct236-save-completed-boundary", "04"),
                )
                val afterCompletedBoundary = checkNotNull(database.loadBook()) {
                    "CT-236 SQLCipher book disappeared after completed boundary rule."
                }
                checkStoredCompletedRule(afterCompletedBoundary)
                check(Recurrences.expand(completedAtCalendarEnd, emptyList(), "9999-12-31", "9999-12-31").isEmpty()
                    && Recurrences.nextOccurrence(completedAtCalendarEnd, emptyList(), "9999-12-31") == null) {
                    "CT-236 completed recurrence produced a cycle outside the supported civil calendar."
                }
                savedSnapshot = afterCompletedBoundary.toString()
            }

            proofStage = "persisted-long-recurrence-boundary-reopen"
            SqlCipherBookDatabase.open(file, key).use { reopened ->
                val restored = checkNotNull(reopened.loadBook()) { "CT-235 long recurrence disappeared after SQLCipher reopen." }
                checkStoredRule(restored)
                checkStoredCompletedRule(restored)
                val loadedExceptions = storedExceptions(restored)
                val overrideOnly = loadedExceptions.filter { it.action == ExceptionAction.OVERRIDE }
                check(restored.toString() == savedSnapshot
                    && Recurrences.nextOccurrence(rule, overrideOnly, lastDate)?.date == lastDate
                    && Recurrences.nextOccurrence(rule, loadedExceptions, lastDate) == null
                    && Recurrences.nextOccurrence(rule, loadedExceptions, "9999-12-02") == null
                    && Recurrences.expand(completedAtCalendarEnd, emptyList(), "9999-12-31", "9999-12-31").isEmpty()
                    && Recurrences.nextOccurrence(completedAtCalendarEnd, emptyList(), "9999-12-31") == null) {
                    "CT-235 long recurrence results changed after SQLCipher reopen."
                }
            }
        } finally {
            key.fill(0)
            listOf(file, File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
                .forEach { it.delete() }
        }
    }

    private fun freshPassword(): CharArray {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return try { bytes.joinToString("") { "%02x".format(it) }.toCharArray() } finally { bytes.fill(0) }
    }
}
