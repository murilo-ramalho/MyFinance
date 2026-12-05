package br.com.myfinance.kotlin

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Money
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.BookCommandService
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.RefundDestination
import br.com.myfinance.kotlin.commands.RefundInput
import br.com.myfinance.kotlin.commands.RefundStatus
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.SettlementMethod
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.compatibility.LegacyBookBackup
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.queries.BookMovementQueries
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookOperationQueries
import br.com.myfinance.kotlin.queries.BookProjectQueries
import br.com.myfinance.kotlin.queries.BookStockQueries
import br.com.myfinance.kotlin.queries.MovementListQueries
import br.com.myfinance.kotlin.vault.VaultService
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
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
            val result = try { prove(); "SQLCIPHER_PROOF_PASSED" } catch (error: Throwable) { "SQLCIPHER_PROOF_FAILED_${proofStage}_${error.javaClass.simpleName}" }
            runOnUiThread { view.text = result }
        }.start()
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
        proofStage = "cipher-open"
        System.loadLibrary("sqlcipher")
        val file = File.createTempFile("cipher-proof-", ".db", cacheDir)
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val wrong = ByteArray(32).also(SecureRandom()::nextBytes)
        fun rawKey(bytes: ByteArray): ByteArray = ("x'" + bytes.joinToString("") { "%02x".format(it) } + "'").toByteArray(Charsets.US_ASCII)
        val key = rawKey(random); val wrongKey = rawKey(wrong)
        // A wrong key must never trigger SQLCipher's default corruption handler, which may delete a database.
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun open(password: ByteArray): SQLiteDatabase = SQLiteDatabase.openDatabase(file.path, password, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, noDelete, null)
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
                db.execSQL("PRAGMA user_version = 1")
                db.execSQL("CREATE TRIGGER abort_v2_update BEFORE UPDATE ON categories BEGIN SELECT RAISE(ABORT, 'synthetic migration failure'); END")
            }
            proofStage = "v2-open-attempt"
            val v2Failure = try { SqlCipherBookDatabase.open(file, random).close(); null } catch (error: Throwable) { error }
            proofStage = if (v2Failure == null) "v2-did-not-fail" else "v2-failure-type"
            check(v2Failure is IOException && file.exists())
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
            SqlCipherBookDatabase.open(file, random).use { check(it.schemaVersion == 3) }
            proofStage = "v2-migration-compare"
            open(key).use { db ->
                LegacySchemaProof.verifyMigrated(db, fixture) { proofStage = it }
                proofStage = "v3-rollback-setup"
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
            proofStage = "v3-rollback-check"
            val rejectedV3 = try { SqlCipherBookDatabase.open(file, random).close(); false } catch (_: IOException) { true }
            check(rejectedV3 && file.exists())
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
            SqlCipherBookDatabase.open(file, random).use { check(it.schemaVersion == 3) }
            proofStage = "future-version-check"
            open(key).use { db ->
                LegacySchemaProof.verifyMigrated(db, fixture) { proofStage = it }
                db.execSQL("PRAGMA user_version = 4")
                val rejectedFuture = try { LegacySnapshotReader.read(db); false } catch (_: IllegalArgumentException) { true }
                check(rejectedFuture)
                db.execSQL("PRAGMA user_version = 3")
            }
            proofStage = "wrong-key-check"
            val rejectedProductionWrongKey = try { SqlCipherBookDatabase.open(file, wrong).close(); false } catch (_: IOException) { true }
            check(rejectedProductionWrongKey && file.exists())
            val rejectedProductionNoKey = try { SqlCipherBookDatabase.open(file, byteArrayOf()).close(); false } catch (_: IllegalArgumentException) { true }
            check(rejectedProductionNoKey && file.exists())

            proofStage = "backup-book-load"
            val book = JSONObject(fixture).getJSONObject("book")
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
            check(unknownVersionRejected && truncatedRejected && duplicateKeyRejected)

            proofStage = "backup-restore-rollback"
            val store = SqlCipherBookDatabase.open(file, random)
            try {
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

            proofStage = "operation-command-commit"
            SqlCipherBookDatabase.open(file, random).use { operationDb ->
                val commands = BookCommandService(operationDb)
                val initialFlows = BookMovementQueries.cashFlows(operationDb.loadBook() ?: error("Livro sintético ausente."))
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
                check(initialFlows.size == 22)
                proofStage = "project-flow-query"
                val foodProjectFlow = BookProjectQueries.cashFlow(operationDb.loadBook()!!, "food")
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
                check(projectedMonths.map { it.openingBalanceMinor } == listOf(350000L, 466350L, 631700L))
                check(projectedMonths.map { it.inflowMinor } == listOf(428000L, 420000L, 0L))
                check(projectedMonths.map { it.outflowMinor } == listOf(311650L, 254650L, 0L))
                check(projectedMonths.map { it.closingBalanceMinor } == listOf(466350L, 631700L, 631700L))
                check(projectedMonths.map { it.lowestBalanceMinor } == listOf(350000L, 466350L, 631700L))
                check(projectedMonths.map { it.lowestBalanceOn } == listOf("2026-10-01", "2026-11-01", "2026-12-01"))
                val octoberList = MovementListQueries.forMonth(operationDb.loadBook()!!, "2026-10")
                check(octoberList.any { it.movement.id == "demo-salary" && it.editable })
                check(octoberList.any { it.movement.id == "refund:synthetic-refund-pending" && !it.editable })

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
                check(BookProjectQueries.cashFlow(afterProjectMovement, project.id).realizedIncomeMinor == 1234L)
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
                check(BookProjectQueries.cashFlow(closedProject, project.id).realizedIncomeMinor == 1234L)
                val closeAuditCount = closedProject.getJSONArray("audit").length()
                val repeatedClose = commands.closeProject(project.id, "2026-12-05",
                    projectContext.copy(requestId = "request-project-close", recordedAt = "2026-12-05T16:12:11.000Z"))
                check(repeatedClose.getJSONArray("audit").length() == closeAuditCount)
                val recloseRejected = try {
                    commands.closeProject(project.id, "2026-12-05",
                        projectContext.copy(requestId = "request-project-reclose", recordedAt = "2026-12-05T16:12:12.000Z")); false
                } catch (_: Exception) { true }
                check(recloseRejected && operationDb.loadBook()!!.getJSONArray("audit").length() == closeAuditCount)

                proofStage = "account-command-commit"
                val accountContext = CommandContext("request-account-proof", "2026-12-05", "2026-12-05T16:12:04.000Z")
                val extraAccount = AccountInput("account-command-proof", "Conta sintética nova", kind = "cash", moneyType = "digital",
                    openingOn = "2026-10-01", openingMinor = 0, eligible = true)
                val afterAccount = commands.saveAccount(extraAccount, accountContext)
                check(afterAccount.getJSONArray("accounts").length() == 4)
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
                val stockItem = StockItemInput("stock-command-proof", "Filamento sintético", "g")
                val afterStockItem = commands.saveStockItem(stockItem, stockContext)
                check(BookStockQueries.positions(afterStockItem).single { it.id == stockItem.id }.quantity == 0L)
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
                proofStage = "production-cost-command"
                val costContext = stockContext.copy(requestId = "request-production-cost-proof", recordedAt = "2026-12-05T16:12:20.000Z")
                val productionCost = ProductionCostInput("production-cost-command-proof", "Custo calculado fora do app", "printer-3d", "synthetic-sale", 700, "2026-12-05")
                val cashBeforeCost = BookFinancialQueries.cashPosition(operationDb.loadBook()!!, "2026-12-05")
                val afterProductionCost = commands.saveProductionCost(productionCost, costContext)
                check(BookFinancialQueries.cashPosition(afterProductionCost, "2026-12-05") == cashBeforeCost
                    && (0 until afterProductionCost.getJSONArray("productionCosts").length()).any {
                        afterProductionCost.getJSONArray("productionCosts").getJSONObject(it).optString("id") == productionCost.id
                    })
                val productionCostAuditCount = afterProductionCost.getJSONArray("audit").length()
                val repeatedProductionCost = commands.saveProductionCost(productionCost, costContext)
                check(repeatedProductionCost.getJSONArray("audit").length() == productionCostAuditCount)

                val operationContext = CommandContext("request-operation-proof", "2026-12-05", "2026-12-05T16:10:00.000Z")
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
                val cancelPendingContext = operationContext.copy(requestId = "request-cancel-refund-proof",
                    recordedAt = "2026-12-05T16:11:07.000Z")
                val afterRefundCancel = commands.cancelRefund("synthetic-refund-pending", cancelPendingContext)
                val cancelledRefund = afterRefundCancel.getJSONArray("refunds").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == "synthetic-refund-pending" }
                }
                check(cancelledRefund.getString("status") == "cancelled" && cancelledRefund.isNull("receivedOn"))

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
                val pendingRefundFlow = BookMovementQueries.cashFlows(afterRefundRequest).single { it.movement.id == "refund:${refund.id}" }
                check(pendingRefundFlow.movement.nature == Nature.COMMITMENT && pendingRefundFlow.movement.settledOn == null
                    && pendingRefundFlow.movement.plannedSettlementOn == refund.plannedOn)
                val receiveRefundContext = operationContext.copy(requestId = "request-receive-refund-proof",
                    recordedAt = "2026-12-05T16:11:09.000Z")
                val afterRefundReceive = commands.receiveRefund(refund.id, "2026-10-28", receiveRefundContext)
                val receivedRefund = afterRefundReceive.getJSONArray("refunds").let { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == refund.id }
                }
                check(receivedRefund.getString("status") == "received" && receivedRefund.getString("receivedOn") == "2026-10-28")
                val receivedRefundFlow = BookMovementQueries.cashFlows(afterRefundReceive).single { it.movement.id == "refund:${refund.id}" }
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
            }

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
                check(afterSeries.getJSONArray("movements").getJSONObject(1).getString("recurrenceKey") == "rule-series-proof:0")
                val forecasts = Recurrences.simpleForecasts(
                    RecurrenceRule("rule-series-proof", "Série fictícia", 1, RecurrenceKind.MONTHLY,
                        "2026-01-31", 1, count = 3, shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                        contractual = false, amountMinor = 3000, direction = Direction.EXPENSE, simpleTemplate = monthly),
                    emptyList(), setOf("rule-series-proof:0"), "2026-12-31",
                )
                check(forecasts.map { it.expectedOn } == listOf("2026-02-28", "2026-03-31"))
                proofStage = "monthly-series-cash-flow-query"
                val derivedSeries = BookMovementQueries.cashFlows(afterSeries).map { it.movement }
                    .filter { it.recurrenceKey?.startsWith("rule-series-proof:") == true }
                check(derivedSeries.map { it.recurrenceKey } == listOf("rule-series-proof:0", "rule-series-proof:1", "rule-series-proof:2"))
                check(derivedSeries.drop(1).map { it.expectedOn } == listOf("2026-02-28", "2026-03-31"))
                check(derivedSeries.drop(1).map { it.plannedSettlementOn } == listOf("2026-03-02", "2026-04-02"))
                val invalidSeriesRejected = try {
                    reopenedSession.saveMovementSeries(monthly.copy(id = "movement-too-long-proof"), "2029-02", "rule-too-long-proof",
                        CommandContext("request-too-long-proof", "2026-12-05", "2026-12-05T16:00:04.000Z")); false
                } catch (_: Exception) { true }
                check(invalidSeriesRejected && reopenedSession.snapshot().getJSONArray("audit").length() == 2)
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

    private fun freshPassword(): CharArray {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return try { bytes.joinToString("") { "%02x".format(it) }.toCharArray() } finally { bytes.fill(0) }
    }
}
