package br.com.myfinance.domain

import java.math.BigInteger
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

enum class Direction { INCOME, EXPENSE }
enum class Nature { REALIZED, COMMITMENT, FORECAST }
enum class MoneyType { DIGITAL, PHYSICAL }
enum class FlowKind { EXTERNAL, TRANSFER, INVESTMENT, REFUND, INVESTMENT_DIVIDEND }
enum class PaymentMethod { DEBIT, PIX, TRANSFER, PHYSICAL_CASH, CREDIT_CARD, DIGITAL_OTHER }

data class Movement(
    val id: String, val title: String, val direction: Direction, val moneyType: MoneyType,
    val amountMinor: Long, val nature: Nature, val occurredOn: String? = null,
    val expectedOn: String? = null, val plannedSettlementOn: String? = null,
    val settledOn: String? = null, val occurredTime: String? = null, val settledTime: String? = null,
    val cardId: String? = null, val projectId: String? = null, val paymentMethod: PaymentMethod? = null,
    val flowKind: FlowKind? = null, val displayOn: String? = null, val currency: String = "BRL",
    val accountId: String? = null, val categoryId: String? = null, val recurrenceKey: String? = null,
)

data class MonthSummary(
    val month: String, val currency: String = "BRL", val openingBalanceMinor: Long,
    val inflowMinor: Long, val outflowMinor: Long,
    val realizedInflowMinor: Long, val committedInflowMinor: Long, val forecastInflowMinor: Long,
    val realizedOutflowMinor: Long, val committedOutflowMinor: Long, val forecastOutflowMinor: Long,
    val closingBalanceMinor: Long, val lowestBalanceMinor: Long, val lowestBalanceOn: String,
    val lowestBalanceTime: String?,
)

data class OpeningCash(val digital: Long, val physical: Long)
data class CashOpening(val month: String, val cash: OpeningCash)
enum class SafeSpendScenario { CONSERVATIVE, EXPECTED }
data class SafeSpendOptions(val openingBalanceMinor: Long, val asOf: String, val horizonDate: String, val protectedMinor: Long, val cushionMinor: Long, val scenario: SafeSpendScenario)
data class SafeSpendEstimate(
    val asOf: String, val horizonDate: String, val scenario: SafeSpendScenario,
    val currentCashMinor: Long, val lowestProjectedBalanceMinor: Long, val lowestBalanceOn: String,
    val firstInsufficientOn: String?, val protectedMinor: Long, val cushionMinor: Long, val spendableMinor: Long,
)

object Movements {
    private val civilPattern = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val timePattern = Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$")
    private val dateFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

    fun validateDate(date: String) {
        require(civilPattern.matches(date) && date.substring(0, 4) != "0000")
        try { LocalDate.parse(date, dateFormatter) } catch (error: java.time.DateTimeException) { throw IllegalArgumentException("Invalid civil date", error) }
    }

    fun validate(m: Movement) {
        require(m.id.isNotBlank() && m.title.isNotBlank() && m.currency == "BRL")
        Exact.requireSafe(m.amountMinor, positive = true)
        listOfNotNull(m.occurredOn, m.expectedOn, m.plannedSettlementOn, m.settledOn, m.displayOn).forEach(::validateDate)
        if (m.occurredTime != null) require(m.occurredOn != null && timePattern.matches(m.occurredTime))
        if (m.settledTime != null) require(m.settledOn != null && timePattern.matches(m.settledTime))
        require(m.cardId == null || (m.cardId.isNotBlank() && m.direction == Direction.EXPENSE && m.moneyType == MoneyType.DIGITAL && m.nature != Nature.REALIZED))
        require(m.projectId == null || m.projectId.isNotBlank())
        m.paymentMethod?.let { method ->
            require((method == PaymentMethod.PHYSICAL_CASH) == (m.moneyType == MoneyType.PHYSICAL))
            require((method == PaymentMethod.CREDIT_CARD) == (m.cardId != null))
            require(method !in listOf(PaymentMethod.DEBIT, PaymentMethod.CREDIT_CARD) || m.direction == Direction.EXPENSE)
            require(method != PaymentMethod.DIGITAL_OTHER || m.direction == Direction.INCOME)
        }
        if (m.nature == Nature.REALIZED) require(m.settledOn != null && m.plannedSettlementOn == null)
        else require(m.settledOn == null && m.plannedSettlementOn != null)
    }

