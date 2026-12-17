package br.com.myfinance.domain

import java.time.DateTimeException
import java.time.temporal.ChronoUnit
import java.time.LocalDate
import java.time.YearMonth

enum class ShortMonthPolicy { LAST_DAY, SKIP, NEXT_MONTH }
enum class RecurrenceKind { MONTHLY, INTERVAL, AFTER_COMPLETION, CONDITION }
enum class ExceptionAction { SKIP, OVERRIDE }

data class RecurrenceRevision(val fromPosition: Long, val amountMinor: Long, val title: String)
data class RecurrenceRule(
    val id: String, val title: String, val version: Long, val kind: RecurrenceKind,
    val anchorOn: String, val interval: Long, val endOn: String? = null, val count: Long? = null,
    val shortMonthPolicy: ShortMonthPolicy, val canceledFrom: String? = null, val contractual: Boolean,
    val amountMinor: Long, val direction: Direction, val accountId: String? = null,
    val categoryId: String? = null, val projectId: String? = null, val lastCompletedOn: String? = null,
    val completedCount: Long = 0, val conditionNote: String? = null,
    val simpleTemplate: Movement? = null, val revisions: List<RecurrenceRevision> = emptyList(),
)
data class RecurrenceException(
    val id: String, val ruleId: String, val position: Long, val action: ExceptionAction,
    val date: String? = null, val amountMinor: Long? = null, val title: String? = null,
)
data class RecurrenceOccurrence(val key: String, val ruleId: String, val position: Long, val date: String, val amountMinor: Long, val title: String)

object Recurrences {
    /** Virtual occurrences remain forecasts and never replace materialized records. */
    fun simpleForecasts(rule: RecurrenceRule, exceptions: List<RecurrenceException>, materializedKeys: Set<String>, through: String): List<Movement> {
        validate(rule); Movements.validateDate(through)
        val template = requireNotNull(rule.simpleTemplate)
        val cashAnchor = requireNotNull(template.settledOn ?: template.plannedSettlementOn)
        val last = requireNotNull(addMonths(rule.anchorOn, requireNotNull(rule.count) - 1, ShortMonthPolicy.LAST_DAY))
        return expand(rule, exceptions, rule.anchorOn, maxOf(through, last)).mapNotNull { occurrence ->
            if (occurrence.position == 0L || occurrence.key in materializedKeys) return@mapNotNull null
            val cash = if (cashAnchor == rule.anchorOn) occurrence.date else requireNotNull(addMonths(cashAnchor, occurrence.position, ShortMonthPolicy.LAST_DAY))
            if (occurrence.date > through && cash > through) return@mapNotNull null
            template.copy(id = "recurrence:${occurrence.key}", title = occurrence.title, amountMinor = occurrence.amountMinor,
                recurrenceKey = occurrence.key, nature = Nature.FORECAST, occurredOn = null, expectedOn = occurrence.date,
                plannedSettlementOn = cash, settledOn = null, occurredTime = null, settledTime = null)
        }
    }

    fun addDays(date: String, days: Long): String {
        Movements.validateDate(date); Exact.requireSafe(days)
        val result = try { LocalDate.parse(date).plusDays(days) } catch (error: DateTimeException) { throw IllegalArgumentException("Data fora do intervalo suportado", error) }
        require(result.year in 1..9999)
        return result.toString()
    }

    fun addMonths(date: String, offset: Long, policy: ShortMonthPolicy): String? {
        Movements.validateDate(date)
        val month = Dates.monthAtOffset(date.substring(0, 7), offset)
        val day = date.substring(8).toInt()
        val last = Dates.daysInMonth(month.substring(0, 4).toInt(), month.substring(5).toInt())
        if (day <= last) return "$month-${day.toString().padStart(2, '0')}"
        return when (policy) {
            ShortMonthPolicy.SKIP -> null
            ShortMonthPolicy.NEXT_MONTH -> "${Dates.monthAtOffset(month, 1)}-01"
            ShortMonthPolicy.LAST_DAY -> "$month-$last"
        }
    }

