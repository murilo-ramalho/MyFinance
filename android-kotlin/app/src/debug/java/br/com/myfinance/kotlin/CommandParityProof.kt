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
import br.com.myfinance.kotlin.commands.InvestmentAssetInput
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
            require(steps.length() == 53) { "Expected 53 persisted positive command transitions." }
            for (index in 0 until steps.length()) {
                val step = steps.getJSONObject(index)
                val label = step.getString("label")
                onStage("command-parity-${index + 1}-$label")
                val returned = execute(
                    service = service,
                    database = db,
                    command = step.getJSONObject("command"),
                    context = commandContext(step.getJSONObject("context")),
                )
                val persisted = db.loadBook() ?: throw IllegalStateException("SQLCipher book disappeared after $label.")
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
            }

            val negativeCases = fixture.getJSONArray("negativeCases")
            require(negativeCases.length() == 43) { "Expected one negative command case for each FinanceCommand kind." }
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
            check(rejectedKinds.size == 43) { "Negative command proof missed a FinanceCommand kind." }
        } finally {
            try { database?.close() } finally { SQLiteDatabase.deleteDatabase(file) }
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
    )

    private fun investmentTrade(row: JSONObject) = InvestmentTradeInput(
        id = row.getString("id"), assetId = row.getString("assetId"),
        kind = enumValue(InvestmentTradeKind::class.java, row.getString("kind")),
        quantity = row.getLong("quantity"), amountMinor = row.getLong("amountMinor"),
        costBasisMinor = row.getLong("costBasisMinor"), accountId = row.getString("accountId"),
        occurredOn = row.getString("occurredOn"),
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
        amountMinor = row.getLong("amountMinor"),
    )

    private fun normalizeRequestContents(book: JSONObject): JSONObject = JSONObject(book.toString()).apply {
        val requests = getJSONArray("requests")
        for (index in 0 until requests.length()) {
            requests.getJSONObject(index).put("content", NORMALIZED_REQUEST_CONTENT)
        }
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