    private fun add(a: Long, b: Long): Long = Exact.safe(BigInteger.valueOf(a) + BigInteger.valueOf(b))
    private fun signed(m: Movement) = if (m.direction == Direction.INCOME) m.amountMinor else -m.amountMinor
    fun cashDate(m: Movement): String? = m.settledOn ?: m.plannedSettlementOn

    fun currentCashByType(records: List<Movement>, month: String, asOf: String, opening: OpeningCash): OpeningCash {
        validateDate(asOf); require(asOf.substring(0, 7) == month)
        Exact.requireSafe(opening.digital); Exact.requireSafe(opening.physical)
        var digital = opening.digital; var physical = opening.physical
        for (m in records) {
            validate(m)
            if (m.nature != Nature.REALIZED || m.settledOn == null || m.settledOn.substring(0, 7) != month || m.settledOn > asOf) continue
            if (m.moneyType == MoneyType.DIGITAL) digital = add(digital, signed(m)) else physical = add(physical, signed(m))
        }
        return OpeningCash(digital, physical)
    }

    fun estimateSafeToSpend(records: List<Movement>, options: SafeSpendOptions): SafeSpendEstimate {
        validateDate(options.asOf); validateDate(options.horizonDate); require(options.horizonDate >= options.asOf)
        Exact.requireSafe(options.openingBalanceMinor); Exact.requireSafe(options.protectedMinor); Exact.requireSafe(options.cushionMinor)
        require(options.protectedMinor >= 0 && options.cushionMinor >= 0)
        var current = options.openingBalanceMinor
        for (m in records) {
            validate(m)
            if (m.nature == Nature.REALIZED && m.settledOn != null && m.settledOn.substring(0, 7) == options.asOf.substring(0, 7) && m.settledOn <= options.asOf) current = add(current, signed(m))
        }
        val dailyFlows = sortedMapOf<String, Long>()
        for (m in records) {
            if (m.nature == Nature.REALIZED) continue
            val date = cashDate(m) ?: continue
            if (date > options.horizonDate || (options.scenario == SafeSpendScenario.CONSERVATIVE && m.direction == Direction.INCOME && m.nature == Nature.FORECAST)) continue
            val projectedDate = maxOf(date, options.asOf)
            dailyFlows[projectedDate] = add(dailyFlows[projectedDate] ?: 0, signed(m))
        }
        var balance = current; var lowest = current; var lowestOn = options.asOf
        val floor = add(options.protectedMinor, options.cushionMinor)
        var firstInsufficient: String? = if (current < floor) options.asOf else null
        for ((date, flow) in dailyFlows) {
            balance = add(balance, flow)
            if (firstInsufficient == null && balance < floor) firstInsufficient = date
            if (balance < lowest) { lowest = balance; lowestOn = date }
        }
        // Match the reference's final safe-range check, including a negative result.
        val spendable = Exact.safe(BigInteger.valueOf(lowest) - BigInteger.valueOf(options.protectedMinor) - BigInteger.valueOf(options.cushionMinor))
        return SafeSpendEstimate(options.asOf, options.horizonDate, options.scenario, current, lowest, lowestOn, firstInsufficient, options.protectedMinor, options.cushionMinor, spendable)
    }

    fun projectAnnualIncome(records: List<Movement>, year: Int, asOf: String): Long {
        validateDate(asOf); require(year in 1..9999)
        val prefix = "${year.toString().padStart(4, '0')}-"
        require(asOf.startsWith(prefix))
        var total = BigInteger.ZERO
        for (m in records) {
            validate(m)
            if (m.direction != Direction.INCOME || (m.flowKind != null && m.flowKind != FlowKind.EXTERNAL)) continue
            val date = cashDate(m) ?: continue
            if (m.nature == Nature.REALIZED && date > asOf) continue
            val projected = if (m.nature != Nature.REALIZED && date < asOf) asOf else date
            if (projected >= "${prefix}01-01" && projected <= "${prefix}12-31") total += BigInteger.valueOf(m.amountMinor)
        }
        return Exact.safe(total)
    }

