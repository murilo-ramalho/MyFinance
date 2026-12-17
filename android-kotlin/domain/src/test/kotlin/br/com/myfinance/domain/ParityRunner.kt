package br.com.myfinance.domain

import java.math.BigInteger
import java.security.MessageDigest

private fun planningScenario(name: String): String {
    val income = Movement("in", "Receita", Direction.INCOME, MoneyType.DIGITAL, 800, Nature.REALIZED, settledOn = "2026-10-03")
    val expense = Movement("out", "Despesa", Direction.EXPENSE, MoneyType.PHYSICAL, 400, Nature.REALIZED, settledOn = "2026-10-04")
    val overdue = Movement("late", "Atraso", Direction.EXPENSE, MoneyType.DIGITAL, 700, Nature.COMMITMENT, plannedSettlementOn = "2026-09-10")
    val forecast = Movement("next", "Previsão", Direction.INCOME, MoneyType.DIGITAL, 1000, Nature.FORECAST, plannedSettlementOn = "2026-10-20")
    val later = Movement("later", "Obrigação", Direction.EXPENSE, MoneyType.DIGITAL, 600, Nature.COMMITMENT, plannedSettlementOn = "2026-10-25")
    val transfer = income.copy(id = "transfer", amountMinor = 300, flowKind = FlowKind.TRANSFER)
    val receivedDividend = income.copy(id = "received-dividend", amountMinor = 275, flowKind = FlowKind.INVESTMENT_DIVIDEND)
    val forecastDividend = forecast.copy(id = "forecast-dividend", amountMinor = 125, flowKind = FlowKind.INVESTMENT_DIVIDEND)
    val records = listOf(income, expense, overdue, forecast, later, transfer, receivedDividend, forecastDividend)
    return when (name) {
        "cash" -> Movements.currentCashByType(records, "2026-10", "2026-10-15", OpeningCash(100, 200)).let { "${it.digital},${it.physical}" }
        "cash-wrong-month" -> Movements.currentCashByType(records, "2026-09", "2026-10-15", OpeningCash(100, 200)).toString()
        "annual" -> Movements.projectAnnualIncome(records, 2026, "2026-10-15").toString()
        "annual-wrong-year" -> Movements.projectAnnualIncome(records, 2025, "2026-10-15").toString()
        else -> {
            val options = SafeSpendOptions(1000, "2026-10-15", if (name == "invalid-horizon") "2026-10-01" else "2026-10-31", if (name == "overflow") Exact.MAX_SAFE_INTEGER else 500, 200, if (name == "expected") SafeSpendScenario.EXPECTED else SafeSpendScenario.CONSERVATIVE)
            val s = Movements.estimateSafeToSpend(records, options)
            "${s.currentCashMinor},${s.lowestProjectedBalanceMinor},${s.lowestBalanceOn},${s.firstInsufficientOn ?: "null"},${s.spendableMinor}"
        }
    }
}

private fun recurrenceScenario(name: String): String {
    val original = RecurrenceRule("series", "Conta", 1, RecurrenceKind.MONTHLY, "2026-01-31", 1, count = 4, shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 100, direction = Direction.EXPENSE, accountId = "bank")
    val rule = when (name) {
        "skip-month" -> original.copy(shortMonthPolicy = ShortMonthPolicy.SKIP)
        "next-month" -> original.copy(shortMonthPolicy = ShortMonthPolicy.NEXT_MONTH)
        "end" -> original.copy(endOn = "2026-03-31")
        "cancel" -> original.copy(canceledFrom = "2026-03-31")
        "contract" -> original.copy(contractual = true)
        "interval" -> original.copy(kind = RecurrenceKind.INTERVAL, interval = 15)
        "completion" -> original.copy(kind = RecurrenceKind.AFTER_COMPLETION, lastCompletedOn = "2026-02-28", completedCount = 1)
        "condition" -> original.copy(kind = RecurrenceKind.CONDITION, conditionNote = "Quando necessário")
        "revision" -> original.copy(revisions = listOf(RecurrenceRevision(2, 250, "Novo")))
        else -> original
    }
    val exception = RecurrenceException("e", "series", 1, ExceptionAction.SKIP)
    val exceptions = when (name) {
        "skip", "contract" -> listOf(exception)
        "duplicate" -> listOf(exception, exception)
        "override" -> listOf(exception.copy(action = ExceptionAction.OVERRIDE, date = "2026-04-01", amountMinor = 300, title = "Mudou"))
        "move-earlier" -> listOf(exception.copy(position = 3, action = ExceptionAction.OVERRIDE, date = "2026-02-01"))
        else -> emptyList()
    }
    return Recurrences.expand(rule, exceptions, "2026-01-01", "2026-06-30").joinToString(";") { "${it.key},${it.date},${it.amountMinor},${it.title}" }.ifEmpty { "empty" }
}

