package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Exact
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

data class ProductionSummaryRow(
    val salesMinor: Long,
    val refundedSalesMinor: Long,
    val informedCostMinor: Long,
    val grossResultMinor: Long,
)

/** User-entered production costs summarize project values; they never create cash events. */
object BookProductionQueries {
    fun summary(book: JSONObject, projectId: String): ProductionSummaryRow {
        require(rows(book, "projects").any { it.optString("id") == projectId }) { "Projeto inexistente." }
        val projectSales = rows(book, "operations").filter { operation ->
            operation.optString("direction") == "income"
                && operation.optString("projectId") == projectId
                && !operation.isNull("occurredOn")
        }
        val sales = sumMinor(
            rows(book, "movements").asSequence().filter { movement ->
                movement.optString("direction") == "income"
                    && movement.optString("nature") == "realized"
                    && movement.optString("projectId") == projectId
                    && movement.optString("flowKind") !in EXCLUDED_FLOWS
            }.map { number(it, "amountMinor") }
                .plus(projectSales.asSequence().map { number(it, "amountMinor") }),
        )
        val projectSaleIds = projectSales.mapTo(mutableSetOf()) { it.optString("id") }
        val refundedSales = sumMinor(rows(book, "refunds").asSequence().filter { refund ->
            refund.optString("status") == "received" && projectSaleIds.contains(refund.optString("operationId"))
        }.map { number(it, "amountMinor") })
        val informedCosts = sumMinor(rows(book, "productionCosts").asSequence().filter { cost ->
            cost.optString("projectId") == projectId
        }.map { number(it, "amountMinor") })
        val result = Exact.safe(
            BigInteger.valueOf(sales) - BigInteger.valueOf(refundedSales) - BigInteger.valueOf(informedCosts),
        )
        return ProductionSummaryRow(sales, refundedSales, informedCosts, result)
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun number(row: JSONObject, field: String): Long = try {
        BigDecimal((row.get(field) as Number).toString()).longValueExact().also(Exact::requireSafe)
    } catch (_: Exception) {
        throw IllegalArgumentException("Valor de produção inválido.")
    }

    private fun sumMinor(values: Sequence<Long>): Long = Exact.safe(
        values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) },
    )

    private val EXCLUDED_FLOWS = setOf("investment", "investment-dividend", "transfer", "refund")
}
