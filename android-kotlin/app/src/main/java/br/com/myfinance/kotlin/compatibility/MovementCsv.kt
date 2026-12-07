package br.com.myfinance.kotlin.compatibility

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Money
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.MoneyType
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class MovementCsvPreview(
    val records: List<Movement>,
    val duplicateIds: List<String>,
    val warnings: List<String>,
)

/** Plain-text movement exchange. This is never used as a vault backup or as executable input. */
object MovementCsv {
    private val columns = listOf(
        "id", "descricao", "tipo", "estado", "valor_brl", "data_fato", "data_prevista_evento", "data_caixa",
        "hora_fato", "hora_caixa", "conta_id", "categoria_id", "projeto_id", "cartao_id", "forma_pagamento",
        "moeda", "natureza_fluxo", "operacao_origem",
    )
    private val legacyColumns = columns.filterNot { it == "forma_pagamento" }
    private val installmentTitle = Regex("\\bINGL[EÊ]S\\s+\\d+\\s*/\\s*\\d+", RegexOption.IGNORE_CASE)
    private val formulaPrefix = Regex("^[\\s]*[=+\\-@\\t\\r]")
    private val exportPrefix = Regex("^'[\\s]*[=+\\-@\\t\\r]")

    fun parse(text: String): List<List<String>> {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "CSV acima do limite de 2 MB." }
        val source = text.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var closedQuote = false

        fun pushCell() {
            row += cell.toString()
            cell.setLength(0)
            closedQuote = false
        }
        fun pushRow() {
            pushCell()
            if (row.any(String::isNotEmpty)) rows += row.toList()
            row.clear()
            require(rows.size <= MAX_RECORDS + 1) { "CSV acima do limite de 10.000 registros." }
        }

