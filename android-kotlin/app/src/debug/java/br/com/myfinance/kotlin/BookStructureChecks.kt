package br.com.myfinance.kotlin

import br.com.myfinance.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

/** Partial checks only. Passing does not mean financial invariants have been validated. */
object BookStructureChecks {
    private val tables = listOf("movements", "accounts", "categories", "projects", "cards", "preferences", "operations", "obligations", "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules", "recurrenceExceptions", "stockItems", "stockLots", "stockUses", "productionCosts", "assets", "trades", "tools")
    private val timestampPattern = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$")
    private val timestampFormat = DateTimeFormatterBuilder().appendInstant(3).toFormatter()

    private fun string(obj: JSONObject, field: String): String = obj.get(field) as? String ?: throw IllegalArgumentException("Campo inválido")
    private fun required(obj: JSONObject, field: String): String = string(obj, field).also { require(it.isNotBlank()) }
    private fun array(obj: JSONObject, field: String): JSONArray = obj.get(field) as? JSONArray ?: throw IllegalArgumentException("Lista inválida")
    private fun nullableString(obj: JSONObject, field: String, optional: Boolean = false): String? {
        if (optional && !obj.has(field)) return null
        val value = obj.get(field)
        return if (value == JSONObject.NULL) null else value as? String ?: throw IllegalArgumentException("Campo inválido")
    }
    private inline fun <reified T : Enum<T>> enumValue(value: String): T = try {
        java.lang.Enum.valueOf(T::class.java, value.replace('-', '_').uppercase(java.util.Locale.ROOT))
    } catch (_: IllegalArgumentException) { throw IllegalArgumentException("Opção inválida") }
    private fun safeInteger(obj: JSONObject, field: String): Long {
        val number = obj.get(field) as? Number ?: throw IllegalArgumentException("Número inválido")
        val integer = try { BigDecimal(number.toString()).longValueExact() } catch (_: ArithmeticException) { throw IllegalArgumentException("Número inválido") }
        Exact.requireSafe(integer)
        return integer
    }

    fun check(book: JSONObject) {
        require(safeInteger(book, "version") == 1L)
        Dates.monthAtOffset(string(book, "openingMonth"), 0)
        require(safeInteger(book, "cushionMinor") >= 0)
        for (table in tables) {
            val ids = mutableSetOf<String>(); val rows = array(book, table)
            for (i in 0 until rows.length()) require(ids.add(required(rows.getJSONObject(i), "id")))
        }
        val baseline = array(book, "baselineMovements")
        for (i in 0 until baseline.length()) validateMovement(baseline.getJSONObject(i))
        val requests = array(book, "requests"); val requestIds = mutableSetOf<String>()
        for (i in 0 until requests.length()) {
            val request = requests.getJSONObject(i)
            require(requestIds.add(required(request, "id")))
            required(request, "content")
        }
        val audit = array(book, "audit"); val auditIds = mutableSetOf<String>()
        for (i in 0 until audit.length()) {
            val entry = audit.getJSONObject(i)
            val requestId = string(entry, "requestId")
            require(requestId in requestIds && auditIds.add(requestId))
            string(entry, "kind"); string(entry, "reason")
            val date = string(entry, "recordedAt")
            require(timestampPattern.matches(date))
            val parsed = try { Instant.parse(date) } catch (_: java.time.DateTimeException) { throw IllegalArgumentException("Data inválida") }
            require(timestampFormat.format(parsed) == date)
            val changes = array(entry, "changes")
            for (j in 0 until changes.length()) {
                val change = changes.getJSONObject(j)
                require(string(change, "table") in tables || string(change, "table") == "settings")
                string(change, "id")
                require(change.has("before") && change.has("after"))
            }
        }
        require(requestIds.size == auditIds.size)
        val references = mapOf("accountId" to "accounts", "categoryId" to "categories", "projectId" to "projects", "cardId" to "cards")
        val idsByTable = references.values.associateWith { table ->
            val items = array(book, table)
            (0 until items.length()).map { string(items.getJSONObject(it), "id") }.toSet()
        }
        val movements = array(book, "movements")
        for (i in 0 until movements.length()) {
            val row = movements.getJSONObject(i)
            validateMovement(row)
            for (derived in listOf("operationId", "obligationId", "displayOn")) require(nullableString(row, derived, true).isNullOrEmpty())
            for ((field, table) in references) {
                val id = nullableString(row, field, true)
                if (!id.isNullOrEmpty()) require(id in idsByTable.getValue(table))
            }
        }
        val accounts = array(book, "accounts")
        for (i in 0 until accounts.length()) {
            val account = accounts.getJSONObject(i)
            required(account, "name")
            val opened = string(account, "openingOn"); Movements.validateDate(opened)
            safeInteger(account, "openingMinor")
            require(string(account, "currency") == "BRL")
            val kind = string(account, "kind"); require(kind == "cash" || kind == "investment")
            require(string(account, "moneyType") in listOf("digital", "physical"))
            val eligible = account.get("eligible") as? Boolean ?: throw IllegalArgumentException("Conta inválida")
            require(kind != "investment" || !eligible)
            require(opened.substring(0, 7) == string(book, "openingMonth") && opened.endsWith("-01"))
        }
        val categories = array(book, "categories")
        for (i in 0 until categories.length()) {
            val category = categories.getJSONObject(i); required(category, "name")
            if (category.has("type")) require(string(category, "type") in listOf("project", "unexpected", "leisure", "recurring", "extra", "custom"))
        }
        val projects = array(book, "projects")
        for (i in 0 until projects.length()) {
            val project = projects.getJSONObject(i); required(project, "name"); required(project, "description")
            val start = nullableString(project, "effectiveFrom", true); val end = nullableString(project, "closedOn", true)
            start?.let(Movements::validateDate); end?.let(Movements::validateDate)
            require(start == null || end == null || end >= start)
        }
        val cards = array(book, "cards")
        for (i in 0 until cards.length()) required(cards.getJSONObject(i), "name")
    }

    private fun validateMovement(row: JSONObject) {
        val method = if (row.has("paymentMethod")) enumValue<PaymentMethod>(string(row, "paymentMethod")) else null
        val m = Movement(
            id = string(row, "id"), title = string(row, "title"), currency = string(row, "currency"),
            direction = enumValue(string(row, "direction")), moneyType = enumValue(string(row, "moneyType")),
            amountMinor = safeInteger(row, "amountMinor"), nature = enumValue(string(row, "nature")),
            occurredOn = nullableString(row, "occurredOn"), expectedOn = nullableString(row, "expectedOn"),
            plannedSettlementOn = nullableString(row, "plannedSettlementOn"), settledOn = nullableString(row, "settledOn"),
            occurredTime = nullableString(row, "occurredTime", true), settledTime = nullableString(row, "settledTime", true),
            cardId = nullableString(row, "cardId"), projectId = nullableString(row, "projectId"), paymentMethod = method,
        )
        Movements.validate(m)
    }
}
