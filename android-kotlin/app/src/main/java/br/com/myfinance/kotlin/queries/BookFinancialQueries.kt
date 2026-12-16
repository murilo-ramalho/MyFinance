package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.CashOpening
import br.com.myfinance.domain.Dates
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.MonthSummary
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.OpeningCash
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.time.YearMonth

data class FinancialPositionSummary(
    val cashMinor: Long,
    val investmentMinor: Long,
    val debtMinor: Long,
    val receivableMinor: Long,
    val cardCreditsMinor: Long,
    val netMinor: Long,
)

/** Read-only cash summaries over the same derived stream used by the movement list. */
object BookFinancialQueries {
    /** Annual external income projection over the persisted cash stream; investment flows stay separate. */
    fun projectAnnualIncome(book: JSONObject, asOf: String): Long {
        Movements.validateDate(asOf)
        val yearText = asOf.substring(0, 4)
        val year = yearText.toInt()
        val through = "$yearText-12-31"
        val records = BookMovementQueries.cashFlows(book, through).map { it.movement }
        return Movements.projectAnnualIncome(records, year, asOf)
    }

    fun historicalMonthSummary(book: JSONObject, month: String): MonthSummary? {
        val openingMonth = book.getString("openingMonth")
        Dates.monthAtOffset(openingMonth, 0)
        Dates.monthAtOffset(month, 0)
        if (month < openingMonth) return null
        val cashFlows = BookMovementQueries.cashFlows(book, YearMonth.parse(month).atEndOfMonth().toString()).map { it.movement }
        val realized = cashFlows.filter { it.nature == br.com.myfinance.domain.Nature.REALIZED }
        val monthOpening = Movements.openingCashForMonth(
            realized,
            BookMovementQueries.baselineMovements(book),
            CashOpening(openingMonth, openingCash(book)),
            month,
        )
        return Movements.summarizeMonth(realized, month, sum(monthOpening.digital, monthOpening.physical))
    }

    fun projectCashMonths(book: JSONObject, asOf: String, through: String): List<MonthSummary> {
        val openingMonth = book.getString("openingMonth")
        Dates.monthAtOffset(openingMonth, 0)
        Dates.monthAtOffset(through, 0)
        val throughDate = YearMonth.parse(through).atEndOfMonth().toString()
        val cashFlows = BookMovementQueries.cashFlows(book, throughDate).map { it.movement }
        return Movements.projectCashMonths(
            cashFlows,
            BookMovementQueries.baselineMovements(book),
            CashOpening(openingMonth, openingCash(book)),
            asOf,
            through,
        )
    }

    /** Mirrors the reference store guard before a book revision is committed. */
    fun assertSafeAmounts(book: JSONObject, asOf: String) {
        Movements.validateDate(asOf)
        val openingMonth = book.getString("openingMonth")
        Dates.monthAtOffset(openingMonth, 0)
        val throughMonth = Dates.monthAtOffset(asOf.substring(0, 7), 1)
        val through = YearMonth.parse(throughMonth).atEndOfMonth().toString()
        val records = BookMovementQueries.cashFlows(book, through, includeAllSimpleForecasts = true).map { it.movement }
        val opening = Movements.openingCashForMonth(
            records,
            BookMovementQueries.baselineMovements(book),
            CashOpening(openingMonth, openingCash(book)),
            openingMonth,
        )
        var balance = sum(opening.digital, opening.physical)
        val daily = sortedMapOf<String, BigInteger>()
        val monthly = mutableMapOf<Pair<String, Direction>, BigInteger>()
        for (record in records) {
            val date = Movements.cashDate(record) ?: continue
            if (date.substring(0, 7) < openingMonth) continue
            val signed = BigInteger.valueOf(record.amountMinor)
                .multiply(if (record.direction == Direction.INCOME) BigInteger.ONE else BigInteger.valueOf(-1))
            daily[date] = (daily[date] ?: BigInteger.ZERO).add(signed)
            if (record.flowKind != FlowKind.TRANSFER) {
                val key = date.substring(0, 7) to record.direction
                val total = (monthly[key] ?: BigInteger.ZERO).add(BigInteger.valueOf(record.amountMinor))
                Exact.safe(total)
                monthly[key] = total
            }
        }
        for (flow in daily.values) {
            balance = Exact.safe(BigInteger.valueOf(balance).add(flow))
        }
        financialPosition(book, asOf)
    }

