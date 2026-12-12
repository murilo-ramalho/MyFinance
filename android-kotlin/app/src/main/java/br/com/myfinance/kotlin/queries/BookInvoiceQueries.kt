package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Dates
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.Movements
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

data class CardInvoiceObligation(val id: String, val dueOn: String, val remainingMinor: Long)
data class CardInvoiceCredit(val refundId: String, val availableMinor: Long)
data class CardInvoiceSummary(
    val cardId: String,
    val month: String,
    val obligations: List<CardInvoiceObligation>,
    val remainingMinor: Long,
    val creditMinor: Long,
    val payableMinor: Long,
)

/** Card invoice totals are derived from purchase obligations, credits, and linked settlements. */
object BookInvoiceQueries {
    fun summary(book: JSONObject, cardId: String, month: String, creditAvailableOn: String): CardInvoiceSummary {
        require(Dates.monthAtOffset(month, 0) == month) { "Mês de fatura inválido." }
        Movements.validateDate(creditAvailableOn)
        require(rows(book, "cards").any { it.optString("id") == cardId }) { "Cartão inexistente." }
        val operationIds = rows(book, "operations")
            .filter { nullableString(it, "cardId") == cardId }
            .mapTo(mutableSetOf()) { it.optString("id") }
        val obligations = rows(book, "obligations")
            .filter { it.optString("operationId") in operationIds && it.optString("dueOn").startsWith("$month-") }
            .map { row ->
                CardInvoiceObligation(
                    id = row.optString("id"),
                    dueOn = row.optString("dueOn"),
                    remainingMinor = remainingMinor(book, row),
                )
            }
            .sortedWith(compareBy<CardInvoiceObligation> { it.dueOn }.thenBy { it.id })
        val remaining = safeSum(obligations.map { it.remainingMinor })
        val credit = safeSum(availableCredits(book, cardId, creditAvailableOn).map { it.availableMinor })
        return CardInvoiceSummary(cardId, month, obligations, remaining, credit, maxOf(0L, safeSum(listOf(remaining, -credit))))
    }

    fun availableCredits(book: JSONObject, cardId: String, availableOn: String): List<CardInvoiceCredit> {
        Movements.validateDate(availableOn)
        return rows(book, "refunds")
            .filter {
                it.optString("destination") == "card" && nullableString(it, "cardId") == cardId
                    && it.optString("status") == "received"
                    && (nullableString(it, "receivedOn") ?: "9999-12-31") <= availableOn
            }
            .mapNotNull { refund ->
                val refundId = refund.optString("id")
                val used = safeSum(rows(book, "settlements")
                    .filter { nullableString(it, "creditRefundId") == refundId }
                    .map { integer(it, "amountMinor") })
                val available = Exact.safe(BigInteger.valueOf(integer(refund, "amountMinor")) - BigInteger.valueOf(used))
                if (available <= 0L) null else CardInvoiceCredit(refundId, available)
            }
    }

    fun remainingMinor(book: JSONObject, obligationId: String): Long {
        val obligation = rows(book, "obligations").firstOrNull { it.optString("id") == obligationId }
            ?: throw IllegalArgumentException("Obrigação inexistente.")
        return remainingMinor(book, obligation)
    }

    private fun remainingMinor(book: JSONObject, obligation: JSONObject): Long {
        if (obligation.optString("status") != "open") return 0L
        val paid = safeSum(rows(book, "settlements")
            .filter { it.optString("obligationId") == obligation.optString("id") }
            .map { integer(it, "amountMinor") })
        return Exact.safe(BigInteger.valueOf(integer(obligation, "amountMinor")) - BigInteger.valueOf(paid))
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val array = book.getJSONArray(table)
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun nullableString(row: JSONObject, key: String): String? =
        if (!row.has(key) || row.isNull(key)) null else row.getString(key)

    private fun integer(row: JSONObject, key: String): Long {
        val value = row.get(key) as? Number ?: throw IllegalArgumentException("Valor monetário inválido.")
        return try {
            BigDecimal(value.toString()).longValueExact().also { Exact.requireSafe(it) }
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("Valor monetário inválido.")
        }
    }

    private fun safeSum(values: Iterable<Long>): Long =
        Exact.safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })
}
