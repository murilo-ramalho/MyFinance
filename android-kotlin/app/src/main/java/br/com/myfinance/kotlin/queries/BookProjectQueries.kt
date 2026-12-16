package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Nature
import org.json.JSONObject
import java.math.BigInteger

data class ProjectCashFlowSummary(
    val realizedIncomeMinor: Long,
    val realizedExpenseMinor: Long,
    val commitmentIncomeMinor: Long,
    val commitmentExpenseMinor: Long,
    val forecastIncomeMinor: Long,
    val forecastExpenseMinor: Long,
)

/** Project cash flow is derived from the shared cash stream; it never creates financial events. */
object BookProjectQueries {
    fun cashFlow(book: JSONObject, projectId: String, through: String): ProjectCashFlowSummary {
        val projects = book.getJSONArray("projects")
        require((0 until projects.length()).any { projects.getJSONObject(it).optString("id") == projectId }) {
            "Projeto inexistente."
        }
        val totals = mutableMapOf<Pair<Nature, Direction>, BigInteger>()
        for (record in BookMovementQueries.cashFlows(book, through)) {
            val movement = record.movement
            if (movement.projectId != projectId || movement.flowKind in setOf(
                    FlowKind.TRANSFER, FlowKind.INVESTMENT, FlowKind.INVESTMENT_DIVIDEND,
                )) continue
            val key = movement.nature to movement.direction
            totals[key] = (totals[key] ?: BigInteger.ZERO) + BigInteger.valueOf(movement.amountMinor)
        }
        fun value(nature: Nature, direction: Direction) = Exact.safe(totals[nature to direction] ?: BigInteger.ZERO)
        return ProjectCashFlowSummary(
            realizedIncomeMinor = value(Nature.REALIZED, Direction.INCOME),
            realizedExpenseMinor = value(Nature.REALIZED, Direction.EXPENSE),
            commitmentIncomeMinor = value(Nature.COMMITMENT, Direction.INCOME),
            commitmentExpenseMinor = value(Nature.COMMITMENT, Direction.EXPENSE),
            forecastIncomeMinor = value(Nature.FORECAST, Direction.INCOME),
            forecastExpenseMinor = value(Nature.FORECAST, Direction.EXPENSE),
        )
    }
}
