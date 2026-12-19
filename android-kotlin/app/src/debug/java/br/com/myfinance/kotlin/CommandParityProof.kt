package br.com.myfinance.kotlin

import android.app.Activity
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRevision
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.SafeSpendScenario
import br.com.myfinance.domain.ShortMonthPolicy
import br.com.myfinance.kotlin.commands.AccountInput
import br.com.myfinance.kotlin.commands.AcquisitionPlanInput
import br.com.myfinance.kotlin.commands.BookCommandService
import br.com.myfinance.kotlin.commands.BudgetInput
import br.com.myfinance.kotlin.commands.CardInput
import br.com.myfinance.kotlin.commands.CategoryInput
import br.com.myfinance.kotlin.commands.CommandContext
import br.com.myfinance.kotlin.commands.InvoicePaymentInput
import br.com.myfinance.kotlin.commands.InvestmentTradeInput
import br.com.myfinance.kotlin.commands.InvestmentDividendInput
import br.com.myfinance.kotlin.commands.InvestmentTradeKind
import br.com.myfinance.kotlin.commands.OperationInput
import br.com.myfinance.kotlin.commands.OperationConfirmationInput
import br.com.myfinance.kotlin.commands.RecurrenceScope
import br.com.myfinance.kotlin.commands.ProductionCostInput
import br.com.myfinance.kotlin.commands.ProjectInput
import br.com.myfinance.kotlin.commands.RefundDestination
import br.com.myfinance.kotlin.commands.RefundInput
import br.com.myfinance.kotlin.commands.RefundStatus
import br.com.myfinance.kotlin.commands.ReserveInput
import br.com.myfinance.kotlin.commands.SettlementInput
import br.com.myfinance.kotlin.commands.SettlementMethod
import br.com.myfinance.kotlin.commands.StockItemInput
import br.com.myfinance.kotlin.commands.StockLotInput
import br.com.myfinance.kotlin.commands.StockUseInput
import br.com.myfinance.kotlin.commands.ToolInput
import br.com.myfinance.kotlin.commands.TransferInput
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookBudgetQueries
import br.com.myfinance.kotlin.queries.BookProductionQueries
import br.com.myfinance.kotlin.queries.BookSafeSpendQueries
import br.com.myfinance.kotlin.commands.InvestmentAssetInput
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.YearMonth
import java.util.Locale

/** Replays TypeScript-generated command sequences against the production SQLCipher service. */
internal object CommandParityProof {
    private const val NORMALIZED_REQUEST_CONTENT = "<normalized-request-content>"

