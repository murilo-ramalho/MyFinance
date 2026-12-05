package br.com.myfinance.domain

import java.math.BigInteger

private fun planningScenario(name: String): String {
    val income = Movement("in", "Receita", Direction.INCOME, MoneyType.DIGITAL, 800, Nature.REALIZED, settledOn = "2026-10-03")
    val expense = Movement("out", "Despesa", Direction.EXPENSE, MoneyType.PHYSICAL, 400, Nature.REALIZED, settledOn = "2026-10-04")
    val overdue = Movement("late", "Atraso", Direction.EXPENSE, MoneyType.DIGITAL, 700, Nature.COMMITMENT, plannedSettlementOn = "2026-09-10")
    val forecast = Movement("next", "Previsão", Direction.INCOME, MoneyType.DIGITAL, 1000, Nature.FORECAST, plannedSettlementOn = "2026-10-20")
    val later = Movement("later", "Obrigação", Direction.EXPENSE, MoneyType.DIGITAL, 600, Nature.COMMITMENT, plannedSettlementOn = "2026-10-25")
    val transfer = income.copy(id = "transfer", amountMinor = 300, flowKind = FlowKind.TRANSFER)
    val records = listOf(income, expense, overdue, forecast, later, transfer)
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

private fun simpleForecastScenario(sameDate: Boolean): String {
    val m = Movement("first", "Venda", Direction.INCOME, MoneyType.DIGITAL, 500, Nature.REALIZED, occurredOn = "2026-01-31", settledOn = if (sameDate) "2026-01-31" else "2026-02-05")
    val r = RecurrenceRule("simple", m.title, 1, RecurrenceKind.MONTHLY, "2026-01-31", 1, count = 4, shortMonthPolicy = ShortMonthPolicy.LAST_DAY, contractual = false, amountMinor = m.amountMinor, direction = m.direction, simpleTemplate = m)
    val exception = RecurrenceException("change", "simple", 1, ExceptionAction.OVERRIDE, date = "2026-02-25", amountMinor = 600)
    return Recurrences.simpleForecasts(r, listOf(exception), setOf("simple:2"), "2026-04-30").joinToString(";") { "${it.id},${it.expectedOn},${it.plannedSettlementOn},${it.amountMinor},${it.nature}" }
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
                "date" -> Dates.parseBrazilianDate(args[1])
                "month" -> Dates.monthAtOffset(args[1], args[2].toLong())
                "projection" -> projectionScenario(args[1])
                "planning" -> planningScenario(args[1])
                "recurrence" -> recurrenceScenario(args[1])
                "simpleForecast" -> simpleForecastScenario(args[1] == "same")
                "addMonths" -> Recurrences.addMonths(args[1], args[2].toLong(), ShortMonthPolicy.valueOf(args[3]))
                "addDays" -> Recurrences.addDays(args[1], args[2].toLong())
                else -> error("Unknown test operation")
            }?.toString() ?: "null"
        } catch (_: IllegalArgumentException) { "error" }
        println(result)
    }
}
