package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.ExceptionAction
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRevision
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale

data class BookMovementRecord(
    val movement: Movement,
    val displayDate: String,
    val operationId: String? = null,
    val obligationId: String? = null,
    val editable: Boolean = false,
)

/** Builds the single cash stream from stored events without writing derived rows back to the book. */
object BookMovementQueries {
    fun baselineMovements(book: JSONObject): List<Movement> = rows(book, "baselineMovements").map(::parseMovement)

    /** Stored simple records only; excludes derived obligations, settlements, and virtual recurrence rows. */
    fun storedMovements(book: JSONObject): List<Movement> = rows(book, "movements").map(::parseMovement)

    /** Earliest expected eligible-cash inflow, including overdue forecasts and the next unmaterialized cycle. */
    fun nextEligibleIncomeDate(book: JSONObject, asOf: String, eligibleAccountIds: Set<String>): String? {
        Movements.validateDate(asOf)
        fun eligible(movement: Movement): Boolean = if (movement.accountId != null) {
            movement.accountId in eligibleAccountIds
        } else movement.flowKind !in setOf(FlowKind.INVESTMENT, FlowKind.INVESTMENT_DIVIDEND)

        val candidates = mutableListOf<String>()
        val overdue = cashFlows(book, asOf).map { it.movement }.filter {
            it.direction == Direction.INCOME && it.nature != Nature.REALIZED && it.plannedSettlementOn != null
                && it.plannedSettlementOn <= asOf && eligible(it)
        }
        if (overdue.isNotEmpty()) candidates += asOf

        for (movement in rows(book, "movements").map(::parseMovement)) {
            val date = movement.plannedSettlementOn
            if (movement.direction == Direction.INCOME && movement.nature != Nature.REALIZED && date != null
                && date >= asOf && eligible(movement)) candidates += date
        }

        val obligations = rows(book, "obligations")
        val settlements = rows(book, "settlements")
        for (operation in rows(book, "operations")) {
            if (text(operation, "direction") != "income" || text(operation, "nature") == "realized"
                || text(operation, "accountId") !in eligibleAccountIds) continue
            val operationId = text(operation, "id")
            for (obligation in obligations.filter { text(it, "operationId") == operationId && text(it, "status") == "open" }) {
                val obligationId = text(obligation, "id")
                val paid = safeSum(settlements.filter { text(it, "obligationId") == obligationId }.map { number(it, "amountMinor") })
                if (number(obligation, "amountMinor") <= paid) continue
                val planned = nullableText(obligation, "plannedOn") ?: text(obligation, "dueOn")
                candidates += maxOf(asOf, planned)
            }
        }

        val operations = rows(book, "operations").associateBy { text(it, "id") }
        for (refund in rows(book, "refunds").filter { text(it, "destination") == "account" && text(it, "status") == "pending" }) {
            val refundAccountId = nullableText(refund, "accountId")
            if (refundAccountId == null || refundAccountId !in eligibleAccountIds) continue
            val original = operations[text(refund, "operationId")] ?: continue
            if (text(original, "direction") == "expense") candidates += maxOf(asOf, text(refund, "plannedOn"))
        }

        val materialized = (rows(book, "movements") + rows(book, "operations")).mapNotNull { nullableText(it, "recurrenceKey") }.toSet()
        val exceptions = rows(book, "recurrenceExceptions").map(::parseRecurrenceException)
        for (row in rows(book, "recurrenceRules")) {
            val rule = parseRecurrenceRule(row)
            if (rule.direction != Direction.INCOME) continue
            val template = rule.simpleTemplate
            if (template != null) {
                if (!eligible(template)) continue
            } else if (rule.accountId == null || rule.accountId !in eligibleAccountIds) continue
            val occurrence = Recurrences.nextOccurrence(rule, exceptions, asOf, materialized) ?: continue
            val date = if (template == null) occurrence.date else {
                val cashAnchor = template.settledOn ?: template.plannedSettlementOn ?: continue
                if (cashAnchor == rule.anchorOn) occurrence.date
                else Recurrences.addMonths(cashAnchor, occurrence.position, ShortMonthPolicy.LAST_DAY) ?: continue
            }
            if (date >= asOf) candidates += date
        }
        return candidates.minOrNull()
    }

