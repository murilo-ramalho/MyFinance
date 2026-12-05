package br.com.myfinance.kotlin.commands

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.ShortMonthPolicy
import br.com.myfinance.kotlin.BookStructureChecks
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Application boundary for atomic, audited ledger commands. */
class BookCommandService(private val database: SqlCipherBookDatabase) {
    fun saveMovement(movement: Movement, context: CommandContext): JSONObject = execute(movement, context, null)

    fun createOperation(input: OperationInput, context: CommandContext): JSONObject = executeOperation(input, context)

    fun settlePayment(input: SettlementInput, context: CommandContext): JSONObject = executeSettlement(input, context, false)

    fun correctSettlement(input: SettlementInput, context: CommandContext): JSONObject = executeSettlement(input, context, true)

    fun saveProject(input: ProjectInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-project").put("project", projectJson(input))
        return executeAuditedMutation("save-project", "projeto", command, context) { next ->
            val name = input.name.trim()
            val description = input.description.trim()
            require(input.id.isNotBlank() && name.isNotBlank() && description.isNotBlank()) {
                "Informe o nome e a descrição do projeto."
            }
            Movements.validateDate(input.effectiveFrom)
            require(input.id !in rowsById(next.getJSONArray("projects"))) { "Este identificador de projeto já está em uso." }
            val duplicate = (0 until next.getJSONArray("projects").length()).any { index ->
                next.getJSONArray("projects").getJSONObject(index).getString("name")
                    .trim().lowercase(Locale.forLanguageTag("pt-BR")) == name.lowercase(Locale.forLanguageTag("pt-BR"))
            }
            require(!duplicate) { "Já existe um projeto com esse nome." }
            next.getJSONArray("projects").put(projectJson(input.copy(name = name, description = description)))
        }
    }

