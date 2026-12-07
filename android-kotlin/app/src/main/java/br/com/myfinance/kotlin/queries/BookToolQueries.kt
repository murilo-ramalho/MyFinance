package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Exact
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

data class ToolCostRow(
    val id: String,
    val name: String,
    val operationId: String,
    val purchaseMinor: Long,
    val attributedMinor: Long,
    val residualMinor: Long,
    val uses: Long,
    val costPerUseMinor: Long?,
)

/** Exact tool cost query; zero uses has no defined per-use cost. */
object BookToolQueries {
    fun rows(book: JSONObject): List<ToolCostRow> {
        val operations = rows(book, "operations").associateBy { it.getString("id") }
        return rows(book, "tools").map { tool ->
            val operationId = tool.getString("operationId")
            val operation = operations[operationId] ?: throw IllegalArgumentException("Compra da ferramenta inexistente.")
            val purchase = operation.getLong("amountMinor")
            val attributed = tool.getLong("attributedMinor")
            val residual = tool.getLong("residualMinor")
            val uses = tool.getLong("uses")
            val numerator = BigInteger.valueOf(purchase) + BigInteger.valueOf(attributed) - BigInteger.valueOf(residual)
            ToolCostRow(
                id = tool.getString("id"),
                name = tool.getString("name"),
                operationId = operationId,
                purchaseMinor = purchase,
                attributedMinor = attributed,
                residualMinor = residual,
                uses = uses,
                costPerUseMinor = if (uses == 0L) null else Exact.roundRatio(numerator, BigInteger.valueOf(uses)),
            )
        }
    }

    private fun rows(book: JSONObject, name: String): List<JSONObject> {
        val values: JSONArray = book.getJSONArray(name)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }
}