    fun cashFlows(book: JSONObject, through: String, includeAllSimpleForecasts: Boolean = false): List<BookMovementRecord> {
        Movements.validateDate(through)
        if (through < "${text(book, "openingMonth")}-01") return emptyList()
        val records = mutableListOf<BookMovementRecord>()
        val accounts = rows(book, "accounts").associateBy { text(it, "id") }
        val operations = rows(book, "operations").associateBy { text(it, "id") }
        val obligations = rows(book, "obligations")
        val settlements = rows(book, "settlements")
        val refunds = rows(book, "refunds")
        val cards = rows(book, "cards").map { text(it, "id") }.toSet()

        for (row in rows(book, "movements")) {
            val movement = parseMovement(row)
            records += BookMovementRecord(
                movement = movement,
                displayDate = displayDate(movement),
                editable = movement.recurrenceKey == null && movement.flowKind in listOf(null, FlowKind.EXTERNAL),
            )
        }

        val projectedCredits = cards.associateWith { cardId -> cardCreditMinor(refunds, settlements, cardId) }.toMutableMap()
        val sortedObligations = obligations.sortedWith(compareBy<JSONObject> { text(it, "dueOn") }.thenBy { text(it, "id") })
        for (obligation in sortedObligations) {
            val operation = operations[text(obligation, "operationId")] ?: throw IllegalArgumentException("Operação inexistente.")
            val operationAccount = accounts[text(operation, "accountId")] ?: throw IllegalArgumentException("Conta da operação inexistente.")
            val operationId = text(operation, "id")
            val obligationId = text(obligation, "id")
            val position = number(obligation, "position").toInt()
            val operationTitle = text(operation, "title")
            val direction = enumValue<Direction>(text(operation, "direction"))
            val operationNature = enumValue<Nature>(text(operation, "nature"))
            val occurredOn = nullableText(operation, "occurredOn")
            val expectedOn = nullableText(operation, "expectedOn")
            val occurredTime = nullableText(operation, "occurredTime")
            val categoryId = nullableText(operation, "categoryId")
            val projectId = nullableText(operation, "projectId")

            for (payment in settlements.filter { text(it, "obligationId") == obligationId && text(it, "method") == "cash" }) {
                val cashAccountId = nullableText(payment, "accountId") ?: throw IllegalArgumentException("Conta do pagamento inexistente.")
                val account = accounts[cashAccountId] ?: throw IllegalArgumentException("Conta do pagamento inexistente.")
                if (text(account, "kind") != "cash") continue
                val settledOn = text(payment, "settledOn")
                val paymentMethod = nullableText(payment, "paymentMethod")?.let { enumValue<PaymentMethod>(it) }
                records += fromCashAccount(
                    account = account,
                    id = "payment:${text(payment, "id")}",
                    title = "$operationTitle · pagamento $position",
                    direction = direction,
                    amountMinor = number(payment, "amountMinor"),
                    nature = Nature.REALIZED,
                    occurredOn = occurredOn,
                    expectedOn = expectedOn,
                    cashDate = settledOn,
                    operationId = operationId,
                    obligationId = obligationId,
                    categoryId = categoryId,
                    projectId = projectId,
                    occurredTime = occurredTime,
                    settledTime = nullableText(payment, "settledTime"),
                    paymentMethod = paymentMethod,
                    recurrenceKey = nullableText(operation, "recurrenceKey"),
                )
            }

            val amountMinor = number(obligation, "amountMinor")
            val paidMinor = safeSum(settlements.filter { text(it, "obligationId") == obligationId }.map { number(it, "amountMinor") })
            var remainingMinor = if (text(obligation, "status") == "open") {
                safe(BigInteger.valueOf(amountMinor) - BigInteger.valueOf(paidMinor))
            } else 0L
            val cardId = nullableText(operation, "cardId")
            if (cardId != null && remainingMinor > 0) {
                val credit = projectedCredits[cardId] ?: 0L
                val applied = minOf(credit, remainingMinor)
                remainingMinor -= applied
                projectedCredits[cardId] = credit - applied
            }
            if (remainingMinor > 0 && text(operationAccount, "kind") == "cash") {
                val hasMultipleInstallments = obligations.count { text(it, "operationId") == operationId } > 1
                val title = if (hasMultipleInstallments) "$operationTitle · parcela $position" else operationTitle
                val plannedOn = text(obligation, "plannedOn")
                val paymentMethod = nullableText(operation, "paymentMethod")?.let { enumValue<PaymentMethod>(it) }
                records += fromCashAccount(
                    account = operationAccount,
                    id = "obligation:$obligationId",
                    title = title,
                    direction = direction,
                    amountMinor = remainingMinor,
                    nature = operationNature,
                    occurredOn = occurredOn,
                    expectedOn = expectedOn,
                    cashDate = plannedOn,
                    operationId = operationId,
                    obligationId = obligationId,
                    categoryId = categoryId,
                    projectId = projectId,
                    occurredTime = occurredTime,
                    cardId = cardId,
                    paymentMethod = paymentMethod,
                    recurrenceKey = nullableText(operation, "recurrenceKey"),
                )
            }
        }

        for (refund in refunds.filter { text(it, "destination") == "account" && text(it, "status") != "cancelled" }) {
            val original = operations[text(refund, "operationId")] ?: throw IllegalArgumentException("Compra original inexistente.")
            val accountId = nullableText(refund, "accountId") ?: throw IllegalArgumentException("Conta de reembolso inexistente.")
            val account = accounts[accountId] ?: throw IllegalArgumentException("Conta de reembolso inexistente.")
            if (text(account, "kind") != "cash") continue
            val status = text(refund, "status")
            val receivedOn = nullableText(refund, "receivedOn")
            val plannedOn = text(refund, "plannedOn")
            val nature = if (status == "received") Nature.REALIZED else Nature.COMMITMENT
            val cashDate = receivedOn ?: plannedOn
            val originalDirection = enumValue<Direction>(text(original, "direction"))
            val refundDirection = if (originalDirection == Direction.EXPENSE) Direction.INCOME else Direction.EXPENSE
            val originalTitle = text(original, "title")
            records += fromCashAccount(
                account = account,
                id = "refund:${text(refund, "id")}",
                title = "${if (originalDirection == Direction.EXPENSE) "Reembolso" else "Devolução"} · $originalTitle",
                direction = refundDirection,
                amountMinor = number(refund, "amountMinor"),
                nature = nature,
                occurredOn = receivedOn,
                expectedOn = plannedOn,
                cashDate = cashDate,
                operationId = text(original, "id"),
                categoryId = nullableText(original, "categoryId"),
                projectId = nullableText(original, "projectId"),
                flowKind = FlowKind.REFUND,
            )
        }

        for (transfer in rows(book, "transfers")) {
            val fromAccount = accounts[text(transfer, "fromAccountId")] ?: throw IllegalArgumentException("Conta de origem inexistente.")
            val toAccount = accounts[text(transfer, "toAccountId")] ?: throw IllegalArgumentException("Conta de destino inexistente.")
            val internal = text(fromAccount, "kind") == "cash" && text(toAccount, "kind") == "cash"
            val occurredOn = text(transfer, "occurredOn")
            val amountMinor = number(transfer, "amountMinor")
            val transferId = text(transfer, "id")
            if (text(fromAccount, "kind") == "cash") records += fromCashAccount(
                account = fromAccount, id = "transfer:$transferId:expense", title = "${if (internal) "Transferência" else "Movimentação de patrimônio"} · ${text(toAccount, "name")}",
                direction = Direction.EXPENSE, amountMinor = amountMinor, nature = Nature.REALIZED,
                occurredOn = occurredOn, expectedOn = null, cashDate = occurredOn, flowKind = if (internal) FlowKind.TRANSFER else FlowKind.INVESTMENT,
            )
            if (text(toAccount, "kind") == "cash") records += fromCashAccount(
                account = toAccount, id = "transfer:$transferId:income", title = "${if (internal) "Transferência" else "Movimentação de patrimônio"} · ${text(fromAccount, "name")}",
                direction = Direction.INCOME, amountMinor = amountMinor, nature = Nature.REALIZED,
                occurredOn = occurredOn, expectedOn = null, cashDate = occurredOn, flowKind = if (internal) FlowKind.TRANSFER else FlowKind.INVESTMENT,
            )
        }

        val assets = rows(book, "assets").associateBy { text(it, "id") }
        for (trade in rows(book, "trades")) {
            val account = accounts[text(trade, "accountId")] ?: throw IllegalArgumentException("Conta do investimento inexistente.")
            if (text(account, "kind") != "cash") continue
            val asset = assets[text(trade, "assetId")] ?: throw IllegalArgumentException("Ativo inexistente.")
            val kind = text(trade, "kind")
            val occurredOn = text(trade, "occurredOn")
            records += fromCashAccount(
                account = account,
                id = "trade:${text(trade, "id")}",
                title = "${if (kind == "buy") "Aporte" else "Resgate"} · ${text(asset, "name")}",
                direction = if (kind == "buy") Direction.EXPENSE else Direction.INCOME,
                amountMinor = number(trade, "amountMinor"),
                nature = Nature.REALIZED,
                occurredOn = occurredOn,
                expectedOn = null,
                cashDate = occurredOn,
                flowKind = FlowKind.INVESTMENT,
            )
        }

        val dividendRows = if (book.has("investmentDividends")) rows(book, "investmentDividends") else emptyList()
        for (dividend in dividendRows) {
            val account = accounts[text(dividend, "accountId")] ?: throw IllegalArgumentException("Conta do provento inexistente.")
            if (text(account, "kind") != "cash") continue
            val asset = assets[text(dividend, "assetId")] ?: throw IllegalArgumentException("Ativo do provento inexistente.")
            val receivedOn = text(dividend, "receivedOn")
            val expectedOn = nullableText(dividend, "expectedOn")
            val movement = fromCashAccount(
                account = account,
                id = "investment-dividend:${text(dividend, "id")}",
                title = "Provento recebido · ${text(asset, "name")}",
                direction = Direction.INCOME,
                amountMinor = number(dividend, "amountMinor"),
                nature = Nature.REALIZED,
                occurredOn = receivedOn,
                expectedOn = expectedOn,
                cashDate = receivedOn,
                flowKind = FlowKind.INVESTMENT_DIVIDEND,
            ).movement
            records += BookMovementRecord(movement, receivedOn, editable = false)
        }

        val receivedDates = dividendRows.mapNotNull { row -> nullableText(row, "expectedOn")?.let { "${text(row, "assetId")}:$it" } }.toSet()
        val tradeRows = rows(book, "trades")
        for (asset in assets.values) {
            val estimate = nullableNumber(asset, "estimatedDividendPerUnitMinor") ?: continue
            val period = nullableNumber(asset, "dividendPeriodMonths") ?: continue
            val first = nullableText(asset, "nextDividendOn") ?: continue
            var offset = 0L
            while (true) {
                val expectedOn = Recurrences.addMonths(first, offset, ShortMonthPolicy.LAST_DAY) ?: break
                if (expectedOn > through) break
                if ("${text(asset, "id")}:$expectedOn" !in receivedDates) {
                    val quantity = safeSum(tradeRows.filter {
                        text(it, "assetId") == text(asset, "id") && text(it, "occurredOn") <= expectedOn
                    }.map { row -> if (text(row, "kind") == "buy") number(row, "quantity") else -number(row, "quantity") })
                    if (quantity > 0) {
                        val amount = Exact.roundRatio(BigInteger.valueOf(estimate) * BigInteger.valueOf(quantity), BigInteger.valueOf(Exact.QUANTITY_SCALE))
                        if (amount > 0) {
                            val movement = Movement(
                                id = "investment-dividend-estimate:${text(asset, "id")}:$expectedOn",
                                title = "Provento estimado · ${text(asset, "name")}",
                                direction = Direction.INCOME,
                                moneyType = MoneyType.DIGITAL,
                                amountMinor = amount,
                                nature = Nature.FORECAST,
                                occurredOn = null,
                                expectedOn = expectedOn,
                                plannedSettlementOn = expectedOn,
                                settledOn = null,
                                flowKind = FlowKind.INVESTMENT_DIVIDEND,
                            )
                            Movements.validate(movement)
                            records += BookMovementRecord(movement, expectedOn, editable = false)
                        }
                    }
                }
                offset += period
            }
        }

        val movementRows = rows(book, "movements")
        val materializedKeys = (movementRows + rows(book, "operations")).mapNotNull { nullableText(it, "recurrenceKey") }.toSet()
        val exceptions = rows(book, "recurrenceExceptions").map(::parseRecurrenceException)
        for (row in rows(book, "recurrenceRules")) {
            val rule = parseRecurrenceRule(row)
            val ruleExceptions = exceptions.filter { it.ruleId == rule.id }
            val template = rule.simpleTemplate
            if (template != null) {
                val seriesThrough = if (includeAllSimpleForecasts) "9999-12-31" else through
                for (movement in Recurrences.simpleForecasts(rule, ruleExceptions, materializedKeys, seriesThrough)) {
                    records += BookMovementRecord(movement, displayDate(movement), editable = false)
                }
                continue
            }
            val account = accounts[requireNotNull(rule.accountId)] ?: throw IllegalArgumentException("Conta da série inexistente.")
            for (occurrence in Recurrences.expand(rule, ruleExceptions, "${book.getString("openingMonth")}-01", through)) {
                if (occurrence.key in materializedKeys) continue
                val rowRecord = fromCashAccount(
                    account = account,
                    id = "recurrence:${occurrence.key}",
                    title = "${occurrence.title} · recorrência",
                    direction = rule.direction,
                    amountMinor = occurrence.amountMinor,
                    nature = if (rule.contractual) Nature.COMMITMENT else Nature.FORECAST,
                    occurredOn = null,
                    expectedOn = occurrence.date,
                    cashDate = occurrence.date,
                    categoryId = rule.categoryId,
                    projectId = rule.projectId,
                )
                records += rowRecord.copy(movement = rowRecord.movement.copy(recurrenceKey = occurrence.key))
            }
        }

        return records
    }

