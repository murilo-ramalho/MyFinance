package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Exact
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

data class BudgetSummaryRow(
    val id: String,
    val categoryId: String,
    val month: String,
    val baselineMinor: Long,
    val plannedMinor: Long,
    val spentMinor: Long,
    val deviationMinor: Long,
    val deviationBasisPoints: Long?,
)

/** Monthly budget views derive actual spending from dated facts; a budget itself never creates cash flow. */
object BookBudgetQueries {
    fun summaries(book: JSONObject): Map<String, BudgetSummaryRow> = rows(book, "budgets").associate { budget ->
        val id = budget.getString("id")
        id to summary(book, budget)
    }

    fun summary(book: JSONObject, budgetId: String): BudgetSummaryRow {
        val budget = rows(book, "budgets").firstOrNull { it.optString("id") == budgetId }
            ?: throw IllegalArgumentException("Orçamento inexistente.")
        return summary(book, budget)
    }

    private fun summary(book: JSONObject, budget: JSONObject): BudgetSummaryRow {
        val id = budget.getString("id")
        val categoryId = budget.getString("categoryId")
        val month = budget.getString("month")
        val planned = number(budget, "amountMinor")
        val baseline = number(budget, "baselineMinor")
        val movementSpend = rows(book, "movements").asSequence().filter { movement ->
            movement.optString("nature") == "realized"
                && movement.optString("direction") == "expense"
                && movement.optString("categoryId") == categoryId
                && !movement.isNull("occurredOn")
                && movement.optString("occurredOn").startsWith("$month-")
                && movement.optString("flowKind") !in EXCLUDED_FLOWS
        }.map { number(it, "amountMinor") }
        val operationSpend = rows(book, "operations").asSequence().filter { operation ->
            operation.optString("direction") == "expense"
                && operation.optString("categoryId") == categoryId
                && !operation.isNull("occurredOn")
                && operation.optString("occurredOn").startsWith("$month-")
        }.map { number(it, "amountMinor") }
        val spent = Exact.safe((movementSpend + operationSpend).fold(BigInteger.ZERO) { total, amount ->
            total + BigInteger.valueOf(amount)
        })
        val deviation = Exact.safe(BigInteger.valueOf(spent) - BigInteger.valueOf(planned))
        val basisPoints = if (planned == 0L) null else Exact.roundRatio(
            BigInteger.valueOf(deviation) * BASIS_POINTS,
            BigInteger.valueOf(planned),
        )
        return BudgetSummaryRow(id, categoryId, month, baseline, planned, spent, deviation, basisPoints)
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun number(row: JSONObject, field: String): Long = try {
        BigDecimal((row.get(field) as Number).toString()).longValueExact().also(Exact::requireSafe)
    } catch (_: Exception) {
        throw IllegalArgumentException("Valor de orçamento ou despesa inválido.")
    }

    private val BASIS_POINTS = BigInteger.valueOf(10_000)
    private val EXCLUDED_FLOWS = setOf("transfer", "investment", "refund")
}