        var index = 0
        while (index < source.length) {
            val character = source[index]
            if (quoted) {
                if (character == '"' && source.getOrNull(index + 1) == '"') {
                    cell.append('"')
                    index += 1
                } else if (character == '"') {
                    quoted = false
                    closedQuote = true
                } else {
                    cell.append(character)
                }
            } else when {
                character == '"' && cell.isEmpty() && !closedQuote -> quoted = true
                character == ';' -> pushCell()
                character == '\n' || character == '\r' -> {
                    if (character == '\r' && source.getOrNull(index + 1) == '\n') index += 1
                    pushRow()
                }
                closedQuote -> throw IllegalArgumentException("Texto após fechamento de aspas no CSV.")
                character == '"' -> throw IllegalArgumentException("Aspas inválidas no CSV.")
                else -> cell.append(character)
            }
            require(cell.length <= MAX_CELL_CHARS) { "Campo CSV acima do limite permitido." }
            index += 1
        }
        require(!quoted) { "CSV com aspas não fechadas." }
        if (cell.isNotEmpty() || row.isNotEmpty() || closedQuote) pushRow()
        return rows
    }

    fun preview(text: String, book: JSONObject, today: String): MovementCsvPreview {
        Movements.validateDate(today)
        val rows = parse(text).toMutableList()
        val header = rows.removeFirstOrNull() ?: throw IllegalArgumentException("Cabeçalho CSV incompatível. Use o modelo exportado pelo aplicativo.")
        val selectedColumns = when (header) {
            columns -> columns
            legacyColumns -> legacyColumns
            else -> throw IllegalArgumentException("Cabeçalho CSV incompatível. Use o modelo exportado pelo aplicativo.")
        }
        val accounts = jsonRows(book, "accounts").associateBy { it.optString("id") }
        val categories = jsonRows(book, "categories").map { it.optString("id") }.toSet()
        val projects = jsonRows(book, "projects").map { it.optString("id") }.toSet()
        val cards = jsonRows(book, "cards").map { it.optString("id") }.toSet()
        val existingIds = buildSet {
            jsonRows(book, "movements").forEach { add(it.optString("id")) }
            jsonRows(book, "operations").forEach { add(it.optString("id")) }
            jsonRows(book, "recurrenceRules").forEach { rule ->
                val ruleId = rule.optString("id")
                if (ruleId.isNotBlank()) add("recurrence:$ruleId:0")
            }
        }
        val seen = mutableSetOf<String>()
        val duplicates = linkedSetOf<String>()
        val warnings = mutableListOf("CSV contém registros simples e não substitui o backup cifrado do livro completo.")
        val records = rows.mapIndexed { index, cells ->
            val line = index + 2
            require(cells.size == selectedColumns.size) { "Linha $line com quantidade de colunas inválida." }
            val values = selectedColumns.mapIndexed { columnIndex, column -> column to importedText(cells[columnIndex]) }.toMap()
            require(values["natureza_fluxo"] == "external" && values["operacao_origem"].isNullOrEmpty()) {
                "Linha $line: registro derivado de operação composta. Use o backup cifrado para preservar os vínculos."
            }

            val accountId = values["conta_id"].orEmpty()
            val account = accounts[accountId]
            require(account != null && account.optString("kind") == "cash") { "Linha $line: conta de caixa inexistente." }
            val amount = Money.parseBrlToMinor(values["valor_brl"].orEmpty())
                ?: throw IllegalArgumentException("Linha $line: valor inválido.")
            val direction = enumValueOrNull<Direction>(values["tipo"])
                ?: throw IllegalArgumentException("Linha $line: tipo de movimento inválido.")
            val nature = enumValueOrNull<Nature>(values["estado"])
                ?: throw IllegalArgumentException("Linha $line: estado do movimento inválido.")
            val paymentMethod = values["forma_pagamento"].orEmpty().takeIf(String::isNotEmpty)?.let { value ->
                enumValueOrNull<PaymentMethod>(value)
                    ?: throw IllegalArgumentException("Linha $line: forma de pagamento inválida.")
            }
            val occurredOn = values["data_fato"].orEmpty().takeIf(String::isNotEmpty)
            val cashDate = values["data_caixa"].orEmpty().takeIf(String::isNotEmpty)
            val categoryId = values["categoria_id"].orEmpty().takeIf(String::isNotEmpty)
            val projectId = values["projeto_id"].orEmpty().takeIf(String::isNotEmpty)
            val cardId = values["cartao_id"].orEmpty().takeIf(String::isNotEmpty)
            val record = Movement(
                id = values["id"].orEmpty(),
                title = values["descricao"].orEmpty(),
                direction = direction,
                moneyType = if (account!!.optString("moneyType") == "physical") MoneyType.PHYSICAL else MoneyType.DIGITAL,
                amountMinor = amount,
                nature = nature,
                occurredOn = occurredOn,
                expectedOn = values["data_prevista_evento"].orEmpty().takeIf(String::isNotEmpty),
                plannedSettlementOn = if (nature == Nature.REALIZED) null else cashDate,
                settledOn = if (nature == Nature.REALIZED) cashDate else null,
                occurredTime = values["hora_fato"].orEmpty().takeIf(String::isNotEmpty),
                settledTime = values["hora_caixa"].orEmpty().takeIf(String::isNotEmpty),
                cardId = cardId,
                projectId = projectId,
                paymentMethod = paymentMethod,
                flowKind = FlowKind.EXTERNAL,
                currency = values["moeda"].orEmpty(),
                accountId = accountId,
                categoryId = categoryId,
            )
            try {
                Movements.validate(record)
                require(record.occurredOn == null || record.occurredOn <= today) { "Fato futuro deve permanecer previsto." }
                require(record.nature != Nature.REALIZED || record.settledOn!! <= today) { "Pagamento futuro deve permanecer previsto." }
            } catch (error: Exception) {
                throw IllegalArgumentException("Linha $line: ${error.message ?: "movimento inválido."}")
            }
            require(record.categoryId == null || record.categoryId in categories) { "Linha $line: categoria inexistente." }
            require(record.projectId == null || record.projectId in projects) { "Linha $line: projeto inexistente." }
            require(record.cardId == null || record.cardId in cards) { "Linha $line: cartão inexistente." }
            require(seen.add(record.id)) { "Linha $line: identificador repetido dentro do arquivo." }
            if (record.id in existingIds || record.id.startsWith("recurrence:") && jsonRows(book, "recurrenceRules").any { record.id.startsWith("recurrence:${it.optString("id")}:" ) }) {
                duplicates += record.id
            }
            if (installmentTitle.containsMatchIn(record.title)) warnings += "Revise a indicação de parcela na linha $line; o texto original será conservado."
            record
        }
        return MovementCsvPreview(records, duplicates.toList(), warnings)
    }

    fun export(records: List<Movement>): String {
        val header = columns.joinToString(";")
        return (listOf(header) + records.map { movement ->
            Movements.validate(movement)
            val cashDate = movement.settledOn ?: movement.plannedSettlementOn
            listOf(
                movement.id,
                movement.title,
                movement.direction.name.lowercase(Locale.ROOT),
                movement.nature.name.lowercase(Locale.ROOT),
                Money.brlInputFromMinor(movement.amountMinor),
                movement.occurredOn.orEmpty(),
                movement.expectedOn.orEmpty(),
                cashDate.orEmpty(),
                movement.occurredTime.orEmpty(),
                movement.settledTime.orEmpty(),
                movement.accountId.orEmpty(),
                movement.categoryId.orEmpty(),
                movement.projectId.orEmpty(),
                movement.cardId.orEmpty(),
                movement.paymentMethod?.name?.lowercase(Locale.ROOT)?.replace('_', '-') ?: "",
                movement.currency,
                movement.flowKind?.name?.lowercase(Locale.ROOT)?.replace('_', '-') ?: "external",
                "",
            ).joinToString(";") { safeCell(it) }
        }).joinToString("\r\n")
    }

    private fun safeCell(value: String): String {
        val escaped = if (formulaPrefix.containsMatchIn(value)) "'$value" else value
        return "\"${escaped.replace("\"", "\"\"")}\""
    }

    private fun importedText(value: String): String = if (exportPrefix.containsMatchIn(value)) value.drop(1) else value

    private fun jsonRows(book: JSONObject, name: String): List<JSONObject> {
        val rows: JSONArray = book.getJSONArray(name)
        return (0 until rows.length()).map { rows.getJSONObject(it) }
    }

    private inline fun <reified T : Enum<T>> enumValueOrNull(value: String?): T? = value?.let {
        runCatching { enumValueOf<T>(it.uppercase(Locale.ROOT).replace('-', '_')) }.getOrNull()
    }

    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_RECORDS = 10_000
    private const val MAX_CELL_CHARS = 4_000
}