    fun closeProject(projectId: String, closedOn: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "close-project").put("projectId", projectId).put("closedOn", closedOn)
        return executeAuditedMutation("close-project", "projeto", command, context) { next ->
            val project = findById(next.getJSONArray("projects"), projectId)
                ?: throw IllegalArgumentException("Projeto inexistente.")
            require(nullableString(project, "closedOn") == null) { "Este projeto já foi encerrado." }
            actualDate(closedOn, context.today)
            val effectiveFrom = nullableString(project, "effectiveFrom")
            require(effectiveFrom == null || closedOn >= effectiveFrom) {
                "O encerramento do projeto não pode anteceder o início da vigência."
            }
            project.put("closedOn", closedOn)
        }
    }

    fun saveStockItem(input: StockItemInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-stock-item").put("item", stockItemJson(input))
        return executeAuditedMutation("save-stock-item", "item de estoque", command, context) { next ->
            require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome do item." }
            require(input.unit in STOCK_UNITS) { "Escolha uma unidade válida." }
            val items = next.getJSONArray("stockItems")
            val original = findById(items, input.id)
            if (original != null && original.optString("unit") != input.unit) {
                val hasLots = (0 until next.getJSONArray("stockLots").length()).any {
                    next.getJSONArray("stockLots").getJSONObject(it).optString("itemId") == input.id
                }
                require(!hasLots) { "Não altere a unidade de um estoque com compras registradas." }
            }
            val item = stockItemJson(input.copy(name = input.name.trim()))
            val index = (0 until items.length()).firstOrNull { items.getJSONObject(it).optString("id") == input.id }
            if (index == null) items.put(item) else items.put(index, item)
        }
    }

    fun purchaseStock(operation: OperationInput, lot: StockLotInput, context: CommandContext): JSONObject =
        executeOperation(operation, context, lot)

    fun consumeStock(input: StockUseInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "consume-stock").put("use", stockUseJson(input))
        return executeAuditedMutation("consume-stock", "consumo de estoque", command, context) { next ->
            actualDate(input.occurredOn, context.today)
            Exact.requireSafe(input.quantity, positive = true)
            require(input.id.isNotBlank() && findById(next.getJSONArray("stockUses"), input.id) == null) {
                "Este identificador de movimento de estoque já está em uso."
            }
            require(findById(next.getJSONArray("stockItems"), input.itemId) != null) { "Item de estoque inexistente." }
            input.projectId?.let { validateProjectAssignment(next, it, input.occurredOn) }
            require(input.kind in listOf("consumption", "loss")) { "Tipo de movimento de estoque inválido." }
            next.getJSONArray("stockUses").put(stockUseJson(input))
        }
    }

    fun saveProductionCost(input: ProductionCostInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-production-cost").put("cost", productionCostJson(input))
        return executeAuditedMutation("save-production-cost", "custo produtivo", command, context) { next ->
            actualDate(input.occurredOn, context.today)
            require(input.id.isNotBlank() && input.title.isNotBlank()) { "Informe a descrição do custo." }
            Exact.requireSafe(input.amountMinor)
            require(input.amountMinor >= 0) { "O custo produtivo não pode ser negativo." }
            val previous = findById(next.getJSONArray("productionCosts"), input.id)
            if (previous == null || nullableString(previous, "projectId") != input.projectId) {
                validateProjectAssignment(next, input.projectId, input.occurredOn)
            }
            input.saleOperationId?.let { saleId ->
                val sale = findById(next.getJSONArray("operations"), saleId) ?: throw IllegalArgumentException("Venda inexistente.")
                require(sale.optString("direction") == "income" && nullableString(sale, "projectId") == input.projectId) {
                    "Vincule uma venda do mesmo projeto."
                }
            }
            val costs = next.getJSONArray("productionCosts")
            val cost = productionCostJson(input.copy(title = input.title.trim()))
            val index = (0 until costs.length()).firstOrNull { costs.getJSONObject(it).optString("id") == input.id }
            if (index == null) costs.put(cost) else costs.put(index, cost)
        }
    }

    fun saveAccount(input: AccountInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-account").put("account", accountJson(input))
        return executeAuditedMutation("save-account", "conta", command, context) { next ->
            require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome da conta." }
            require(input.currency == "BRL" && input.kind in listOf("cash", "investment")
                && input.moneyType in listOf("digital", "physical")) { "Dados de conta inválidos." }
            require(input.kind != "investment" || !input.eligible) { "Conta de investimento não pode ser caixa elegível." }
            Exact.requireSafe(input.openingMinor)
            val openingDate = "${next.getString("openingMonth")}-01"
            require(input.openingOn == openingDate) { "A abertura da conta deve corresponder ao início conhecido do livro." }
            val accounts = next.getJSONArray("accounts")
            val existing = findById(accounts, input.id)
            if (existing != null) {
                require(existing.optString("kind") == input.kind && existing.optString("moneyType") == input.moneyType) {
                    "Tipo e meio de uma conta existente não podem ser reescritos."
                }
            }
            val account = accountJson(input)
            val existingIndex = (0 until accounts.length()).firstOrNull { accounts.getJSONObject(it).optString("id") == input.id }
            if (existingIndex == null) accounts.put(account) else accounts.put(existingIndex, account)
        }
    }

    fun recordTransfer(input: TransferInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "transfer").put("transfer", transferJson(input))
        return executeAuditedMutation("transfer", "transferência", command, context) { next ->
            actualDate(input.occurredOn, context.today)
            Exact.requireSafe(input.amountMinor, positive = true)
            require(input.id.isNotBlank() && findById(next.getJSONArray("transfers"), input.id) == null) {
                "Este identificador de transferência já está em uso."
            }
            val from = findById(next.getJSONArray("accounts"), input.fromAccountId)
                ?: throw IllegalArgumentException("Conta de origem inexistente.")
            val to = findById(next.getJSONArray("accounts"), input.toAccountId)
                ?: throw IllegalArgumentException("Conta de destino inexistente.")
            require(input.fromAccountId != input.toAccountId && from.optString("currency") == to.optString("currency")) {
                "Escolha contas diferentes na mesma moeda."
            }
            next.getJSONArray("transfers").put(transferJson(input))
        }
    }

    fun saveReserve(input: ReserveInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-reserve").put("reserve", reserveJson(input))
        return executeAuditedMutation("save-reserve", "reserva", command, context) { next ->
            require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome da reserva." }
            Exact.requireSafe(input.amountMinor)
            input.accountId?.let { accountId ->
                val account = findById(next.getJSONArray("accounts"), accountId)
                    ?: throw IllegalArgumentException("Conta da reserva inexistente.")
                require(account.optString("kind") == "cash") { "Reserva exige conta de caixa." }
            }
            val reserves = next.getJSONArray("reserves")
            val targetAccountReserves = (0 until reserves.length()).map { reserves.getJSONObject(it) }
                .filter { nullableString(it, "accountId") == input.accountId && it.optString("id") != input.id }
            val other = safeSum(targetAccountReserves.map { safeLong(it, "amountMinor") })
            val previous = (0 until reserves.length()).map { reserves.getJSONObject(it) }
                .firstOrNull { it.optString("id") == input.id && nullableString(it, "accountId") == input.accountId }
            val previousTotal = safeSum(listOf(other, previous?.let { safeLong(it, "amountMinor") } ?: 0L))
            val nextTotal = safeSum(listOf(other, input.amountMinor))
            val cashBalance = input.accountId?.let { BookFinancialQueries.cashAccountBalance(next, it, context.today) }
                ?: BookFinancialQueries.cashPosition(next, context.today)
            if (nextTotal > previousTotal && nextTotal > maxOf(0L, cashBalance)) {
                throw IllegalArgumentException(if (input.accountId != null) "Reserva maior que o saldo disponível nessa conta." else "Reserva maior que o saldo de caixa registrado.")
            }
            val reserve = reserveJson(input)
            val existingIndex = (0 until reserves.length()).firstOrNull { reserves.getJSONObject(it).optString("id") == input.id }
            if (existingIndex == null) reserves.put(reserve) else reserves.put(existingIndex, reserve)
        }
    }

    fun requestRefund(refund: RefundInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "request-refund").put("refund", refundJson(refund))
        return executeAuditedMutation("request-refund", "reembolso", command, context) { next ->
            if (refund.status == RefundStatus.RECEIVED) {
                actualDate(refund.receivedOn ?: throw IllegalArgumentException("Informe a data do recebimento."), context.today)
            }
            val rows = next.getJSONArray("refunds")
            require(refund.id.isNotBlank() && findById(rows, refund.id) == null) { "Este identificador de reembolso já está em uso." }
            rows.put(refundJson(refund))
        }
    }

    fun receiveRefund(refundId: String, receivedOn: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "receive-refund").put("refundId", refundId).put("receivedOn", receivedOn)
        return executeAuditedMutation("receive-refund", "reembolso", command, context) { next ->
            val refund = findById(next.getJSONArray("refunds"), refundId)
                ?: throw IllegalArgumentException("Reembolso inexistente.")
            require(refund.optString("status") == "pending") { "O reembolso já foi recebido." }
            actualDate(receivedOn, context.today)
            refund.put("status", RefundStatus.RECEIVED.value).put("receivedOn", receivedOn)
        }
    }

    fun cancelRefund(refundId: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "cancel-refund").put("refundId", refundId)
        return executeAuditedMutation("cancel-refund", "reembolso", command, context) { next ->
            val refund = findById(next.getJSONArray("refunds"), refundId)
                ?: throw IllegalArgumentException("Reembolso inexistente.")
            require(refund.optString("status") == "pending") {
                "Somente a previsão de reembolso pendente pode ser retirada. Um recebimento real não pode ser apagado."
            }
            refund.put("status", RefundStatus.CANCELLED.value)
        }
    }

    /** Creates a bounded monthly rule; the chosen end month includes the original occurrence. */
    fun saveMovementSeries(movement: Movement, endMonth: String, ruleId: String, context: CommandContext): JSONObject {
        val anchor = movement.occurredOn ?: movement.expectedOn
            ?: throw IllegalArgumentException("Informe a data do fato para repetir.")
        require(MONTH_PATTERN.matches(endMonth) && endMonth.substring(0, 4) != "0000") { "Selecione o mês final da repetição." }
        val startMonth = anchor.substring(0, 7)
        val startIndex = startMonth.substring(0, 4).toInt() * 12 + startMonth.substring(5, 7).toInt()
        val endIndex = endMonth.substring(0, 4).toInt() * 12 + endMonth.substring(5, 7).toInt()
        val count = endIndex - startIndex + 1
        require(count in 2..36) { "Escolha um término entre 2 e 36 meses, incluindo o primeiro." }
        if (movement.projectId != null) {
            val lastMonth = YearMonth.parse(endMonth)
            val lastOccurrence = lastMonth.atDay(minOf(LocalDate.parse(anchor).dayOfMonth, lastMonth.lengthOfMonth())).toString()
            val book = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
            validateProjectAssignment(book, movement.projectId, anchor)
            validateProjectAssignment(book, movement.projectId, lastOccurrence)
        }
        return execute(movement, context, Series(count, ruleId))
    }

    private fun execute(movement: Movement, context: CommandContext, series: Series?): JSONObject {
        validateContext(context)
        Movements.validate(movement)
        movement.occurredOn?.let { actualDate(it, context.today) }
        if (movement.nature.name.lowercase(Locale.ROOT) == "realized") {
            actualDate(requireNotNull(movement.settledOn), context.today)
        }
        val current = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
        val expectedRevision = current.getJSONArray("audit").length()
        val command = commandJson(movement, series)
        val content = canonical(JSONObject().put("command", command).put("context", contextJson(context)))
        val requests = current.getJSONArray("requests")
        for (index in 0 until requests.length()) {
            val previous = requests.getJSONObject(index)
            if (previous.getString("id") != context.requestId) continue
            if (previous.getString("content") != content) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }

        val next = JSONObject(current.toString())
        val movements = next.getJSONArray("movements")
        val existingIndex = (0 until movements.length()).firstOrNull { movements.getJSONObject(it).getString("id") == movement.id }
        val existing = existingIndex?.let(movements::getJSONObject)
        if (series != null) {
            require(existing == null && !movement.id.isBlank()) { "A repetição exige um registro novo." }
            require(movement.recurrenceKey == null) { "A repetição exige um registro simples novo." }
            require(!movementHasOperation(current, movement.id)) { "Este identificador pertence a uma operação existente." }
            require(ruleIdIsFresh(next.getJSONArray("recurrenceRules"), series.ruleId)) { "A série já existe." }
        } else {
            if (existing != null && nullableString(existing, "recurrenceKey") != nullableString(command.getJSONObject("movement"), "recurrenceKey")) {
                throw IllegalArgumentException("O vínculo da série deve ser preservado.")
            }
            if (movement.recurrenceKey != null) throw IllegalArgumentException("Edite ocorrências de série somente pela tela de recorrências.")
            require(!movementHasOperation(current, movement.id)) { "Edite a operação de origem deste evento." }
        }

        movement.accountId?.let { accountId ->
            val account = findById(current.getJSONArray("accounts"), accountId)
                ?: throw IllegalArgumentException("Conta da movimentação inexistente.")
            require(account.optString("kind") == "cash" && account.optString("moneyType") == movement.moneyType.name.lowercase(Locale.ROOT)) {
                "A conta selecionada precisa corresponder ao tipo de dinheiro."
            }
        }
        movement.categoryId?.let { require(findById(current.getJSONArray("categories"), it) != null) { "Categoria inexistente." } }
        movement.projectId?.let { require(findById(current.getJSONArray("projects"), it) != null) { "Projeto inexistente." } }
        if (movement.projectId != null && (series != null || existing == null || nullableString(existing, "projectId") != movement.projectId)) {
            val eventDate = movement.occurredOn ?: movement.expectedOn ?: movement.settledOn ?: movement.plannedSettlementOn
                ?: throw IllegalArgumentException("Informe a data do evento para classificar por projeto.")
            validateProjectAssignment(current, movement.projectId, eventDate)
        }
        movement.cardId?.let { require(findById(current.getJSONArray("cards"), it) != null) { "Cartão inexistente." } }

        val movementJson = movementJson(movement)
        if (series == null) {
            if (existingIndex == null) movements.put(movementJson) else movements.put(existingIndex, movementJson)
        } else {
            val rule = JSONObject()
                .put("id", series.ruleId)
                .put("title", movement.title)
                .put("version", 1)
                .put("kind", "monthly")
                .put("anchorOn", movement.occurredOn ?: movement.expectedOn)
                .put("interval", 1)
                .put("endOn", JSONObject.NULL)
                .put("count", series.count)
                .put("shortMonthPolicy", "last-day")
                .put("canceledFrom", JSONObject.NULL)
                .put("contractual", false)
                .put("amountMinor", movement.amountMinor)
                .put("direction", movement.direction.name.lowercase(Locale.ROOT))
                .put("accountId", movement.accountId ?: JSONObject.NULL)
                .put("categoryId", movement.categoryId ?: JSONObject.NULL)
                .put("projectId", movement.projectId ?: JSONObject.NULL)
                .put("lastCompletedOn", JSONObject.NULL)
                .put("completedCount", 0)
                .put("conditionNote", JSONObject.NULL)
                .put("simpleTemplate", movementJson)
            next.getJSONArray("recurrenceRules").put(rule)
            movements.put(JSONObject(movementJson.toString()).put("recurrenceKey", "${series.ruleId}:0"))
        }

        if (current.getJSONArray("accounts").length() == 0 && movement.accountId == null) {
            val cashDate = movement.settledOn ?: movement.plannedSettlementOn
            if (cashDate != null && cashDate.substring(0, 7) < next.getString("openingMonth")) {
                next.put("openingMonth", cashDate.substring(0, 7))
            }
        }
        appendAudit(current, next, context, if (series == null) "save-movement" else "save-movement-series", content)
        try {
            BookStructureChecks.check(next)
        } catch (_: Exception) {
            throw IllegalArgumentException("A movimentação não passou pela validação financeira do livro.")
        }
        try {
            database.restoreBook(next, expectedRevision)
        } catch (_: Exception) {
            throw IOException("Não foi possível salvar o registro; o livro anterior foi preservado.")
        }
        return database.loadBook() ?: throw IOException("O registro não foi confirmado no livro.")
    }

    private fun executeOperation(input: OperationInput, context: CommandContext, stockLot: StockLotInput? = null): JSONObject {
        validateContext(context)
        val current = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
        validateOperation(input, context, current)
        val expectedRevision = current.getJSONArray("audit").length()
        val command = stockLot?.let { JSONObject().put("kind", "purchase-stock").put("operation", operationJson(input)).put("lot", stockLotJson(it)) }
            ?: operationCommandJson(input)
        val content = canonical(JSONObject().put("command", command).put("context", contextJson(context)))
        val requests = current.getJSONArray("requests")
        for (index in 0 until requests.length()) {
            val previous = requests.getJSONObject(index)
            if (previous.getString("id") != context.requestId) continue
            if (previous.getString("content") != content) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }
        stockLot?.let { validateStockLot(input, it, context, current) }

        val next = JSONObject(current.toString())
        val operations = next.getJSONArray("operations")
        require(findById(operations, input.id) == null && input.id.isNotBlank()) { "Este identificador já pertence a uma operação." }
        val operation = operationJson(input)
        operations.put(operation)

        val obligations = next.getJSONArray("obligations")
        val amounts = Exact.allocateMinor(input.amountMinor, input.installmentCount)
        val createdObligations = mutableListOf<JSONObject>()
        amounts.forEachIndexed { index, amountMinor ->
            val dueOn = Recurrences.addMonths(input.dueOn, index.toLong(), input.shortMonthPolicy)
                ?: throw IllegalArgumentException("Parcelamento precisa de todos os vencimentos. Escolha outra política para mês curto.")
            val obligation = JSONObject()
                .put("id", "${input.id}:installment:${index + 1}")
                .put("operationId", input.id)
                .put("position", index + 1)
                .put("amountMinor", amountMinor)
                .put("dueOn", dueOn)
                .put("plannedOn", dueOn)
                .put("status", "open")
            require(findById(obligations, obligation.getString("id")) == null) { "Este identificador de parcela já está em uso." }
            obligations.put(obligation)
            createdObligations += obligation
        }

        val initialPaidMinor = input.initialPaidMinor ?: 0L
        if (initialPaidMinor > 0) {
            require(input.cardId == null) { "Registre o pagamento de cartão pela fatura." }
            val settledOn = input.settledOn ?: throw IllegalArgumentException("Informe a data do pagamento inicial.")
            require(initialPaidMinor <= input.amountMinor) { "Pagamento inicial inválido." }
            actualDate(settledOn, context.today)
            var remaining = initialPaidMinor
            val settlements = next.getJSONArray("settlements")
            for (obligation in createdObligations) {
                val amountMinor = minOf(remaining, obligation.getLong("amountMinor"))
                if (amountMinor <= 0) continue
                val settlement = JSONObject()
                    .put("id", "${input.id}:initial:${obligation.getInt("position")}")
                    .put("obligationId", obligation.getString("id"))
                    .put("amountMinor", amountMinor)
                    .put("settledOn", settledOn)
                    .put("accountId", input.accountId)
                    .put("method", "cash")
                    .put("creditRefundId", JSONObject.NULL)
                    .put("settledTime", input.settledTime ?: JSONObject.NULL)
                    .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }
                require(findById(settlements, settlement.getString("id")) == null) { "Este identificador de pagamento já está em uso." }
                settlements.put(settlement)
                remaining -= amountMinor
            }
            check(remaining == 0L)
        }

        stockLot?.let { next.getJSONArray("stockLots").put(stockLotJson(it)) }

        appendAudit(current, next, context, if (stockLot == null) "create-operation" else "purchase-stock", content)
        try {
            BookStructureChecks.check(next)
        } catch (_: Exception) {
            throw IllegalArgumentException(if (stockLot == null) "A operação não passou pela validação financeira do livro." else "A compra de estoque não passou pela validação financeira do livro.")
        }
        try {
            database.restoreBook(next, expectedRevision)
        } catch (_: Exception) {
            throw IOException(if (stockLot == null) "Não foi possível salvar a operação; o livro anterior foi preservado." else "Não foi possível salvar a compra; o livro anterior foi preservado.")
        }
        return database.loadBook() ?: throw IOException(if (stockLot == null) "A operação não foi confirmada no livro." else "A compra de estoque não foi confirmada no livro.")
    }

    private fun validateStockLot(operation: OperationInput, lot: StockLotInput, context: CommandContext, book: JSONObject) {
        actualDate(lot.acquiredOn, context.today)
        require(operation.id == lot.operationId) { "O lote deve apontar para a compra criada." }
        require(operation.direction == Direction.EXPENSE) { "Entrada de estoque exige uma compra." }
        Exact.requireSafe(lot.quantity, positive = true)
        Exact.requireSafe(lot.costMinor, positive = true)
        require(findById(book.getJSONArray("stockItems"), lot.itemId) != null) { "Item de estoque inexistente." }
        require(findById(book.getJSONArray("stockLots"), lot.id) == null) { "Este identificador de lote já está em uso." }
    }

    private fun validateOperation(input: OperationInput, context: CommandContext, book: JSONObject) {
        require(input.id.isNotBlank() && input.title.isNotBlank()) { "Informe o identificador e a descrição da operação." }
        require(input.nature == Nature.FORECAST || input.nature == Nature.COMMITMENT) { "A operação precisa ser previsão ou compromisso." }
        Exact.requireSafe(input.amountMinor, positive = true)
        Movements.validateDate(input.dueOn)
        input.occurredOn?.let { actualDate(it, context.today) }
        input.expectedOn?.let(Movements::validateDate)
        validateOptionalTime(input.occurredTime, input.occurredOn)
        val account = findById(book.getJSONArray("accounts"), input.accountId)
            ?: throw IllegalArgumentException("Conta da operação inexistente.")
        require(account.optString("kind") == "cash") { "Escolha uma conta de caixa para a operação." }
        if (input.cardId != null) {
            require(input.direction == Direction.EXPENSE) { "Cartão de crédito é usado em compras." }
            require(account.optString("moneyType") == "digital") { "Cartão exige uma conta digital para pagamento." }
        }
        input.categoryId?.let { require(findById(book.getJSONArray("categories"), it) != null) { "Categoria inexistente." } }
        input.projectId?.let { require(findById(book.getJSONArray("projects"), it) != null) { "Projeto inexistente." } }
        input.projectId?.let { projectId ->
            validateProjectAssignment(book, projectId, input.occurredOn ?: input.expectedOn ?: input.dueOn)
        }
        input.cardId?.let { require(findById(book.getJSONArray("cards"), it) != null) { "Cartão inexistente." } }
        input.paymentMethod?.let { method ->
            require((method == PaymentMethod.PHYSICAL_CASH) == (account.optString("moneyType") == "physical")) {
                "Forma de pagamento incompatível com a conta escolhida."
            }
            require((method == PaymentMethod.CREDIT_CARD) == (input.cardId != null)) {
                "Forma de crédito precisa corresponder ao cartão cadastrado."
            }
            require(method !in listOf(PaymentMethod.DEBIT, PaymentMethod.CREDIT_CARD) || input.direction == Direction.EXPENSE) {
                "Esta forma de pagamento só vale para despesas."
            }
            require(method != PaymentMethod.DIGITAL_OTHER || input.direction == Direction.INCOME) {
                "Outro digital só vale para entradas."
            }
        }
        val initialPaidMinor = input.initialPaidMinor ?: 0L
        if (initialPaidMinor != 0L) Exact.requireSafe(initialPaidMinor, positive = true)
        validateOptionalTime(input.settledTime, if (initialPaidMinor > 0) input.settledOn else null)
        if (initialPaidMinor > 0) {
            require(input.cardId == null) { "Registre o pagamento de cartão pela fatura." }
            require(initialPaidMinor <= input.amountMinor && input.settledOn != null) { "Pagamento inicial inválido." }
            actualDate(input.settledOn, context.today)
            require(input.paymentMethod != PaymentMethod.CREDIT_CARD) { "Registre o pagamento de cartão pela fatura." }
        }
        Exact.allocateMinor(input.amountMinor, input.installmentCount)
    }

    private fun validateProjectAssignment(book: JSONObject, projectId: String, eventDate: String) {
        Movements.validateDate(eventDate)
        val project = findById(book.getJSONArray("projects"), projectId)
            ?: throw IllegalArgumentException("Projeto inexistente.")
        val effectiveFrom = nullableString(project, "effectiveFrom")
        val closedOn = nullableString(project, "closedOn")
        require((effectiveFrom == null || eventDate >= effectiveFrom) && (closedOn == null || eventDate <= closedOn)) {
            "A data do evento está fora da vigência do projeto."
        }
    }

    private fun validateOptionalTime(time: String?, date: String?) {
        if (time != null) require(date != null && TIME_PATTERN.matches(time)) { "Informe uma hora válida junto com a data." }
    }

    private fun operationCommandJson(input: OperationInput): JSONObject = JSONObject()
        .put("kind", "create-operation")
        .put("operation", JSONObject()
            .put("id", input.id)
            .put("title", input.title)
            .put("direction", input.direction.name.lowercase(Locale.ROOT))
            .put("amountMinor", input.amountMinor)
            .put("nature", input.nature.name.lowercase(Locale.ROOT))
            .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
            .put("expectedOn", input.expectedOn ?: JSONObject.NULL)
            .put("accountId", input.accountId)
            .put("categoryId", input.categoryId ?: JSONObject.NULL)
            .put("projectId", input.projectId ?: JSONObject.NULL)
            .put("cardId", input.cardId ?: JSONObject.NULL)
            .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }
            .put("dueOn", input.dueOn)
            .put("installmentCount", input.installmentCount)
            .put("shortMonthPolicy", input.shortMonthPolicy.name.lowercase(Locale.ROOT).replace('_', '-'))
            .apply { input.initialPaidMinor?.let { put("initialPaidMinor", it) } }
            .put("settledOn", input.settledOn ?: JSONObject.NULL)
            .put("occurredTime", input.occurredTime ?: JSONObject.NULL)
            .put("settledTime", input.settledTime ?: JSONObject.NULL))

    private fun operationJson(input: OperationInput): JSONObject = JSONObject()
        .put("id", input.id)
        .put("title", input.title)
        .put("currency", "BRL")
        .put("direction", input.direction.name.lowercase(Locale.ROOT))
        .put("amountMinor", input.amountMinor)
        .put("baselineAmountMinor", input.amountMinor)
        .put("nature", input.nature.name.lowercase(Locale.ROOT))
        .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
        .put("expectedOn", input.expectedOn ?: JSONObject.NULL)
        .put("accountId", input.accountId)
        .put("categoryId", input.categoryId ?: JSONObject.NULL)
        .put("projectId", input.projectId ?: JSONObject.NULL)
        .put("cardId", input.cardId ?: JSONObject.NULL)
        .put("planId", JSONObject.NULL)
        .put("recurrenceKey", JSONObject.NULL)
        .put("occurredTime", input.occurredTime ?: JSONObject.NULL)
        .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }

    private fun paymentMethodJson(method: PaymentMethod): String = method.name.lowercase(Locale.ROOT).replace('_', '-')

    private fun executeSettlement(input: SettlementInput, context: CommandContext, correction: Boolean): JSONObject {
        validateContext(context)
        val current = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
        val expectedRevision = current.getJSONArray("audit").length()
        val command = settlementCommandJson(input, correction)
        val content = canonical(JSONObject().put("command", command).put("context", contextJson(context)))
        val requests = current.getJSONArray("requests")
        for (index in 0 until requests.length()) {
            val previous = requests.getJSONObject(index)
            if (previous.getString("id") != context.requestId) continue
            if (previous.getString("content") != content) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }

        val next = JSONObject(current.toString())
        val settlements = next.getJSONArray("settlements")
        if (correction) {
            require(!context.reason.isNullOrBlank()) { "Informe o motivo da correção do pagamento." }
            val original = findById(settlements, input.id) ?: throw IllegalArgumentException("Pagamento inexistente.")
            require(nullableString(original, "obligationId") == input.obligationId
                && nullableString(original, "method") == input.method.value) {
                "O vínculo e o meio do pagamento não podem ser reescritos."
            }
            val withoutOriginal = JSONArray()
            for (index in 0 until settlements.length()) {
                val row = settlements.getJSONObject(index)
                if (row.getString("id") != input.id) withoutOriginal.put(row)
            }
            next.put("settlements", withoutOriginal)
            validateSettlement(input, context, next)
            withoutOriginal.put(settlementJson(input))
        } else {
            validateSettlement(input, context, current)
            require(findById(settlements, input.id) == null && input.id.isNotBlank()) { "Este identificador de pagamento já está em uso." }
            settlements.put(settlementJson(input))
        }
        appendAudit(current, next, context, if (correction) "correct-settlement" else "settle", content)
        try {
            BookStructureChecks.check(next)
        } catch (_: Exception) {
            throw IllegalArgumentException("O pagamento não passou pela validação financeira do livro.")
        }
        try {
            database.restoreBook(next, expectedRevision)
        } catch (_: Exception) {
            throw IOException("Não foi possível salvar o pagamento; o livro anterior foi preservado.")
        }
        return database.loadBook() ?: throw IOException("O pagamento não foi confirmado no livro.")
    }

    private fun validateSettlement(input: SettlementInput, context: CommandContext, book: JSONObject) {
        require(input.id.isNotBlank()) { "Informe o identificador do pagamento." }
        Exact.requireSafe(input.amountMinor, positive = true)
        actualDate(input.settledOn, context.today)
        validateOptionalTime(input.settledTime, input.settledOn)
        val obligation = findById(book.getJSONArray("obligations"), input.obligationId)
            ?: throw IllegalArgumentException("Obrigação inexistente.")
        val existingSettlements = book.getJSONArray("settlements")
        val paid = safeSum((0 until existingSettlements.length()).map { index ->
            val row = existingSettlements.getJSONObject(index)
            if (row.optString("obligationId") == input.obligationId) safeLong(row, "amountMinor") else 0L
        })
        val remaining = Exact.safe(BigInteger.valueOf(obligation.getLong("amountMinor")) - BigInteger.valueOf(paid))
        require(input.amountMinor <= remaining) { "O pagamento excede o saldo em aberto." }
        when (input.method) {
            SettlementMethod.CASH -> {
                val accountId = input.accountId ?: throw IllegalArgumentException("Pagamento precisa de uma conta de caixa.")
                val account = findById(book.getJSONArray("accounts"), accountId)
                    ?: throw IllegalArgumentException("Conta de pagamento inexistente.")
                require(account.optString("kind") == "cash" && input.creditRefundId == null) { "Conta de pagamento inválida." }
                input.paymentMethod?.let { method ->
                    require(method != PaymentMethod.CREDIT_CARD) { "Crédito de cartão não é dinheiro em conta." }
                    require((method == PaymentMethod.PHYSICAL_CASH) == (account.optString("moneyType") == "physical")) {
                        "Forma de liquidação incompatível com a conta."
                    }
                    val operationId = obligation.getString("operationId")
                    val operation = findById(book.getJSONArray("operations"), operationId)
                        ?: throw IllegalArgumentException("Operação inexistente.")
                    val direction = operation.optString("direction")
                    require(method != PaymentMethod.DEBIT || direction == "expense") { "Débito só vale para despesas." }
                    require(method != PaymentMethod.DIGITAL_OTHER || direction == "income") { "Outro digital só vale para entradas." }
                }
            }
            SettlementMethod.CARD_CREDIT -> {
                require(input.accountId == null && input.creditRefundId != null && input.paymentMethod == null) {
                    "Crédito de cartão não é dinheiro em conta."
                }
                val refund = findById(book.getJSONArray("refunds"), input.creditRefundId)
                    ?: throw IllegalArgumentException("Crédito de cartão inexistente.")
                val operation = findById(book.getJSONArray("operations"), obligation.getString("operationId"))
                    ?: throw IllegalArgumentException("Operação inexistente.")
                val refundId = refund.getString("id")
                val used = safeSum((0 until existingSettlements.length()).map { index ->
                    val row = existingSettlements.getJSONObject(index)
                    if (nullableString(row, "creditRefundId") == refundId) safeLong(row, "amountMinor") else 0L
                })
                val receivedOn = nullableString(refund, "receivedOn")
                require(refund.optString("status") == "received" && receivedOn != null && receivedOn <= input.settledOn
                    && refund.optString("destination") == "card" && nullableString(refund, "cardId") == nullableString(operation, "cardId")
                    && Exact.safe(BigInteger.valueOf(used) + BigInteger.valueOf(input.amountMinor)) <= refund.getLong("amountMinor")) {
                    "Crédito de cartão insuficiente ou incompatível."
                }
            }
        }
    }

    private fun settlementCommandJson(input: SettlementInput, correction: Boolean): JSONObject = JSONObject()
        .put("kind", if (correction) "correct-settlement" else "settle")
        .put("settlement", JSONObject()
            .put("id", input.id)
            .put("obligationId", input.obligationId)
            .put("amountMinor", input.amountMinor)
            .put("settledOn", input.settledOn)
            .put("accountId", input.accountId ?: JSONObject.NULL)
            .put("method", input.method.value)
            .put("creditRefundId", input.creditRefundId ?: JSONObject.NULL)
            .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }
            .put("settledTime", input.settledTime ?: JSONObject.NULL))

    private fun settlementJson(input: SettlementInput): JSONObject = JSONObject()
        .put("id", input.id)
        .put("obligationId", input.obligationId)
        .put("amountMinor", input.amountMinor)
        .put("settledOn", input.settledOn)
        .put("accountId", input.accountId ?: JSONObject.NULL)
        .put("method", input.method.value)
        .put("creditRefundId", input.creditRefundId ?: JSONObject.NULL)
        .put("settledTime", input.settledTime ?: JSONObject.NULL)
        .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }

    private fun safeLong(row: JSONObject, key: String): Long {
        val number = row.get(key) as? Number ?: throw IllegalArgumentException("Número inválido")
        return try { BigDecimal(number.toString()).longValueExact().also { Exact.requireSafe(it) } }
        catch (_: ArithmeticException) { throw IllegalArgumentException("Número inválido") }
    }

    private fun safeSum(values: Iterable<Long>): Long = Exact.safe(values.fold(BigInteger.ZERO) { total, value -> total + BigInteger.valueOf(value) })

    private fun executeAuditedMutation(
        kind: String,
        subject: String,
        command: JSONObject,
        context: CommandContext,
        mutation: (JSONObject) -> Unit,
    ): JSONObject {
        validateContext(context)
        val current = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
        val expectedRevision = current.getJSONArray("audit").length()
        val content = canonical(JSONObject().put("command", command).put("context", contextJson(context)))
        val requests = current.getJSONArray("requests")
        for (index in 0 until requests.length()) {
            val previous = requests.getJSONObject(index)
            if (previous.getString("id") != context.requestId) continue
            if (previous.getString("content") != content) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }

        val next = JSONObject(current.toString())
        mutation(next)
        appendAudit(current, next, context, kind, content)
        try {
            BookStructureChecks.check(next)
        } catch (_: Exception) {
            throw IllegalArgumentException("A ação de $subject não passou pela validação financeira do livro.")
        }
        try {
            database.restoreBook(next, expectedRevision)
        } catch (_: Exception) {
            throw IOException("Não foi possível salvar a ação de $subject; o livro anterior foi preservado.")
        }
        return database.loadBook() ?: throw IOException("A ação de $subject não foi confirmada no livro.")
    }

    private fun transferJson(input: TransferInput): JSONObject = JSONObject()
        .put("id", input.id).put("fromAccountId", input.fromAccountId).put("toAccountId", input.toAccountId)
        .put("amountMinor", input.amountMinor).put("occurredOn", input.occurredOn)

    private fun accountJson(input: AccountInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("currency", input.currency).put("kind", input.kind)
        .put("moneyType", input.moneyType).put("openingOn", input.openingOn).put("openingMinor", input.openingMinor)
        .put("eligible", input.eligible)

    private fun reserveJson(input: ReserveInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("amountMinor", input.amountMinor)
        .apply { input.accountId?.let { put("accountId", it) } }

    private fun projectJson(input: ProjectInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("description", input.description)
        .put("effectiveFrom", input.effectiveFrom).put("closedOn", JSONObject.NULL)

    private fun stockItemJson(input: StockItemInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("unit", input.unit)

    private fun stockLotJson(input: StockLotInput): JSONObject = JSONObject()
        .put("id", input.id).put("itemId", input.itemId).put("operationId", input.operationId)
        .put("quantity", input.quantity).put("costMinor", input.costMinor).put("acquiredOn", input.acquiredOn)

    private fun stockUseJson(input: StockUseInput): JSONObject = JSONObject()
        .put("id", input.id).put("itemId", input.itemId).put("quantity", input.quantity)
        .put("occurredOn", input.occurredOn).put("kind", input.kind)
        .put("projectId", input.projectId ?: JSONObject.NULL)

    private fun productionCostJson(input: ProductionCostInput): JSONObject = JSONObject()
        .put("id", input.id).put("title", input.title).put("projectId", input.projectId)
        .put("saleOperationId", input.saleOperationId ?: JSONObject.NULL)
        .put("amountMinor", input.amountMinor).put("occurredOn", input.occurredOn)

    private fun refundJson(refund: RefundInput): JSONObject = JSONObject()
        .put("id", refund.id)
        .put("operationId", refund.operationId)
        .put("amountMinor", refund.amountMinor)
        .put("status", refund.status.value)
        .put("plannedOn", refund.plannedOn)
        .put("receivedOn", refund.receivedOn ?: JSONObject.NULL)
        .put("destination", refund.destination.value)
        .put("accountId", refund.accountId ?: JSONObject.NULL)
        .put("cardId", refund.cardId ?: JSONObject.NULL)
        .put("reason", refund.reason)

    private fun appendAudit(before: JSONObject, after: JSONObject, context: CommandContext, kind: String, content: String) {
        val changes = JSONArray()
        for (table in BookStructureChecks.tableNames) {
            val beforeRows = byId(before.getJSONArray(table))
            val afterRows = byId(after.getJSONArray(table))
            for (id in (beforeRows.keys + afterRows.keys).toSortedSet()) {
                val old = beforeRows[id]
                val new = afterRows[id]
                if (canonical(old ?: JSONObject.NULL) == canonical(new ?: JSONObject.NULL)) continue
                changes.put(JSONObject().put("table", table).put("id", id)
                    .put("before", old ?: JSONObject.NULL).put("after", new ?: JSONObject.NULL))
            }
        }
        if (before.getLong("cushionMinor") != after.getLong("cushionMinor")) {
            changes.put(JSONObject().put("table", "settings").put("id", "cushion")
                .put("before", before.getLong("cushionMinor")).put("after", after.getLong("cushionMinor")))
        }
        if (before.getString("openingMonth") != after.getString("openingMonth")) {
            changes.put(JSONObject().put("table", "settings").put("id", "ledger-start")
                .put("before", before.getString("openingMonth")).put("after", after.getString("openingMonth")))
        }
        after.getJSONArray("audit").put(JSONObject()
            .put("requestId", context.requestId)
            .put("recordedAt", context.recordedAt)
            .put("kind", kind)
            .put("reason", context.reason ?: "")
            .put("changes", changes))
        after.getJSONArray("requests").put(JSONObject().put("id", context.requestId).put("content", content))
    }

    private fun commandJson(movement: Movement, series: Series?): JSONObject {
        val value = movementJson(movement)
        return if (series == null) JSONObject().put("kind", "save-movement").put("movement", value)
        else JSONObject().put("kind", "save-movement-series").put("movement", value).put("months", series.count).put("ruleId", series.ruleId)
    }

    private fun movementJson(m: Movement): JSONObject = JSONObject()
        .put("id", m.id).put("title", m.title).put("currency", m.currency)
        .put("direction", m.direction.name.lowercase(Locale.ROOT))
        .put("moneyType", m.moneyType.name.lowercase(Locale.ROOT))
        .put("amountMinor", m.amountMinor).put("nature", m.nature.name.lowercase(Locale.ROOT))
        .put("occurredOn", m.occurredOn ?: JSONObject.NULL)
        .put("expectedOn", m.expectedOn ?: JSONObject.NULL)
        .put("plannedSettlementOn", m.plannedSettlementOn ?: JSONObject.NULL)
        .put("settledOn", m.settledOn ?: JSONObject.NULL)
        .put("occurredTime", m.occurredTime ?: JSONObject.NULL)
        .put("settledTime", m.settledTime ?: JSONObject.NULL)
        .put("cardId", m.cardId ?: JSONObject.NULL)
        .put("projectId", m.projectId ?: JSONObject.NULL)
        .put("flowKind", m.flowKind?.name?.lowercase(Locale.ROOT)?.replace('_', '-') ?: JSONObject.NULL)
        .put("displayOn", m.displayOn ?: JSONObject.NULL)
        .put("accountId", m.accountId ?: JSONObject.NULL)
        .put("categoryId", m.categoryId ?: JSONObject.NULL)
        .put("recurrenceKey", m.recurrenceKey ?: JSONObject.NULL)
        .apply { m.paymentMethod?.let { put("paymentMethod", it.name.lowercase(Locale.ROOT).replace('_', '-')) } }

    private fun contextJson(context: CommandContext): JSONObject = JSONObject()
        .put("requestId", context.requestId)
        .put("recordedAt", context.recordedAt)
        .put("today", context.today)
        .apply { context.reason?.let { put("reason", it) } }

    private fun validateContext(context: CommandContext) {
        require(context.requestId.isNotBlank()) { "Informe o identificador da solicitação." }
        Movements.validateDate(context.today)
        require(TIMESTAMP_PATTERN.matches(context.recordedAt)) { "Informe o instante UTC de registro." }
        val parsed = try { Instant.parse(context.recordedAt) } catch (_: Exception) { throw IllegalArgumentException("Informe o instante UTC de registro.") }
        require(UTC_MILLIS.format(parsed) == context.recordedAt) { "Informe o instante UTC de registro." }
    }

    private fun actualDate(date: String, today: String) {
        Movements.validateDate(date)
        require(date <= today) { "Um evento efetivo não pode estar no futuro." }
    }

    private fun movementHasOperation(book: JSONObject, id: String): Boolean = findById(book.getJSONArray("operations"), id) != null
    private fun ruleIdIsFresh(rules: JSONArray, id: String): Boolean = id.isNotBlank() && findById(rules, id) == null
    private fun nullableString(row: JSONObject, key: String): String? = if (!row.has(key) || row.isNull(key)) null else row.getString(key)
    private fun findById(rows: JSONArray, id: String): JSONObject? = (0 until rows.length()).firstNotNullOfOrNull { index ->
        rows.getJSONObject(index).takeIf { it.optString("id") == id }
    }

    private fun rowsById(rows: JSONArray): Map<String, JSONObject> = buildMap {
        for (index in 0 until rows.length()) put(rows.getJSONObject(index).getString("id"), rows.getJSONObject(index))
    }

    private fun byId(rows: JSONArray): Map<String, JSONObject> = buildMap {
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            put(row.getString("id"), row)
        }
    }

    private fun canonical(value: Any?): String = when {
        value == null || value === JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
            "${JSONObject.quote(it)}:${canonical(value.get(it))}"
        }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        value is String -> JSONObject.quote(value)
        value is Number -> {
            val number = BigDecimal(value.toString())
            if (number.signum() == 0) "0" else number.stripTrailingZeros().toPlainString()
        }
        value is Boolean -> value.toString()
        else -> throw IllegalArgumentException("Conteúdo de solicitação inválido.")
    }

    private data class Series(val count: Int, val ruleId: String)

    companion object {
        private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
        private val TIME_PATTERN = Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$")
        private val TIMESTAMP_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$")
        private val UTC_MILLIS = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        private val STOCK_UNITS = setOf("kg", "g", "un", "L", "mL", "m")
    }
}

data class CommandContext(val requestId: String, val today: String, val recordedAt: String, val reason: String? = null)

data class ProjectInput(val id: String, val name: String, val description: String, val effectiveFrom: String)
data class StockItemInput(val id: String, val name: String, val unit: String)
data class StockLotInput(val id: String, val itemId: String, val operationId: String, val quantity: Long, val costMinor: Long, val acquiredOn: String)
data class StockUseInput(val id: String, val itemId: String, val quantity: Long, val occurredOn: String, val projectId: String?, val kind: String)
data class ProductionCostInput(val id: String, val title: String, val projectId: String, val saleOperationId: String?, val amountMinor: Long, val occurredOn: String)

data class OperationInput(
    val id: String,
    val title: String,
    val direction: Direction,
    val amountMinor: Long,
    val nature: Nature,
    val occurredOn: String?,
    val expectedOn: String?,
    val accountId: String,
    val categoryId: String?,
    val projectId: String?,
    val cardId: String?,
    val dueOn: String,
    val installmentCount: Int,
    val shortMonthPolicy: ShortMonthPolicy,
    val paymentMethod: PaymentMethod? = null,
    val initialPaidMinor: Long? = null,
    val settledOn: String? = null,
    val occurredTime: String? = null,
    val settledTime: String? = null,
)

enum class SettlementMethod(val value: String) {
    CASH("cash"), CARD_CREDIT("card-credit"),
}

data class SettlementInput(
    val id: String,
    val obligationId: String,
    val amountMinor: Long,
    val settledOn: String,
    val accountId: String?,
    val method: SettlementMethod,
    val creditRefundId: String?,
    val paymentMethod: PaymentMethod? = null,
    val settledTime: String? = null,
)

enum class RefundStatus(val value: String) {
    PENDING("pending"), RECEIVED("received"), CANCELLED("cancelled"),
}

enum class RefundDestination(val value: String) {
    ACCOUNT("account"), CARD("card"),
}

data class RefundInput(
    val id: String,
    val operationId: String,
    val amountMinor: Long,
    val status: RefundStatus,
    val plannedOn: String,
    val receivedOn: String?,
    val destination: RefundDestination,
    val accountId: String?,
    val cardId: String?,
    val reason: String,
)

data class TransferInput(
    val id: String,
    val fromAccountId: String,
    val toAccountId: String,
    val amountMinor: Long,
    val occurredOn: String,
)

data class ReserveInput(
    val id: String,
    val name: String,
    val amountMinor: Long,
    val accountId: String? = null,
)

data class AccountInput(
    val id: String,
    val name: String,
    val currency: String = "BRL",
    val kind: String,
    val moneyType: String,
    val openingOn: String,
    val openingMinor: Long,
    val eligible: Boolean,
)