    fun summarizeMonth(records: List<Movement>, month: String, opening: Long): MonthSummary {
        Dates.monthAtOffset(month, 0)
        Exact.requireSafe(opening)
        records.forEach(::validate)
        val flows = records.filter { cashDate(it)?.startsWith("$month-") == true }
            .sortedWith(compareBy<Movement> { cashDate(it) }.thenBy { it.id })
        var inflow = 0L; var outflow = 0L
        val buckets = mutableMapOf<Pair<Direction, Nature>, Long>()
        var balance = opening; var lowest = opening; var lowestOn = "$month-01"; var lowestTime: String? = null
        for ((date, daily) in flows.groupBy { cashDate(it)!! }) {
            var net = 0L; var dailyIn = 0L; var dailyOut = 0L
            val minutes = sortedMapOf<String, Long>()
            var allTimesKnown = true
            for (m in daily) {
                val amount = signed(m)
                net = add(net, amount)
                if (m.settledTime == null) allTimesKnown = false
                else minutes[m.settledTime] = add(minutes[m.settledTime] ?: 0, amount)
                if (m.flowKind == FlowKind.TRANSFER) continue
                if (m.direction == Direction.INCOME) dailyIn = add(dailyIn, m.amountMinor)
                else dailyOut = add(dailyOut, m.amountMinor)
                val key = m.direction to m.nature
                buckets[key] = add(buckets[key] ?: 0, m.amountMinor)
            }
            inflow = add(inflow, dailyIn); outflow = add(outflow, dailyOut)
            if (allTimesKnown) {
                var timed = balance
                for ((time, flow) in minutes) {
                    timed = add(timed, flow)
                    if (timed < lowest) { lowest = timed; lowestOn = date; lowestTime = time }
                }
            }
            balance = add(balance, net)
            if (balance < lowest) { lowest = balance; lowestOn = date; lowestTime = null }
        }
        fun bucket(direction: Direction, nature: Nature) = buckets[direction to nature] ?: 0L
        return MonthSummary(month, openingBalanceMinor = opening, inflowMinor = inflow, outflowMinor = outflow,
            realizedInflowMinor = bucket(Direction.INCOME, Nature.REALIZED), committedInflowMinor = bucket(Direction.INCOME, Nature.COMMITMENT),
            forecastInflowMinor = bucket(Direction.INCOME, Nature.FORECAST), realizedOutflowMinor = bucket(Direction.EXPENSE, Nature.REALIZED),
            committedOutflowMinor = bucket(Direction.EXPENSE, Nature.COMMITMENT), forecastOutflowMinor = bucket(Direction.EXPENSE, Nature.FORECAST),
            closingBalanceMinor = balance, lowestBalanceMinor = lowest, lowestBalanceOn = lowestOn, lowestBalanceTime = lowestTime)
    }

    fun openingCashForMonth(records: List<Movement>, baseline: List<Movement>, opening: CashOpening, month: String): OpeningCash {
        Dates.monthAtOffset(opening.month, 0); Dates.monthAtOffset(month, 0)
        require(month >= opening.month)
        Exact.requireSafe(opening.cash.digital); Exact.requireSafe(opening.cash.physical)
        var digital = BigInteger.valueOf(opening.cash.digital); var physical = BigInteger.valueOf(opening.cash.physical)
        fun apply(items: List<Movement>, limit: String, multiplier: Int) {
            for (m in items) {
                validate(m)
                if (m.nature != Nature.REALIZED || m.settledOn == null || m.settledOn.substring(0, 7) >= limit) continue
                val amount = BigInteger.valueOf(signed(m)) * BigInteger.valueOf(multiplier.toLong())
                if (m.moneyType == MoneyType.DIGITAL) digital += amount else physical += amount
            }
        }
        apply(records, month, 1); apply(baseline, opening.month, -1)
        return OpeningCash(Exact.safe(digital), Exact.safe(physical))
    }

    fun projectCashMonths(records: List<Movement>, baseline: List<Movement>, opening: CashOpening, asOf: String, through: String): List<MonthSummary> {
        validateDate(asOf); Dates.monthAtOffset(through, 0)
        val start = asOf.substring(0, 7)
        require(through >= start)
        val cash = openingCashForMonth(records, baseline, opening, start)
        var balance = add(cash.digital, cash.physical)
        val projected = records.map { m ->
            validate(m)
            if (m.nature != Nature.REALIZED && m.plannedSettlementOn!! < asOf) m.copy(plannedSettlementOn = asOf) else m
        }
        val result = mutableListOf<MonthSummary>()
        var month = start
        while (true) {
            val summary = summarizeMonth(projected, month, balance)
            result.add(summary); balance = summary.closingBalanceMinor
            if (month == through) break
            month = Dates.monthAtOffset(month, 1)
        }
        return result
    }
}