private fun recurrenceBoundaryScenario(): String {
    val anchor = "9999-12-31"
    val rules = listOf(
        RecurrenceRule("boundary-monthly", "Mensal", 1, RecurrenceKind.MONTHLY, anchor, 1,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 1,
            direction = Direction.INCOME, accountId = "boundary-account"),
        RecurrenceRule("boundary-interval", "Intervalo", 1, RecurrenceKind.INTERVAL, anchor, 1,
            shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 1,
            direction = Direction.INCOME, accountId = "boundary-account"),
    )
    val calendarEndResults = rules.joinToString(";") { rule ->
        val firstKey = "${rule.id}:0"
        val reference = Recurrences.expand(rule, emptyList(), anchor, anchor).firstOrNull()
        val first = Recurrences.nextOccurrence(rule, emptyList(), anchor)
        check(first == reference) { "Last supported recurrence date $rule: expected $reference, got $first" }

        val excluded = Recurrences.nextOccurrence(rule, emptyList(), anchor, setOf(firstKey))
        val expectedAfterExclusion = Recurrences.expand(rule, emptyList(), anchor, anchor)
            .firstOrNull { it.key != firstKey }
        check(excluded == expectedAfterExclusion) {
            "Exhausted recurrence boundary $rule: expected $expectedAfterExclusion, got $excluded"
        }

        val impossibleOverride = RecurrenceException(
            "${rule.id}-out-of-range", rule.id, 1, ExceptionAction.OVERRIDE, date = anchor,
        )
        val overrideResult = Recurrences.nextOccurrence(rule, listOf(impossibleOverride), anchor, setOf(firstKey))
        val expectedOverride = Recurrences.expand(rule, listOf(impossibleOverride), anchor, anchor)
            .firstOrNull { it.key != firstKey }
        check(overrideResult == expectedOverride) {
            "Out-of-range recurrence exception $rule: expected $expectedOverride, got $overrideResult"
        }
        "${first?.date ?: "null"},${excluded?.date ?: "null"},${overrideResult?.date ?: "null"}"
    }

    val longRule = RecurrenceRule(
        "boundary-long-monthly", "Mensal longo", 1, RecurrenceKind.MONTHLY, "0001-01-01", 1,
        shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 1,
        direction = Direction.INCOME, accountId = "boundary-account",
    )
    val lastSupportedDate = "9999-12-01"
    val lastCycleKey = "${longRule.id}:119987"
    val reference = Recurrences.expand(longRule, emptyList(), lastSupportedDate, "9999-12-31")
    val lastOccurrence = reference.firstOrNull()
    check(lastOccurrence?.position == 119_987L && lastOccurrence.date == lastSupportedDate) {
        "Long monthly reference did not reach the last civil month: $lastOccurrence"
    }
    val actualLast = Recurrences.nextOccurrence(longRule, emptyList(), lastSupportedDate)
    check(actualLast == lastOccurrence) {
        "Long monthly final cycle: expected $lastOccurrence, got $actualLast"
    }

    val afterLastReference = Recurrences.expand(longRule, emptyList(), "9999-12-02", "9999-12-31").firstOrNull()
    val afterLast = Recurrences.nextOccurrence(longRule, emptyList(), "9999-12-02")
    check(afterLast == afterLastReference && afterLast == null) {
        "Long monthly query after last cycle: expected $afterLastReference, got $afterLast"
    }

    val afterSkipReference = reference.firstOrNull { it.key != lastCycleKey }
    val afterSkip = Recurrences.nextOccurrence(longRule, emptyList(), lastSupportedDate, setOf(lastCycleKey))
    check(afterSkip == afterSkipReference && afterSkip == null) {
        "Long monthly exhausted series: expected $afterSkipReference, got $afterSkip"
    }

    val impossibleOverride = RecurrenceException(
        "${longRule.id}-out-of-range", longRule.id, 119_988, ExceptionAction.OVERRIDE, date = lastSupportedDate,
    )
    val overrideReference = Recurrences.expand(longRule, listOf(impossibleOverride), lastSupportedDate, "9999-12-31")
        .firstOrNull()
    val overrideResult = Recurrences.nextOccurrence(longRule, listOf(impossibleOverride), lastSupportedDate)
    check(overrideResult == overrideReference && overrideResult == lastOccurrence) {
        "Long monthly out-of-range exception: expected $overrideReference, got $overrideResult"
    }
    return "$calendarEndResults;${lastOccurrence.date},${afterLast?.date ?: "null"},${afterSkip?.date ?: "null"},${overrideResult.date}"
}

private fun recurrenceCompletionBoundaryScenario(): String {
    val anchor = "9999-12-31"
    val exhausted = RecurrenceRule(
        "completion-exhausted", "Depois da última data", 1, RecurrenceKind.AFTER_COMPLETION, anchor, 1,
        count = null, shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = 1,
        direction = Direction.INCOME, accountId = "boundary-account", lastCompletedOn = anchor, completedCount = 1,
    )
    val exhaustedExpansion = Recurrences.expand(exhausted, emptyList(), anchor, anchor)
    val exhaustedNext = Recurrences.nextOccurrence(exhausted, emptyList(), anchor)
    check(exhaustedExpansion.isEmpty() && exhaustedNext == null) {
        "After-completion recurrence beyond the calendar must be exhausted: $exhaustedExpansion / $exhaustedNext"
    }

    val pending = exhausted.copy(
        id = "completion-pending-at-boundary", lastCompletedOn = null, completedCount = 0,
    )
    val pendingExpansion = Recurrences.expand(pending, emptyList(), anchor, anchor).singleOrNull()
    val pendingNext = Recurrences.nextOccurrence(pending, emptyList(), anchor)
    check(pendingExpansion?.date == anchor && pendingNext == pendingExpansion) {
        "An uncompleted after-completion anchor on the boundary must remain eligible: $pendingExpansion / $pendingNext"
    }
    return "${if (exhaustedExpansion.isEmpty()) "empty" else exhaustedExpansion.first().date},${exhaustedNext?.date ?: "null"},${pendingExpansion.date},${pendingNext.date}"
}

