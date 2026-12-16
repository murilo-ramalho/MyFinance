package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.ExceptionAction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.util.Locale

enum class RecurrenceCancellationScope {
    THIS,
    FUTURE,
    PENDING,
    RULE,
}

data class RecurrenceCancellationPreview(
    val forecastCount: Int,
    val commitmentCount: Int,
    val fullyPaid: Int,
    val partiallyPaid: Int,
    val virtualCount: Int,
    val virtualCountUnavailable: Boolean,
    val virtualSelected: Boolean,
    val simple: Boolean,
    val contractual: Boolean,
)

/** Read-only cancellation summary for a recurrence rule and the selected scope. */
object BookRecurrenceQueries {
    fun cancellationPreview(
        book: JSONObject,
        rule: JSONObject,
        scope: RecurrenceCancellationScope,
        position: Long,
    ): RecurrenceCancellationPreview {
        val ruleId = rule.getString("id")
        val operations = rows(book, "operations")
        val obligations = rows(book, "obligations")
        val settlementsByObligation = rows(book, "settlements").groupBy { it.optString("obligationId") }
        val movements = rows(book, "movements")
        val keyPosition: (String?) -> Long? = { key ->
            key?.takeIf { it.startsWith("$ruleId:") }?.substringAfterLast(':')?.toLongOrNull()
        }
        val selected: (Long) -> Boolean = { candidate ->
            when (scope) {
                RecurrenceCancellationScope.THIS -> candidate == position
                RecurrenceCancellationScope.FUTURE -> candidate >= position
                RecurrenceCancellationScope.PENDING, RecurrenceCancellationScope.RULE -> true
            }
        }
        val selectedOperations = operations.filter { operation ->
            keyPosition(nullableString(operation, "recurrenceKey"))?.let(selected) == true
        }
        val selectedIds = selectedOperations.map { it.optString("id") }.toSet()
        val openRows = BookOperationQueries.openObligations(book).filter { it.operationId in selectedIds }
        var forecastCount = openRows.count { row ->
            selectedOperations.firstOrNull { it.optString("id") == row.operationId }?.optString("nature") == "forecast"
        }
        var commitmentCount = openRows.size - forecastCount
        var fullyPaid = 0
        var partiallyPaid = 0
        obligations.filter { it.optString("operationId") in selectedIds }.forEach { obligation ->
            val paid = settlementsByObligation[obligation.optString("id")].orEmpty().fold(BigInteger.ZERO) { total, settlement ->
                total + BigInteger.valueOf(settlement.optLong("amountMinor"))
            }
            val amount = BigInteger.valueOf(obligation.optLong("amountMinor"))
            if (paid >= amount && paid.signum() > 0) fullyPaid++
            else if (paid.signum() > 0 && paid < amount) partiallyPaid++
        }

        val simple = rule.has("simpleTemplate") && !rule.isNull("simpleTemplate")
        val exceptions = rows(book, "recurrenceExceptions")
        val materializedKeys = operations.mapNotNull { nullableString(it, "recurrenceKey") }.toMutableSet()
        movements.mapNotNull { nullableString(it, "recurrenceKey") }.forEach(materializedKeys::add)
        fun exceptionAction(candidate: Long): String? = exceptions
            .firstOrNull { it.optString("ruleId") == ruleId && it.optLong("position", -1) == candidate }
            ?.optString("action")

        val selectedPendingMovements = movements.filter { row ->
            val rowPosition = keyPosition(nullableString(row, "recurrenceKey"))
            rowPosition != null && rowPosition > 0 && selected(rowPosition) && row.optString("nature") != "realized"
        }
        forecastCount += selectedPendingMovements.count { it.optString("nature") == "forecast" }
        commitmentCount += selectedPendingMovements.count { it.optString("nature") == "commitment" }

        fun boundedGenericVirtualCount(): Int? {
            val kind = runCatching {
                RecurrenceKind.valueOf(rule.optString("kind").uppercase(Locale.ROOT).replace('-', '_'))
            }.getOrNull() ?: return null
            if (kind == RecurrenceKind.CONDITION) return 0
            val anchorOn = rule.optString("anchorOn").takeIf { it.isNotBlank() && it != "null" } ?: return null
            val interval = rule.optLong("interval", 1L).takeIf { it > 0 } ?: return null
            val count = if (rule.isNull("count")) null else rule.optLong("count").takeIf { it > 0 }
            val endOn = rule.optString("endOn").takeUnless { it.isBlank() || it == "null" }
            val shortMonthPolicy = runCatching {
                ShortMonthPolicy.valueOf(rule.optString("shortMonthPolicy").uppercase(Locale.ROOT).replace('-', '_'))
            }.getOrNull() ?: return null
            val countEnd = when {
                count == null -> null
                count > 120_000L -> return null
                kind == RecurrenceKind.AFTER_COMPLETION -> {
                    if (count <= rule.optLong("completedCount")) return 0
                    val lastCompletedOn = rule.optString("lastCompletedOn").takeUnless { it.isBlank() || it == "null" }
                    if (lastCompletedOn == null) anchorOn
                    else runCatching { Recurrences.addMonths(lastCompletedOn, interval, shortMonthPolicy) }.getOrNull()
                }
                else -> {
                    val offset = runCatching {
                        Exact.safe(BigInteger.valueOf(count - 1) * BigInteger.valueOf(interval))
                    }.getOrNull() ?: return null
                    runCatching {
                        if (kind == RecurrenceKind.INTERVAL) Recurrences.addDays(anchorOn, offset)
                        else Recurrences.addMonths(anchorOn, offset, shortMonthPolicy)
                    }.getOrNull()
                }
            }
            val through = listOfNotNull(endOn, countEnd).minOrNull() ?: return null
            val genericRule = runCatching {
                RecurrenceRule(
                    id = ruleId,
                    title = rule.optString("title"),
                    version = rule.optLong("version", 1L),
                    kind = kind,
                    anchorOn = anchorOn,
                    interval = interval,
                    endOn = endOn,
                    count = count,
                    shortMonthPolicy = shortMonthPolicy,
                    canceledFrom = rule.optString("canceledFrom").takeUnless { it.isBlank() || it == "null" },
                    contractual = rule.optBoolean("contractual"),
                    amountMinor = rule.optLong("amountMinor"),
                    direction = Direction.valueOf(rule.optString("direction").uppercase(Locale.ROOT)),
                    accountId = rule.optString("accountId").takeUnless { it.isBlank() || it == "null" },
                    categoryId = rule.optString("categoryId").takeUnless { it.isBlank() || it == "null" },
                    projectId = rule.optString("projectId").takeUnless { it.isBlank() || it == "null" },
                    lastCompletedOn = rule.optString("lastCompletedOn").takeUnless { it.isBlank() || it == "null" },
                    completedCount = rule.optLong("completedCount"),
                    conditionNote = rule.optString("conditionNote").takeUnless { it.isBlank() || it == "null" },
                )
            }.getOrNull() ?: return null
            val ruleExceptions = exceptions.map { row ->
                RecurrenceException(
                    id = row.optString("id"),
                    ruleId = row.optString("ruleId"),
                    position = row.optLong("position"),
                    action = runCatching {
                        ExceptionAction.valueOf(row.optString("action").uppercase(Locale.ROOT).replace('-', '_'))
                    }.getOrDefault(ExceptionAction.SKIP),
                    date = row.optString("date").takeUnless { it.isBlank() || it == "null" },
                    amountMinor = if (row.isNull("amountMinor")) null else row.optLong("amountMinor"),
                    title = row.optString("title").takeUnless { it.isBlank() || it == "null" },
                )
            }.filter { it.ruleId == ruleId }
            return runCatching {
                Recurrences.expand(genericRule, ruleExceptions, anchorOn, maxOf(anchorOn, through))
                    .count { selected(it.position) && it.key !in materializedKeys }
            }.getOrNull()
        }

        var virtualCountUnavailable = false
        val virtualCount = when {
            scope == RecurrenceCancellationScope.THIS && selectedOperations.none { keyPosition(nullableString(it, "recurrenceKey")) == position }
                && selectedPendingMovements.none { keyPosition(nullableString(it, "recurrenceKey"))?.let(selected) == true } -> 1
            scope == RecurrenceCancellationScope.PENDING && simple -> (1L until rule.optLong("count")).count { candidate ->
                "$ruleId:$candidate" !in materializedKeys && exceptionAction(candidate) != "skip"
            }
            scope == RecurrenceCancellationScope.PENDING -> exceptions.count { row ->
                row.optString("ruleId") == ruleId && row.optString("action") == "override"
                    && "$ruleId:${row.optLong("position")}" !in materializedKeys
            }
            (scope == RecurrenceCancellationScope.FUTURE || scope == RecurrenceCancellationScope.RULE) && simple -> {
                val firstPosition = if (scope == RecurrenceCancellationScope.RULE) 1L else position
                (firstPosition until rule.optLong("count")).count { candidate ->
                    "$ruleId:$candidate" !in materializedKeys && exceptionAction(candidate) != "skip"
                }
            }
            (scope == RecurrenceCancellationScope.FUTURE || scope == RecurrenceCancellationScope.RULE) && !simple ->
                boundedGenericVirtualCount() ?: run { virtualCountUnavailable = true; 0 }
            else -> 0
        }
        if (rule.optBoolean("contractual")) commitmentCount += virtualCount else forecastCount += virtualCount
        return RecurrenceCancellationPreview(
            forecastCount = forecastCount,
            commitmentCount = commitmentCount,
            fullyPaid = fullyPaid,
            partiallyPaid = partiallyPaid,
            virtualCount = virtualCount,
            virtualCountUnavailable = virtualCountUnavailable,
            virtualSelected = scope == RecurrenceCancellationScope.THIS && virtualCount > 0,
            simple = simple,
            contractual = rule.optBoolean("contractual"),
        )
    }

    private fun rows(book: JSONObject, key: String): List<JSONObject> {
        val values: JSONArray = book.getJSONArray(key)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun nullableString(row: JSONObject, key: String): String? = row.optString(key)
        .takeUnless { it.isBlank() || it == "null" }
}