    private fun cardCreditMinor(refunds: List<JSONObject>, settlements: List<JSONObject>, cardId: String): Long {
        val received = refunds.filter {
            text(it, "destination") == "card" && nullableText(it, "cardId") == cardId && text(it, "status") == "received"
        }
        val ids = received.map { text(it, "id") }.toSet()
        val credits = received.map { number(it, "amountMinor") }
        val used = settlements.filter { nullableText(it, "creditRefundId") in ids }.map { -number(it, "amountMinor") }
        return safeSum(credits + used)
    }

    private fun fromCashAccount(
        account: JSONObject,
        id: String,
        title: String,
        direction: Direction,
        amountMinor: Long,
        nature: Nature,
        occurredOn: String?,
        expectedOn: String?,
        cashDate: String,
        operationId: String? = null,
        obligationId: String? = null,
        categoryId: String? = null,
        projectId: String? = null,
        occurredTime: String? = null,
        settledTime: String? = null,
        cardId: String? = null,
        paymentMethod: PaymentMethod? = null,
        flowKind: FlowKind? = null,
        recurrenceKey: String? = null,
    ): BookMovementRecord {
        val realized = nature == Nature.REALIZED
        val movement = Movement(
            id = id,
            title = title,
            direction = direction,
            moneyType = enumValue(text(account, "moneyType")),
            amountMinor = amountMinor,
            nature = nature,
            occurredOn = occurredOn,
            expectedOn = expectedOn,
            plannedSettlementOn = if (realized) null else cashDate,
            settledOn = if (realized) cashDate else null,
            occurredTime = occurredTime,
            settledTime = settledTime,
            cardId = cardId,
            projectId = projectId,
            paymentMethod = paymentMethod,
            flowKind = flowKind,
            displayOn = cashDate,
            accountId = text(account, "id"),
            categoryId = categoryId,
            recurrenceKey = recurrenceKey,
        )
        Movements.validate(movement)
        return BookMovementRecord(movement, cashDate, operationId, obligationId)
    }