    fun validate(rule: RecurrenceRule) {
        require(rule.id.isNotBlank() && rule.title.isNotBlank() && (rule.simpleTemplate != null || !rule.accountId.isNullOrBlank()))
        rule.simpleTemplate?.let { m ->
            Movements.validate(m)
            require(rule.kind == RecurrenceKind.MONTHLY && rule.interval == 1L && !rule.contractual && rule.count != null && rule.count in 2..36 &&
                rule.anchorOn == (m.occurredOn ?: m.expectedOn) && rule.title == m.title && rule.amountMinor == m.amountMinor && rule.direction == m.direction &&
                rule.accountId == m.accountId && rule.categoryId == m.categoryId && rule.projectId == m.projectId && m.recurrenceKey == null)
        }
        Movements.validateDate(rule.anchorOn)
        listOfNotNull(rule.endOn, rule.canceledFrom, rule.lastCompletedOn).forEach(Movements::validateDate)
        require(rule.endOn == null || rule.endOn >= rule.anchorOn)
        Exact.requireSafe(rule.version, true); Exact.requireSafe(rule.interval, true); Exact.requireSafe(rule.amountMinor, true)
        Exact.requireSafe(rule.completedCount); require(rule.completedCount >= 0)
        rule.count?.let { Exact.requireSafe(it, true) }
        rule.revisions.forEach { Exact.requireSafe(it.fromPosition); require(it.fromPosition >= 0 && it.title.isNotBlank()); Exact.requireSafe(it.amountMinor, true) }
        require(rule.kind != RecurrenceKind.CONDITION || !rule.conditionNote.isNullOrBlank())
    }

    fun expand(rule: RecurrenceRule, exceptions: List<RecurrenceException>, from: String, through: String): List<RecurrenceOccurrence> {
        validate(rule); Movements.validateDate(from); Movements.validateDate(through); require(through >= from)
        if (rule.kind == RecurrenceKind.CONDITION) return emptyList()
        val overrides = mutableMapOf<Long, RecurrenceException>()
        for (exception in exceptions.filter { it.ruleId == rule.id }) {
            Exact.requireSafe(exception.position); require(exception.position >= 0 && !overrides.containsKey(exception.position))
            require(exception.action != ExceptionAction.SKIP || !rule.contractual)
            exception.date?.let(Movements::validateDate)
            exception.amountMinor?.let { Exact.requireSafe(it, true) }
            overrides[exception.position] = exception
        }
        val completion = rule.kind == RecurrenceKind.AFTER_COMPLETION
        if (completion && rule.count != null && rule.completedCount >= rule.count) return emptyList()
        val anchor = if (completion) rule.lastCompletedOn ?: rule.anchorOn else rule.anchorOn
        val maximum = if (completion) 1L else rule.count ?: 120_000L
        val result = mutableListOf<RecurrenceOccurrence>()
        var position = 0L
        while (position < maximum) {
            val base = try {
                val n = position + if (completion && rule.lastCompletedOn != null) 1 else 0
                val offset = Exact.safe(java.math.BigInteger.valueOf(n) * java.math.BigInteger.valueOf(rule.interval))
                if (rule.kind == RecurrenceKind.INTERVAL) addDays(anchor, offset) else addMonths(anchor, offset, rule.shortMonthPolicy)
            } catch (error: IllegalArgumentException) {
                if (position > 0 || (completion && rule.lastCompletedOn != null)) break else throw error
            }
            val identity = if (completion) rule.completedCount + position else position
            val exception = overrides[identity]
            position++
            if (base == null) continue
            if ((rule.endOn != null && base > rule.endOn) || (rule.canceledFrom != null && base >= rule.canceledFrom)) break
            val date = exception?.date ?: base
            if (date >= from && date <= through && exception?.action != ExceptionAction.SKIP) {
                val revision = rule.revisions.filter { it.fromPosition <= identity }.maxByOrNull { it.fromPosition }
                result.add(RecurrenceOccurrence("${rule.id}:$identity", rule.id, identity, date, exception?.amountMinor ?: revision?.amountMinor ?: rule.amountMinor, exception?.title ?: revision?.title ?: rule.title))
            }
            if (base > through && overrides.none { (index, value) -> index > position - 1 && value.date != null && value.date <= through }) break
        }
        return result.sortedWith(compareBy<RecurrenceOccurrence> { it.date }.thenBy { it.position })
    }