private fun recurrenceCompletionPropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    repeat(iterations) { iteration ->
        val year = 9_997 + random.next(3)
        val month = 1 + random.next(12)
        val anchorOn = dateText(year, month, 1 + random.next(Dates.daysInMonth(year, month)))
        val interval = 1 + random.next(36)
        val count = when (random.next(3)) {
            0 -> null
            else -> (2 + random.next(35)).toLong()
        }
        val completedCount = if (count == null) 1L + random.next(5) else 1L + random.next(count.toInt() + 1)
        val id = "completion-property-$seed-$iteration"
        val rule = RecurrenceRule(
            id = id, title = "Conclusão $iteration", version = 1, kind = RecurrenceKind.AFTER_COMPLETION,
            anchorOn = anchorOn, interval = interval.toLong(),
            endOn = if (random.next(4) == 0) anchorOn else null,
            count = count,
            shortMonthPolicy = listOf(ShortMonthPolicy.LAST_DAY, ShortMonthPolicy.SKIP, ShortMonthPolicy.NEXT_MONTH)[random.next(3)],
            canceledFrom = if (random.next(5) == 0) anchorOn else null,
            contractual = false, amountMinor = 1L + random.next(1_000_000),
            direction = if (random.next(2) == 0) Direction.INCOME else Direction.EXPENSE,
            accountId = "completion-property-account", lastCompletedOn = anchorOn, completedCount = completedCount,
        )
        val exceptions = mutableListOf<RecurrenceException>()
        if (random.next(3) == 0) {
            val action = if (random.next(2) == 0) ExceptionAction.SKIP else ExceptionAction.OVERRIDE
            exceptions += RecurrenceException(
                id = "$id-exception", ruleId = id, position = completedCount, action = action,
                date = if (action == ExceptionAction.OVERRIDE && random.next(2) == 0) anchorOn else null,
                amountMinor = if (action == ExceptionAction.OVERRIDE && random.next(2) == 0) 1L + random.next(1_000_000) else null,
                title = if (action == ExceptionAction.OVERRIDE && random.next(2) == 0) "Exceção $iteration" else null,
            )
        }
        val occurrences = Recurrences.expand(rule, exceptions, "0001-01-01", "9999-12-31")
        check(occurrences.size <= 1) { "After-completion recurrence generated multiple pending occurrences: $rule / $occurrences" }
        val signature = occurrences.joinToString(";") { "${it.key},${it.date},${it.amountMinor},${it.title}" }.ifEmpty { "empty" }
        for (onOrAfter in listOf(anchorOn, "9999-12-30", "9999-12-31")) {
            val expected = Recurrences.expand(rule, exceptions, onOrAfter, "9999-12-31").firstOrNull()
            val actual = Recurrences.nextOccurrence(rule, exceptions, onOrAfter)
            check(actual == expected) {
                "After-completion next occurrence mismatch for $rule on $onOrAfter: expected $expected, got $actual"
            }
        }
        digest.update("$signature\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun simpleForecastScenario(sameDate: Boolean): String {
    val m = Movement("first", "Venda", Direction.INCOME, MoneyType.DIGITAL, 500, Nature.REALIZED, occurredOn = "2026-01-31", settledOn = if (sameDate) "2026-01-31" else "2026-02-05")
    val r = RecurrenceRule("simple", m.title, 1, RecurrenceKind.MONTHLY, "2026-01-31", 1, count = 4, shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = m.amountMinor, direction = m.direction, simpleTemplate = m)
    val exception = RecurrenceException("change", "simple", 1, ExceptionAction.OVERRIDE, date = "2026-02-25", amountMinor = 600)
    return Recurrences.simpleForecasts(r, listOf(exception), setOf("simple:2"), "2026-04-30").joinToString(";") { "${it.id},${it.expectedOn},${it.plannedSettlementOn},${it.amountMinor},${it.nature}" }
}

private class PropertyRandom(seed: Long) {
    private var state = seed.toInt()
    fun next(bound: Int): Int {
        state = state * 1664525 + 1013904223
        return ((state.toLong() and 0xffff_ffffL) % bound.toLong()).toInt()
    }
}

private fun dateText(year: Int, month: Int, day: Int) =
    "%04d-%02d-%02d".format(year, month, day)

private fun recurrencePropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    repeat(iterations) { iteration ->
        val year = 2024 + random.next(5)
        val month = 1 + random.next(12)
        val anchorOn = dateText(year, month, 1 + random.next(Dates.daysInMonth(year, month)))
        val id = "property-$seed-$iteration"
        val count = 1 + random.next(12)
        val kind = if (random.next(2) == 0) RecurrenceKind.MONTHLY else RecurrenceKind.INTERVAL
        val interval = 1 + random.next(3)
        val endOn = if (random.next(4) == 0) Recurrences.addDays(anchorOn, random.next(500).toLong()) else null
        val policy = listOf(ShortMonthPolicy.LAST_DAY, ShortMonthPolicy.SKIP, ShortMonthPolicy.NEXT_MONTH)[random.next(3)]
        val canceledFrom = if (random.next(5) == 0) Recurrences.addDays(anchorOn, random.next(500).toLong()) else null
        val amountMinor = 1L + random.next(1_000_000)
        val direction = if (random.next(2) == 0) Direction.INCOME else Direction.EXPENSE
        val rule = RecurrenceRule(
            id = id, title = "Série $iteration", version = 1, kind = kind, anchorOn = anchorOn,
            interval = interval.toLong(), endOn = endOn, count = count.toLong(), shortMonthPolicy = policy,
            canceledFrom = canceledFrom, contractual = false, amountMinor = amountMinor, direction = direction,
            accountId = "property-account",
        )
        val revisions = mutableListOf<RecurrenceRevision>()
        val revisedPositions = mutableSetOf<Int>()
        val revisionCount = random.next(3)
        repeat(revisionCount) {
            val position = random.next(count)
            if (revisedPositions.add(position)) {
                revisions += RecurrenceRevision(position.toLong(), 1L + random.next(1_000_000), "Revisão $position")
            }
        }
        val ruleWithRevisions = rule.copy(revisions = revisions)

        val exceptions = mutableListOf<RecurrenceException>()
        val exceptionPositions = mutableSetOf<Int>()
        val exceptionCount = random.next(minOf(count, 5) + 1)
        repeat(exceptionCount) { index ->
            val position = random.next(count + 2)
            if (!exceptionPositions.add(position)) return@repeat
            val action = if (random.next(3) == 0) ExceptionAction.SKIP else ExceptionAction.OVERRIDE
            val date = if (action == ExceptionAction.OVERRIDE && random.next(3) == 0)
                Recurrences.addDays(anchorOn, (random.next(901) - 450).toLong()) else null
            val exceptionAmount = if (action == ExceptionAction.OVERRIDE && random.next(2) == 0)
                1L + random.next(1_000_000) else null
            val title = if (action == ExceptionAction.OVERRIDE && random.next(2) == 0) "Exceção $position" else null
            exceptions += RecurrenceException("$id-exception-$index", id, position.toLong(), action, date, exceptionAmount, title)
        }
        val duplicateInput = iteration % 19 == 0
        if (duplicateInput) {
            val duplicate = exceptions.firstOrNull() ?: RecurrenceException(
                "$id-exception-first", id, 0, ExceptionAction.SKIP,
            ).also { exceptions += it }
            exceptions += duplicate.copy(id = "$id-exception-duplicate")
        }
        exceptions += RecurrenceException("$id-unrelated", "$id-other", 0, ExceptionAction.SKIP)

        val occurrences = try {
            Recurrences.expand(ruleWithRevisions, exceptions, Recurrences.addDays(anchorOn, -60), Recurrences.addDays(anchorOn, 900))
        } catch (_: IllegalArgumentException) {
            check(duplicateInput) { "Unexpected invalid generated series $id" }
            null
        }
        check((occurrences == null) == duplicateInput) { "Duplicate exception behavior $id" }
        val signature = if (occurrences == null) "error" else {
            check(occurrences.map { it.key }.toSet().size == occurrences.size) { "Duplicate key $id" }
            check(occurrences.map { it.position }.toSet().size == occurrences.size) { "Duplicate position $id" }
            val from = Recurrences.addDays(anchorOn, -60)
            val through = Recurrences.addDays(anchorOn, 900)
            check(occurrences.all { it.date in from..through && it.amountMinor > 0 && it.title.isNotBlank() })
            check(occurrences.zipWithNext().all { (left, right) ->
                left.date < right.date || (left.date == right.date && left.position <= right.position)
            })
            check(exceptions.filter { it.ruleId == id && it.action == ExceptionAction.SKIP }
                .none { skipped -> occurrences.any { it.position == skipped.position } })
            repeat(3) { sample ->
                val offset = ((iteration * 53L + sample * 311L + seed) % 961L).toInt() - 60
                val onOrAfter = Recurrences.addDays(anchorOn, offset.toLong())
                val allFollowing = Recurrences.expand(ruleWithRevisions, exceptions, onOrAfter, "9999-12-31")
                val excludedKeys = if (allFollowing.isNotEmpty() && (iteration + sample) % 2 == 0) {
                    setOf(allFollowing[(iteration + sample) % allFollowing.size].key)
                } else emptySet()
                val expectedNext = allFollowing.firstOrNull { it.key !in excludedKeys }
                val actualNext = Recurrences.nextOccurrence(ruleWithRevisions, exceptions, onOrAfter, excludedKeys)
                check(actualNext == expectedNext) {
                    "Next recurrence mismatch $id/$sample on $onOrAfter with rule=$ruleWithRevisions and exceptions=$exceptions: expected $expectedNext, got $actualNext"
                }
            }
            occurrences.joinToString(";") { "${it.key},${it.date},${it.amountMinor},${it.title}" }.ifEmpty { "empty" }
        }
        digest.update("$signature\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun propertyMovement(
    id: String, direction: Direction, nature: Nature, moneyType: MoneyType,
    amountMinor: Long, cashDate: String, flowKind: FlowKind? = null,
) = Movement(
    id = id, title = id, direction = direction, moneyType = moneyType, amountMinor = amountMinor, nature = nature,
    occurredOn = if (nature == Nature.FORECAST) null else cashDate,
    expectedOn = if (nature == Nature.FORECAST) cashDate else null,
    plannedSettlementOn = if (nature == Nature.REALIZED) null else cashDate,
    settledOn = if (nature == Nature.REALIZED) cashDate else null,
    flowKind = flowKind,
)

private fun cashPropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    val asOf = "2026-10-01"
    val openingMonth = "2026-09"
    repeat(iterations) { iteration ->
        val opening = CashOpening(openingMonth, OpeningCash(
            random.next(2_000_001).toLong() - 1_000_000L,
            random.next(2_000_001).toLong() - 1_000_000L,
        ))
        val baseline = mutableListOf<Movement>()
        val movements = mutableListOf<Movement>()
        val baselineCount = 1 + random.next(5)
        repeat(baselineCount) { index ->
            val date = dateText(2026, 8, 1 + random.next(28))
            val original = propertyMovement(
                "base-$iteration-$index",
                if (random.next(2) != 0) Direction.INCOME else Direction.EXPENSE,
                Nature.REALIZED,
                if (random.next(2) != 0) MoneyType.DIGITAL else MoneyType.PHYSICAL,
                1L + random.next(1_000_000), date,
            )
            baseline += original
            movements += original.copy(amountMinor = 1L + random.next(1_000_000))
        }
        val movementCount = 4 + random.next(15)
        repeat(movementCount) { index ->
            val type = random.next(10)
            val yearMonth = listOf("2026-08", "2026-09", "2026-10", "2026-11")[random.next(4)]
            val date = "$yearMonth-${(1 + random.next(28)).toString().padStart(2, '0')}"
            val amount = 1L + random.next(1_000_000)
            if (type == 0) {
                val transferMonth = listOf("2026-10", "2026-11")[random.next(2)]
                val transferDate = "$transferMonth-${(1 + random.next(28)).toString().padStart(2, '0')}"
                movements += propertyMovement("transfer-out-$iteration-$index", Direction.EXPENSE, Nature.REALIZED, MoneyType.DIGITAL, amount, transferDate, FlowKind.TRANSFER)
                movements += propertyMovement("transfer-in-$iteration-$index", Direction.INCOME, Nature.REALIZED, MoneyType.PHYSICAL, amount, transferDate, FlowKind.TRANSFER)
            } else {
                val nature = listOf(Nature.REALIZED, Nature.COMMITMENT, Nature.FORECAST)[random.next(3)]
                movements += propertyMovement(
                    "flow-$iteration-$index",
                    if (random.next(2) != 0) Direction.INCOME else Direction.EXPENSE,
                    nature,
                    if (random.next(2) != 0) MoneyType.DIGITAL else MoneyType.PHYSICAL,
                    amount, date,
                )
            }
        }

        val summaries = Movements.projectCashMonths(movements, baseline, opening, asOf, "2026-11")
        check(summaries.size == 2)
        var expectedOpening = opening.cash.digital + opening.cash.physical
        movements.filter { it.nature == Nature.REALIZED && it.settledOn!! < asOf }.forEach {
            expectedOpening += it.amountMinor * if (it.direction == Direction.INCOME) 1 else -1
        }
        baseline.filter { it.nature == Nature.REALIZED && it.settledOn!! < openingMonth }.forEach {
            expectedOpening -= it.amountMinor * if (it.direction == Direction.INCOME) 1 else -1
        }
        summaries.forEachIndexed { monthIndex, summary ->
            val month = if (monthIndex == 0) "2026-10" else "2026-11"
            check(summary.openingBalanceMinor == expectedOpening) { "Month opening $seed/$iteration/$month" }
            var monthNet = 0L
            var inflow = 0L
            var outflow = 0L
            val buckets = mutableMapOf<Pair<Direction, Nature>, Long>()
            val dailyNet = sortedMapOf<String, Long>()
            for (movement in movements) {
                var cashDate = requireNotNull(Movements.cashDate(movement))
                if (movement.nature != Nature.REALIZED && cashDate < asOf) cashDate = asOf
                if (!cashDate.startsWith("$month-")) continue
                val signed = movement.amountMinor * if (movement.direction == Direction.INCOME) 1 else -1
                monthNet += signed
                dailyNet[cashDate] = (dailyNet[cashDate] ?: 0) + signed
                if (movement.flowKind != FlowKind.TRANSFER) {
                    if (movement.direction == Direction.INCOME) inflow += movement.amountMinor else outflow += movement.amountMinor
                    val key = movement.direction to movement.nature
                    buckets[key] = (buckets[key] ?: 0) + movement.amountMinor
                }
            }
            check(summary.inflowMinor == inflow)
            check(summary.outflowMinor == outflow)
            check(summary.realizedInflowMinor == (buckets[Direction.INCOME to Nature.REALIZED] ?: 0L))
            check(summary.committedInflowMinor == (buckets[Direction.INCOME to Nature.COMMITMENT] ?: 0L))
            check(summary.forecastInflowMinor == (buckets[Direction.INCOME to Nature.FORECAST] ?: 0L))
            check(summary.realizedOutflowMinor == (buckets[Direction.EXPENSE to Nature.REALIZED] ?: 0L))
            check(summary.committedOutflowMinor == (buckets[Direction.EXPENSE to Nature.COMMITMENT] ?: 0L))
            check(summary.forecastOutflowMinor == (buckets[Direction.EXPENSE to Nature.FORECAST] ?: 0L))
            expectedOpening += monthNet
            check(summary.closingBalanceMinor == expectedOpening) { "Month close $seed/$iteration/$month" }
            var running = summary.openingBalanceMinor
            var lowest = running
            var lowestOn = "$month-01"
            dailyNet.forEach { (date, flow) ->
                running += flow
                if (running < lowest) { lowest = running; lowestOn = date }
            }
            check(summary.lowestBalanceMinor == lowest) { "Daily low $seed/$iteration/$month" }
            check(summary.lowestBalanceOn == lowestOn) { "Daily low date $seed/$iteration/$month" }
            check(summary.lowestBalanceTime == null)
            val fields = listOf(
                summary.month, summary.openingBalanceMinor, summary.inflowMinor, summary.outflowMinor,
                summary.realizedInflowMinor, summary.committedInflowMinor, summary.forecastInflowMinor,
                summary.realizedOutflowMinor, summary.committedOutflowMinor, summary.forecastOutflowMinor,
                summary.closingBalanceMinor, summary.lowestBalanceMinor, summary.lowestBalanceOn,
            ).joinToString(",")
            digest.update("$fields\n".toByteArray(Charsets.UTF_8))
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun allocationPropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    repeat(iterations) { iteration ->
        val total = if (random.next(4) == 0) {
            Exact.MAX_SAFE_INTEGER - random.next(1201)
        } else {
            1L + random.next(1_000_000)
        }
        val maxCount = minOf(total, 1200L).toInt()
        val randomCount = 1 + random.next(maxCount)
        val count = when (random.next(3)) {
            0 -> 1
            1 -> maxCount
            else -> randomCount
        }
        val parts = Exact.allocateMinor(total, count)
        check(Exact.allocateMinor(total, count) == parts) { "Allocation is not deterministic $seed/$iteration" }
        check(parts.size == count) { "Allocation count $seed/$iteration" }
        check(parts.all { it > 0 && it <= Exact.MAX_SAFE_INTEGER }) { "Positive safe parts $seed/$iteration" }

        val exactTotal = parts.fold(BigInteger.ZERO) { sum, part -> sum + BigInteger.valueOf(part) }
        check(exactTotal == BigInteger.valueOf(total)) { "Allocation sum $seed/$iteration" }
        val (quotient, remainder) = BigInteger.valueOf(total).divideAndRemainder(BigInteger.valueOf(count.toLong()))
        parts.forEachIndexed { index, part ->
            val expected = quotient + if (BigInteger.valueOf(index.toLong()) < remainder) BigInteger.ONE else BigInteger.ZERO
            check(BigInteger.valueOf(part) == expected) { "Allocation remainder order $seed/$iteration/$index" }
        }
        val signature = "$total,$count,${parts.joinToString(",")}"
        digest.update("$signature\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun exactPropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    val maxSafe = BigInteger.valueOf(Exact.MAX_SAFE_INTEGER)
    val two = BigInteger.valueOf(2)
    fun randomSafe() = BigInteger.valueOf(random.next(1 shl 26).toLong()).shiftLeft(27)
        .add(BigInteger.valueOf(random.next(1 shl 27).toLong()))

    repeat(iterations) { iteration ->
        val minor = randomSafe().mod(maxSafe).add(BigInteger.ONE).longValueExact()
        val moneyInput = Money.brlInputFromMinor(minor)
        check(Money.parseBrlToMinor(moneyInput) == minor) { "Money round-trip $seed/$iteration" }

        val randomDisplayMinor = if (iteration % 2 == 0) minor else -minor
        val randomDisplay = Money.formatBrl(randomDisplayMinor)
        val boundaryMinor = Exact.MAX_SAFE_INTEGER - (iteration % 1000).toLong()
        val boundaryDisplayMinor = if (iteration % 2 == 0) boundaryMinor else -boundaryMinor
        val boundaryDisplay = Money.formatBrl(boundaryDisplayMinor)

        val quantity = randomSafe().mod(maxSafe).add(BigInteger.ONE).longValueExact()
        val quantityInput = Exact.formatQuantity(quantity)
        check(Exact.parseQuantity(quantityInput) == quantity) { "Quantity round-trip $seed/$iteration" }

        val scaledQuantity = 1L + random.next(1_000_000).toLong()
        val unitPrice = randomSafe().mod(maxSafe).add(BigInteger.ONE).longValueExact()
        val product = BigInteger.valueOf(scaledQuantity) * BigInteger.valueOf(unitPrice)
        val (amountQuotient, amountRemainder) = product.divideAndRemainder(BigInteger.valueOf(Exact.QUANTITY_SCALE))
        val scale = BigInteger.valueOf(Exact.QUANTITY_SCALE)
        val expectedAmount = amountQuotient + if (amountRemainder.shiftLeft(1) > scale ||
            (amountRemainder.shiftLeft(1) == scale && amountQuotient.testBit(0))) BigInteger.ONE else BigInteger.ZERO
        val amount = Exact.amountForQuantity(scaledQuantity, unitPrice)
        check(BigInteger.valueOf(amount) == expectedAmount) { "Quantity amount $seed/$iteration" }

        val denominator = if (iteration % 4 == 0) 2 * (1 + random.next(500_000)) else 1 + random.next(1_000_000)
        val divisor = BigInteger.valueOf(denominator.toLong())
        val quotientLimit = maxSafe / divisor
        val ratioQuotient = randomSafe().mod(quotientLimit / two) * two +
            if (iteration % 8 == 4) BigInteger.ONE else BigInteger.ZERO
        val ratioRemainder = if (iteration % 4 == 0) divisor / two else BigInteger.valueOf(random.next(denominator).toLong())
        val unsignedNumerator = ratioQuotient * divisor + ratioRemainder
        val numerator = if (random.next(2) == 0) unsignedNumerator.negate() else unsignedNumerator

        val rounded = Exact.roundRatio(numerator, divisor)
        val (ratioBase, remainder) = numerator.abs().divideAndRemainder(divisor)
        val roundedMagnitude = ratioBase + if (remainder.shiftLeft(1) > divisor ||
            (remainder.shiftLeft(1) == divisor && ratioBase.testBit(0))) BigInteger.ONE else BigInteger.ZERO
        val expectedRounded = if (numerator.signum() < 0) roundedMagnitude.negate() else roundedMagnitude
        check(BigInteger.valueOf(rounded) == expectedRounded) { "Ties-to-even $seed/$iteration" }
        check(Exact.roundRatio(numerator.negate(), divisor) == -rounded) { "Rounding symmetry $seed/$iteration" }

        digest.update("$minor,$moneyInput,$randomDisplayMinor,$randomDisplay,$boundaryDisplayMinor,$boundaryDisplay,$quantity,$quantityInput,$scaledQuantity,$unitPrice,$amount,$numerator,$denominator,$rounded\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun expectedDaysInMonth(year: Int, month: Int): Int = when (month) {
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

private fun shiftCivilDate(date: String, delta: Int): String {
    val parts = date.split('-').map(String::toInt)
    var year = parts[0]
    var month = parts[1]
    var day = parts[2]
    val direction = if (delta < 0) -1 else 1
    repeat(kotlin.math.abs(delta)) {
        day += direction
        if (direction > 0 && day > expectedDaysInMonth(year, month)) {
            day = 1
            month += 1
            if (month > 12) { month = 1; year += 1 }
        } else if (direction < 0 && day < 1) {
            month -= 1
            if (month < 1) { month = 12; year -= 1 }
            day = expectedDaysInMonth(year, month)
        }
    }
    return dateText(year, month, day)
}

private fun calendarPropertyScenario(seed: Long, iterations: Int): String {
    val random = PropertyRandom(seed)
    val digest = MessageDigest.getInstance("SHA-256")
    val policies = listOf(ShortMonthPolicy.LAST_DAY, ShortMonthPolicy.SKIP, ShortMonthPolicy.NEXT_MONTH)
    repeat(iterations) { iteration ->
        val year = when (iteration) { 0 -> 1; 1 -> 9999; else -> 2 + random.next(9997) }
        val month = 1 + random.next(12)
        val day = 1 + random.next(expectedDaysInMonth(year, month))
        val date = dateText(year, month, day)
        val monthText = date.substring(0, 7)
        val brazilian = "${day.toString().padStart(2, '0')}/${month.toString().padStart(2, '0')}/${year.toString().padStart(4, '0')}"
        check(Dates.daysInMonth(year, month) == expectedDaysInMonth(year, month)) { "Month length $seed/$iteration" }
        check(Dates.parseBrazilianDate(brazilian) == date) { "Civil date parse $seed/$iteration" }

        val sourceMonthIndex = (year - 1) * 12 + month - 1
        val targetMonthIndex = random.next(119_987)
        val offset = targetMonthIndex - sourceMonthIndex
        val targetYear = targetMonthIndex / 12 + 1
        val targetMonth = targetMonthIndex % 12 + 1
        val expectedMonth = dateText(targetYear, targetMonth, 1).substring(0, 7)
        check(Dates.monthAtOffset(monthText, offset.toLong()) == expectedMonth) { "Month offset $seed/$iteration" }

        val policy = policies[random.next(policies.size)]
        val policyText = when (policy) {
            ShortMonthPolicy.LAST_DAY -> "last-day"
            ShortMonthPolicy.SKIP -> "skip"
            ShortMonthPolicy.NEXT_MONTH -> "next-month"
        }
        val targetLastDay = expectedDaysInMonth(targetYear, targetMonth)
        val expectedMonthlyDate = when {
            day <= targetLastDay -> dateText(targetYear, targetMonth, day)
            policy == ShortMonthPolicy.SKIP -> null
            policy == ShortMonthPolicy.LAST_DAY -> dateText(targetYear, targetMonth, targetLastDay)
            else -> {
                val nextMonthIndex = targetMonthIndex + 1
                dateText(nextMonthIndex / 12 + 1, nextMonthIndex % 12 + 1, 1)
            }
        }
        check(Recurrences.addMonths(date, offset.toLong(), policy) == expectedMonthlyDate) { "Monthly date $seed/$iteration" }

        var delta = random.next(721) - 360
        if (year == 1) delta = kotlin.math.abs(delta)
        if (year == 9999) delta = -kotlin.math.abs(delta)
        val expectedShift = shiftCivilDate(date, delta)
        check(Recurrences.addDays(date, delta.toLong()) == expectedShift) { "Daily date $seed/$iteration" }
        digest.update("$date,$brazilian,$expectedMonth,$offset,$policyText,${expectedMonthlyDate ?: "null"},$delta,$expectedShift\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

private fun projectionScenario(name: String): String {
    val income = Movement("income", "Receita", Direction.INCOME, MoneyType.DIGITAL, 1000, Nature.REALIZED, occurredOn = "2026-09-01", settledOn = "2026-10-02", settledTime = "12:00")
    val expense = Movement("expense", "Despesa", Direction.EXPENSE, MoneyType.PHYSICAL, 1200, Nature.REALIZED, occurredOn = "2026-09-03", settledOn = "2026-10-02", settledTime = "08:00")
    val pending = Movement("pending", "Pendente", Direction.EXPENSE, MoneyType.DIGITAL, 500, Nature.COMMITMENT, occurredOn = "2026-09-01", plannedSettlementOn = "2026-09-15")
    val forecast = Movement("forecast", "Previsto", Direction.INCOME, MoneyType.DIGITAL, 200, Nature.FORECAST, expectedOn = "2026-11-30", plannedSettlementOn = "2026-11-30")
    val transferOut = Movement("transfer-out", "Transferência", Direction.EXPENSE, MoneyType.DIGITAL, 50, Nature.REALIZED, settledOn = "2026-10-03", flowKind = FlowKind.TRANSFER)
    val transferIn = transferOut.copy(id = "transfer-in", direction = Direction.INCOME, moneyType = MoneyType.PHYSICAL)
    val old = expense.copy(id = "old", amountMinor = 100, settledOn = "2026-09-01", settledTime = null)
    val edited = old.copy(amountMinor = name.removePrefix("retroactive-").toLongOrNull() ?: 300)
    val records = when (name) {
        "timed" -> listOf(income, expense)
        "untimed" -> listOf(income, expense.copy(settledTime = null))
        "retroactive" -> listOf(income, expense, pending, forecast, transferOut, transferIn, edited)
        "overflow" -> listOf(income.copy(amountMinor = Exact.MAX_SAFE_INTEGER))
        "invalid-date" -> listOf(income.copy(settledOn = "2026-02-30"))
        "invalid-state" -> listOf(pending.copy(settledOn = "2026-10-02"))
        "invalid-card" -> listOf(income.copy(cardId = "card"))
        "invalid-time" -> listOf(income.copy(settledTime = "24:00"))
        in listOf("retroactive-1", "retroactive-100", "retroactive-1000", "retroactive-1000000") -> listOf(income, expense, pending, forecast, transferOut, transferIn, edited)
        else -> error("Unknown scenario")
    }
    val result = if (name.startsWith("retroactive")) Movements.projectCashMonths(records, listOf(old), CashOpening("2026-10", OpeningCash(800, 100)), "2026-10-15", "2026-11")
        else listOf(Movements.summarizeMonth(records, "2026-10", if (name == "overflow") 1 else 900))
    return result.joinToString(";") { s -> listOf(s.openingBalanceMinor, s.inflowMinor, s.outflowMinor, s.realizedInflowMinor, s.committedInflowMinor, s.forecastInflowMinor, s.realizedOutflowMinor, s.committedOutflowMinor, s.forecastOutflowMinor, s.closingBalanceMinor, s.lowestBalanceMinor, s.lowestBalanceOn, s.lowestBalanceTime ?: "null").joinToString(",") }
}

/** Line-oriented test adapter; never included in the Android application. */
fun main() {
    generateSequence(::readlnOrNull).forEach { line ->
        val args = line.split('\t')
        val result = try {
            when (args[0]) {
                "money" -> Money.parseBrlToMinor(args[1])
                "input" -> Money.brlInputFromMinor(args[1].toLong())
                "format" -> Money.formatBrl(args[1].toLong())
                "quantity" -> Exact.parseQuantity(args[1])
                "formatQuantity" -> Exact.formatQuantity(args[1].toLong())
                "amount" -> Exact.amountForQuantity(args[1].toLong(), args[2].toLong())
                "round" -> Exact.roundRatio(BigInteger(args[1]), BigInteger(args[2]))
                "allocate" -> Exact.allocateMinor(args[1].toLong(), args[2].toInt()).joinToString(",")
                "allocate-property" -> allocationPropertyScenario(args[1].toLong(), args[2].toInt())
                "exact-property" -> exactPropertyScenario(args[1].toLong(), args[2].toInt())
                "calendar-property" -> calendarPropertyScenario(args[1].toLong(), args[2].toInt())
                "date" -> Dates.parseBrazilianDate(args[1])
                "month" -> Dates.monthAtOffset(args[1], args[2].toLong())
                "projection" -> projectionScenario(args[1])
                "planning" -> planningScenario(args[1])
                "recurrence" -> recurrenceScenario(args[1])
                "recurrence-next-boundary" -> recurrenceBoundaryScenario()
                "recurrence-completion-boundary" -> recurrenceCompletionBoundaryScenario()
                "recurrence-completion-property" -> recurrenceCompletionPropertyScenario(args[1].toLong(), args[2].toInt())
                "simpleForecast" -> simpleForecastScenario(args[1] == "same")
                "recurrence-property" -> recurrencePropertyScenario(args[1].toLong(), args[2].toInt())
                "cash-property" -> cashPropertyScenario(args[1].toLong(), args[2].toInt())
                "addMonths" -> Recurrences.addMonths(args[1], args[2].toLong(), ShortMonthPolicy.valueOf(args[3]))
                "addDays" -> Recurrences.addDays(args[1], args[2].toLong())
                else -> error("Unknown test operation")
            }?.toString() ?: "null"
        } catch (_: IllegalArgumentException) { "error" }
        println(result)
    }
}
