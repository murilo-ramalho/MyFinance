package br.com.myfinance.domain

import java.math.BigInteger

/** Arithmetic compatible with JavaScript's safe integer range and the existing ledger. */
object Exact {
    const val MAX_SAFE_INTEGER: Long = 9_007_199_254_740_991
    const val QUANTITY_SCALE: Long = 1_000_000
    private val max = BigInteger.valueOf(MAX_SAFE_INTEGER)
    private val quantityPattern = Regex("^\\d+(?:[,.]\\d{1,6})?$")

    fun safe(value: BigInteger): Long {
        require(value.abs() <= max) { "O resultado excede o limite de precisão." }
        return value.toLong()
    }

    fun requireSafe(value: Long, positive: Boolean = false) {
        require(value in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER && (!positive || value > 0))
    }

    /** Round ties to even, including negative values. */
    fun roundRatio(numerator: BigInteger, denominator: BigInteger): Long {
        require(denominator.signum() > 0)
        val (quotient, remainder) = numerator.abs().divideAndRemainder(denominator)
        val comparison = remainder.shiftLeft(1).compareTo(denominator)
        val rounded = if (comparison > 0 || (comparison == 0 && quotient.testBit(0))) quotient + BigInteger.ONE else quotient
        return safe(if (numerator.signum() < 0) rounded.negate() else rounded)
    }

    fun allocateMinor(total: Long, count: Int): List<Long> {
        requireSafe(total, positive = true)
        require(count > 0 && count <= 1200 && count.toLong() <= total)
        val quotient = total / count
        val remainder = total % count
        return List(count) { quotient + if (it.toLong() < remainder) 1 else 0 }
    }

    fun parseQuantity(text: String): Long? {
        val value = text.trim()
        if (!quantityPattern.matches(value)) return null
        val parts = value.replace(',', '.').split('.')
        val fraction = parts.getOrElse(1) { "" }.padEnd(6, '0')
        val scaled = BigInteger(parts[0]) * BigInteger.valueOf(QUANTITY_SCALE) + BigInteger(fraction)
        return if (scaled.signum() > 0 && scaled <= max) scaled.toLong() else null
    }

    fun formatQuantity(scaled: Long): String {
        requireSafe(scaled)
        val absolute = kotlin.math.abs(scaled)
        val fraction = (absolute % QUANTITY_SCALE).toString().padStart(6, '0').trimEnd('0')
        return (if (scaled < 0) "-" else "") + (absolute / QUANTITY_SCALE) + if (fraction.isEmpty()) "" else ",$fraction"
    }

    fun amountForQuantity(quantity: Long, unitPriceMinor: Long): Long {
        requireSafe(quantity, positive = true)
        requireSafe(unitPriceMinor, positive = true)
        return roundRatio(BigInteger.valueOf(quantity) * BigInteger.valueOf(unitPriceMinor), BigInteger.valueOf(QUANTITY_SCALE))
    }
}
