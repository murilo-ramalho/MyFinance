package br.com.myfinance.kotlin.queries

import br.com.myfinance.domain.CashOpening
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.OpeningCash
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.SafeSpendEstimate
import br.com.myfinance.domain.SafeSpendOptions
import br.com.myfinance.domain.SafeSpendScenario
import org.json.JSONObject
import java.math.BigInteger

/** Eligible cash and protected reserves used by the safe-to-spend indicator. */
object BookSafeSpendQueries {
    fun estimate(book: JSONObject, asOf: String, scenario: SafeSpendScenario): SafeSpendEstimate? {
        Movements.validateDate(asOf)
        val eligibleAccountIds = rows(book, "accounts").filter {
            it.optString("kind") == "cash" && it.optBoolean("eligible")
        }.map { it.getString("id") }.toSet()
        fun eligible(movement: br.com.myfinance.domain.Movement): Boolean =
            if (movement.accountId != null) movement.accountId in eligibleAccountIds
            else movement.flowKind !in setOf(
                br.com.myfinance.domain.FlowKind.INVESTMENT,
                br.com.myfinance.domain.FlowKind.INVESTMENT_DIVIDEND,
            )

        val horizon = when (preference(book, "safe-horizon") ?: "next-income") {
            "next-income" -> BookMovementQueries.nextEligibleIncomeDate(book, asOf, eligibleAccountIds)
            "30-days" -> Recurrences.addDays(asOf, 30)
            "90-days" -> Recurrences.addDays(asOf, 90)
            else -> throw IllegalArgumentException("Horizonte do disponível inválido.")
        } ?: return null
        val movements = BookMovementQueries.cashFlows(book, horizon).map { it.movement }.filter(::eligible)
        val baseline = BookMovementQueries.baselineMovements(book).filter(::eligible)

        val openingMonth = book.getString("openingMonth")
        val eligibleAccounts = rows(book, "accounts").filter {
            it.optString("kind") == "cash" && it.optBoolean("eligible")
        }
        val digitalOpening = eligibleAccounts.filter { it.optString("moneyType") == "digital" }
            .fold(BigInteger.ZERO) { total, account -> total + BigInteger.valueOf(account.getLong("openingMinor")) }
        val physicalOpening = eligibleAccounts.filter { it.optString("moneyType") == "physical" }
            .fold(BigInteger.ZERO) { total, account -> total + BigInteger.valueOf(account.getLong("openingMinor")) }
        val openingCash = OpeningCash(Exact.safe(digitalOpening), Exact.safe(physicalOpening))
        val monthOpening = Movements.openingCashForMonth(
            movements, baseline, CashOpening(openingMonth, openingCash), asOf.substring(0, 7),
        )
        val openingMinor = Exact.safe(BigInteger.valueOf(monthOpening.digital) + BigInteger.valueOf(monthOpening.physical))
        val protectedMinor = rows(book, "reserves").filter { reserve ->
            val accountId = nullableText(reserve, "accountId")
            accountId == null || accountId in eligibleAccountIds
        }.fold(BigInteger.ZERO) { total, reserve -> total + BigInteger.valueOf(reserve.getLong("amountMinor")) }

        return Movements.estimateSafeToSpend(
            movements,
            SafeSpendOptions(
                openingBalanceMinor = openingMinor,
                asOf = asOf,
                horizonDate = horizon,
                protectedMinor = Exact.safe(protectedMinor),
                cushionMinor = book.getLong("cushionMinor"),
                scenario = scenario,
            ),
        )
    }

    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun preference(book: JSONObject, id: String): String? = rows(book, "preferences")
        .firstOrNull { it.optString("id") == id }?.optString("value")

    private fun nullableText(row: JSONObject, field: String): String? =
        if (!row.has(field) || row.isNull(field)) null else row.getString(field)
}
