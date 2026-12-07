package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Exact
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

data class InvestmentAssetPositionRow(
    val id: String,
    val name: String,
    val marketUnitPriceMinor: Long,
    val valuedOn: String,
    val quantity: Long,
    val costMinor: Long,
    val marketMinor: Long,
    val realizedGainMinor: Long,
    val unrealizedGainMinor: Long,
)

/** Manual asset valuations and trades, kept separate from cash income and expenses. */
object BookInvestmentQueries {
    fun positions(book: JSONObject): List<InvestmentAssetPositionRow> = rows(book, "assets")
        .map { asset -> position(book, asset) }
        .sortedBy { it.name.lowercase() }

    fun position(book: JSONObject, assetId: String): InvestmentAssetPositionRow {
        val asset = rows(book, "assets").firstOrNull { it.optString("id") == assetId }
            ?: throw IllegalArgumentException("Ativo inexistente.")
        return position(book, asset)
    }

    /** Position available immediately before a trade in the book's stable trade order. */
    fun positionBeforeTrade(
        book: JSONObject,
        assetId: String,
        kind: String,
        occurredOn: String,
        tradeId: String,
    ): Pair<Long, Long> {
        require(kind == "buy" || kind == "sell") { "Tipo de investimento inválido." }
        val existing = rows(book, "trades").filter { it.optString("assetId") == assetId }
        val prior = existing.filter { row ->
            val dateOrder = row.getString("occurredOn").compareTo(occurredOn)
            if (dateOrder != 0) dateOrder < 0 else {
                val rowKind = row.getString("kind")
                val kindOrder = (if (rowKind == "buy") 0 else 1).compareTo(if (kind == "buy") 0 else 1)
                if (kindOrder != 0) kindOrder < 0 else row.getString("id") < tradeId
            }
        }
        val quantity = sum(prior.map { row ->
            val amount = number(row, "quantity")
            if (row.optString("kind") == "buy") amount else -amount
        })
        val cost = sum(prior.map { row ->
            if (row.optString("kind") == "buy") number(row, "amountMinor") else -number(row, "costBasisMinor")
        })
        return quantity to cost
    }

    private fun position(book: JSONObject, asset: JSONObject): InvestmentAssetPositionRow {
        val id = asset.getString("id")
        val trades = rows(book, "trades").filter { it.optString("assetId") == id }
        val quantity = sum(trades.map { row ->
            val amount = number(row, "quantity")
            if (row.optString("kind") == "buy") amount else -amount
        })
        val cost = sum(trades.map { row ->
            if (row.optString("kind") == "buy") number(row, "amountMinor") else -number(row, "costBasisMinor")
        })
        val realized = sum(trades.filter { it.optString("kind") == "sell" }.map { row ->
            Exact.safe(BigInteger.valueOf(number(row, "amountMinor")) - BigInteger.valueOf(number(row, "costBasisMinor")))
        })
        val marketUnitPrice = number(asset, "marketUnitPriceMinor")
        val market = Exact.roundRatio(
            BigInteger.valueOf(quantity) * BigInteger.valueOf(marketUnitPrice),
            BigInteger.valueOf(Exact.QUANTITY_SCALE),
        )
        val unrealized = Exact.safe(BigInteger.valueOf(market) - BigInteger.valueOf(cost))
        return InvestmentAssetPositionRow(
            id = id,
            name = asset.getString("name"),
            marketUnitPriceMinor = marketUnitPrice,
            valuedOn = asset.getString("valuedOn"),
            quantity = quantity,
            costMinor = cost,
            marketMinor = market,
            realizedGainMinor = realized,
            unrealizedGainMinor = unrealized,
        )
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun number(row: JSONObject, field: String): Long = try {
        BigDecimal((row.get(field) as Number).toString()).longValueExact().also(Exact::requireSafe)
    } catch (_: Exception) {
        throw IllegalArgumentException("Valor de investimento inválido.")
    }

    private fun sum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { total, value ->
        total + BigInteger.valueOf(value)
    })
}