    /** Current realized balance for a cash account, including corrections before its opening date. */
    fun cashAccountBalance(book: JSONObject, accountId: String, asOf: String): Long {
        Movements.validateDate(asOf)
        val accounts = rows(book, "accounts")
        val account = accounts.firstOrNull { it.optString("id") == accountId }
            ?: throw IllegalArgumentException("Conta inexistente.")
        require(account.optString("kind") == "cash") { "A conta selecionada não é de caixa." }
        val openingOn = account.getString("openingOn")
        Movements.validateDate(openingOn)
        require(asOf >= openingOn) { "Não há abertura conhecida para essa data." }
        val values = mutableListOf(accountLong(account, "openingMinor"))
        for (record in BookMovementQueries.cashFlows(book, asOf).map { it.movement }) {
            if (record.accountId == accountId && record.nature == Nature.REALIZED
                && record.settledOn != null && record.settledOn <= asOf) {
                values += signed(record.direction, record.amountMinor)
            }
        }
        val firstCashAccountByType = accounts.firstOrNull { it.optString("kind") == "cash" && it.optString("moneyType") == account.optString("moneyType") }
            ?.optString("id")
        for (baseline in BookMovementQueries.baselineMovements(book)) {
            val baselineAccountId = baseline.accountId ?: firstCashAccountByType
            if (baselineAccountId == accountId && baseline.nature == Nature.REALIZED
                && baseline.settledOn != null && baseline.settledOn < openingOn) {
                values += signed(baseline.direction, baseline.amountMinor).let { -it }
            }
        }
        return safeSum(values)
    }

    /** Consolidated realized cash; transfers and investment flows are excluded from unassigned movements. */
    fun cashPosition(book: JSONObject, asOf: String): Long {
        Movements.validateDate(asOf)
        val accounts = rows(book, "accounts").filter { it.optString("kind") == "cash" }
        val assigned = safeSum(accounts.map { cashAccountBalance(book, it.getString("id"), asOf) })
        val unassigned = BookMovementQueries.cashFlows(book, asOf).map { it.movement }.filter { record ->
            record.accountId == null && record.flowKind != FlowKind.INVESTMENT
                && record.flowKind != FlowKind.INVESTMENT_DIVIDEND
                && record.flowKind != FlowKind.TRANSFER
                && record.nature == Nature.REALIZED
                && record.settledOn != null && record.settledOn <= asOf
        }.map { signed(it.direction, it.amountMinor) }
        return safeSum(listOf(assigned) + unassigned)
    }

    /** Current balance of a brokerage or other investment account, including its internal transfers and trades. */
    fun investmentAccountBalance(book: JSONObject, accountId: String, asOf: String): Long {
        Movements.validateDate(asOf)
        val account = rows(book, "accounts").firstOrNull { it.optString("id") == accountId }
            ?: throw IllegalArgumentException("Conta inexistente.")
        require(account.optString("kind") == "investment") { "A conta selecionada não é de investimento." }
        val openingOn = account.getString("openingOn")
        Movements.validateDate(openingOn)
        require(asOf >= openingOn) { "Não há abertura conhecida para essa data." }
        val values = mutableListOf(accountLong(account, "openingMinor"))
        for (transfer in rows(book, "transfers")) {
            if (transfer.getString("occurredOn") > asOf) continue
            if (transfer.optString("fromAccountId") == accountId) values += -number(transfer, "amountMinor")
            if (transfer.optString("toAccountId") == accountId) values += number(transfer, "amountMinor")
        }
        for (trade in rows(book, "trades")) {
            if (trade.optString("accountId") != accountId || trade.getString("occurredOn") > asOf) continue
            val amount = number(trade, "amountMinor")
            values += if (trade.optString("kind") == "buy") -amount else amount
        }
        return safeSum(values)
    }

