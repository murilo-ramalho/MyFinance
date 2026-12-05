package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Exact
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

data class StockPositionRow(
    val id: String,
    val name: String,
    val unit: String,
    val quantity: Long,
    val purchasedMinor: Long,
    val consumedQuantity: Long,
    val lostQuantity: Long,
)

/** Exact stock positions derived from purchases, consumption and loss events. */
object BookStockQueries {
    fun positions(book: JSONObject): List<StockPositionRow> {
        val lots = rows(book, "stockLots").groupBy { it.getString("itemId") }
        val uses = rows(book, "stockUses").groupBy { it.getString("itemId") }
        return rows(book, "stockItems").map { item ->
            val itemLots = lots[item.getString("id")].orEmpty()
            val itemUses = uses[item.getString("id")].orEmpty()
            val acquired = sum(itemLots.map { number(it, "quantity") })
            val consumed = sum(itemUses.filter { it.getString("kind") == "consumption" }.map { number(it, "quantity") })
            val lost = sum(itemUses.filter { it.getString("kind") == "loss" }.map { number(it, "quantity") })
            StockPositionRow(
                id = item.getString("id"),
                name = item.getString("name"),
                unit = item.getString("unit"),
                quantity = Exact.safe(BigInteger.valueOf(acquired) - BigInteger.valueOf(sum(itemUses.map { number(it, "quantity") }))),
                purchasedMinor = sum(itemLots.map { number(it, "costMinor") }),
                consumedQuantity = consumed,
                lostQuantity = lost,
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun number(row: JSONObject, field: String): Long = try {
        BigDecimal((row.get(field) as Number).toString()).longValueExact().also(Exact::requireSafe)
    } catch (_: Exception) { throw IllegalArgumentException("Quantidade ou custo de estoque inválido.") }

    private fun sum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })
}
