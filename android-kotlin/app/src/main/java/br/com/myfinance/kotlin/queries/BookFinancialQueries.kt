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

/** Read-only cash summaries over the same derived stream used by the movement list. */
object BookFinancialQueries {
    fun historicalMonthSummary(book: JSONObject, month: String): MonthSummary? {
        val openingMonth = book.getString("openingMonth")
        Dates.monthAtOffset(openingMonth, 0)
        Dates.monthAtOffset(month, 0)
        if (month < openingMonth) return null
        val cashFlows = BookMovementQueries.cashFlows(book).map { it.movement }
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
        val cashFlows = BookMovementQueries.cashFlows(book).map { it.movement }
        return Movements.projectCashMonths(
            cashFlows,
            BookMovementQueries.baselineMovements(book),
            CashOpening(openingMonth, openingCash(book)),
            asOf,
            through,
        )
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
        for (record in BookMovementQueries.cashFlows(book).map { it.movement }) {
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
        val unassigned = BookMovementQueries.cashFlows(book).map { it.movement }.filter { record ->
            record.accountId == null && record.flowKind != FlowKind.INVESTMENT
                && record.flowKind != FlowKind.TRANSFER
                && record.nature == Nature.REALIZED
                && record.settledOn != null && record.settledOn <= asOf
        }.map { signed(it.direction, it.amountMinor) }
        return safeSum(listOf(assigned) + unassigned)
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

    private fun signed(direction: Direction, amountMinor: Long): Long =
        if (direction == Direction.INCOME) amountMinor else -amountMinor

    private fun safeSum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })

    private fun sum(left: Long, right: Long): Long = Exact.safe(BigInteger.valueOf(left) + BigInteger.valueOf(right))
}