    /** Financial net worth keeps brokerage balances, marked assets, receivables and card credits distinct. */
    fun financialPosition(book: JSONObject, asOf: String): FinancialPositionSummary {
        Movements.validateDate(asOf)
        val cash = cashPosition(book, asOf)
        val investmentAccounts = rows(book, "accounts").filter { it.optString("kind") == "investment" }
            .map { investmentAccountBalance(book, it.getString("id"), asOf) }
        val assets = BookInvestmentQueries.positions(book).map { it.marketMinor }
        val investments = safeSum(investmentAccounts + assets)

        val commitments = rows(book, "operations").filter { it.optString("nature") == "commitment" }
            .associateBy { it.getString("id") }
        val settlementsByObligation = rows(book, "settlements").groupBy { it.getString("obligationId") }
        fun remaining(obligation: JSONObject): Long {
            if (obligation.optString("status") != "open") return 0L
            val paid = safeSum(settlementsByObligation[obligation.getString("id")].orEmpty().map { number(it, "amountMinor") })
            return Exact.safe(BigInteger.valueOf(number(obligation, "amountMinor")) - BigInteger.valueOf(paid))
        }
        val obligations = rows(book, "obligations")
        val debtValues = obligations.mapNotNull { obligation ->
            val operation = commitments[obligation.optString("operationId")]
            if (operation?.optString("direction") == "expense") remaining(obligation) else null
        } + rows(book, "movements").filter {
            it.optString("nature") == "commitment" && it.optString("direction") == "expense"
        }.map { number(it, "amountMinor") }
        val debt = safeSum(debtValues)
        val receivables = safeSum(obligations.mapNotNull { obligation ->
            val operation = commitments[obligation.optString("operationId")]
            if (operation?.optString("direction") == "income" && !operation.isNull("occurredOn")) remaining(obligation) else null
        })
        val cardCredits = safeSum(rows(book, "cards").map { card ->
            val cardId = card.getString("id")
            val received = rows(book, "refunds").filter {
                it.optString("destination") == "card" && nullableText(it, "cardId") == cardId
                    && it.optString("status") == "received"
            }
            val refundIds = received.map { it.getString("id") }.toSet()
            val credits = received.map { number(it, "amountMinor") }
            val used = rows(book, "settlements").filter { row ->
                nullableText(row, "creditRefundId")?.let(refundIds::contains) == true
            }
                .map { -number(it, "amountMinor") }
            safeSum(credits + used)
        })
        val net = safeSum(listOf(cash, investments, receivables, cardCredits, -debt))
        return FinancialPositionSummary(cash, investments, debt, receivables, cardCredits, net)
    }

    private fun openingCash(book: JSONObject): OpeningCash {
        val accounts = book.getJSONArray("accounts")
        var digital = BigInteger.ZERO
        var physical = BigInteger.ZERO
        for (index in 0 until accounts.length()) {
            val account = accounts.getJSONObject(index)
            if (account.optString("kind") != "cash") continue
            val openingMinor = account.getLong("openingMinor")
            try { Exact.requireSafe(openingMinor) } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Saldo inicial da conta inválido.")
            }
            val value = BigInteger.valueOf(openingMinor)
            when (account.optString("moneyType")) {
                "digital" -> digital += value
                "physical" -> physical += value
                else -> throw IllegalArgumentException("Tipo de dinheiro inválido.")
            }
        }
        return OpeningCash(Exact.safe(digital), Exact.safe(physical))
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun accountLong(account: JSONObject, field: String): Long {
        val value = account.get(field) as? Number ?: throw IllegalArgumentException("Saldo inicial inválido.")
        return try { BigDecimal(value.toString()).longValueExact().also { Exact.requireSafe(it) } }
        catch (_: Exception) { throw IllegalArgumentException("Saldo inicial inválido.") }
    }

    private fun number(row: JSONObject, field: String): Long = try {
        BigDecimal((row.get(field) as Number).toString()).longValueExact().also(Exact::requireSafe)
    } catch (_: Exception) { throw IllegalArgumentException("Valor financeiro inválido.") }

    private fun nullableText(row: JSONObject, field: String): String? =
        if (!row.has(field) || row.isNull(field)) null else row.getString(field)

    private fun signed(direction: Direction, amountMinor: Long): Long =
        if (direction == Direction.INCOME) amountMinor else -amountMinor

    private fun safeSum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })

    private fun sum(left: Long, right: Long): Long = Exact.safe(BigInteger.valueOf(left) + BigInteger.valueOf(right))
}
