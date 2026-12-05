package br.com.myfinance.domain

import java.math.BigInteger

object Money {
    private val amount = Regex("^(?:\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,\\d{1,2})?$")

    fun parseBrlToMinor(input: String, allowNegative: Boolean = false, allowZero: Boolean = false): Long? {
        val value = input.trim()
        val negative = value.startsWith('-')
        if (negative && !allowNegative) return null
        val unsigned = if (negative) value.substring(1) else value
        if (!amount.matches(unsigned)) return null
        val parts = unsigned.split(',')
        val cents = BigInteger(parts[0].replace(".", "")) * BigInteger.valueOf(100) +
            BigInteger(parts.getOrElse(1) { "" }.padEnd(2, '0'))
        if (cents.signum() == 0 && !allowZero || cents > BigInteger.valueOf(Exact.MAX_SAFE_INTEGER)) return null
        return (if (negative) cents.negate() else cents).toLong()
    }

    fun brlInputFromMinor(minor: Long): String {
        Exact.requireSafe(minor, positive = true)
        return "${minor / 100},${(minor % 100).toString().padStart(2, '0')}"
    }

    fun formatBrl(minor: Long): String {
        Exact.requireSafe(minor)
        val absolute = kotlin.math.abs(minor)
        val whole = (absolute / 100).toString().reversed().chunked(3).joinToString(".").reversed()
        return (if (minor < 0) "-" else "") + "R$\u00a0$whole,${(absolute % 100).toString().padStart(2, '0')}"
    }
}
