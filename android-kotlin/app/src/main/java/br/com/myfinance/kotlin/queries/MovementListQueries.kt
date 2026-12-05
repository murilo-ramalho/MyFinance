package br.com.myfinance.kotlin.queries

import org.json.JSONObject

data class MovementListRow(
    val movement: br.com.myfinance.domain.Movement,
    val displayDate: String,
    val operationId: String?,
    val obligationId: String?,
    val editable: Boolean,
)

/** Read-only month selector over raw movements and derived financial cash flows. */
object MovementListQueries {
    fun totalCount(book: JSONObject): Int = BookMovementQueries.cashFlows(book).size

    fun forMonth(book: JSONObject, month: String): List<MovementListRow> {
        require(MONTH_PATTERN.matches(month) && month.substring(0, 4) != "0000")
        return BookMovementQueries.cashFlows(book)
            .filter { it.displayDate.substring(0, 7) == month }
            .sortedWith(compareByDescending<BookMovementRecord> { it.displayDate }.thenBy { it.movement.id })
            .map { MovementListRow(it.movement, it.displayDate, it.operationId, it.obligationId, it.editable) }
    }

    private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
}
