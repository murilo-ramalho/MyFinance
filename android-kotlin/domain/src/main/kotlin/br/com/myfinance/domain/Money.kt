package br.com.myfinance.domain

import java.math.BigInteger

object Money {
    private val amount = Regex("^(?:\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,\\d{1,2})?$")

    fun parseBrlToMinor(input: String): Long? {
        val value = input.trim()
        if (!amount.matches(value)) return null
        val parts = value.split(',')
        val cents = BigInteger(parts[0].replace(".", "")) * BigInteger.valueOf(100) +
            BigInteger(parts.getOrElse(1) { "" }.padEnd(2, '0'))
        return if (cents.signum() > 0 && cents <= BigInteger.valueOf(Exact.MAX_SAFE_INTEGER)) cents.toLong() else null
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