    /** Returns the next still-planned occurrence without expanding an unbounded series. */
    fun nextOccurrence(
        rule: RecurrenceRule,
        exceptions: List<RecurrenceException>,
        onOrAfter: String,
        excludedKeys: Set<String> = emptySet(),
    ): RecurrenceOccurrence? {
        validate(rule); Movements.validateDate(onOrAfter)
        if (rule.kind == RecurrenceKind.CONDITION) return null
        if (rule.kind == RecurrenceKind.AFTER_COMPLETION && rule.count != null && rule.completedCount >= rule.count) return null

        val overrides = mutableMapOf<Long, RecurrenceException>()
        for (exception in exceptions.filter { it.ruleId == rule.id }) {
            Exact.requireSafe(exception.position)
            require(exception.position >= 0 && !overrides.containsKey(exception.position))
            require(exception.action != ExceptionAction.SKIP || !rule.contractual)
            exception.date?.let(Movements::validateDate)
            exception.amountMinor?.let { Exact.requireSafe(it, true) }
            overrides[exception.position] = exception
        }

        val completion = rule.kind == RecurrenceKind.AFTER_COMPLETION
        val maximum = if (completion) 1L else minOf(rule.count ?: 120_000L, 120_000L)
        val anchor = if (completion) rule.lastCompletedOn ?: rule.anchorOn else rule.anchorOn
        val seed = when {
            completion || onOrAfter <= anchor -> 0L
            rule.kind == RecurrenceKind.INTERVAL -> {
                val elapsed = ChronoUnit.DAYS.between(LocalDate.parse(anchor), LocalDate.parse(onOrAfter)).coerceAtLeast(0)
                (elapsed / rule.interval).coerceAtMost(maximum)
            }
            else -> {
                val fromMonth = YearMonth.parse(anchor.substring(0, 7))
                val toMonth = YearMonth.parse(onOrAfter.substring(0, 7))
                val elapsed = ChronoUnit.MONTHS.between(fromMonth, toMonth).coerceAtLeast(0)
                (elapsed / rule.interval).coerceAtMost(maximum)
            }
        }

        fun scheduledDate(position: Long): String? {
            if (position < 0 || position >= maximum) return null
            val offsetPosition = position + if (completion && rule.lastCompletedOn != null) 1 else 0
            val offset = Exact.safe(java.math.BigInteger.valueOf(offsetPosition) * java.math.BigInteger.valueOf(rule.interval))
            return if (rule.kind == RecurrenceKind.INTERVAL) addDays(anchor, offset)
                else addMonths(anchor, offset, rule.shortMonthPolicy)
        }

        fun occurrenceAt(position: Long): RecurrenceOccurrence? {
            if (position < 0 || position >= maximum) return null
            val base = try {
                scheduledDate(position)
            } catch (error: IllegalArgumentException) {
                // Like expand(), a cycle beyond the supported civil calendar does not exist.
                if (position == 0L && !(completion && rule.lastCompletedOn != null)) throw error
                return null
            } ?: return null
            if ((rule.endOn != null && base > rule.endOn) || (rule.canceledFrom != null && base >= rule.canceledFrom)) return null
            val identity = if (completion) rule.completedCount + position else position
            val exception = overrides[identity]
            if (exception?.action == ExceptionAction.SKIP) return null
            val date = exception?.date ?: base
            return RecurrenceOccurrence("${rule.id}:$identity", rule.id, identity, date,
                exception?.amountMinor ?: rule.revisions.filter { it.fromPosition <= identity }.maxByOrNull { it.fromPosition }?.amountMinor ?: rule.amountMinor,
                exception?.title ?: rule.revisions.filter { it.fromPosition <= identity }.maxByOrNull { it.fromPosition }?.title ?: rule.title)
        }

        val candidates = mutableListOf<RecurrenceOccurrence>()
        var position = seed
        while (position < maximum) {
            val base = try {
                scheduledDate(position)
            } catch (error: IllegalArgumentException) {
                if (position == 0L && !(completion && rule.lastCompletedOn != null)) throw error
                break
            }
            if (base != null && ((rule.endOn != null && base > rule.endOn) || (rule.canceledFrom != null && base >= rule.canceledFrom))) break
            val occurrence = occurrenceAt(position)
            val exception = overrides[if (completion) rule.completedCount + position else position]
            // Moved exceptions can reorder cycles; the exception pass below sorts them with regular dates.
            val dateWasMoved = exception?.date != null && exception.date != base
            if (occurrence != null && !dateWasMoved && occurrence.date >= onOrAfter && occurrence.key !in excludedKeys) {
                candidates += occurrence
                break
            }
            if (completion) break
            position++
        }

        // An exception may move a far-future cycle into the requested window.
        for ((identity, exception) in overrides) {
            if (exception.action == ExceptionAction.SKIP || exception.date == null || exception.date < onOrAfter) continue
            val occurrencePosition = if (completion) identity - rule.completedCount else identity
            val occurrence = occurrenceAt(occurrencePosition) ?: continue
            if (occurrence.key !in excludedKeys) candidates += occurrence
        }
        return candidates.minWithOrNull(compareBy<RecurrenceOccurrence> { it.date }.thenBy { it.position })
    }
}