    private fun parseMovement(row: JSONObject): Movement {
        fun nullable(field: String): String? = nullableText(row, field)
        val movement = Movement(
            id = text(row, "id"), title = text(row, "title"), currency = text(row, "currency"),
            direction = enumValue(text(row, "direction")), moneyType = enumValue(text(row, "moneyType")),
            amountMinor = number(row, "amountMinor"), nature = enumValue(text(row, "nature")),
            occurredOn = nullable("occurredOn"), expectedOn = nullable("expectedOn"),
            plannedSettlementOn = nullable("plannedSettlementOn"), settledOn = nullable("settledOn"),
            occurredTime = nullable("occurredTime"), settledTime = nullable("settledTime"),
            cardId = nullable("cardId"), projectId = nullable("projectId"),
            paymentMethod = nullable("paymentMethod")?.let { enumValue<PaymentMethod>(it) },
            flowKind = nullable("flowKind")?.let { enumValue<FlowKind>(it) }, displayOn = nullable("displayOn"),
            accountId = nullable("accountId"), categoryId = nullable("categoryId"), recurrenceKey = nullable("recurrenceKey"),
        )
        Movements.validate(movement)
        return movement
    }

    private fun parseRecurrenceRule(row: JSONObject): RecurrenceRule {
        val revisions = if (!row.has("revisions") || row.isNull("revisions")) emptyList() else {
            val values = row.getJSONArray("revisions")
            (0 until values.length()).map { index ->
                val revision = values.getJSONObject(index)
                RecurrenceRevision(number(revision, "fromPosition"), number(revision, "amountMinor"), text(revision, "title"))
            }
        }
        val templateRow = if (!row.has("simpleTemplate") || row.isNull("simpleTemplate")) null else row.getJSONObject("simpleTemplate")
        val rule = RecurrenceRule(
            id = text(row, "id"), title = text(row, "title"), version = number(row, "version"),
            kind = enumValue<RecurrenceKind>(text(row, "kind")), anchorOn = text(row, "anchorOn"),
            interval = number(row, "interval"), endOn = nullableText(row, "endOn"),
            count = nullableNumber(row, "count"), shortMonthPolicy = enumValue<ShortMonthPolicy>(text(row, "shortMonthPolicy")),
            canceledFrom = nullableText(row, "canceledFrom"), contractual = row.getBoolean("contractual"),
            amountMinor = number(row, "amountMinor"), direction = enumValue(text(row, "direction")),
            accountId = nullableText(row, "accountId"), categoryId = nullableText(row, "categoryId"),
            projectId = nullableText(row, "projectId"), lastCompletedOn = nullableText(row, "lastCompletedOn"),
            completedCount = number(row, "completedCount"), conditionNote = nullableText(row, "conditionNote"),
            simpleTemplate = templateRow?.let(::parseMovement), revisions = revisions,
        )
        Recurrences.validate(rule)
        return rule
    }