    fun run(activity: Activity, sqlCipherKey: ByteArray, onStage: (String) -> Unit) {
        val fixtureText = activity.assets.open("command-parity-fixture.json").bufferedReader().use { it.readText() }
        val fixture = JSONObject(fixtureText)
        require(fixture.getInt("version") == 1) { "Versão da fixture de paridade desconhecida." }

        val file = File.createTempFile("command-parity-proof-", ".db", activity.cacheDir)
        var database: SqlCipherBookDatabase? = null
        try {
            check(file.delete())
            val db = SqlCipherBookDatabase.open(file, sqlCipherKey)
            database = db
            db.restoreBook(fixture.getJSONObject("seedBook"), null)
            val service = BookCommandService(db)
            val steps = fixture.getJSONArray("steps")
            require(steps.length() == 107) { "Expected 107 persisted positive command transitions." }
            verifySeriesWriteRollback(service, db, file, sqlCipherKey, steps, onStage)
            verifyOperationWriteRollbacks(service, db, file, sqlCipherKey, steps, onStage)
            verifyPlanConversionWriteRollback(service, db, file, sqlCipherKey, steps, onStage)
            verifyOperationRevisionWriteRollback(service, db, file, sqlCipherKey, steps, onStage)
            verifyInvalidSeriesEndMonths(service, db, file, steps, onStage)
            verifyRefundReceiptWriteRollback(service, db, file, sqlCipherKey, steps, fixture.getJSONObject("seedBook"), onStage)
            for (index in 0 until steps.length()) {
                val step = steps.getJSONObject(index)
                val label = step.getString("label")
                onStage("command-parity-${index + 1}-$label")
                val before = db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared before $label.")
                val returned = execute(
                    service = service,
                    database = db,
                    command = step.getJSONObject("command"),
                    context = commandContext(step.getJSONObject("context")),
                )
                val persisted = db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after $label.")
                val request = findById(persisted.getJSONArray("requests"), commandContext(step.getJSONObject("context")).requestId)
                    ?: throw IllegalStateException("SQLCipher request disappeared after $label.")
                val requestContentDifference = firstDifference(
                    comparableRequestContent(request.getString("content")),
                    comparableRequestContent(step.getString("expectedRequestContent")),
                    "request-content-$label",
                )
                if (requestContentDifference != null) throw IllegalStateException(
                    "Kotlin/TypeScript idempotency payload diverged after step ${index + 1} ($label): $requestContentDifference",
                )
                val returnedComparable = normalizeRequestContents(returned)
                val actualComparable = normalizeRequestContents(persisted)
                val returnPersistenceDifference = firstDifference(actualComparable, returnedComparable, "returned-vs-sqlcipher-$label")
                if (returnPersistenceDifference != null) throw IllegalStateException(
                    "Kotlin returned a different state than SQLCipher after step ${index + 1} ($label): $returnPersistenceDifference",
                )
                val expectedComparable = step.getJSONObject("expectedBook")
                val difference = firstDifference(actualComparable, expectedComparable, "book")
                if (difference != null) throw IllegalStateException(
                    "Kotlin/TypeScript command result diverged at step ${index + 1} ($label): $difference",
                )
                verifyGeneralReserveTransferState(persisted, step.getJSONObject("command"))
                verifyCrossKindTransferState(before, persisted, step.getJSONObject("command"))
                verifyStockCashSemantics(before, persisted, step.getJSONObject("command"))
                verifyChangedRequestForStep(service, db, step, index, onStage)
            }

            verifyLinkedReserveInvestmentCashSequence(
                db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after the linked-reserve transfer sequence."),
                steps,
                onStage,
            )
            verifyCanonicalAcceptanceExamples(
                db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after command replay."),
                fixture.getJSONArray("canonicalAcceptanceExamples"),
            )
            verifyCanonicalMonthlyCashSummary(
                activity = activity,
                sqlCipherKey = sqlCipherKey,
                seedBook = fixture.getJSONObject("seedBook"),
                steps = steps,
                examples = fixture.getJSONArray("canonicalAcceptanceExamples"),
                onStage = onStage,
            )

            verifyDelayedExactRetries(service, db, steps, onStage)
            verifyChangedRequestPayloads(service, db, steps, onStage)

            val negativeCases = fixture.getJSONArray("negativeCases")
            require(negativeCases.length() == 44) { "Expected one negative command case for each FinanceCommand kind." }
            val rejectedKinds = mutableSetOf<String>()
            for (index in 0 until negativeCases.length()) {
                val negative = negativeCases.getJSONObject(index)
                val label = negative.getString("label")
                val command = negative.getJSONObject("command")
                val kind = command.getString("kind")
                require(rejectedKinds.add(kind)) { "Duplicate negative command case for $kind." }
                onStage("command-negative-${index + 1}-$label")
                val before = normalizeRequestContents(db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared before $label."))
                var rejected = false
                try {
                    execute(service, db, command, commandContext(negative.getJSONObject("context")))
                } catch (_: IllegalArgumentException) {
                    rejected = true
                }
                check(rejected) { "Kotlin accepted negative command case $label ($kind)." }
                val after = normalizeRequestContents(db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after $label."))
                val difference = firstDifference(after, before, "book-after-rejected-$kind")
                check(difference == null) { "Rejected command changed SQLCipher state for $label: $difference" }
            }
            check(rejectedKinds.size == 44) { "Negative command proof missed a FinanceCommand kind." }
        } finally {
            try { database?.close() } finally { SQLiteDatabase.deleteDatabase(file) }
        }
    }

    private fun verifyCanonicalAcceptanceExamples(book: JSONObject, examples: JSONArray) {
        fun example(id: String): JSONObject = (0 until examples.length()).map { examples.getJSONObject(it) }
            .firstOrNull { it.optString("id") == id } ?: throw IllegalStateException("Missing canonical acceptance example $id.")

        val food = example("FOOD-01")
        val budget = BookBudgetQueries.summary(book, "acceptance-food-budget")
        check(budget.plannedMinor == food.getLong("planned")
            && budget.spentMinor == food.getLong("actual")
            && budget.deviationMinor == food.getLong("expectedDifference")) {
            "FOOD-01 diverged in Kotlin budget aggregation: $budget"
        }

        val firstPrint = example("PRINT-01")
        val secondPrint = example("PRINT-02")
        val production = BookProductionQueries.summary(book, "acceptance-print")
        val expectedSales = firstPrint.getLong("sale") + secondPrint.getLong("sale")
        val expectedCosts = firstPrint.getLong("productionCost") + secondPrint.getLong("productionCost")
        val expectedGross = firstPrint.getLong("expectedGrossProfit") + secondPrint.getLong("expectedGrossProfit")
        check(production.salesMinor == expectedSales && production.informedCostMinor == expectedCosts
            && production.grossResultMinor == expectedGross && production.refundedSalesMinor == 0L) {
            "PRINT-01/02 diverged in Kotlin production summary: $production"
        }
        check((0 until book.getJSONArray("operations").length()).count { index ->
            book.getJSONArray("operations").getJSONObject(index).optString("id").startsWith("acceptance-sale-")
        } == 2) { "The two production sales must remain separate operation records." }

        val refundExample = example("REFUND-01")
        val purchase = findById(book.getJSONArray("operations"), "acceptance-refund-purchase")
            ?: throw IllegalStateException("REFUND-01 purchase is missing.")
        val refund = findById(book.getJSONArray("refunds"), "acceptance-refund")
            ?: throw IllegalStateException("REFUND-01 refund is missing.")
        val expectedNet = refundExample.getLong("purchaseMinor") + refundExample.getLong("refundMinor")
        check(expectedNet == refundExample.getLong("expectedNetMinor")
            && purchase.optString("direction") == "expense"
            && purchase.getLong("amountMinor") == -refundExample.getLong("purchaseMinor")
            && refund.getLong("amountMinor") == refundExample.getLong("refundMinor")
            && refund.optString("status") == "received") { "REFUND-01 amounts or persisted status diverged." }
        val account = findById(book.getJSONArray("accounts"), "acceptance-cash")
            ?: throw IllegalStateException("Canonical acceptance cash account is missing.")
        val expectedCash = account.getLong("openingMinor") - food.getLong("actual") + expectedNet
        check(BookFinancialQueries.cashAccountBalance(book, "acceptance-cash", "2026-10-25") == expectedCash) {
            "REFUND-01 changed cash by a different net amount than its fixture."
        }

        val october = example("OCT-01")
        val november = example("NOV-01")
        val monthlyCashAccount = findById(book.getJSONArray("accounts"), "acceptance-projection-cash")
            ?: throw IllegalStateException("Canonical OCT-01/NOV-01 cash account is missing.")
        check(monthlyCashAccount.getLong("openingMinor") == october.getLong("opening")) {
            "OCT-01 opening balance diverged from its canonical example."
        }
        val octoberClosing = BookFinancialQueries.cashAccountBalance(book, "acceptance-projection-cash", "2026-10-31")
        val novemberClosing = BookFinancialQueries.cashAccountBalance(book, "acceptance-projection-cash", "2026-11-30")
        check(octoberClosing == october.getLong("expectedClosing")
            && november.getLong("opening") == octoberClosing
            && novemberClosing == november.getLong("expectedClosing")) {
            "OCT-01/NOV-01 monthly cash balances diverged: October=$octoberClosing, November=$novemberClosing."
        }
    }

    private fun verifyCanonicalMonthlyCashSummary(
        activity: Activity,
        sqlCipherKey: ByteArray,
        seedBook: JSONObject,
        steps: JSONArray,
        examples: JSONArray,
        onStage: (String) -> Unit,
    ) {
        fun example(id: String): JSONObject = (0 until examples.length()).map { examples.getJSONObject(it) }
            .firstOrNull { it.optString("id") == id } ?: throw IllegalStateException("Missing canonical acceptance example $id.")

        val monthlyMovementIds = setOf(
            "acceptance-oct-income", "acceptance-oct-expense", "acceptance-nov-income", "acceptance-nov-expense",
        )
        val monthlySteps = (0 until steps.length()).map { steps.getJSONObject(it) }.filter { step ->
            val command = step.getJSONObject("command")
            when (command.getString("kind")) {
                "save-account" -> command.getJSONObject("account").optString("id") == "acceptance-projection-cash"
                "save-movement" -> command.getJSONObject("movement").optString("id") in monthlyMovementIds
                else -> false
            }
        }
        require(monthlySteps.size == 5) { "Expected one synthetic account and four monthly cash commands." }

        val file = File.createTempFile("command-monthly-cash-proof-", ".db", activity.cacheDir)
        var database: SqlCipherBookDatabase? = null
        try {
            check(file.delete())
            var monthlyDatabase = SqlCipherBookDatabase.open(file, sqlCipherKey)
            database = monthlyDatabase
            monthlyDatabase.restoreBook(seedBook, null)
            val service = BookCommandService(monthlyDatabase)
            for (step in monthlySteps) {
                val command = step.getJSONObject("command")
                val context = step.getJSONObject("context")
                onStage("canonical-month-cash-${context.getString("requestId")}")
                execute(service, monthlyDatabase, command, commandContext(context))
            }

            fun verifyMonthlySummaries(book: JSONObject) {
                val october = example("OCT-01")
                val octoberSummary = BookFinancialQueries.historicalMonthSummary(book, "2026-10")
                    ?: throw IllegalStateException("OCT-01 SQLCipher month summary is missing.")
                check(octoberSummary.openingBalanceMinor == october.getLong("opening")
                    && octoberSummary.inflowMinor == october.getLong("inflow")
                    && octoberSummary.outflowMinor == october.getLong("outflow")
                    && octoberSummary.realizedInflowMinor == october.getLong("inflow")
                    && octoberSummary.realizedOutflowMinor == october.getLong("outflow")
                    && octoberSummary.closingBalanceMinor == october.getLong("expectedClosing")) {
                    "OCT-01 diverged in Kotlin monthly cash summary: $octoberSummary"
                }

                val november = example("NOV-01")
                val novemberSummary = BookFinancialQueries.historicalMonthSummary(book, "2026-11")
                    ?: throw IllegalStateException("NOV-01 SQLCipher month summary is missing.")
                check(novemberSummary.openingBalanceMinor == november.getLong("opening")
                    && novemberSummary.inflowMinor == november.getLong("inflow")
                    && novemberSummary.outflowMinor == november.getLong("outflow")
                    && novemberSummary.realizedInflowMinor == november.getLong("inflow")
                    && novemberSummary.realizedOutflowMinor == november.getLong("outflow")
                    && novemberSummary.closingBalanceMinor == november.getLong("expectedClosing")
                    && novemberSummary.openingBalanceMinor == octoberSummary.closingBalanceMinor) {
                    "NOV-01 diverged in Kotlin monthly cash summary: $novemberSummary"
                }
            }

            val beforeReopen = monthlyDatabase.loadBook()
                ?: throw IllegalStateException("Isolated monthly SQLCipher book disappeared before reopen.")
            verifyMonthlySummaries(beforeReopen)
            val normalizedBeforeReopen = normalizeRequestContents(beforeReopen)
            monthlyDatabase.close()
            database = null

            onStage("canonical-month-cash-reopen")
            monthlyDatabase = SqlCipherBookDatabase.open(file, sqlCipherKey)
            database = monthlyDatabase
            val afterReopen = monthlyDatabase.loadBook()
                ?: throw IllegalStateException("Isolated monthly SQLCipher book disappeared after reopen.")
            val difference = firstDifference(
                normalizeRequestContents(afterReopen), normalizedBeforeReopen, "canonical-month-cash-reopen",
            )
            check(difference == null) { "OCT-01/NOV-01 SQLCipher state changed after reopen: $difference" }
            verifyMonthlySummaries(afterReopen)
        } finally {
            try { database?.close() } finally { SQLiteDatabase.deleteDatabase(file) }
        }
    }

    private fun verifyGeneralReserveTransferState(book: JSONObject, command: JSONObject) {
        val kind = command.getString("kind")
        val asOf = "2026-10-21"
        when (kind) {
            "save-reserve" -> if (command.getJSONObject("reserve").optString("id") == "parity-general-reserve") {
                check(BookFinancialQueries.cashPosition(book, asOf) == 55_000L)
                check(BookFinancialQueries.cashAccountBalance(book, "parity-digital", asOf) == 50_000L)
                check(BookFinancialQueries.cashAccountBalance(book, "parity-physical", asOf) == 5_000L)
                val estimate = BookSafeSpendQueries.estimate(book, asOf, SafeSpendScenario.EXPECTED)
                    ?: error("General reserve parity case needs a configured safe-spend horizon.")
                check(estimate.protectedMinor == 10_000L && estimate.spendableMinor == 45_000L)
            }
            "transfer" -> if (command.getJSONObject("transfer").optString("id") == "parity-reserve-transfer") {
                check(BookFinancialQueries.cashPosition(book, asOf) == 55_000L)
                check(BookFinancialQueries.cashAccountBalance(book, "parity-digital", asOf) == 30_000L)
                check(BookFinancialQueries.cashAccountBalance(book, "parity-physical", asOf) == 25_000L)
                val estimate = BookSafeSpendQueries.estimate(book, asOf, SafeSpendScenario.EXPECTED)
                    ?: error("General reserve transfer parity case needs a configured safe-spend horizon.")
                check(estimate.protectedMinor == 10_000L && estimate.spendableMinor == 45_000L)
            }
        }
    }

    private fun verifyLinkedReserveInvestmentCashSequence(book: JSONObject, steps: JSONArray, onStage: (String) -> Unit) {
        val sourceId = "parity-linked-reserve-combo-cash"
        val destinationId = "parity-linked-reserve-combo-destination"
        val investmentId = "parity-linked-reserve-combo-investment"
        val startIndex = (0 until steps.length()).firstOrNull { index ->
            val command = steps.getJSONObject(index).getJSONObject("command")
            command.optString("kind") == "save-account"
                && command.getJSONObject("account").optString("id") == sourceId
        } ?: throw IllegalStateException("Missing linked-reserve investment/cash parity sequence.")
        check(startIndex > 0) { "The linked-reserve sequence must have an earlier baseline snapshot." }
        val before = steps.getJSONObject(startIndex - 1).getJSONObject("expectedBook")
        val asOf = "2026-12-31"
        val beforePosition = BookFinancialQueries.financialPosition(before, asOf)
        val afterPosition = BookFinancialQueries.financialPosition(book, asOf)
        val beforeSafe = BookSafeSpendQueries.estimate(before, asOf, SafeSpendScenario.EXPECTED)
            ?: throw IllegalStateException("Baseline parity book has no safe-spend horizon.")
        val afterSafe = BookSafeSpendQueries.estimate(book, asOf, SafeSpendScenario.EXPECTED)
            ?: throw IllegalStateException("Final parity book has no safe-spend horizon.")
        val reserve = findById(book.getJSONArray("reserves"), "parity-linked-reserve-combo-reserve")
            ?: throw IllegalStateException("The linked reserve was not persisted.")
        val beforeReserveCount = before.getJSONArray("reserves").length()
        val beforeTransferCount = before.getJSONArray("transfers").length()
        val beforeMovementCount = before.getJSONArray("movements").length()

        onStage("linked-reserve-investment-negative-cash-invariants")
        check(BookFinancialQueries.cashAccountBalance(book, sourceId, asOf) == -5_001L
            && BookFinancialQueries.cashAccountBalance(book, destinationId, asOf) == 20_001L
            && BookFinancialQueries.investmentAccountBalance(book, investmentId, asOf) == 35_000L) {
            "Linked-reserve transfer sequence produced unexpected per-account balances."
        }
        check(reserve.getLong("amountMinor") == 30_000L && reserve.optString("accountId") == sourceId
            && afterSafe.protectedMinor == beforeSafe.protectedMinor + 30_000L) {
            "The linked reserve changed or was not included in the protected amount."
        }
        check(afterPosition.cashMinor == beforePosition.cashMinor + 15_000L
            && afterPosition.investmentMinor == beforePosition.investmentMinor + 35_000L
            && afterPosition.netMinor == beforePosition.netMinor + 50_000L) {
            "Investment and cash transfers changed their expected aggregate financial position."
        }
        check(afterSafe.spendableMinor == beforeSafe.spendableMinor - 15_000L) {
            "The safe-spend amount did not reflect the linked reserve and excluded investment cash."
        }
        check(reserve.getLong("amountMinor") > maxOf(0L, BookFinancialQueries.cashAccountBalance(book, sourceId, asOf))
            && book.getJSONArray("transfers").length() == beforeTransferCount + 3
            && book.getJSONArray("movements").length() == beforeMovementCount
            && book.getJSONArray("reserves").length() == beforeReserveCount + 1) {
            "Negative source balance, reserve retention, or transfer-only persistence diverged."
        }
    }

    private fun verifyCrossKindTransferState(before: JSONObject, after: JSONObject, command: JSONObject) {
        if (command.getString("kind") != "transfer") return
        val transfer = command.getJSONObject("transfer")
        val id = transfer.optString("id")
        if (id != "parity-cash-investment-transfer" && id != "parity-investment-cash-transfer") return

        val date = "2026-12-31"
        val amount = transfer.getLong("amountMinor")
        val beforePosition = BookFinancialQueries.financialPosition(before, date)
        val afterPosition = BookFinancialQueries.financialPosition(after, date)
        val transferCountBefore = before.getJSONArray("transfers").length()
        val transferCountAfter = after.getJSONArray("transfers").length()
        check(afterPosition.netMinor == beforePosition.netMinor
            && transferCountAfter == transferCountBefore + 1
            && after.getJSONArray("movements").length() == before.getJSONArray("movements").length()) {
            "Cross-kind transfer changed net worth, duplicated a record, or created a movement."
        }

        if (id == "parity-cash-investment-transfer") {
            check(afterPosition.cashMinor == beforePosition.cashMinor - amount
                && afterPosition.investmentMinor == beforePosition.investmentMinor + amount
                && BookFinancialQueries.cashAccountBalance(after, "parity-digital", date)
                    == BookFinancialQueries.cashAccountBalance(before, "parity-digital", date) - amount
                && BookFinancialQueries.investmentAccountBalance(after, "parity-investment", date)
                    == BookFinancialQueries.investmentAccountBalance(before, "parity-investment", date) + amount) {
                "Cash-to-investment transfer did not move the exact amount between account kinds."
            }
        } else {
            check(afterPosition.cashMinor == beforePosition.cashMinor + amount
                && afterPosition.investmentMinor == beforePosition.investmentMinor - amount
                && BookFinancialQueries.cashAccountBalance(after, "parity-digital", date)
                    == BookFinancialQueries.cashAccountBalance(before, "parity-digital", date) + amount
                && BookFinancialQueries.investmentAccountBalance(after, "parity-investment", date)
                    == BookFinancialQueries.investmentAccountBalance(before, "parity-investment", date) - amount) {
                "Investment-to-cash transfer did not move the exact amount between account kinds."
            }
        }
    }

    private fun verifyStockCashSemantics(before: JSONObject, after: JSONObject, command: JSONObject) {
        val kind = command.getString("kind")
        val cashBefore = BookFinancialQueries.cashPosition(before, "2026-12-31")
        val cashAfter = BookFinancialQueries.cashPosition(after, "2026-12-31")
        when (kind) {
            "purchase-stock" -> if (command.getJSONObject("operation").optString("id") == "parity-stock-operation") {
                check(cashAfter == cashBefore - 800L) { "The initial stock purchase payment must reduce cash exactly once." }
            }
            "settle" -> if (command.getJSONObject("settlement").optString("id") == "parity-stock-settlement") {
                check(cashAfter == cashBefore - 1_200L) { "The remaining stock purchase payment must reduce cash by its exact amount." }
            }
            "consume-stock" -> if (command.optString("id") == "parity-stock-use") {
                check(cashAfter == cashBefore) { "Stock consumption created a second cash movement." }
            }
            "save-production-cost" -> if (command.getJSONObject("cost").optString("id") == "parity-production-cost") {
                check(cashAfter == cashBefore) { "Manual production cost created a second cash movement." }
            }
        }
    }

    private fun execute(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        command: JSONObject,
        context: CommandContext,
    ): JSONObject {
        return when (command.getString("kind")) {
            "save-account" -> service.saveAccount(account(command.getJSONObject("account")), context)
            "save-category" -> service.saveCategory(category(command.getJSONObject("category")), context)
            "save-project" -> service.saveProject(project(command.getJSONObject("project")), context)
            "save-card" -> service.saveCard(card(command.getJSONObject("card")), context)
            "save-movement" -> service.saveMovement(movement(command.getJSONObject("movement")), context)
            "save-movement-series" -> {
                val template = movement(command.getJSONObject("movement"))
                val anchor = template.occurredOn ?: template.expectedOn
                    ?: throw IllegalArgumentException("Movement series parity fixture requires an anchor date.")
                val endMonth = YearMonth.parse(anchor.substring(0, 7)).plusMonths(command.getInt("months") - 1L).toString()
                service.saveMovementSeries(template, endMonth, command.getString("ruleId"), context)
            }
            "import-movements" -> service.importMovements(
                command.getJSONArray("movements").let { rows ->
                    (0 until rows.length()).map { movement(rows.getJSONObject(it)) }
                }, context,
            )
            "promote-movement" -> service.promoteMovement(command.getString("movementId"), context)
            "edit-operation" -> service.editOperation(
                command.getString("operationId"), command.getString("title"), nullableString(command, "categoryId"),
                nullableString(command, "projectId"), nullableString(command, "occurredOn"), context,
            )
            "transfer" -> service.recordTransfer(transfer(command.getJSONObject("transfer")), context)
            "save-reserve" -> service.saveReserve(reserve(command.getJSONObject("reserve")), context)
            "create-operation" -> service.createOperation(operation(command.getJSONObject("operation")), context)
            "confirm-operation" -> service.confirmOperation(OperationConfirmationInput(
                command.getString("operationId"), command.getLong("amountMinor"), nullableString(command, "occurredOn"),
            ), context)
            "settle" -> service.settlePayment(settlement(command.getJSONObject("settlement")), context)
            "pay-invoice" -> service.payInvoice(InvoicePaymentInput(
                cardId = command.getString("cardId"), month = command.getString("month"),
                amountMinor = command.getLong("amountMinor"), accountId = command.getString("accountId"),
                settledOn = command.getString("settledOn"),
                paymentMethod = nullableString(command, "paymentMethod")?.let { enumValue(PaymentMethod::class.java, it) },
            ), context)
            "request-refund" -> service.requestRefund(refund(command.getJSONObject("refund")), context)
            "receive-refund" -> service.receiveRefund(command.getString("refundId"), command.getString("receivedOn"), context)
            "cancel-refund" -> service.cancelRefund(command.getString("refundId"), context)
            "revise-operation" -> service.reviseOperation(revisedOperation(command, database.loadBook()!!), context)
            "correct-settlement" -> service.correctSettlement(settlement(command.getJSONObject("settlement")), context)
            "reschedule" -> service.rescheduleObligation(command.getString("obligationId"), command.getString("plannedOn"), context)
            "waive" -> service.waiveObligations(
                command.getJSONArray("obligationIds").let { rows -> (0 until rows.length()).map(rows::getString) },
                command.getBoolean("legalReleaseConfirmed"), context,
            )
            "save-plan" -> service.saveAcquisitionPlan(acquisitionPlan(command.getJSONObject("plan")), context)
            "convert-plan" -> service.convertPlan(command.getString("planId"), operation(command.getJSONObject("operation")), context)
            "save-tool" -> service.saveTool(tool(command.getJSONObject("tool")), context)
            "tool-use" -> service.recordToolUse(command.getString("toolId"), command.getLong("count"), context)
            "save-recurrence" -> service.saveRecurrenceRule(recurrenceRule(command.getJSONObject("rule")), context)
            "revise-recurrence" -> service.reviseRecurrence(
                command.getString("ruleId"), command.getLong("fromPosition"), command.getLong("amountMinor"),
                command.getString("title"), context,
            )
            "recurrence-exception" -> service.saveRecurrenceException(recurrenceException(command.getJSONObject("exception")), context)
            "materialize-occurrence" -> service.materializeRecurrenceOccurrence(
                command.getString("ruleId"), command.getLong("position"), command.getString("through"), context,
            )
            "cancel-recurrence" -> service.cancelRecurrence(
                command.getString("ruleId"), enumValue(RecurrenceScope::class.java, command.getString("scope")),
                command.getLong("position"), command.getString("from"), command.getBoolean("legalReleaseConfirmed"), context,
            )
            "complete-recurrence" -> service.completeRecurrence(
                command.getString("ruleId"), command.getString("completedOn"), context,
            )
            "save-stock-item" -> service.saveStockItem(stockItem(command.getJSONObject("item")), context)
            "purchase-stock" -> service.purchaseStock(
                operation(command.getJSONObject("operation")), stockLot(command.getJSONObject("lot")), context,
            )
            "consume-stock" -> service.consumeStock(stockUse(command), context)
            "save-production-cost" -> service.saveProductionCost(productionCost(command.getJSONObject("cost")), context)
            "save-budget" -> service.saveBudget(budget(command.getJSONObject("budget")), context)
            "save-asset" -> service.saveInvestmentAsset(investmentAsset(command.getJSONObject("asset")), context)
            "trade" -> service.recordInvestmentTrade(investmentTrade(command.getJSONObject("trade")), context)
            "save-investment-dividend" -> service.saveInvestmentDividend(investmentDividend(command.getJSONObject("dividend")), context)
            "close-project" -> service.closeProject(command.getString("projectId"), command.getString("closedOn"), context)
            "set-cushion" -> service.setCushion(command.getLong("amountMinor"), context)
            "set-profile-name" -> service.setProfileName(command.getString("name"), context)
            "set-preferences" -> service.setPreferences(command.getString("timeZone"), command.getString("horizon"), context)
            else -> throw IllegalArgumentException("Unsupported command parity case: ${command.optString("kind")}")
        }
    }

    private fun commandContext(row: JSONObject) = CommandContext(
        requestId = row.getString("requestId"),
        today = row.getString("today"),
        recordedAt = row.getString("recordedAt"),
        reason = nullableString(row, "reason"),
    )

    private fun verifyDelayedExactRetries(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        for (index in 0 until steps.length()) {
            val step = steps.getJSONObject(index)
            val label = "${index + 1}-${step.getString("label")}"
            onStage("command-idempotency-delayed-$label")
            val before = database.loadBook()
                ?: throw IllegalStateException("SQLCipher book disappeared before delayed retry $label.")
            val returned = execute(
                service,
                database,
                step.getJSONObject("command"),
                commandContext(step.getJSONObject("context")),
            )
            val returnedDifference = firstDifference(returned, before, "delayed-retry-return-$label")
            check(returnedDifference == null) {
                "Delayed identical retry returned a different book for $label: $returnedDifference"
            }
            val after = database.loadBook()
                ?: throw IllegalStateException("SQLCipher book disappeared after delayed retry $label.")
            val persistedDifference = firstDifference(after, before, "delayed-retry-persisted-$label")
            check(persistedDifference == null) {
                "Delayed identical retry mutated SQLCipher state for $label: $persistedDifference"
            }
        }
    }

    private fun verifySeriesWriteRollback(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        sqlCipherKey: ByteArray,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        val source = (0 until steps.length()).asSequence()
            .map { steps.getJSONObject(it) }
            .firstOrNull { it.getJSONObject("command").optString("kind") == "save-movement-series" }
            ?: error("Missing save-movement-series fixture.")
        val command = JSONObject(source.getJSONObject("command").toString())
            .put("ruleId", "ct174-series-rollback-rule")
        command.getJSONObject("movement")
            .put("id", "ct174-series-rollback-movement")
            .put("accountId", JSONObject.NULL)
            .put("categoryId", JSONObject.NULL)
            .put("cardId", JSONObject.NULL)
            .put("paymentMethod", JSONObject.NULL)
            .put("projectId", JSONObject.NULL)
        val context = JSONObject(source.getJSONObject("context").toString())
            .put("requestId", "ct174-series-rollback-request")
        val before = database.loadBook() ?: error("SQLCipher seed book is missing before the series rollback proof.")
        val beforeRevision = database.currentRevision()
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
        fun openRawDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path,
            rawKey,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> },
            null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        var triggerCreated = false
        try {
            onStage("command-series-rollback-setup")
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("""CREATE TRIGGER abort_ct174_series_rule BEFORE INSERT ON recurrenceRules
                    WHEN NEW.id = 'ct174-series-rollback-rule' BEGIN SELECT RAISE(ABORT, 'synthetic series save failure'); END""".trimIndent())
                triggerCreated = true
            }

            val beforeFailureFiles = encryptedFileSnapshot()
            onStage("command-series-rollback-attempt")
            val rejected = try {
                execute(service, database, command, commandContext(context))
                false
            } catch (_: java.io.IOException) {
                true
            }
            val after = database.loadBook() ?: error("SQLCipher book is missing after the series rollback proof.")
            val afterFailureFiles = encryptedFileSnapshot()
            val encryptedFilesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
            check(rejected
                && encryptedFilesUnchanged
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("movements").length()).none {
                    after.getJSONArray("movements").getJSONObject(it).optString("id") == "ct174-series-rollback-movement"
                }
                && (0 until after.getJSONArray("recurrenceRules").length()).none {
                    after.getJSONArray("recurrenceRules").getJSONObject(it).optString("id") == "ct174-series-rollback-rule"
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == "ct174-series-rollback-request"
                }) {
                "Series write failure changed SQLCipher bytes, book state, revision, movement, rule or request."
            }
        } finally {
            if (triggerCreated) {
                openRawDatabase().use { rawDatabase ->
                    rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct174_series_rule")
                }
            }
            rawKey.fill(0)
        }
    }

    private fun verifyInvalidSeriesEndMonths(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        val source = (0 until steps.length()).asSequence()
            .map { steps.getJSONObject(it) }
            .firstOrNull { it.getJSONObject("command").optString("kind") == "save-movement-series" }
            ?: error("Missing save-movement-series fixture.")
        val template = movement(source.getJSONObject("command").getJSONObject("movement"))
        val anchorMonth = (template.occurredOn ?: template.expectedOn)
            ?.substring(0, 4) ?: error("Movement series fixture is missing its anchor month.")
        val context = commandContext(source.getJSONObject("context"))
        val invalidMonths = listOf("$anchorMonth-00", "$anchorMonth-13", "0000-12")
        val before = database.loadBook() ?: error("SQLCipher seed book is missing before invalid series month checks.")
        val beforeRevision = database.currentRevision()
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        val beforeFiles = encryptedFileSnapshot()
        invalidMonths.forEachIndexed { index, endMonth ->
            val label = "${index + 1}-${endMonth.replace('-', '_')}"
            onStage("command-series-invalid-end-month-$label")
            val message = try {
                service.saveMovementSeries(
                    template.copy(id = "ct180-invalid-month-movement-$index"),
                    endMonth,
                    "ct180-invalid-month-rule-$index",
                    context.copy(requestId = "ct180-invalid-month-request-$index"),
                )
                null
            } catch (error: IllegalArgumentException) {
                error.message
            }
            check(message == "Selecione o mês final da repetição.") {
                "Kotlin did not reject invalid series end month $endMonth with the expected validation."
            }
            val after = database.loadBook()
                ?: error("SQLCipher book disappeared after invalid series end month $endMonth.")
            val difference = firstDifference(after, before, "invalid-series-end-month-$label")
            check(difference == null && database.currentRevision() == beforeRevision) {
                "Invalid series end month $endMonth changed SQLCipher state: $difference"
            }
        }
        val afterFiles = encryptedFileSnapshot()
        check(beforeFiles.keys == afterFiles.keys
            && beforeFiles.all { (name, bytes) -> bytes.contentEquals(afterFiles[name]) }) {
            "Invalid series end months changed SQLCipher database or sidecar bytes."
        }
    }

    private fun verifyRefundReceiptWriteRollback(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        sqlCipherKey: ByteArray,
        steps: JSONArray,
        seedBook: JSONObject,
        onStage: (String) -> Unit,
    ) {
        val requestIndex = (0 until steps.length()).firstOrNull {
            steps.getJSONObject(it).getJSONObject("command").optString("kind") == "request-refund"
        } ?: error("Missing request-refund fixture.")
        val receiveIndex = (0 until steps.length()).firstOrNull {
            steps.getJSONObject(it).getJSONObject("command").optString("kind") == "receive-refund"
        } ?: error("Missing receive-refund fixture.")
        check(receiveIndex > requestIndex) { "Refund receipt fixture precedes its pending request." }
        val pendingStep = steps.getJSONObject(requestIndex)
        val receiveStep = steps.getJSONObject(receiveIndex)
        val pendingBook = pendingStep.getJSONObject("expectedBook")
        val receiveCommand = receiveStep.getJSONObject("command")
        val receiveContext = commandContext(receiveStep.getJSONObject("context"))
        val refundId = receiveCommand.getString("refundId")
        val requestId = receiveContext.requestId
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
        fun openRawDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path,
            rawKey,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> },
            null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        var triggerCreated = false
        try {
            onStage("command-refund-receipt-rollback-setup")
            database.restoreBook(pendingBook, database.currentRevision())
            val before = database.loadBook() ?: error("Pending-refund SQLCipher snapshot is missing.")
            val beforeRevision = database.currentRevision()
            val pendingRefund = findById(before.getJSONArray("refunds"), refundId)
                ?: error("Pending-refund snapshot does not contain $refundId.")
            check(pendingRefund.optString("status") == "pending") { "Refund receipt rollback fixture is not pending." }
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL(
                    """CREATE TRIGGER abort_ct218_refund_receipt_audit BEFORE INSERT ON book_audit
                        WHEN NEW.request_id = '$requestId'
                        BEGIN SELECT RAISE(ABORT, 'synthetic refund receipt audit failure'); END""".trimIndent(),
                )
                triggerCreated = true
            }
            val beforeFailureFiles = encryptedFileSnapshot()
            onStage("command-refund-receipt-rollback-attempt")
            val rejected = try {
                service.receiveRefund(refundId, receiveCommand.getString("receivedOn"), receiveContext)
                false
            } catch (_: java.io.IOException) {
                true
            }
            val afterFailure = database.loadBook() ?: error("SQLCipher book disappeared after refund receipt failure.")
            val afterFailureFiles = encryptedFileSnapshot()
            val encryptedFilesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
            val afterFailureRefund = findById(afterFailure.getJSONArray("refunds"), refundId)
                ?: error("Refund disappeared after the audit write failed.")
            check(rejected && encryptedFilesUnchanged && afterFailure.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && afterFailureRefund.optString("status") == "pending"
                && afterFailureRefund.isNull("receivedOn")
                && (0 until afterFailure.getJSONArray("audit").length()).none {
                    afterFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }
                && (0 until afterFailure.getJSONArray("requests").length()).none {
                    afterFailure.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                }) {
                "Refund receipt audit failure changed the pending record, revision, audit, request or SQLCipher bytes."
            }

            openRawDatabase().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct218_refund_receipt_audit") }
            triggerCreated = false
            onStage("command-refund-receipt-rollback-retry")
            val receivedOn = receiveCommand.getString("receivedOn")
            val committed = service.receiveRefund(refundId, receivedOn, receiveContext)
            val persisted = database.loadBook() ?: error("Refund receipt retry was not persisted.")
            val receivedRefund = findById(persisted.getJSONArray("refunds"), refundId)
                ?: error("Refund receipt retry removed the record.")
            val committedRevision = database.currentRevision()
            check(committed.toString() == persisted.toString()
                && committedRevision == (beforeRevision ?: -1) + 1
                && receivedRefund.optString("status") == "received"
                && receivedRefund.optString("receivedOn") == receivedOn
                && (0 until persisted.getJSONArray("audit").length()).count {
                    persisted.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                } == 1
                && (0 until persisted.getJSONArray("requests").length()).count {
                    persisted.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                } == 1) {
                "Refund receipt retry did not commit exactly one received record, audit and request."
            }
            val retried = service.receiveRefund(refundId, receivedOn, receiveContext)
            check(retried.toString() == persisted.toString() && database.currentRevision() == committedRevision) {
                "Refund receipt retry duplicated history or changed the SQLCipher book."
            }
        } finally {
            if (triggerCreated) {
                openRawDatabase().use { it.execSQL("DROP TRIGGER IF EXISTS abort_ct218_refund_receipt_audit") }
            }
            rawKey.fill(0)
            database.restoreBook(seedBook, database.currentRevision())
        }
    }

    private fun verifyOperationWriteRollbacks(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        sqlCipherKey: ByteArray,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        val sourceIndex = (0 until steps.length()).firstOrNull { index ->
            val command = steps.getJSONObject(index).getJSONObject("command")
            val operation = command.optJSONObject("operation")
            command.optString("kind") == "create-operation"
                && operation != null
                && operation.optInt("installmentCount") >= 2
                && operation.optLong("initialPaidMinor") > 0
                && operation.optString("settledOn").isNotBlank()
        } ?: error("Missing create-operation fixture.")
        val source = steps.getJSONObject(sourceIndex)
        val seed = database.loadBook() ?: error("SQLCipher seed book is missing before the installment rollback proof.")
        for (index in 0 until sourceIndex) {
            val preceding = steps.getJSONObject(index)
            execute(service, database, preceding.getJSONObject("command"), commandContext(preceding.getJSONObject("context")))
        }
        val operationId = "ct176-installment-rollback-operation"
        val installmentRequestId = "ct176-installment-rollback-request"
        val command = JSONObject(source.getJSONObject("command").toString())
        command.getJSONObject("operation").put("id", operationId)
        val operationInput = command.getJSONObject("operation")
        val installmentCount = operationInput.getInt("installmentCount")
        check(installmentCount >= 2 && operationInput.optLong("initialPaidMinor") > 0
            && operationInput.optString("settledOn").isNotBlank()) {
            "The create-operation rollback fixture must include multiple installments and an initial settlement."
        }
        val before = database.loadBook() ?: error("SQLCipher book is missing before the installment rollback attempt.")
        val beforeRevision = database.currentRevision()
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
        fun openRawDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path,
            rawKey,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> },
            null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        try {
            onStage("command-operation-installment-rollback-setup")
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("""CREATE TRIGGER abort_ct176_second_installment BEFORE INSERT ON obligations
                    WHEN NEW.id = '$operationId:installment:2'
                      AND EXISTS (SELECT 1 FROM obligations WHERE id = '$operationId:installment:1')
                    BEGIN SELECT RAISE(ABORT, 'synthetic second installment failure'); END""".trimIndent())
            }

            val beforeFailureFiles = encryptedFileSnapshot()
            onStage("command-operation-installment-rollback-attempt")
            val installmentContext = JSONObject(source.getJSONObject("context").toString())
                .put("requestId", installmentRequestId)
            val failureMessage = try {
                execute(service, database, command, commandContext(installmentContext))
                null
            } catch (error: java.io.IOException) {
                error.message
            }
            val after = database.loadBook() ?: error("SQLCipher book is missing after the installment rollback proof.")
            val afterFailureFiles = encryptedFileSnapshot()
            val encryptedFilesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
            check(failureMessage == "Não foi possível salvar a operação; o livro anterior foi preservado."
                && encryptedFilesUnchanged
                && after.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("operations").length()).none {
                    after.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
                }
                && (0 until after.getJSONArray("obligations").length()).none {
                    after.getJSONArray("obligations").getJSONObject(it).optString("operationId") == operationId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == installmentRequestId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == installmentRequestId
                }) {
                "Second installment failure changed SQLCipher bytes, book state, revision, operation, obligations, audit or request."
            }

            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct176_second_installment")
            }

            val settlementRequestId = "ct177-initial-settlement-rollback-request"
            val initialSettlementId = "$operationId:initial:1"
            onStage("command-operation-initial-settlement-rollback-setup")
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("""CREATE TRIGGER abort_ct177_initial_settlement BEFORE INSERT ON settlements
                    WHEN NEW.id = '$initialSettlementId'
                      AND EXISTS (SELECT 1 FROM operations WHERE id = '$operationId')
                      AND (SELECT COUNT(*) FROM obligations WHERE operationId = '$operationId') = $installmentCount
                    BEGIN SELECT RAISE(ABORT, 'synthetic initial settlement failure'); END""".trimIndent())
            }
            val beforeSettlementFailureFiles = encryptedFileSnapshot()
            onStage("command-operation-initial-settlement-rollback-attempt")
            val settlementContext = JSONObject(source.getJSONObject("context").toString())
                .put("requestId", settlementRequestId)
            val settlementFailureMessage = try {
                execute(service, database, command, commandContext(settlementContext))
                null
            } catch (error: java.io.IOException) {
                error.message
            }
            val afterSettlementFailure = database.loadBook()
                ?: error("SQLCipher book is missing after the initial settlement rollback proof.")
            val afterSettlementFailureFiles = encryptedFileSnapshot()
            val settlementFailureFilesUnchanged = beforeSettlementFailureFiles.keys == afterSettlementFailureFiles.keys
                && beforeSettlementFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterSettlementFailureFiles[name]) }
            check(settlementFailureMessage == "Não foi possível salvar a operação; o livro anterior foi preservado."
                && settlementFailureFilesUnchanged
                && afterSettlementFailure.toString() == before.toString()
                && database.currentRevision() == beforeRevision
                && (0 until afterSettlementFailure.getJSONArray("operations").length()).none {
                    afterSettlementFailure.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
                }
                && (0 until afterSettlementFailure.getJSONArray("obligations").length()).none {
                    afterSettlementFailure.getJSONArray("obligations").getJSONObject(it).optString("operationId") == operationId
                }
                && (0 until afterSettlementFailure.getJSONArray("settlements").length()).none {
                    afterSettlementFailure.getJSONArray("settlements").getJSONObject(it).optString("obligationId")
                        .startsWith("$operationId:installment:")
                }
                && (0 until afterSettlementFailure.getJSONArray("requests").length()).none {
                    afterSettlementFailure.getJSONArray("requests").getJSONObject(it).optString("id") == settlementRequestId
                }
                && (0 until afterSettlementFailure.getJSONArray("audit").length()).none {
                    afterSettlementFailure.getJSONArray("audit").getJSONObject(it).optString("requestId") == settlementRequestId
                }) {
                "Initial settlement failure changed SQLCipher bytes, book state, revision, operation, obligations, settlements, audit or request."
            }
        } finally {
            try {
                openRawDatabase().use { rawDatabase ->
                    rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct176_second_installment")
                    rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct177_initial_settlement")
                }
            } finally {
                rawKey.fill(0)
                database.restoreBook(seed, database.currentRevision())
            }
        }
    }

    private fun verifyPlanConversionWriteRollback(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        sqlCipherKey: ByteArray,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        val sourceIndex = (0 until steps.length()).firstOrNull {
            steps.getJSONObject(it).getJSONObject("command").optString("kind") == "convert-plan"
        } ?: error("Missing convert-plan fixture.")
        val source = steps.getJSONObject(sourceIndex)
        val planId = source.getJSONObject("command").getString("planId")
        val operationId = "ct178-plan-conversion-operation"
        val requestId = "ct178-plan-conversion-request"
        val seed = database.loadBook() ?: error("SQLCipher seed book is missing before the plan conversion proof.")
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
        fun openRawDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path,
            rawKey,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> },
            null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        var triggerCreated = false
        try {
            for (index in 0 until sourceIndex) {
                val preceding = steps.getJSONObject(index)
                execute(service, database, preceding.getJSONObject("command"), commandContext(preceding.getJSONObject("context")))
            }
            val before = database.loadBook() ?: error("SQLCipher book is missing before the plan conversion attempt.")
            val beforeRevision = database.currentRevision()
            val planBefore = findById(before.getJSONArray("plans"), planId)
                ?: error("Plan conversion fixture disappeared before the rollback proof.")
            check(nullableString(planBefore, "convertedOperationId") == null) {
                "Plan conversion fixture must still be unconverted before the rollback proof."
            }
            val command = JSONObject(source.getJSONObject("command").toString())
            command.getJSONObject("operation").put("id", operationId)
            val context = JSONObject(source.getJSONObject("context").toString()).put("requestId", requestId)

            onStage("command-plan-conversion-rollback-setup")
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("""CREATE TRIGGER abort_ct178_plan_conversion BEFORE INSERT ON plans
                    WHEN NEW.id = '$planId'
                      AND json_extract(NEW.payload, '$.convertedOperationId') = '$operationId'
                      AND EXISTS (SELECT 1 FROM operations WHERE id = '$operationId')
                      AND EXISTS (SELECT 1 FROM obligations WHERE operationId = '$operationId')
                    BEGIN SELECT RAISE(ABORT, 'synthetic plan conversion failure'); END""".trimIndent())
                triggerCreated = true
            }

            val beforeFailureFiles = encryptedFileSnapshot()
            onStage("command-plan-conversion-rollback-attempt")
            val failureMessage = try {
                execute(service, database, command, commandContext(context))
                null
            } catch (error: java.io.IOException) {
                error.message
            }
            val after = database.loadBook() ?: error("SQLCipher book is missing after the plan conversion rollback proof.")
            val afterFailureFiles = encryptedFileSnapshot()
            val encryptedFilesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
            val planAfter = findById(after.getJSONArray("plans"), planId)
                ?: error("Plan disappeared after the conversion rollback proof.")
            check(failureMessage == "Não foi possível salvar a operação; o livro anterior foi preservado."
                && encryptedFilesUnchanged
                && after.toString() == before.toString()
                && planAfter.toString() == planBefore.toString()
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("operations").length()).none {
                    after.getJSONArray("operations").getJSONObject(it).optString("id") == operationId
                }
                && (0 until after.getJSONArray("obligations").length()).none {
                    after.getJSONArray("obligations").getJSONObject(it).optString("operationId") == operationId
                }
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }) {
                "Plan conversion failure changed SQLCipher bytes, book state, plan, revision, operation, obligations, audit or request."
            }
        } finally {
            try {
                if (triggerCreated) {
                    openRawDatabase().use { rawDatabase ->
                        rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct178_plan_conversion")
                    }
                }
            } finally {
                rawKey.fill(0)
                database.restoreBook(seed, database.currentRevision())
            }
        }
    }

    private fun verifyOperationRevisionWriteRollback(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        file: File,
        sqlCipherKey: ByteArray,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        val sourceIndex = (0 until steps.length()).firstOrNull {
            steps.getJSONObject(it).getJSONObject("command").optString("kind") == "revise-operation"
        } ?: error("Missing revise-operation fixture.")
        val source = steps.getJSONObject(sourceIndex)
        val operationId = source.getJSONObject("command").getString("operationId")
        val requestId = "ct179-operation-revision-request"
        val seed = database.loadBook() ?: error("SQLCipher seed book is missing before the operation revision proof.")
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
        fun openRawDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(
            file.path,
            rawKey,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { _, _ -> },
            null,
        )
        fun encryptedFileSnapshot(): Map<String, ByteArray> = listOf(
            file,
            File("${file.path}-journal"),
            File("${file.path}-wal"),
            File("${file.path}-shm"),
        ).filter { it.isFile }.associate { it.name to it.readBytes() }

        var triggerCreated = false
        try {
            for (index in 0 until sourceIndex) {
                val preceding = steps.getJSONObject(index)
                execute(service, database, preceding.getJSONObject("command"), commandContext(preceding.getJSONObject("context")))
            }
            val before = database.loadBook() ?: error("SQLCipher book is missing before operation revision.")
            val beforeRevision = database.currentRevision()
            val operationBefore = findById(before.getJSONArray("operations"), operationId)
                ?: error("Operation revision fixture disappeared before the rollback proof.")
            val obligationsBefore = (0 until before.getJSONArray("obligations").length())
                .map { before.getJSONArray("obligations").getJSONObject(it) }
                .filter { it.optString("operationId") == operationId }
                .sortedBy { it.optInt("position") }
            val revisedAmount = source.getJSONObject("command").getLong("amountMinor")
            check(obligationsBefore.size >= 2 && revisedAmount % obligationsBefore.size == 0L) {
                "Operation revision fixture must have multiple equally revised obligations."
            }
            val revisedInstallmentAmount = revisedAmount / obligationsBefore.size
            val secondInstallmentId = "${operationId}:installment:2"
            val command = JSONObject(source.getJSONObject("command").toString())
            val context = JSONObject(source.getJSONObject("context").toString()).put("requestId", requestId)

            onStage("command-operation-revision-rollback-setup")
            openRawDatabase().use { rawDatabase ->
                rawDatabase.execSQL("""CREATE TRIGGER abort_ct179_second_revised_installment BEFORE INSERT ON obligations
                    WHEN NEW.id = '$secondInstallmentId'
                      AND json_extract(NEW.payload, '$.amountMinor') = $revisedInstallmentAmount
                      AND EXISTS (SELECT 1 FROM obligations WHERE id = '${operationId}:installment:1'
                        AND json_extract(payload, '$.amountMinor') = $revisedInstallmentAmount)
                    BEGIN SELECT RAISE(ABORT, 'synthetic operation revision failure'); END""".trimIndent())
                triggerCreated = true
            }

            val beforeFailureFiles = encryptedFileSnapshot()
            onStage("command-operation-revision-rollback-attempt")
            val failureMessage = try {
                execute(service, database, command, commandContext(context))
                null
            } catch (error: java.io.IOException) {
                error.message
            }
            val after = database.loadBook() ?: error("SQLCipher book is missing after operation revision rollback.")
            val afterFailureFiles = encryptedFileSnapshot()
            val encryptedFilesUnchanged = beforeFailureFiles.keys == afterFailureFiles.keys
                && beforeFailureFiles.all { (name, bytes) -> bytes.contentEquals(afterFailureFiles[name]) }
            val operationAfter = findById(after.getJSONArray("operations"), operationId)
                ?: error("Operation disappeared after the revision rollback proof.")
            val obligationsAfter = (0 until after.getJSONArray("obligations").length())
                .map { after.getJSONArray("obligations").getJSONObject(it) }
                .filter { it.optString("operationId") == operationId }
                .sortedBy { it.optInt("position") }
            check(failureMessage == "Não foi possível salvar a ação de operação; o livro anterior foi preservado."
                && encryptedFilesUnchanged
                && after.toString() == before.toString()
                && operationAfter.toString() == operationBefore.toString()
                && obligationsAfter.map(JSONObject::toString) == obligationsBefore.map(JSONObject::toString)
                && database.currentRevision() == beforeRevision
                && (0 until after.getJSONArray("requests").length()).none {
                    after.getJSONArray("requests").getJSONObject(it).optString("id") == requestId
                }
                && (0 until after.getJSONArray("audit").length()).none {
                    after.getJSONArray("audit").getJSONObject(it).optString("requestId") == requestId
                }) {
                "Operation revision failure changed SQLCipher bytes, operation, installments, payments, audit or request."
            }
        } finally {
            try {
                if (triggerCreated) {
                    openRawDatabase().use { rawDatabase ->
                        rawDatabase.execSQL("DROP TRIGGER IF EXISTS abort_ct179_second_revised_installment")
                    }
                }
            } finally {
                rawKey.fill(0)
                database.restoreBook(seed, database.currentRevision())
            }
        }
    }

    private fun verifyChangedRequestPayloads(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        steps: JSONArray,
        onStage: (String) -> Unit,
    ) {
        fun rejectAlteredRequest(
            label: String,
            kind: String,
            matches: (JSONObject) -> Boolean,
            alter: (JSONObject) -> Unit,
        ) {
            val step = (0 until steps.length()).map { steps.getJSONObject(it) }.firstOrNull { candidate ->
                val command = candidate.getJSONObject("command")
                command.optString("kind") == kind && matches(command)
            } ?: throw IllegalStateException("Missing idempotency fixture for $label.")
            val changedCommand = JSONObject(step.getJSONObject("command").toString())
            alter(changedCommand)
            onStage("command-idempotency-$label")
            val context = commandContext(step.getJSONObject("context"))
            val before = database.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared before $label.")
            var rejectionMessage: String? = null
            try {
                execute(service, database, changedCommand, context)
            } catch (error: IllegalArgumentException) {
                rejectionMessage = error.message
            }
            check(rejectionMessage == "Solicitação repetida com conteúdo diferente.") {
                "Kotlin did not reject changed content through the idempotency guard for $label: $rejectionMessage"
            }
            val after = database.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after $label.")
            val difference = firstDifference(after, before, "book-after-changed-request-$label")
            check(difference == null) { "Changed request mutated SQLCipher state for $label: $difference" }
        }

        fun nextDate(date: String): String = java.time.LocalDate.parse(date).plusDays(1).toString()

        val nullableOperationStep = (0 until steps.length()).map { steps.getJSONObject(it) }.firstOrNull { candidate ->
            val command = candidate.getJSONObject("command")
            command.optString("kind") == "create-operation"
                && command.getJSONObject("operation").optString("id") == "parity-operation"
        } ?: throw IllegalStateException("Missing nullable-operation replay fixture.")
        val importedRequestBook = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before nullable-operation replay.")
        val importedRequest = findById(
            importedRequestBook.getJSONArray("requests"),
            commandContext(nullableOperationStep.getJSONObject("context")).requestId,
        ) ?: throw IllegalStateException("Nullable-operation request disappeared before replay.")
        importedRequest.put("content", nullableOperationStep.getString("expectedRequestContent"))
        val revision = database.currentRevision()
            ?: throw IllegalStateException("SQLCipher revision disappeared before nullable-operation replay.")
        database.restoreBook(importedRequestBook, revision)
        onStage("command-idempotency-typescript-null-replay")
        val beforeNullableReplay = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before nullable-operation retry.")
        val returnedNullableReplay = execute(
            service,
            database,
            nullableOperationStep.getJSONObject("command"),
            commandContext(nullableOperationStep.getJSONObject("context")),
        )
        val nullableReplayDifference = firstDifference(returnedNullableReplay, beforeNullableReplay, "typescript-null-request-replay")
        check(nullableReplayDifference == null) {
            "Kotlin did not accept the equivalent TypeScript request payload: $nullableReplayDifference"
        }

        rejectAlteredRequest("create-operation", "create-operation",
            matches = { it.getJSONObject("operation").optString("id") == "parity-forecast" },
            alter = { command ->
                val operation = command.getJSONObject("operation")
                operation.put("dueOn", nextDate(operation.getString("dueOn")))
            })
        rejectAlteredRequest("convert-plan", "convert-plan", matches = { true }, alter = { command ->
            val operation = command.getJSONObject("operation")
            operation.put("dueOn", nextDate(operation.getString("dueOn")))
        })
        rejectAlteredRequest("purchase-stock", "purchase-stock", matches = { true }, alter = { command ->
            val operation = command.getJSONObject("operation")
            operation.put("dueOn", nextDate(operation.getString("dueOn")))
        })
        rejectAlteredRequest("consume-stock", "consume-stock", matches = { true }, alter = { command ->
            command.put("quantity", command.getLong("quantity") + 1)
        })
        rejectAlteredRequest("save-budget", "save-budget", matches = { true }, alter = { command ->
            val budget = command.getJSONObject("budget")
            budget.put("baselineMinor", budget.getLong("baselineMinor") + 1)
        })
        rejectAlteredRequest("cancel-recurrence", "cancel-recurrence", matches = { true }, alter = { command ->
            command.put("from", nextDate(command.getString("from")))
        })

        val projectSeriesStep = (0 until steps.length()).map { steps.getJSONObject(it) }.firstOrNull { candidate ->
            val command = candidate.getJSONObject("command")
            command.optString("kind") == "save-movement-series"
                && !command.getJSONObject("movement").isNull("projectId")
        } ?: throw IllegalStateException("Missing project-linked series retry fixture.")
        val seriesCommand = projectSeriesStep.getJSONObject("command")
        val projectId = seriesCommand.getJSONObject("movement").getString("projectId")
        val beforeClosedProjectRetry = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before the closed-project series retry.")
        val closedProject = findById(beforeClosedProjectRetry.getJSONArray("projects"), projectId)
            ?: throw IllegalStateException("Project disappeared before the closed-project series retry.")
        check(nullableString(closedProject, "closedOn") != null) {
            "The delayed series retry fixture must run after its project has been closed."
        }
        onStage("command-idempotency-series-after-project-close")
        val returnedClosedProjectRetry = execute(
            service,
            database,
            seriesCommand,
            commandContext(projectSeriesStep.getJSONObject("context")),
        )
        val returnedClosedProjectDifference = firstDifference(
            returnedClosedProjectRetry,
            beforeClosedProjectRetry,
            "closed-project-series-retry-return",
        )
        check(returnedClosedProjectDifference == null) {
            "Delayed idempotent series retry changed its returned book: $returnedClosedProjectDifference"
        }
        val afterClosedProjectRetry = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared after the closed-project series retry.")
        val closedProjectRetryDifference = firstDifference(
            afterClosedProjectRetry,
            beforeClosedProjectRetry,
            "closed-project-series-retry-persisted",
        )
        check(closedProjectRetryDifference == null) {
            "Delayed idempotent series retry mutated SQLCipher state: $closedProjectRetryDifference"
        }

        val newClosedProjectSeries = JSONObject(seriesCommand.toString())
            .put("ruleId", "parity-closed-project-new-series")
        newClosedProjectSeries.getJSONObject("movement").put("id", "parity-closed-project-new-movement")
        val beforeClosedRangeRejection = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before closed-project range rejection.")
        onStage("project-series-new-after-close-rejected")
        var closedRangeRejection: String? = null
        try {
            execute(
                service,
                database,
                newClosedProjectSeries,
                CommandContext(
                    requestId = "command-negative-closed-project-series",
                    today = "2026-12-31",
                    recordedAt = "2026-12-31T10:00:00.000Z",
                    reason = null,
                ),
            )
        } catch (error: IllegalArgumentException) {
            closedRangeRejection = error.message
        }
        check(closedRangeRejection == "A data do evento está fora da vigência do projeto.") {
            "New series outside closed project validity was not rejected by its range check: $closedRangeRejection"
        }
        val afterClosedRangeRejection = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared after closed-project range rejection.")
        val closedRangeDifference = firstDifference(
            afterClosedRangeRejection,
            beforeClosedRangeRejection,
            "book-after-closed-project-series-rejection",
        )
        check(closedRangeDifference == null) {
            "Rejected out-of-range series changed SQLCipher state: $closedRangeDifference"
        }

    }

    private fun verifyChangedRequestForStep(
        service: BookCommandService,
        database: SqlCipherBookDatabase,
        step: JSONObject,
        index: Int,
        onStage: (String) -> Unit,
    ) {
        val label = "${index + 1}-${step.getString("label")}"
        onStage("command-idempotency-replay-$label")
        val original = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before changed retry $label.")

        onStage("command-idempotency-exact-$label")
        val exactRetryResult = execute(
            service,
            database,
            step.getJSONObject("command"),
            commandContext(step.getJSONObject("context")),
        )
        val exactRetryResultDifference = firstDifference(exactRetryResult, original, "book-after-exact-retry-$label")
        check(exactRetryResultDifference == null) {
            "Identical retry returned a different SQLCipher book for $label: $exactRetryResultDifference"
        }
        val exactRetryPersisted = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared after identical retry $label.")
        val exactRetryPersistenceDifference = firstDifference(exactRetryPersisted, original, "persisted-after-exact-retry-$label")
        check(exactRetryPersistenceDifference == null) {
            "Identical retry mutated SQLCipher state for $label: $exactRetryPersistenceDifference"
        }

        val tampered = JSONObject(original.toString())
        val expectedContent = JSONObject(step.getString("expectedRequestContent"))
        check(mutateFirstCommandScalar(expectedContent.getJSONObject("command"))) {
            "Could not mutate a command input for idempotency case $label."
        }
        val requestId = commandContext(step.getJSONObject("context")).requestId
        val request = findById(tampered.getJSONArray("requests"), requestId)
            ?: throw IllegalStateException("SQLCipher request disappeared before idempotency case $label.")
        request.put("content", expectedContent.toString())
        val revision = database.currentRevision()
            ?: throw IllegalStateException("SQLCipher revision disappeared before changed retry $label.")
        database.restoreBook(tampered, revision)

        val before = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared before changed retry $label.")
        var rejectionMessage: String? = null
        try {
            execute(service, database, step.getJSONObject("command"), commandContext(step.getJSONObject("context")))
        } catch (error: IllegalArgumentException) {
            rejectionMessage = error.message
        }
        check(rejectionMessage == "Solicitação repetida com conteúdo diferente.") {
            "Changed retry was not rejected by the idempotency guard for $label: $rejectionMessage"
        }
        val after = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared after changed retry $label.")
        val difference = firstDifference(after, before, "book-after-changed-retry-$label")
        check(difference == null) { "Changed retry mutated SQLCipher state for $label: $difference" }

        database.restoreBook(original, revision)
        val restored = database.loadBook()
            ?: throw IllegalStateException("SQLCipher book disappeared after restoring idempotency fixture $label.")
        val restoreDifference = firstDifference(restored, original, "book-restored-after-changed-retry-$label")
        check(restoreDifference == null) { "Idempotency fixture was not restored after $label: $restoreDifference" }
    }

    private fun mutateFirstCommandScalar(value: Any?): Boolean {
        return when (value) {
            is JSONObject -> {
                val keys = value.keys().asSequence().filterNot { it == "kind" }.toList()
                for (key in keys) {
                    val child = value.get(key)
                    if (child is JSONObject || child is JSONArray) {
                        if (mutateFirstCommandScalar(child)) return true
                    } else if (child != JSONObject.NULL) {
                        val changed: Any = when (child) {
                            is String -> "$child-changed"
                            is Number -> java.math.BigDecimal(child.toString()).add(java.math.BigDecimal.ONE)
                            is Boolean -> !child
                            else -> continue
                        }
                        value.put(key, changed)
                        return true
                    }
                }
                false
            }
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    if (mutateFirstCommandScalar(value.get(index))) return true
                }
                false
            }
            else -> false
        }
    }

    private fun movement(row: JSONObject) = Movement(
        id = row.getString("id"), title = row.getString("title"),
        direction = enumValue(Direction::class.java, row.getString("direction")),
        moneyType = enumValue(MoneyType::class.java, row.getString("moneyType")),
        amountMinor = row.getLong("amountMinor"), nature = enumValue(Nature::class.java, row.getString("nature")),
        occurredOn = nullableString(row, "occurredOn"), expectedOn = nullableString(row, "expectedOn"),
        plannedSettlementOn = nullableString(row, "plannedSettlementOn"), settledOn = nullableString(row, "settledOn"),
        occurredTime = nullableString(row, "occurredTime"), settledTime = nullableString(row, "settledTime"),
        cardId = nullableString(row, "cardId"), projectId = nullableString(row, "projectId"),
        paymentMethod = nullableString(row, "paymentMethod")?.let { enumValue(PaymentMethod::class.java, it) },
        flowKind = nullableString(row, "flowKind")?.let { enumValue(FlowKind::class.java, it) },
        displayOn = nullableString(row, "displayOn"), currency = row.optString("currency", "BRL"),
        accountId = nullableString(row, "accountId"), categoryId = nullableString(row, "categoryId"),
        recurrenceKey = nullableString(row, "recurrenceKey"),
    )

    private fun account(row: JSONObject) = AccountInput(
        id = row.getString("id"), name = row.getString("name"), currency = row.getString("currency"),
        kind = row.getString("kind"), moneyType = row.getString("moneyType"),
        openingOn = row.getString("openingOn"), openingMinor = row.getLong("openingMinor"),
        eligible = row.getBoolean("eligible"),
    )

    private fun category(row: JSONObject) = CategoryInput(
        id = row.getString("id"), name = row.getString("name"), type = row.optString("type", "custom"),
    )

    private fun project(row: JSONObject) = ProjectInput(
        id = row.getString("id"), name = row.getString("name"), description = row.getString("description"),
        effectiveFrom = row.getString("effectiveFrom"),
    )

    private fun card(row: JSONObject) = CardInput(row.getString("id"), row.getString("name"))

    private fun operation(row: JSONObject) = OperationInput(
        id = row.getString("id"), title = row.getString("title"),
        direction = enumValue(Direction::class.java, row.getString("direction")),
        amountMinor = row.getLong("amountMinor"), nature = enumValue(Nature::class.java, row.getString("nature")),
        occurredOn = nullableString(row, "occurredOn"), expectedOn = nullableString(row, "expectedOn"),
        accountId = row.getString("accountId"), categoryId = nullableString(row, "categoryId"),
        projectId = nullableString(row, "projectId"), cardId = nullableString(row, "cardId"),
        dueOn = row.getString("dueOn"), installmentCount = row.getInt("installmentCount"),
        shortMonthPolicy = enumValue(ShortMonthPolicy::class.java, row.getString("shortMonthPolicy")),
        paymentMethod = nullableString(row, "paymentMethod")?.let { enumValue(PaymentMethod::class.java, it) },
        initialPaidMinor = nullableLong(row, "initialPaidMinor"), settledOn = nullableString(row, "settledOn"),
        occurredTime = nullableString(row, "occurredTime"), settledTime = nullableString(row, "settledTime"),
    )

    private fun revisedOperation(row: JSONObject, book: JSONObject): OperationInput {
        val operationId = row.getString("operationId")
        val saved = findById(book.getJSONArray("operations"), operationId)
            ?: throw IllegalArgumentException("Operation for revise parity fixture is missing.")
        val obligations = book.getJSONArray("obligations")
        val firstDue = (0 until obligations.length()).map { obligations.getJSONObject(it) }
            .firstOrNull { it.optString("operationId") == operationId }?.optString("dueOn")
            ?: throw IllegalArgumentException("Operation has no obligations for revise parity fixture.")
        val installmentCount = (0 until obligations.length()).count { obligations.getJSONObject(it).optString("operationId") == operationId }
        return OperationInput(
            id = operationId, title = row.getString("title"),
            direction = enumValue(Direction::class.java, saved.getString("direction")),
            amountMinor = row.getLong("amountMinor"), nature = enumValue(Nature::class.java, saved.getString("nature")),
            occurredOn = nullableString(row, "occurredOn"), expectedOn = nullableString(row, "expectedOn"),
            accountId = row.getString("accountId"), categoryId = nullableString(row, "categoryId"),
            projectId = nullableString(row, "projectId"), cardId = nullableString(saved, "cardId"),
            dueOn = firstDue, installmentCount = installmentCount,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
            paymentMethod = nullableString(row, "paymentMethod")?.let { enumValue(PaymentMethod::class.java, it) },
            occurredTime = nullableString(row, "occurredTime"),
        )
    }

    private fun settlement(row: JSONObject) = SettlementInput(
        id = row.getString("id"), obligationId = row.getString("obligationId"),
        amountMinor = row.getLong("amountMinor"), settledOn = row.getString("settledOn"),
        accountId = nullableString(row, "accountId"), method = enumValue(SettlementMethod::class.java, row.getString("method")),
        creditRefundId = nullableString(row, "creditRefundId"),
        paymentMethod = nullableString(row, "paymentMethod")?.let { enumValue(PaymentMethod::class.java, it) },
        settledTime = nullableString(row, "settledTime"),
    )

    private fun refund(row: JSONObject) = RefundInput(
        id = row.getString("id"), operationId = row.getString("operationId"), amountMinor = row.getLong("amountMinor"),
        status = enumValue(RefundStatus::class.java, row.getString("status")), plannedOn = row.getString("plannedOn"),
        receivedOn = nullableString(row, "receivedOn"), destination = enumValue(RefundDestination::class.java, row.getString("destination")),
        accountId = nullableString(row, "accountId"), cardId = nullableString(row, "cardId"), reason = row.getString("reason"),
    )

    private fun transfer(row: JSONObject) = TransferInput(
        id = row.getString("id"), fromAccountId = row.getString("fromAccountId"),
        toAccountId = row.getString("toAccountId"), amountMinor = row.getLong("amountMinor"), occurredOn = row.getString("occurredOn"),
    )

    private fun reserve(row: JSONObject) = ReserveInput(
        id = row.getString("id"), name = row.getString("name"), amountMinor = row.getLong("amountMinor"),
        accountId = nullableString(row, "accountId"),
    )

    private fun acquisitionPlan(row: JSONObject) = AcquisitionPlanInput(
        id = row.getString("id"), title = row.getString("title"),
        estimatedMinor = nullableLong(row, "estimatedMinor"), targetMinor = nullableLong(row, "targetMinor"),
        notes = row.optString("notes", ""), projectId = nullableString(row, "projectId"),
        convertedOperationId = nullableString(row, "convertedOperationId"),
    )

    private fun tool(row: JSONObject) = ToolInput(
        id = row.getString("id"), name = row.getString("name"), operationId = row.getString("operationId"),
        attributedMinor = row.getLong("attributedMinor"), residualMinor = row.getLong("residualMinor"), uses = row.getLong("uses"),
    )

    private fun stockItem(row: JSONObject) = StockItemInput(row.getString("id"), row.getString("name"), row.getString("unit"))

    private fun stockLot(row: JSONObject) = StockLotInput(
        id = row.getString("id"), itemId = row.getString("itemId"), operationId = row.getString("operationId"),
        quantity = row.getLong("quantity"), costMinor = row.getLong("costMinor"), acquiredOn = row.getString("acquiredOn"),
    )

    private fun stockUse(row: JSONObject) = StockUseInput(
        id = row.getString("id"), itemId = row.getString("itemId"), quantity = row.getLong("quantity"),
        occurredOn = row.getString("occurredOn"), projectId = nullableString(row, "projectId"),
        kind = if (row.getBoolean("loss")) "loss" else "consumption",
    )

    private fun productionCost(row: JSONObject) = ProductionCostInput(
        id = row.getString("id"), title = row.getString("title"), projectId = row.getString("projectId"),
        saleOperationId = nullableString(row, "saleOperationId"), amountMinor = row.getLong("amountMinor"),
        occurredOn = row.getString("occurredOn"),
    )

    private fun investmentAsset(row: JSONObject) = InvestmentAssetInput(
        id = row.getString("id"), name = row.getString("name"),
        marketUnitPriceMinor = row.getLong("marketUnitPriceMinor"), valuedOn = row.getString("valuedOn"),
        estimatedDividendPerUnitMinor = if (row.has("estimatedDividendPerUnitMinor") && !row.isNull("estimatedDividendPerUnitMinor")) row.getLong("estimatedDividendPerUnitMinor") else null,
        dividendPeriodMonths = if (row.has("dividendPeriodMonths") && !row.isNull("dividendPeriodMonths")) row.getLong("dividendPeriodMonths") else null,
        nextDividendOn = nullableString(row, "nextDividendOn"),
    )

    private fun investmentTrade(row: JSONObject) = InvestmentTradeInput(
        id = row.getString("id"), assetId = row.getString("assetId"),
        kind = enumValue(InvestmentTradeKind::class.java, row.getString("kind")),
        quantity = row.getLong("quantity"), amountMinor = row.getLong("amountMinor"),
        costBasisMinor = row.getLong("costBasisMinor"), accountId = row.getString("accountId"),
        occurredOn = row.getString("occurredOn"),
    )

    private fun investmentDividend(row: JSONObject) = InvestmentDividendInput(
        id = row.getString("id"), assetId = row.getString("assetId"), amountMinor = row.getLong("amountMinor"),
        receivedOn = row.getString("receivedOn"), expectedOn = nullableString(row, "expectedOn"), accountId = row.getString("accountId"),
    )

    private fun recurrenceRule(row: JSONObject): RecurrenceRule {
        val revisions = if (!row.has("revisions") || row.isNull("revisions")) emptyList() else {
            val rows = row.getJSONArray("revisions")
            (0 until rows.length()).map { index ->
                val revision = rows.getJSONObject(index)
                RecurrenceRevision(
                    fromPosition = revision.getLong("fromPosition"),
                    amountMinor = revision.getLong("amountMinor"),
                    title = revision.getString("title"),
                )
            }
        }
        return RecurrenceRule(
            id = row.getString("id"), title = row.getString("title"), version = row.getLong("version"),
            kind = enumValue(RecurrenceKind::class.java, row.getString("kind")),
            anchorOn = row.getString("anchorOn"), interval = row.getLong("interval"),
            endOn = nullableString(row, "endOn"), count = nullableLong(row, "count"),
            shortMonthPolicy = enumValue(ShortMonthPolicy::class.java, row.getString("shortMonthPolicy")),
            canceledFrom = nullableString(row, "canceledFrom"), contractual = row.getBoolean("contractual"),
            amountMinor = row.getLong("amountMinor"), direction = enumValue(Direction::class.java, row.getString("direction")),
            accountId = nullableString(row, "accountId"), categoryId = nullableString(row, "categoryId"),
            projectId = nullableString(row, "projectId"), lastCompletedOn = nullableString(row, "lastCompletedOn"),
            completedCount = row.getLong("completedCount"), conditionNote = nullableString(row, "conditionNote"),
            simpleTemplate = if (!row.has("simpleTemplate") || row.isNull("simpleTemplate")) null else movement(row.getJSONObject("simpleTemplate")),
            revisions = revisions,
        )
    }

    private fun recurrenceException(row: JSONObject) = RecurrenceException(
        id = row.getString("id"), ruleId = row.getString("ruleId"), position = row.getLong("position"),
        action = enumValue(br.com.myfinance.domain.ExceptionAction::class.java, row.getString("action")),
        date = nullableString(row, "date"), amountMinor = nullableLong(row, "amountMinor"),
        title = nullableString(row, "title"),
    )

    private fun budget(row: JSONObject) = BudgetInput(
        id = row.getString("id"), categoryId = row.getString("categoryId"), month = row.getString("month"),
        amountMinor = row.getLong("amountMinor"), baselineMinor = row.getLong("baselineMinor"),
    )

    private fun normalizeRequestContents(book: JSONObject): JSONObject = JSONObject(book.toString()).apply {
        val requests = getJSONArray("requests")
        for (index in 0 until requests.length()) {
            requests.getJSONObject(index).put("content", NORMALIZED_REQUEST_CONTENT)
        }
    }

    private fun comparableRequestContent(content: String): JSONObject {
        val normalized = JSONObject(content)
        val command = normalized.optJSONObject("command") ?: return normalized
        if (command.optString("kind") !in setOf("create-operation", "convert-plan", "purchase-stock")) return normalized
        val operation = command.optJSONObject("operation") ?: return normalized
        // Kotlin nullable inputs cannot distinguish an omitted optional field from explicit null.
        listOf("occurredTime", "settledOn", "settledTime").forEach { field ->
            if (operation.has(field) && operation.isNull(field)) operation.remove(field)
        }
        return normalized
    }

    private fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().sorted().joinToString(prefix = "{", postfix = "}") { key ->
            "${JSONObject.quote(key)}:${canonical(value.get(key))}"
        }
        is JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") { index -> canonical(value.get(index)) }
        is Number, is Boolean -> value.toString()
        is String -> JSONObject.quote(value)
        else -> JSONObject.quote(value.toString())
    }

    private fun firstDifference(actual: Any?, expected: Any?, path: String): String? {
        if (actual is JSONObject && expected is JSONObject) {
            val actualKeys = actual.keys().asSequence().toSet()
            val expectedKeys = expected.keys().asSequence().toSet()
            if (actualKeys != expectedKeys) {
                val missing = (expectedKeys - actualKeys).sorted()
                val extra = (actualKeys - expectedKeys).sorted()
                return "$path keys differ (missing=$missing, extra=$extra, actual=${actualKeys.sorted()}, expected=${expectedKeys.sorted()})"
            }
            for (key in actualKeys.sorted()) {
                firstDifference(actual.get(key), expected.get(key), "$path.$key")?.let { return it }
            }
            return null
        }
        if (actual is JSONArray && expected is JSONArray) {
            if (actual.length() != expected.length()) {
                return "$path length differs (Kotlin=${actual.length()}, TypeScript=${expected.length()})"
            }
            for (index in 0 until actual.length()) {
                firstDifference(actual.get(index), expected.get(index), "$path[$index]")?.let { return it }
            }
            return null
        }
        return if (canonical(actual) == canonical(expected)) null else "$path value differs"
    }

    private fun nullableString(row: JSONObject, key: String): String? =
        if (!row.has(key) || row.isNull(key)) null else row.getString(key)

    private fun nullableLong(row: JSONObject, key: String): Long? =
        if (!row.has(key) || row.isNull(key)) null else row.getLong(key)

    private fun findById(rows: JSONArray, id: String): JSONObject? =
        (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == id }

    private fun <T : Enum<T>> enumValue(type: Class<T>, value: String): T =
        java.lang.Enum.valueOf(type, value.uppercase(Locale.ROOT).replace('-', '_'))
}
