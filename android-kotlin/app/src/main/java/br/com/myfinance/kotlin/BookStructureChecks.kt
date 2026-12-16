package br.com.myfinance.kotlin

import br.com.myfinance.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Validates a complete persisted book against the current TypeScript rules before persistence or restore. */
object BookStructureChecks {
    private val tables = listOf("movements", "accounts", "categories", "projects", "cards", "preferences", "operations", "obligations", "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules", "recurrenceExceptions", "stockItems", "stockLots", "stockUses", "productionCosts", "assets", "trades", "investmentDividends", "tools")
    val tableNames: List<String> get() = tables
    private val timestampPattern = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$")
    private val timestampFormat = DateTimeFormatterBuilder().appendInstant(3).toFormatter()

    private fun string(obj: JSONObject, field: String): String = obj.get(field) as? String ?: throw IllegalArgumentException("Campo inválido")
    private fun required(obj: JSONObject, field: String): String = string(obj, field).also { require(it.isNotBlank()) }
    private fun array(obj: JSONObject, field: String): JSONArray = obj.get(field) as? JSONArray ?: throw IllegalArgumentException("Lista inválida")
    private fun entries(obj: JSONObject, field: String): List<JSONObject> {
        val rows = array(obj, field)
        return (0 until rows.length()).map { rows.getJSONObject(it) }
    }
    private fun nullableString(obj: JSONObject, field: String, optional: Boolean = false): String? {
        if (optional && !obj.has(field)) return null
        val value = obj.get(field)
        return if (value == JSONObject.NULL) null else value as? String ?: throw IllegalArgumentException("Campo inválido")
    }
    private inline fun <reified T : Enum<T>> enumValue(value: String): T = try {
        java.lang.Enum.valueOf(T::class.java, value.replace('-', '_').uppercase(Locale.ROOT))
    } catch (_: IllegalArgumentException) { throw IllegalArgumentException("Opção inválida") }
    private fun safeInteger(obj: JSONObject, field: String, positive: Boolean = false): Long {
        val number = obj.get(field) as? Number ?: throw IllegalArgumentException("Número inválido")
        val integer = try { BigDecimal(number.toString()).longValueExact() } catch (_: ArithmeticException) { throw IllegalArgumentException("Número inválido") }
        Exact.requireSafe(integer, positive)
        return integer
    }
    private fun safeSum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { sum, value -> sum + BigInteger.valueOf(value) })
    private fun find(rows: List<JSONObject>, id: String, label: String): JSONObject = rows.firstOrNull { it.optString("id") == id }
        ?: throw IllegalArgumentException("Referência inexistente: $label")
    private fun date(value: String) = Movements.validateDate(value)
    private fun nullableDate(obj: JSONObject, field: String, optional: Boolean = false): String? = nullableString(obj, field, optional)?.also(::date)
    private fun isPresent(obj: JSONObject, field: String): Boolean = obj.has(field) && obj.get(field) != JSONObject.NULL

    private fun movement(row: JSONObject): Movement {
        val payment = if (row.has("paymentMethod")) enumValue<PaymentMethod>(string(row, "paymentMethod")) else null
        val flow = if (row.has("flowKind") && row.get("flowKind") != JSONObject.NULL) enumValue<FlowKind>(string(row, "flowKind")) else null
        val value = Movement(
            id = string(row, "id"), title = string(row, "title"), currency = string(row, "currency"),
            direction = enumValue(string(row, "direction")), moneyType = enumValue(string(row, "moneyType")),
            amountMinor = safeInteger(row, "amountMinor"), nature = enumValue(string(row, "nature")),
            occurredOn = nullableDate(row, "occurredOn"), expectedOn = nullableDate(row, "expectedOn"),
            plannedSettlementOn = nullableDate(row, "plannedSettlementOn"), settledOn = nullableDate(row, "settledOn"),
            occurredTime = nullableString(row, "occurredTime", true), settledTime = nullableString(row, "settledTime", true),
            cardId = nullableString(row, "cardId"), projectId = nullableString(row, "projectId"), paymentMethod = payment,
            flowKind = flow, displayOn = nullableDate(row, "displayOn", true),
            accountId = nullableString(row, "accountId", true), categoryId = nullableString(row, "categoryId", true),
            recurrenceKey = nullableString(row, "recurrenceKey", true),
        )
        Movements.validate(value)
        return value
    }

    private fun paymentMethod(book: JSONObject, operation: JSONObject) {
        if (!operation.has("paymentMethod")) return
        val method = enumValue<PaymentMethod>(string(operation, "paymentMethod"))
        val account = find(entries(book, "accounts"), string(operation, "accountId"), "Conta")
        val cardId = nullableString(operation, "cardId")
        val direction = string(operation, "direction")
        require((method == PaymentMethod.PHYSICAL_CASH) == (string(account, "moneyType") == "physical"))
        require((method == PaymentMethod.CREDIT_CARD) == (cardId != null))
        require(method !in listOf(PaymentMethod.DEBIT, PaymentMethod.CREDIT_CARD) || direction == "expense")
        require(method != PaymentMethod.DIGITAL_OTHER || direction == "income")
    }

    private fun operationReferences(book: JSONObject, record: JSONObject) {
        val account = find(entries(book, "accounts"), string(record, "accountId"), "Conta")
        require(string(account, "kind") == "cash")
        val cardId = nullableString(record, "cardId", true)
        if (!cardId.isNullOrEmpty()) require(string(account, "moneyType") == "digital")
        nullableString(record, "projectId")?.let { find(entries(book, "projects"), it, "Projeto") }
        nullableString(record, "categoryId")?.let { find(entries(book, "categories"), it, "Categoria") }
        cardId?.let { find(entries(book, "cards"), it, "Cartão") }
    }

    private fun paidMinor(book: JSONObject, obligationId: String): Long = safeSum(entries(book, "settlements")
        .filter { string(it, "obligationId") == obligationId }.map { safeInteger(it, "amountMinor") })

    private fun operationPaidMinor(book: JSONObject, operationId: String): Long {
        val obligationIds = entries(book, "obligations").filter { string(it, "operationId") == operationId }.map { string(it, "id") }.toSet()
        return safeSum(entries(book, "settlements").filter { string(it, "obligationId") in obligationIds }.map { safeInteger(it, "amountMinor") })
    }

    private fun recurrenceRule(row: JSONObject): RecurrenceRule {
        val template = if (isPresent(row, "simpleTemplate")) movement(row.getJSONObject("simpleTemplate")) else null
        val revisions = if (!row.has("revisions") || row.get("revisions") == JSONObject.NULL) emptyList() else entries(row, "revisions").map {
            RecurrenceRevision(safeInteger(it, "fromPosition"), safeInteger(it, "amountMinor"), string(it, "title"))
        }
        return RecurrenceRule(
            id = string(row, "id"), title = string(row, "title"), version = safeInteger(row, "version"),
            kind = enumValue(string(row, "kind")), anchorOn = string(row, "anchorOn"), interval = safeInteger(row, "interval"),
            endOn = nullableString(row, "endOn"), count = nullableLong(row, "count"),
            shortMonthPolicy = enumValue(string(row, "shortMonthPolicy")), canceledFrom = nullableString(row, "canceledFrom"),
            contractual = row.get("contractual") as? Boolean ?: throw IllegalArgumentException("Série inválida"),
            amountMinor = safeInteger(row, "amountMinor"), direction = enumValue(string(row, "direction")),
            accountId = nullableString(row, "accountId", true), categoryId = nullableString(row, "categoryId", true),
            projectId = nullableString(row, "projectId", true), lastCompletedOn = nullableString(row, "lastCompletedOn"),
            completedCount = safeInteger(row, "completedCount"), conditionNote = nullableString(row, "conditionNote"),
            simpleTemplate = template, revisions = revisions,
        )
    }
    private fun nullableLong(obj: JSONObject, field: String): Long? = if (!obj.has(field) || obj.get(field) == JSONObject.NULL) null else safeInteger(obj, field)

    fun check(book: JSONObject) {
        // Authenticated backups from before schema v4 have no dividend receipts.
        if (!book.has("investmentDividends")) book.put("investmentDividends", JSONArray())
        require(safeInteger(book, "version") == 1L)
        Dates.monthAtOffset(string(book, "openingMonth"), 0)
        require(safeInteger(book, "cushionMinor") >= 0)
        val rows = tables.associateWith { entries(book, it) }
        for (table in tables) {
            val ids = mutableSetOf<String>()
            for (row in rows.getValue(table)) require(ids.add(required(row, "id")))
        }

        entries(book, "baselineMovements").forEach { movement(it) }
        val requests = entries(book, "requests")
        val requestIds = mutableSetOf<String>()
        for (request in requests) { require(requestIds.add(required(request, "id"))); required(request, "content") }
        val auditIds = mutableSetOf<String>()
        for (entry in entries(book, "audit")) {
            val requestId = string(entry, "requestId")
            require(requestId in requestIds && auditIds.add(requestId))
            string(entry, "kind"); string(entry, "reason")
            val recordedAt = string(entry, "recordedAt")
            require(timestampPattern.matches(recordedAt))
            val parsed = try { Instant.parse(recordedAt) } catch (_: java.time.DateTimeException) { throw IllegalArgumentException("Data inválida") }
            require(timestampFormat.format(parsed) == recordedAt)
            for (change in entries(entry, "changes")) {
                require(string(change, "table") in tables || string(change, "table") == "settings")
                string(change, "id"); require(change.has("before") && change.has("after"))
            }
        }
        require(requestIds.size == auditIds.size)

        val accounts = rows.getValue("accounts")
        val categories = rows.getValue("categories")
        val projects = rows.getValue("projects")
        val cards = rows.getValue("cards")
        for (preference in rows.getValue("preferences")) {
            val value = string(preference, "value")
            when (string(preference, "id")) {
                "safe-horizon" -> require(value in listOf("next-income", "30-days", "90-days"))
                "time-zone" -> if (value != "device") ZoneId.of(value)
                "profile-name" -> require(value.length <= 50 && value.trim() == value && value.none { it.code < 32 || it.code in 127..159 })
                else -> throw IllegalArgumentException("Preferência desconhecida")
            }
        }
        for (row in rows.getValue("movements")) {
            val record = movement(row)
            require(nullableString(row, "operationId", true).isNullOrEmpty())
            require(nullableString(row, "obligationId", true).isNullOrEmpty())
            require(nullableString(row, "displayOn", true).isNullOrEmpty())
            record.accountId?.let { find(accounts, it, "Conta da movimentação") }
            record.categoryId?.let { find(categories, it, "Categoria") }
            record.projectId?.let { find(projects, it, "Projeto") }
            record.cardId?.let { find(cards, it, "Cartão") }
        }
        for (account in accounts) {
            required(account, "name"); date(string(account, "openingOn")); safeInteger(account, "openingMinor")
            require(string(account, "currency") == "BRL")
            val kind = string(account, "kind"); require(kind == "cash" || kind == "investment")
            require(string(account, "moneyType") in listOf("digital", "physical"))
            val eligible = account.get("eligible") as? Boolean ?: throw IllegalArgumentException("Conta inválida")
            require(kind != "investment" || !eligible)
            require(string(account, "openingOn").substring(0, 7) == string(book, "openingMonth") && string(account, "openingOn").endsWith("-01"))
        }
        for (category in categories) {
            required(category, "name")
            if (category.has("type")) require(string(category, "type") in listOf("project", "unexpected", "leisure", "recurring", "extra", "custom"))
        }
        for (project in projects) {
            required(project, "name"); required(project, "description")
            val start = nullableDate(project, "effectiveFrom", true); val end = nullableDate(project, "closedOn", true)
            require(start == null || end == null || end >= start)
        }
        (cards + rows.getValue("stockItems") + rows.getValue("assets") + rows.getValue("tools")).forEach { required(it, "name") }

        val operations = rows.getValue("operations")
        val obligations = rows.getValue("obligations")
        val settlements = rows.getValue("settlements")
        val refunds = rows.getValue("refunds")
        for (operation in operations) {
            required(operation, "title"); operationReferences(book, operation)
            val total = safeInteger(operation, "amountMinor", true); safeInteger(operation, "baselineAmountMinor", true)
            require(string(operation, "currency") == "BRL" && string(operation, "nature") in listOf("forecast", "commitment"))
            val direction = string(operation, "direction"); require(direction in listOf("income", "expense"))
            require(nullableString(operation, "cardId").isNullOrEmpty() || direction == "expense")
            paymentMethod(book, operation)
            nullableDate(operation, "occurredOn"); nullableDate(operation, "expectedOn")
            val time = nullableString(operation, "occurredTime", true)
            if (time != null) require(nullableString(operation, "occurredOn") != null && Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$").matches(time))
            val parts = obligations.filter { string(it, "operationId") == string(operation, "id") }
            require(parts.isNotEmpty() && safeSum(parts.map { safeInteger(it, "amountMinor") }) == total)
            val planId = nullableString(operation, "planId")
            if (planId != null) require(string(find(rows.getValue("plans"), planId, "Aquisição"), "convertedOperationId") == string(operation, "id"))
        }
        val occurrenceKeys = operations.mapNotNull { nullableString(it, "recurrenceKey") }
        require(occurrenceKeys.size == occurrenceKeys.toSet().size)
        for (obligation in obligations) {
            find(operations, string(obligation, "operationId"), "Operação")
            val amount = safeInteger(obligation, "amountMinor", true); safeInteger(obligation, "position", true)
            date(string(obligation, "dueOn")); date(string(obligation, "plannedOn"))
            require(string(obligation, "status") in listOf("open", "waived", "cancelled-forecast"))
            require(paidMinor(book, string(obligation, "id")) <= amount)
        }
        for (payment in settlements) {
            val obligation = find(obligations, string(payment, "obligationId"), "Obrigação")
            safeInteger(payment, "amountMinor", true); val settledOn = string(payment, "settledOn"); date(settledOn)
            val time = nullableString(payment, "settledTime", true)
            if (time != null) require(Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$").matches(time))
            when (string(payment, "method")) {
                "cash" -> {
                    val accountId = nullableString(payment, "accountId")
                    require(accountId != null && string(find(accounts, accountId, "Conta"), "kind") == "cash" && nullableString(payment, "creditRefundId").isNullOrEmpty())
                    if (payment.has("paymentMethod")) {
                        val method = enumValue<PaymentMethod>(string(payment, "paymentMethod"))
                        require(method != PaymentMethod.CREDIT_CARD)
                        val account = find(accounts, accountId!!, "Conta")
                        val operation = find(operations, string(find(obligations, string(payment, "obligationId"), "Obrigação"), "operationId"), "Operação")
                        require((method == PaymentMethod.PHYSICAL_CASH) == (string(account, "moneyType") == "physical"))
                        require(method != PaymentMethod.DEBIT || string(operation, "direction") == "expense")
                        require(method != PaymentMethod.DIGITAL_OTHER || string(operation, "direction") == "income")
                    }
                }
                "card-credit" -> {
                    require(isPresent(payment, "creditRefundId") && nullableString(payment, "accountId").isNullOrEmpty() && !payment.has("paymentMethod"))
                    val refund = find(refunds, string(payment, "creditRefundId"), "Crédito")
                    val operation = find(operations, string(obligation, "operationId"), "Compra")
                    require(string(refund, "status") == "received" && string(refund, "receivedOn") <= settledOn
                        && string(refund, "destination") == "card" && nullableString(refund, "cardId") == nullableString(operation, "cardId"))
                }
                else -> throw IllegalArgumentException("Meio de liquidação inválido")
            }
        }
        for (refund in refunds) {
            val operation = find(operations, string(refund, "operationId"), "Compra original")
            safeInteger(refund, "amountMinor", true); date(string(refund, "plannedOn"))
            val status = string(refund, "status"); require(status in listOf("pending", "received", "cancelled"))
            val receivedOn = nullableString(refund, "receivedOn")
            require((status == "received") == (receivedOn != null)); receivedOn?.let(::date)
            when (string(refund, "destination")) {
                "account" -> {
                    val accountId = nullableString(refund, "accountId")
                    require(accountId != null && string(find(accounts, accountId, "Conta"), "kind") == "cash" && nullableString(refund, "cardId").isNullOrEmpty())
                }
                "card" -> {
                    val cardId = nullableString(refund, "cardId")
                    require(cardId != null && cardId == nullableString(operation, "cardId") && nullableString(refund, "accountId").isNullOrEmpty())
                }
                else -> throw IllegalArgumentException("Destino de reembolso inválido")
            }
            val operationId = string(operation, "id")
            val eligible = if (!nullableString(operation, "cardId").isNullOrEmpty()) safeInteger(operation, "amountMinor") else operationPaidMinor(book, operationId)
            val refunded = safeSum(refunds.filter { string(it, "operationId") == operationId && string(it, "status") != "cancelled" }.map { safeInteger(it, "amountMinor") })
            require(refunded <= eligible)
            val used = safeSum(settlements.filter { nullableString(it, "creditRefundId") == string(refund, "id") }.map { safeInteger(it, "amountMinor") })
            require(used <= safeInteger(refund, "amountMinor"))
        }

        for (transfer in rows.getValue("transfers")) {
            find(accounts, string(transfer, "fromAccountId"), "Conta de origem"); find(accounts, string(transfer, "toAccountId"), "Conta de destino")
            require(string(transfer, "fromAccountId") != string(transfer, "toAccountId"))
            safeInteger(transfer, "amountMinor", true); date(string(transfer, "occurredOn"))
        }
        for (reserve in rows.getValue("reserves")) {
            required(reserve, "name"); require(safeInteger(reserve, "amountMinor") >= 0)
            if (reserve.has("accountId")) require(string(find(accounts, string(reserve, "accountId"), "Conta"), "kind") == "cash")
        }
        for (plan in rows.getValue("plans")) {
            required(plan, "title"); require(string(plan, "currency") == "BRL")
            for (field in listOf("estimatedMinor", "targetMinor")) {
                require(plan.has(field))
                if (isPresent(plan, field)) safeInteger(plan, field, true)
            }
            nullableString(plan, "projectId")?.let { find(projects, it, "Projeto") }
            nullableString(plan, "convertedOperationId")?.let { require(string(find(operations, it, "Compra"), "planId") == string(plan, "id")) }
        }
        val budgetKeys = mutableSetOf<String>()
        for (budget in rows.getValue("budgets")) {
            find(categories, string(budget, "categoryId"), "Categoria")
            val month = string(budget, "month"); Dates.monthAtOffset(month, 0)
            require(safeInteger(budget, "amountMinor") >= 0 && safeInteger(budget, "baselineMinor") >= 0)
            require(budgetKeys.add("$month:${string(budget, "categoryId")}"))
        }

        val rules = rows.getValue("recurrenceRules")
        for (row in rules) {
            val rule = recurrenceRule(row); Recurrences.validate(rule)
            if (rule.simpleTemplate == null) operationReferences(book, JSONObject().put("accountId", rule.accountId)
                .put("projectId", rule.projectId ?: JSONObject.NULL).put("categoryId", rule.categoryId ?: JSONObject.NULL))
            else {
                val template = rule.simpleTemplate
                val source = find(rows.getValue("movements"), template.id, "Registro inicial da série")
                require(nullableString(source, "recurrenceKey") == "${rule.id}:0")
                val keys = mutableSetOf<String>()
                for (record in rows.getValue("movements").filter { nullableString(it, "recurrenceKey")?.startsWith("${rule.id}:") == true }) {
                    require(keys.add(string(record, "recurrenceKey")))
                }
                template.accountId?.let { val account = find(accounts, it, "Conta"); require(string(account, "kind") == "cash" && string(account, "moneyType") == template.moneyType.name.lowercase(Locale.ROOT)) }
                template.categoryId?.let { find(categories, it, "Categoria") }
                template.projectId?.let { find(projects, it, "Projeto") }
                template.cardId?.let { find(cards, it, "Cartão") }
            }
        }
        val exceptionKeys = mutableSetOf<String>()
        for (exception in rows.getValue("recurrenceExceptions")) {
            val rule = recurrenceRule(find(rules, string(exception, "ruleId"), "Série"))
            val position = safeInteger(exception, "position")
            require(position >= 0 && exceptionKeys.add("${rule.id}:$position"))
            val action = string(exception, "action")
            require(action in listOf("skip", "override") && (action != "skip" || !rule.contractual))
            nullableDate(exception, "date")
            require(exception.has("amountMinor"))
            if (isPresent(exception, "amountMinor")) safeInteger(exception, "amountMinor", true)
            if (exception.has("title") && exception.get("title") != JSONObject.NULL) required(exception, "title")
        }

        val stockItems = rows.getValue("stockItems"); val stockLots = rows.getValue("stockLots"); val stockUses = rows.getValue("stockUses")
        for (item in stockItems) {
            require(string(item, "unit") in listOf("kg", "g", "un", "L", "mL", "m"))
            val id = string(item, "id")
            val lots = stockLots.filter { string(it, "itemId") == id }
            val uses = stockUses.filter { string(it, "itemId") == id }
            require(safeSum(lots.map { safeInteger(it, "quantity") } + uses.map { -safeInteger(it, "quantity") }) >= 0)
            var consumed = 0L
            for (use in uses.sortedWith(compareBy<JSONObject> { string(it, "occurredOn") }.thenBy { string(it, "id") })) {
                consumed = safeSum(listOf(consumed, safeInteger(use, "quantity")))
                val acquired = safeSum(lots.filter { string(it, "acquiredOn") <= string(use, "occurredOn") }.map { safeInteger(it, "quantity") })
                require(consumed <= acquired)
            }
        }
        for (lot in stockLots) {
            find(stockItems, string(lot, "itemId"), "Item")
            val operation = find(operations, string(lot, "operationId"), "Compra")
            require(string(operation, "direction") == "expense")
            safeInteger(lot, "quantity", true); safeInteger(lot, "costMinor", true); date(string(lot, "acquiredOn"))
            require(safeSum(stockLots.filter { string(it, "operationId") == string(operation, "id") }.map { safeInteger(it, "costMinor") }) <= safeInteger(operation, "amountMinor"))
        }
        for (use in stockUses) {
            find(stockItems, string(use, "itemId"), "Item"); safeInteger(use, "quantity", true); date(string(use, "occurredOn"))
            nullableString(use, "projectId")?.let { find(projects, it, "Projeto") }
            require(string(use, "kind") in listOf("consumption", "loss"))
        }
        for (cost in rows.getValue("productionCosts")) {
            required(cost, "title"); find(projects, string(cost, "projectId"), "Projeto")
            require(safeInteger(cost, "amountMinor") >= 0); date(string(cost, "occurredOn"))
            nullableString(cost, "saleOperationId")?.let { val sale = find(operations, it, "Venda"); require(string(sale, "direction") == "income" && nullableString(sale, "projectId") == string(cost, "projectId")) }
        }

        val assets = rows.getValue("assets"); val trades = rows.getValue("trades")
        for (asset in assets) {
            require(safeInteger(asset, "marketUnitPriceMinor") >= 0); date(string(asset, "valuedOn"))
            val estimate = nullableLong(asset, "estimatedDividendPerUnitMinor")
            val period = nullableLong(asset, "dividendPeriodMonths")
            val next = nullableDate(asset, "nextDividendOn", true)
            if (estimate != null || period != null || next != null) {
                require(estimate != null && estimate > 0 && period != null && period in 1..1200 && next != null)
            }
        }
        for (trade in trades) {
            find(assets, string(trade, "assetId"), "Ativo"); find(accounts, string(trade, "accountId"), "Conta")
            require(string(trade, "kind") in listOf("buy", "sell"))
            safeInteger(trade, "quantity", true); safeInteger(trade, "amountMinor", true); require(safeInteger(trade, "costBasisMinor") >= 0)
            date(string(trade, "occurredOn"))
        }
        val dividendExpectedDates = mutableSetOf<String>()
        for (dividend in rows.getValue("investmentDividends")) {
            find(assets, string(dividend, "assetId"), "Ativo do provento")
            val account = find(accounts, string(dividend, "accountId"), "Conta do provento")
            require(string(account, "kind") == "cash")
            safeInteger(dividend, "amountMinor", true)
            date(string(dividend, "receivedOn"))
            val expectedOn = nullableDate(dividend, "expectedOn", true)
            if (expectedOn != null) require(dividendExpectedDates.add("${string(dividend, "assetId")}:$expectedOn"))
        }
        for (asset in assets) {
            val assetTrades = trades.filter { string(it, "assetId") == string(asset, "id") }.sortedWith(
                compareBy<JSONObject> { string(it, "occurredOn") }.thenBy { if (string(it, "kind") == "buy") 0 else 1 }.thenBy { string(it, "id") })
            var historicalQuantity = 0L; var historicalCost = 0L
            for (trade in assetTrades) {
                val buy = string(trade, "kind") == "buy"
                historicalQuantity = safeSum(listOf(historicalQuantity, if (buy) safeInteger(trade, "quantity") else -safeInteger(trade, "quantity")))
                historicalCost = safeSum(listOf(historicalCost, if (buy) safeInteger(trade, "amountMinor") else -safeInteger(trade, "costBasisMinor")))
                require(historicalQuantity >= 0 && historicalCost >= 0 && (historicalQuantity != 0L || historicalCost == 0L))
            }
            val quantity = safeSum(assetTrades.map { if (string(it, "kind") == "buy") safeInteger(it, "quantity") else -safeInteger(it, "quantity") })
            val cost = safeSum(assetTrades.map { if (string(it, "kind") == "buy") safeInteger(it, "amountMinor") else -safeInteger(it, "costBasisMinor") })
            require(quantity >= 0 && cost >= 0 && (quantity != 0L || cost == 0L))
            val market = Exact.roundRatio(BigInteger.valueOf(quantity) * BigInteger.valueOf(safeInteger(asset, "marketUnitPriceMinor")), BigInteger.valueOf(Exact.QUANTITY_SCALE))
            safeSum(listOf(market, -cost))
            safeSum(assetTrades.filter { string(it, "kind") == "sell" }.map { safeSum(listOf(safeInteger(it, "amountMinor"), -safeInteger(it, "costBasisMinor"))) })
        }
        for (tool in rows.getValue("tools")) {
            val operation = find(operations, string(tool, "operationId"), "Compra da ferramenta")
            require(string(operation, "direction") == "expense")
            val uses = safeInteger(tool, "uses"); val attributed = safeInteger(tool, "attributedMinor"); val residual = safeInteger(tool, "residualMinor")
            val operationAmount = safeInteger(operation, "amountMinor")
            require(uses >= 0 && attributed >= 0 && residual >= 0 && residual <= safeSum(listOf(operationAmount, attributed)))
        }
    }
}
