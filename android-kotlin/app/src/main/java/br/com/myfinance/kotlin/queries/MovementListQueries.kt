package br.com.myfinance.kotlin.queries

import org.json.JSONArray
import org.json.JSONObject
import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.Nature
import java.time.YearMonth
import java.util.Locale

data class MovementListRow(
    val movement: br.com.myfinance.domain.Movement,
    val displayDate: String,
    val operationId: String?,
    val obligationId: String?,
    val editable: Boolean,
    val searchableText: String = movement.title,
    val source: MovementListSource = MovementListSource.MOVEMENT,
    val eventClass: MovementListClass = MovementListClass.EXTERNAL,
)

enum class MovementListOrder { NEWEST_FIRST, OLDEST_FIRST }

enum class MovementListSource {
    MOVEMENT,
    OBLIGATION,
    PAYMENT,
    REFUND,
    TRANSFER,
    INVESTMENT,
    RECURRENCE,
}

enum class MovementListClass { EXTERNAL, TRANSFER, INVESTMENT, REFUND }

sealed class MovementListSelection {
    object All : MovementListSelection()
    object Missing : MovementListSelection()
    data class Id(val value: String) : MovementListSelection()
}

data class MovementListFilter(
    val direction: Direction? = null,
    val nature: Nature? = null,
    val search: String = "",
    val order: MovementListOrder = MovementListOrder.NEWEST_FIRST,
    val periodFrom: String? = null,
    val periodTo: String? = null,
    val account: MovementListSelection = MovementListSelection.All,
    val card: MovementListSelection = MovementListSelection.All,
    val category: MovementListSelection = MovementListSelection.All,
    val project: MovementListSelection = MovementListSelection.All,
    val source: MovementListSource? = null,
    val eventClass: MovementListClass? = null,
) {
    fun activeCount(): Int = listOf(
        direction != null,
        nature != null,
        search.isNotBlank(),
        order != MovementListOrder.NEWEST_FIRST,
        periodFrom != null || periodTo != null,
        account != MovementListSelection.All,
        card != MovementListSelection.All,
        category != MovementListSelection.All,
        project != MovementListSelection.All,
        source != null,
        eventClass != null,
    ).count { it }
}

/** Read-only filters over stored movements and derived financial cash flows. */
object MovementListQueries {
    fun totalCount(book: JSONObject, through: String): Int = BookMovementQueries.cashFlows(book, through).size

    fun forMonth(book: JSONObject, month: String): List<MovementListRow> {
        require(MONTH_PATTERN.matches(month) && month.substring(0, 4) != "0000")
        val range = YearMonth.parse(month)
        return forDateRange(book, range.atDay(1).toString(), range.atEndOfMonth().toString())
    }

    /** The range is inclusive and uses the same effective/expected date displayed by the list. */
    fun forDateRange(book: JSONObject, from: String, through: String): List<MovementListRow> {
        Movements.validateDate(from)
        Movements.validateDate(through)
        require(from <= through) { "A data inicial deve ser anterior ou igual à data final." }
        if (through < "${book.getString("openingMonth")}-01") return emptyList()

        val movementDescriptions = rows(book, "movements").associate { it.getString("id") to description(it) }
        val operationDescriptions = rows(book, "operations").associate { it.getString("id") to description(it) }
        return BookMovementQueries.cashFlows(book, through)
            .asSequence()
            .filter { it.displayDate >= from && it.displayDate <= through }
            .map { record ->
                val movement = record.movement
                val source = sourceOf(movement.id, movement.recurrenceKey)
                val descriptions = listOfNotNull(
                    movementDescriptions[movement.id],
                    record.operationId?.let(operationDescriptions::get),
                ).filter(String::isNotBlank)
                MovementListRow(
                    movement = movement,
                    displayDate = record.displayDate,
                    operationId = record.operationId,
                    obligationId = record.obligationId,
                    editable = record.editable,
                    searchableText = (listOf(movement.title) + descriptions).joinToString(" "),
                    source = source,
                    eventClass = eventClassOf(movement.flowKind),
                )
            }
            .sortedWith(compareByDescending<MovementListRow> { it.displayDate }.thenBy { it.movement.id })
            .toList()
    }

    fun applyFilters(rows: List<MovementListRow>, filter: MovementListFilter): List<MovementListRow> {
        require((filter.periodFrom == null) == (filter.periodTo == null)) { "Informe as duas datas do intervalo." }
        val from = filter.periodFrom
        val through = filter.periodTo
        if (from != null && through != null) {
            Movements.validateDate(from)
            Movements.validateDate(through)
            require(from <= through) { "A data inicial deve ser anterior ou igual à data final." }
        }

        val query = filter.search.trim().lowercase(Locale.ROOT)
        val matching = rows.asSequence().filter { row ->
            val movement = row.movement
            (filter.direction == null || movement.direction == filter.direction) &&
                (filter.nature == null || movement.nature == filter.nature) &&
                (query.isEmpty() || row.searchableText.lowercase(Locale.ROOT).contains(query)) &&
                (from == null || row.displayDate >= from) &&
                (through == null || row.displayDate <= through) &&
                matches(filter.account, movement.accountId) &&
                matches(filter.card, movement.cardId) &&
                matches(filter.category, movement.categoryId) &&
                matches(filter.project, movement.projectId) &&
                (filter.source == null || row.source == filter.source) &&
                (filter.eventClass == null || row.eventClass == filter.eventClass)
        }
        val ordering = when (filter.order) {
            MovementListOrder.NEWEST_FIRST -> compareByDescending<MovementListRow> { it.displayDate }
            MovementListOrder.OLDEST_FIRST -> compareBy<MovementListRow> { it.displayDate }
        }
        return matching.sortedWith(ordering.thenBy { it.movement.id }).toList()
    }

    private fun matches(selection: MovementListSelection, value: String?): Boolean = when (selection) {
        MovementListSelection.All -> true
        MovementListSelection.Missing -> value == null
        is MovementListSelection.Id -> value == selection.value
    }

    private fun eventClassOf(kind: FlowKind?): MovementListClass = when (kind) {
        FlowKind.TRANSFER -> MovementListClass.TRANSFER
        FlowKind.INVESTMENT, FlowKind.INVESTMENT_DIVIDEND -> MovementListClass.INVESTMENT
        FlowKind.REFUND -> MovementListClass.REFUND
        FlowKind.EXTERNAL, null -> MovementListClass.EXTERNAL
    }

    private fun sourceOf(id: String, recurrenceKey: String?): MovementListSource = when {
        id.startsWith("payment:") -> MovementListSource.PAYMENT
        id.startsWith("obligation:") -> MovementListSource.OBLIGATION
        id.startsWith("refund:") -> MovementListSource.REFUND
        id.startsWith("transfer:") -> MovementListSource.TRANSFER
        id.startsWith("trade:") -> MovementListSource.INVESTMENT
        id.startsWith("investment-dividend:") -> MovementListSource.INVESTMENT
        id.startsWith("recurrence:") || recurrenceKey != null -> MovementListSource.RECURRENCE
        else -> MovementListSource.MOVEMENT
    }

    private fun description(row: JSONObject): String? = row.optString("description", "").takeIf(String::isNotBlank)

    private fun rows(book: JSONObject, key: String): List<JSONObject> {
        val values: JSONArray = book.optJSONArray(key) ?: JSONArray()
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
}
