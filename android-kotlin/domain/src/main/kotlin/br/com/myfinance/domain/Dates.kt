package br.com.myfinance.domain

import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth

object Dates {
    private val brazilian = Regex("^(\\d{2})/(\\d{2})/(\\d{4})$")
    private val monthPattern = Regex("^\\d{4}-(?:0[1-9]|1[0-2])$")

    fun daysInMonth(year: Int, month: Int): Int {
        require(year in 1..9999 && month in 1..12)
        return YearMonth.of(year, month).lengthOfMonth()
    }

    fun parseBrazilianDate(input: String): String? {
        val match = brazilian.matchEntire(input.trim()) ?: return null
        val (day, month, year) = match.destructured
        if (year.toInt() !in 1..9999) return null
        return try { LocalDate.of(year.toInt(), month.toInt(), day.toInt()).toString() } catch (_: DateTimeException) { null }
    }

    fun formatBrazilianDate(date: String): String {
        val parts = date.split('-')
        require(parts.size == 3)
        return "${parts[2]}/${parts[1]}/${parts[0]}"
    }

    fun monthAtOffset(month: String, offset: Long): String {
        require(monthPattern.matches(month) && month.substring(0, 4).toInt() in 1..9999)
        val absolute = (month.substring(0, 4).toLong() * 12) + month.substring(5).toLong() - 1
        require(offset in (12 - absolute)..(119_999 - absolute))
        val result = absolute + offset
        return "${(result / 12).toString().padStart(4, '0')}-${(result % 12 + 1).toString().padStart(2, '0')}"
    }
}