    private fun parseRecurrenceException(row: JSONObject): RecurrenceException = RecurrenceException(
        id = text(row, "id"), ruleId = text(row, "ruleId"), position = number(row, "position"),
        action = enumValue<ExceptionAction>(text(row, "action")), date = nullableText(row, "date"),
        amountMinor = nullableNumber(row, "amountMinor"), title = nullableText(row, "title"),
    )

    private fun displayDate(movement: Movement): String = movement.displayOn ?: movement.settledOn
        ?: movement.plannedSettlementOn ?: movement.expectedOn ?: movement.occurredOn
        ?: throw IllegalArgumentException("Movimentação sem data de exibição.")

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val array = book.getJSONArray(table)
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun text(row: JSONObject, field: String): String = row.get(field) as? String
        ?: throw IllegalArgumentException("Campo inválido: $field")

    private fun nullableText(row: JSONObject, field: String): String? =
        if (!row.has(field) || row.isNull(field)) null else text(row, field)

    private fun number(row: JSONObject, field: String): Long {
        val value = row.get(field) as? Number ?: throw IllegalArgumentException("Número inválido: $field")
        return try { BigDecimal(value.toString()).longValueExact() }
        catch (_: ArithmeticException) { throw IllegalArgumentException("Número inválido: $field") }
    }

    private fun nullableNumber(row: JSONObject, field: String): Long? =
        if (!row.has(field) || row.isNull(field)) null else number(row, field)

    private fun safeSum(values: Iterable<Long>): Long = safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })

    private fun safe(value: BigInteger): Long {
        require(value.abs() <= BigInteger.valueOf(9_007_199_254_740_991L)) { "O total excede o limite de precisão." }
        return value.toLong()
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String): T = try {
        java.lang.Enum.valueOf(T::class.java, value.replace('-', '_').uppercase(Locale.ROOT))
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("Opção inválida: $value")
    }
}
