package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

data class OpenObligationRow(
    val operationId: String,
    val operationTitle: String,
    val direction: Direction,
    val obligationId: String,
    val position: Int,
    val installmentCount: Int,
    val dueOn: String,
    val plannedOn: String,
    val amountMinor: Long,
    val paidMinor: Long,
    val remainingMinor: Long,
    val accountId: String,
)

/** Read-only operation and settlement projection for the Compose organizer. */
object BookOperationQueries {
    fun openObligations(book: JSONObject): List<OpenObligationRow> {
        val operations = rows(book, "operations").associateBy { it.getString("id") }
        val obligations = rows(book, "obligations")
        val settlementsByObligation = rows(book, "settlements").groupBy { it.getString("obligationId") }
        val installmentCounts = obligations.groupingBy { it.getString("operationId") }.eachCount()

        return obligations.mapNotNull { obligation ->
            if (obligation.optString("status") != "open") return@mapNotNull null
            val operationId = obligation.getString("operationId")
            val operation = operations[operationId] ?: throw IllegalArgumentException("Operação da obrigação inexistente.")
            val paid = settlementsByObligation[obligation.getString("id")].orEmpty().fold(BigInteger.ZERO) { total, settlement ->
                total + BigInteger.valueOf(settlement.getLong("amountMinor"))
            }
            val amount = BigInteger.valueOf(obligation.getLong("amountMinor"))
            val remaining = amount - paid
            require(remaining.signum() >= 0) { "A soma dos pagamentos excede a obrigação." }
            if (remaining.signum() == 0) return@mapNotNull null

            OpenObligationRow(
                operationId = operationId,
                operationTitle = operation.getString("title"),
                direction = Direction.valueOf(operation.getString("direction").uppercase()),
                obligationId = obligation.getString("id"),
                position = obligation.getInt("position"),
                installmentCount = installmentCounts[operationId] ?: 1,
                dueOn = obligation.getString("dueOn"),
                plannedOn = obligation.getString("plannedOn"),
                amountMinor = obligation.getLong("amountMinor"),
                paidMinor = Exact.safe(paid),
                remainingMinor = Exact.safe(remaining),
                accountId = operation.getString("accountId"),
            )
        }.sortedWith(compareBy<OpenObligationRow> { it.dueOn }.thenBy { it.operationTitle }.thenBy { it.position })
    }

    private fun rows(book: JSONObject, key: String): List<JSONObject> {
        val values: JSONArray = book.getJSONArray(key)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }
}
