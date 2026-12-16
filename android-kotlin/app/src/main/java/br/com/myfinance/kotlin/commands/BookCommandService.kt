package br.com.myfinance.kotlin.commands

import br.com.myfinance.domain.Direction
import br.com.myfinance.domain.Dates
import br.com.myfinance.domain.Exact
import br.com.myfinance.domain.FlowKind
import br.com.myfinance.domain.Movement
import br.com.myfinance.domain.Movements
import br.com.myfinance.domain.Nature
import br.com.myfinance.domain.PaymentMethod
import br.com.myfinance.domain.Recurrences
import br.com.myfinance.domain.RecurrenceException
import br.com.myfinance.domain.RecurrenceKind
import br.com.myfinance.domain.RecurrenceRule
import br.com.myfinance.domain.RecurrenceRevision
import br.com.myfinance.domain.ExceptionAction
import br.com.myfinance.domain.ShortMonthPolicy
import br.com.myfinance.kotlin.BookStructureChecks
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import br.com.myfinance.kotlin.queries.BookFinancialQueries
import br.com.myfinance.kotlin.queries.BookInvoiceQueries
import br.com.myfinance.kotlin.queries.BookInvestmentQueries
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Application boundary for atomic, audited ledger commands. */
class BookCommandService(private val database: SqlCipherBookDatabase) {
    fun saveMovement(movement: Movement, context: CommandContext): JSONObject = execute(movement, context, null)

    /** Converts a simple movement into an operation without duplicating its cash flow. */
    fun promoteMovement(movementId: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "promote-movement").put("movementId", movementId)
        return executeAuditedMutation("promote-movement", "movimentação", command, context) { next ->
            val movements = next.getJSONArray("movements")
            val movementRow = findById(movements, movementId)
                ?: throw IllegalArgumentException("Movimentação inexistente.")
            val movement = parseMovement(movementRow)
            require(movement.recurrenceKey == null) {
                "Edite esta ocorrência pela lista para preservar o vínculo da série."
            }
            require(movement.flowKind == null || movement.flowKind == FlowKind.EXTERNAL) {
                "Abra a operação de origem desse evento."
            }
            val account = movement.accountId?.let { accountId ->
                findById(next.getJSONArray("accounts"), accountId)
                    ?: throw IllegalArgumentException("Conta da movimentação inexistente.")
            } ?: rows(next, "accounts").firstOrNull {
                it.optString("kind") == "cash" && it.optString("moneyType") == movement.moneyType.name.lowercase(Locale.ROOT)
            } ?: throw IllegalArgumentException("Cadastre a conta dessa movimentação.")
            require(account.optString("kind") == "cash") { "Escolha uma conta de caixa para a movimentação." }

            val input = OperationInput(
                id = movement.id,
                title = movement.title,
                direction = movement.direction,
                amountMinor = movement.amountMinor,
                nature = if (movement.nature == Nature.FORECAST) Nature.FORECAST else Nature.COMMITMENT,
                occurredOn = movement.occurredOn,
                expectedOn = movement.expectedOn,
                accountId = account.getString("id"),
                categoryId = movement.categoryId,
                projectId = movement.projectId,
                cardId = movement.cardId,
                dueOn = movement.plannedSettlementOn ?: movement.settledOn
                    ?: throw IllegalArgumentException("A movimentação não tem data de caixa para criar a obrigação."),
                installmentCount = 1,
                shortMonthPolicy = ShortMonthPolicy.LAST_DAY,
                paymentMethod = movement.paymentMethod,
                initialPaidMinor = if (movement.nature == Nature.REALIZED) movement.amountMinor else 0L,
                settledOn = movement.settledOn,
                occurredTime = movement.occurredTime,
                settledTime = movement.settledTime,
            )
            validateOperation(input, context, next)
            appendOperationToBook(next, input)

            val movementIndex = (0 until movements.length()).first { movements.getJSONObject(it).optString("id") == movementId }
            movements.remove(movementIndex)
        }
    }

    fun createOperation(input: OperationInput, context: CommandContext): JSONObject = executeOperation(input, context)

    /** Edits operation metadata without recalculating obligations or rewriting payment history. */
    fun editOperation(
        operationId: String,
        title: String,
        categoryId: String?,
        projectId: String?,
        occurredOn: String?,
        context: CommandContext,
    ): JSONObject {
        val command = JSONObject()
            .put("kind", "edit-operation")
            .put("operationId", operationId)
            .put("title", title)
            .put("categoryId", categoryId ?: JSONObject.NULL)
            .put("projectId", projectId ?: JSONObject.NULL)
            .put("occurredOn", occurredOn ?: JSONObject.NULL)
        return executeAuditedMutation("edit-operation", "operação", command, context) { next ->
            val operation = findById(next.getJSONArray("operations"), operationId)
                ?: throw IllegalArgumentException("Operação inexistente.")
            occurredOn?.let { actualDate(it, context.today) }
            operation.put("title", title)
                .put("categoryId", categoryId ?: JSONObject.NULL)
                .put("projectId", projectId ?: JSONObject.NULL)
                .put("occurredOn", occurredOn ?: JSONObject.NULL)
        }
    }

    /** Revises an existing operation while preserving its installment identities and payment history. */
    fun reviseOperation(input: OperationInput, context: CommandContext): JSONObject {
        val operationCommand = JSONObject()
            .put("kind", "revise-operation")
            .put("operationId", input.id)
            .put("title", input.title)
            .put("amountMinor", input.amountMinor)
            .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
            .put("expectedOn", input.expectedOn ?: JSONObject.NULL)
            .put("accountId", input.accountId)
            .put("categoryId", input.categoryId ?: JSONObject.NULL)
            .put("projectId", input.projectId ?: JSONObject.NULL)
            .put("occurredTime", input.occurredTime ?: JSONObject.NULL)
            .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }
        return executeAuditedMutation("revise-operation", "operação", operationCommand, context) { next ->
            val operation = findById(next.getJSONArray("operations"), input.id)
                ?: throw IllegalArgumentException("Operação inexistente.")
            require(input.title.isNotBlank()) { "Informe a descrição da operação." }
            Exact.requireSafe(input.amountMinor, positive = true)
            input.occurredOn?.let { actualDate(it, context.today) }
            input.expectedOn?.let(Movements::validateDate)
            val account = findById(next.getJSONArray("accounts"), input.accountId)
                ?: throw IllegalArgumentException("Conta da operação inexistente.")
            require(account.optString("kind") == "cash") { "Escolha uma conta de caixa." }
            input.categoryId?.let { require(findById(next.getJSONArray("categories"), it) != null) { "Categoria inexistente." } }
            input.projectId?.let { projectId ->
                val fallbackDate = next.getJSONArray("obligations").let { obligations ->
                    (0 until obligations.length()).map { obligations.getJSONObject(it) }
                        .firstOrNull { it.optString("operationId") == input.id }
                        ?.optString("dueOn")
                }
                validateProjectAssignment(next, projectId, input.occurredOn ?: input.expectedOn ?: fallbackDate
                    ?: throw IllegalArgumentException("A operação não tem data para validar o projeto."))
            }
            input.paymentMethod?.let { method ->
                require((method == PaymentMethod.PHYSICAL_CASH) == (account.optString("moneyType") == "physical")) {
                    "Forma de pagamento incompatível com a conta escolhida."
                }
                require((method == PaymentMethod.CREDIT_CARD) == (nullableString(operation, "cardId") != null)) {
                    "Forma de crédito precisa corresponder ao cartão cadastrado."
                }
                require(method !in listOf(PaymentMethod.DEBIT, PaymentMethod.CREDIT_CARD)
                    || operation.optString("direction") == "expense") { "Esta forma de pagamento só vale para despesas." }
                require(method != PaymentMethod.DIGITAL_OTHER || operation.optString("direction") == "income") {
                    "Outro digital só vale para entradas."
                }
            }

            val obligations = next.getJSONArray("obligations")
            val installments = (0 until obligations.length()).map { obligations.getJSONObject(it) }
                .filter { it.optString("operationId") == input.id }
                .sortedBy { it.optInt("position") }
            require(installments.isNotEmpty()) { "A operação não tem parcelas para revisar." }
            val revisedAmounts = Exact.allocateMinor(input.amountMinor, installments.size)
            installments.forEachIndexed { index, obligation ->
                val paid = paidMinor(next, obligation.getString("id"))
                require(revisedAmounts[index] >= paid) {
                    "O total revisado não pode ficar abaixo dos pagamentos históricos. Corrija o pagamento ou registre uma devolução."
                }
                obligation.put("amountMinor", revisedAmounts[index])
            }

            operation.put("title", input.title)
                .put("amountMinor", input.amountMinor)
                .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
                .put("expectedOn", input.expectedOn ?: JSONObject.NULL)
                .put("accountId", input.accountId)
                .put("categoryId", input.categoryId ?: JSONObject.NULL)
                .put("projectId", input.projectId ?: JSONObject.NULL)
                .put("occurredTime", when {
                    input.occurredOn == null -> JSONObject.NULL
                    input.occurredTime != null -> input.occurredTime
                    else -> nullableString(operation, "occurredTime") ?: JSONObject.NULL
                })
            input.paymentMethod?.let { operation.put("paymentMethod", paymentMethodJson(it)) }
        }
    }

    /** Confirms a forecast as a commitment without creating a payment or replacing its baseline. */
    fun confirmOperation(input: OperationConfirmationInput, context: CommandContext): JSONObject {
        val command = JSONObject()
            .put("kind", "confirm-operation")
            .put("operationId", input.operationId)
            .put("amountMinor", input.amountMinor)
            .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
        return executeAuditedMutation("confirm-operation", "operação", command, context) { next ->
            val operation = findById(next.getJSONArray("operations"), input.operationId)
                ?: throw IllegalArgumentException("Operação inexistente.")
            require(operation.optString("nature") == "forecast") { "Somente uma previsão pode ser confirmada." }
            Exact.requireSafe(input.amountMinor, positive = true)
            input.occurredOn?.let { actualDate(it, context.today) }

            val obligations = next.getJSONArray("obligations")
            val installments = (0 until obligations.length()).map { obligations.getJSONObject(it) }
                .filter { it.optString("operationId") == input.operationId }
                .sortedBy { it.optInt("position") }
            require(installments.isNotEmpty()) { "A operação não tem parcelas para confirmar." }
            val confirmedAmounts = Exact.allocateMinor(input.amountMinor, installments.size)
            installments.forEachIndexed { index, obligation ->
                require(confirmedAmounts[index] >= paidMinor(next, obligation.getString("id"))) {
                    "O total confirmado não pode ficar abaixo dos pagamentos históricos. Corrija o pagamento ou registre uma devolução."
                }
                obligation.put("amountMinor", confirmedAmounts[index])
            }

            operation.put("amountMinor", input.amountMinor)
                .put("occurredOn", input.occurredOn ?: JSONObject.NULL)
                .put("nature", "commitment")
                .put("occurredTime", if (input.occurredOn == null) JSONObject.NULL else nullableString(operation, "occurredTime") ?: JSONObject.NULL)
        }
    }

    fun settlePayment(input: SettlementInput, context: CommandContext): JSONObject = executeSettlement(input, context, false)

    fun correctSettlement(input: SettlementInput, context: CommandContext): JSONObject = executeSettlement(input, context, true)

    /** Pays a card invoice from digital cash, applying eligible card refunds before cash. */
    fun payInvoice(input: InvoicePaymentInput, context: CommandContext): JSONObject = executeAuditedMutation(
        "pay-invoice", "fatura", invoicePaymentCommandJson(input), context,
    ) { next ->
        require(input.cardId.isNotBlank()) { "Escolha o cartão da fatura." }
        require(input.accountId.isNotBlank()) { "Escolha a conta digital de pagamento." }
        require(Dates.monthAtOffset(input.month, 0) == input.month) { "Mês de fatura inválido." }
        actualDate(input.settledOn, context.today)
        Exact.requireSafe(input.amountMinor)
        require(input.amountMinor >= 0L) { "O pagamento da fatura não pode ser negativo." }

        require(findById(next.getJSONArray("cards"), input.cardId) != null) { "Cartão inexistente." }
        val account = findById(next.getJSONArray("accounts"), input.accountId)
            ?: throw IllegalArgumentException("Conta de pagamento inexistente.")
        require(account.optString("kind") == "cash" && account.optString("moneyType") == "digital") {
            "Pague a fatura usando uma conta digital de caixa."
        }
        require(input.paymentMethod == null || input.paymentMethod in setOf(
            PaymentMethod.DEBIT, PaymentMethod.PIX, PaymentMethod.TRANSFER,
        )) { "Forma de pagamento de fatura inválida." }

        val invoice = BookInvoiceQueries.summary(next, input.cardId, input.month, input.settledOn)
        require(input.amountMinor <= invoice.payableMinor) { "Pagamento maior que a fatura após créditos." }
        require(input.amountMinor > 0L || invoice.creditMinor > 0L) { "Informe um pagamento ou crédito disponível." }

        var cashRemaining = input.amountMinor
        val settlements = next.getJSONArray("settlements")
        val credits = BookInvoiceQueries.availableCredits(next, input.cardId, input.settledOn)
        val creditRemaining = credits.associate { it.refundId to it.availableMinor }.toMutableMap()
        for (obligation in invoice.obligations) {
            var obligationRemaining = BookInvoiceQueries.remainingMinor(next, obligation.id)
            for (credit in credits) {
                val available = creditRemaining[credit.refundId] ?: 0L
                val amount = minOf(obligationRemaining, available)
                if (amount > 0L) {
                    settlements.put(settlementJson(SettlementInput(
                        id = "${context.requestId}:credit:${credit.refundId}:${obligation.id}",
                        obligationId = obligation.id,
                        amountMinor = amount,
                        settledOn = input.settledOn,
                        accountId = null,
                        method = SettlementMethod.CARD_CREDIT,
                        creditRefundId = credit.refundId,
                    ), includeNullSettledTime = false))
                    creditRemaining[credit.refundId] = available - amount
                    obligationRemaining -= amount
                }
            }
            val cashAmount = minOf(cashRemaining, obligationRemaining)
            if (cashAmount > 0L) {
                settlements.put(settlementJson(SettlementInput(
                    id = "${context.requestId}:cash:${obligation.id}",
                    obligationId = obligation.id,
                    amountMinor = cashAmount,
                    settledOn = input.settledOn,
                    accountId = input.accountId,
                    method = SettlementMethod.CASH,
                    creditRefundId = null,
                    paymentMethod = input.paymentMethod,
                ), includeNullSettledTime = false))
                cashRemaining -= cashAmount
            }
        }
        require(cashRemaining == 0L) { "O pagamento excede as obrigações desta fatura." }
    }

    fun saveCategory(input: CategoryInput, context: CommandContext): JSONObject = executeAuditedMutation(
        "save-category", "categoria", JSONObject().put("kind", "save-category").put("category", categoryJson(input)), context,
    ) { next ->
        require(input.type in CATEGORY_TYPES) { "Tipo de categoria inválido." }
        require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome da categoria." }
        putById(next.getJSONArray("categories"), categoryJson(input))
    }

    fun saveCard(input: CardInput, context: CommandContext): JSONObject = executeAuditedMutation(
        "save-card", "cartão", JSONObject().put("kind", "save-card").put("card", cardJson(input)), context,
    ) { next ->
        require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome do cartão." }
        putById(next.getJSONArray("cards"), cardJson(input))
    }

    fun saveAcquisitionPlan(input: AcquisitionPlanInput, context: CommandContext): JSONObject = executeAuditedMutation(
        "save-plan", "aquisição", JSONObject().put("kind", "save-plan").put("plan", acquisitionPlanJson(input)), context,
    ) { next ->
        require(input.id.isNotBlank() && input.title.isNotBlank()) { "Informe o nome da aquisição." }
        input.estimatedMinor?.let { Exact.requireSafe(it, positive = true) }
        input.targetMinor?.let { Exact.requireSafe(it, positive = true) }
        input.projectId?.let { require(findById(next.getJSONArray("projects"), it) != null) { "Projeto inexistente." } }
        val existing = findById(next.getJSONArray("plans"), input.id)
        require(existing == null || nullableString(existing, "convertedOperationId") == input.convertedOperationId) {
            "O vínculo da aquisição convertida não pode ser removido."
        }
        putById(next.getJSONArray("plans"), acquisitionPlanJson(input))
    }

    fun convertPlan(planId: String, input: OperationInput, context: CommandContext): JSONObject =
        executeOperation(input, context, acquisitionPlanId = planId)

    fun saveTool(input: ToolInput, context: CommandContext): JSONObject = executeAuditedMutation(
        "save-tool", "ferramenta", JSONObject().put("kind", "save-tool").put("tool", toolJson(input)), context,
    ) { next ->
        require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome da ferramenta." }
        val operation = findById(next.getJSONArray("operations"), input.operationId)
            ?: throw IllegalArgumentException("Compra da ferramenta inexistente.")
        require(operation.optString("direction") == "expense") { "Escolha uma compra de despesa." }
        Exact.requireSafe(input.attributedMinor); Exact.requireSafe(input.residualMinor); Exact.requireSafe(input.uses)
        require(input.attributedMinor >= 0 && input.residualMinor >= 0 && input.uses >= 0) { "Custos e usos não podem ser negativos." }
        require(input.residualMinor <= safeSum(listOf(operation.optLong("amountMinor"), input.attributedMinor))) {
            "O valor residual excede o custo total da ferramenta."
        }
        val existing = findById(next.getJSONArray("tools"), input.id)
        require(existing == null || existing.optString("operationId") == input.operationId) {
            "A compra de origem da ferramenta não pode ser trocada."
        }
        putById(next.getJSONArray("tools"), toolJson(input))
    }

    fun recordToolUse(toolId: String, count: Long, context: CommandContext): JSONObject = executeAuditedMutation(
        "tool-use", "usos da ferramenta", JSONObject().put("kind", "tool-use").put("toolId", toolId).put("count", count), context,
    ) { next ->
        Exact.requireSafe(count, positive = true)
        val tool = findById(next.getJSONArray("tools"), toolId) ?: throw IllegalArgumentException("Ferramenta inexistente.")
        tool.put("uses", safeSum(listOf(tool.optLong("uses"), count)))
    }

    fun setCushion(amountMinor: Long, context: CommandContext): JSONObject = executeAuditedMutation(
        "set-cushion", "margem de segurança", JSONObject().put("kind", "set-cushion").put("amountMinor", amountMinor), context,
    ) { next ->
        Exact.requireSafe(amountMinor)
        require(amountMinor >= 0) { "A margem de segurança não pode ser negativa." }
        next.put("cushionMinor", amountMinor)
    }

    fun setProfileName(name: String, context: CommandContext): JSONObject = executeAuditedMutation(
        "set-profile-name", "nome de exibição", JSONObject().put("kind", "set-profile-name").put("name", name), context,
    ) { next ->
        val normalized = name.trim()
        require(normalized.length <= 50 && normalized.none { it.code < 32 || it.code in 127..159 }) {
            "O nome de exibição deve ter até 50 caracteres e não pode conter controles."
        }
        putById(next.getJSONArray("preferences"), JSONObject().put("id", "profile-name").put("value", normalized))
    }

    fun setPreferences(timeZone: String, horizon: String, context: CommandContext): JSONObject = executeAuditedMutation(
        "set-preferences", "preferências", JSONObject().put("kind", "set-preferences").put("timeZone", timeZone).put("horizon", horizon), context,
    ) { next ->
        require(horizon in SAFE_HORIZONS) { "Horizonte do disponível inválido." }
        require(timeZone == "device" || runCatching { ZoneId.of(timeZone) }.isSuccess) { "Fuso de planejamento inválido." }
        putById(next.getJSONArray("preferences"), JSONObject().put("id", "time-zone").put("value", timeZone))
        putById(next.getJSONArray("preferences"), JSONObject().put("id", "safe-horizon").put("value", horizon))
    }

    fun importMovements(movements: List<Movement>, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "import-movements").put("movements", JSONArray().apply {
            movements.forEach { put(movementJson(it)) }
        })
        return executeAuditedMutation("import-movements", "importação de movimentos", command, context) { next ->
            require(movements.isNotEmpty() && movements.size <= 10_000) { "Selecione de 1 a 10.000 movimentos para importar." }
            val knownIds = (0 until next.getJSONArray("movements").length()).map { next.getJSONArray("movements").getJSONObject(it).optString("id") }
                .toMutableSet()
            val operationIds = (0 until next.getJSONArray("operations").length()).map { next.getJSONArray("operations").getJSONObject(it).optString("id") }.toSet()
            for (movement in movements) {
                Movements.validate(movement)
                require(movement.recurrenceKey == null && movement.flowKind == FlowKind.EXTERNAL) {
                    "Importe somente movimentos externos simples; operações compostas exigem o backup cifrado."
                }
                movement.occurredOn?.let { actualDate(it, context.today) }
                if (movement.nature == Nature.REALIZED) actualDate(requireNotNull(movement.settledOn), context.today)
                movement.accountId?.let { accountId ->
                    val account = findById(next.getJSONArray("accounts"), accountId)
                        ?: throw IllegalArgumentException("A conta do movimento importado não existe.")
                    require(account.optString("kind") == "cash") { "Escolha uma conta de caixa para o movimento importado." }
                    require((account.optString("moneyType") == "physical") == (movement.moneyType == br.com.myfinance.domain.MoneyType.PHYSICAL)) {
                        "O meio de dinheiro do movimento não corresponde à conta escolhida."
                    }
                }
                require(movement.occurredOn == null || movement.occurredOn <= context.today) { "Fato futuro deve permanecer previsto." }
                require(movement.nature != Nature.REALIZED || movement.settledOn!! <= context.today) { "Pagamento futuro deve permanecer previsto." }
                movement.categoryId?.let { require(findById(next.getJSONArray("categories"), it) != null) { "Categoria do movimento importado inexistente." } }
                movement.projectId?.let { require(findById(next.getJSONArray("projects"), it) != null) { "Projeto do movimento importado inexistente." } }
                movement.cardId?.let { require(findById(next.getJSONArray("cards"), it) != null) { "Cartão do movimento importado inexistente." } }
                require(movement.id !in operationIds) { "O identificador importado pertence a uma operação." }
                require(knownIds.add(movement.id)) { "Identificador repetido ou já existente no livro." }
                next.getJSONArray("movements").put(movementJson(movement))
            }
        }
    }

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

    fun editProject(input: ProjectEditInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "edit-project").put("project", projectEditJson(input))
        return executeAuditedMutation("edit-project", "projeto", command, context) { next ->
            val project = findById(next.getJSONArray("projects"), input.id)
                ?: throw IllegalArgumentException("Projeto inexistente.")
            val name = input.name.trim()
            val description = input.description.trim()
            require(name.isNotBlank() && description.isNotBlank()) { "Informe o nome e a descrição do projeto." }
            val duplicate = (0 until next.getJSONArray("projects").length()).any { index ->
                val candidate = next.getJSONArray("projects").getJSONObject(index)
                candidate.optString("id") != input.id && candidate.optString("name")
                    .trim().lowercase(Locale.forLanguageTag("pt-BR")) == name.lowercase(Locale.forLanguageTag("pt-BR"))
            }
            require(!duplicate) { "Já existe um projeto com esse nome." }
            project.put("name", name).put("description", description)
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

    fun saveBudget(input: BudgetInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-budget").put("budget", budgetJson(input))
        return executeAuditedMutation("save-budget", "orçamento", command, context) { next ->
            require(input.id.isNotBlank()) { "Informe o identificador do orçamento." }
            require(MONTH_PATTERN.matches(input.month)) { "Informe um mês válido." }
            YearMonth.parse(input.month)
            Exact.requireSafe(input.amountMinor)
            require(input.amountMinor >= 0) { "O orçamento não pode ser negativo." }
            findById(next.getJSONArray("categories"), input.categoryId)
                ?: throw IllegalArgumentException("Categoria do orçamento inexistente.")

            val budgets = next.getJSONArray("budgets")
            val duplicate = (0 until budgets.length()).any { index ->
                val row = budgets.getJSONObject(index)
                row.optString("id") != input.id && row.optString("categoryId") == input.categoryId
                    && row.optString("month") == input.month
            }
            require(!duplicate) { "Já existe um orçamento para essa categoria e esse mês." }
            val original = findById(budgets, input.id)
            val baselineMinor = original?.let { safeLong(it, "baselineMinor") } ?: input.amountMinor
            val budget = budgetJson(input).put("baselineMinor", baselineMinor)
            val existingIndex = (0 until budgets.length()).firstOrNull { budgets.getJSONObject(it).optString("id") == input.id }
            if (existingIndex == null) budgets.put(budget) else budgets.put(existingIndex, budget)
        }
    }

    fun saveInvestmentAsset(input: InvestmentAssetInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-asset").put("asset", investmentAssetJson(input))
        return executeAuditedMutation("save-asset", "ativo de investimento", command, context) { next ->
            actualDate(input.valuedOn, context.today)
            require(input.id.isNotBlank() && input.name.isNotBlank()) { "Informe o nome do ativo." }
            Exact.requireSafe(input.marketUnitPriceMinor)
            require(input.marketUnitPriceMinor >= 0) { "O preço de mercado não pode ser negativo." }
            val assets = next.getJSONArray("assets")
            val asset = investmentAssetJson(input)
            val existingIndex = (0 until assets.length()).firstOrNull { assets.getJSONObject(it).optString("id") == input.id }
            if (existingIndex == null) assets.put(asset) else assets.put(existingIndex, asset)
        }
    }

    fun recordInvestmentTrade(input: InvestmentTradeInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "trade").put("trade", investmentTradeJson(input))
        return executeAuditedMutation("trade", "movimentação de investimento", command, context) { next ->
            actualDate(input.occurredOn, context.today)
            require(input.id.isNotBlank() && findById(next.getJSONArray("trades"), input.id) == null) {
                "Este identificador de investimento já está em uso."
            }
            Exact.requireSafe(input.quantity, positive = true)
            Exact.requireSafe(input.amountMinor, positive = true)
            Exact.requireSafe(input.costBasisMinor)
            require(input.costBasisMinor >= 0) { "O custo baixado não pode ser negativo." }
            findById(next.getJSONArray("assets"), input.assetId)
                ?: throw IllegalArgumentException("Ativo de investimento inexistente.")
            findById(next.getJSONArray("accounts"), input.accountId)
                ?: throw IllegalArgumentException("Conta do investimento inexistente.")
            val (availableQuantity, availableCost) = BookInvestmentQueries.positionBeforeTrade(
                next, input.assetId, input.kind.value, input.occurredOn, input.id,
            )
            when (input.kind) {
                InvestmentTradeKind.BUY -> require(input.costBasisMinor == 0L) { "Aporte não baixa custo anterior." }
                InvestmentTradeKind.SELL -> require(input.quantity <= availableQuantity
                    && input.costBasisMinor <= availableCost
                    && (input.quantity != availableQuantity || input.costBasisMinor == availableCost)) {
                    "Resgate excede a posição ou a baixa de custo informada."
                }
            }
            next.getJSONArray("trades").put(investmentTradeJson(input))
        }
    }

    fun saveInvestmentDividend(input: InvestmentDividendInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-investment-dividend").put("dividend", investmentDividendJson(input))
        return executeAuditedMutation("save-investment-dividend", "provento de investimento", command, context) { next ->
            actualDate(input.receivedOn, context.today)
            require(input.id.isNotBlank()) { "Identificador do provento inválido." }
            Exact.requireSafe(input.amountMinor, positive = true)
            if (input.expectedOn != null) Movements.validateDate(input.expectedOn)
            findById(next.getJSONArray("assets"), input.assetId)
                ?: throw IllegalArgumentException("Ativo do provento inexistente.")
            val account = findById(next.getJSONArray("accounts"), input.accountId)
                ?: throw IllegalArgumentException("Conta do provento inexistente.")
            require(account.optString("kind") == "cash") { "Escolha uma conta de caixa para receber o provento." }
            val dividends = next.getJSONArray("investmentDividends")
            val duplicateDate = input.expectedOn?.let { expected ->
                (0 until dividends.length()).any { index ->
                    val row = dividends.getJSONObject(index)
                    row.optString("id") != input.id && row.optString("assetId") == input.assetId
                        && nullableString(row, "expectedOn") == expected
                }
            } ?: false
            require(!duplicateDate) { "Já existe um recebimento para essa previsão do ativo." }
            val row = investmentDividendJson(input)
            val existingIndex = (0 until dividends.length()).firstOrNull { dividends.getJSONObject(it).optString("id") == input.id }
            if (existingIndex == null) dividends.put(row) else dividends.put(existingIndex, row)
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
            val item = stockItemJson(input)
            val index = (0 until items.length()).firstOrNull { items.getJSONObject(it).optString("id") == input.id }
            if (index == null) items.put(item) else items.put(index, item)
        }
    }

    fun purchaseStock(operation: OperationInput, lot: StockLotInput, context: CommandContext): JSONObject =
        executeOperation(operation, context, lot)

    fun consumeStock(input: StockUseInput, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "consume-stock")
            .put("id", input.id)
            .put("itemId", input.itemId)
            .put("quantity", input.quantity)
            .put("occurredOn", input.occurredOn)
            .put("projectId", input.projectId ?: JSONObject.NULL)
            .put("loss", input.kind == "loss")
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
            val cost = productionCostJson(input)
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

    fun rescheduleObligation(obligationId: String, plannedOn: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "reschedule").put("obligationId", obligationId).put("plannedOn", plannedOn)
        return executeAuditedMutation("reschedule-obligation", "obrigação", command, context) { next ->
            Movements.validateDate(plannedOn)
            val obligation = findById(next.getJSONArray("obligations"), obligationId)
                ?: throw IllegalArgumentException("Obrigação inexistente.")
            require(obligation.optString("status") == "open") { "Somente obrigações em aberto podem ser reagendadas." }
            obligation.put("plannedOn", plannedOn)
        }
    }

    fun waiveObligations(obligationIds: List<String>, legalReleaseConfirmed: Boolean, context: CommandContext): JSONObject {
        val command = JSONObject()
            .put("kind", "waive")
            .put("obligationIds", JSONArray(obligationIds))
            .put("legalReleaseConfirmed", legalReleaseConfirmed)
        return executeAuditedMutation("waive-obligations", "obrigação", command, context) { next ->
            require(obligationIds.isNotEmpty() && obligationIds.distinct().size == obligationIds.size) {
                "Selecione obrigações distintas."
            }
            obligationIds.forEach { id ->
                val obligation = findById(next.getJSONArray("obligations"), id)
                    ?: throw IllegalArgumentException("Obrigação inexistente.")
                require(obligation.optString("status") == "open") { "Somente obrigações em aberto podem ser dispensadas." }
                val operation = findById(next.getJSONArray("operations"), obligation.getString("operationId"))
                    ?: throw IllegalArgumentException("Operação inexistente.")
                val paid = paidMinor(next, id)
                val remaining = BigInteger.valueOf(obligation.getLong("amountMinor")) - BigInteger.valueOf(paid)
                if (remaining.signum() <= 0) return@forEach
                val isCommitment = operation.optString("nature") == "commitment"
                require(!isCommitment || legalReleaseConfirmed) {
                    "Confirme que a obrigação foi efetivamente dispensada pelo credor."
                }
                obligation.put("status", if (isCommitment) "waived" else "cancelled-forecast")
            }
        }
    }

    /** Cancels only the unpaid remainder of an operation, retaining every settlement. */
    fun cancelOperation(operationId: String, legalReleaseConfirmed: Boolean, context: CommandContext): JSONObject {
        val command = JSONObject()
            .put("kind", "cancel-operation")
            .put("operationId", operationId)
            .put("legalReleaseConfirmed", legalReleaseConfirmed)
        return executeAuditedMutation("cancel-operation", "operação", command, context) { next ->
            require(operationId.isNotBlank()) { "Informe a operação a cancelar." }
            val operation = findById(next.getJSONArray("operations"), operationId)
                ?: throw IllegalArgumentException("Operação inexistente.")
            val isCommitment = operation.optString("nature") == "commitment"
            val pending = next.getJSONArray("obligations").let { obligations ->
                (0 until obligations.length()).map { obligations.getJSONObject(it) }
                    .filter { it.optString("operationId") == operationId && it.optString("status") == "open" }
                    .filter { obligation ->
                        BigInteger.valueOf(obligation.getLong("amountMinor"))
                            .subtract(BigInteger.valueOf(paidMinor(next, obligation.getString("id"))))
                            .signum() > 0
                    }
            }
            require(pending.isNotEmpty()) { "A operação não tem obrigações pendentes para cancelar." }
            require(!isCommitment || legalReleaseConfirmed) {
                "Confirme que o credor dispensou as obrigações pendentes."
            }
            pending.forEach { obligation ->
                obligation.put("status", if (isCommitment) "waived" else "cancelled-forecast")
            }
        }
    }

    fun saveRecurrenceException(input: RecurrenceException, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "recurrence-exception").put("exception", recurrenceExceptionJson(input))
        return executeAuditedMutation("recurrence-exception", "série", command, context) { next ->
            val rule = findById(next.getJSONArray("recurrenceRules"), input.ruleId)
                ?: throw IllegalArgumentException("Série inexistente.")
            Exact.requireSafe(input.position)
            require(input.position >= 0) { "Posição da exceção inválida." }
            require(input.action != ExceptionAction.SKIP || rule.optBoolean("contractual").not()) {
                "Não é permitido pular dívida contratada."
            }
            val key = "${input.ruleId}:${input.position}"
            val operations = rows(next, "operations")
            require(operations.none { operation ->
                nullableString(operation, "recurrenceKey") == key && operationPaidMinor(next, operation.getString("id")) > 0L
            }) { "A ocorrência com pagamento histórico não pode ser reescrita pela série." }
            val simple = rule.has("simpleTemplate") && !rule.isNull("simpleTemplate")
            if (simple) {
                require(!hasMaterializedSimpleOccurrence(next, key)) {
                    "Esta ocorrência já foi registrada; altere-a individualmente."
                }
            }
            putRecurrenceException(next.getJSONArray("recurrenceExceptions"), input)
            for (operation in operations.filter { nullableString(it, "recurrenceKey") == key }) {
                input.title?.let { operation.put("title", it) }
                val obligations = rows(next, "obligations").filter { it.optString("operationId") == operation.optString("id") }
                if (input.action == ExceptionAction.SKIP) {
                    obligations.forEach { it.put("status", "cancelled-forecast") }
                } else {
                    input.amountMinor?.let { amountMinor ->
                        operation.put("amountMinor", amountMinor)
                        val allocations = Exact.allocateMinor(amountMinor, obligations.size)
                        obligations.forEachIndexed { index, obligation -> obligation.put("amountMinor", allocations[index]) }
                    }
                    input.date?.let { date ->
                        operation.put("expectedOn", date)
                        obligations.forEach { it.put("plannedOn", date) }
                    }
                }
            }
        }
    }

    fun saveRecurrenceRule(input: RecurrenceRule, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "save-recurrence").put("rule", recurrenceRuleJson(input))
        return executeAuditedMutation("save-recurrence", "série", command, context) { next ->
            Recurrences.validate(input)
            val rules = next.getJSONArray("recurrenceRules")
            val existing = findById(rules, input.id)
            if (existing != null) {
                val requestedWithoutVersion = recurrenceRuleJson(input).put("version", 0)
                val existingWithoutVersion = recurrenceRuleJson(recurrenceRuleFromJson(existing)).put("version", 0)
                require(canonical(existingWithoutVersion) == canonical(requestedWithoutVersion)) {
                    "Altere ocorrências por exceção ou encerre a regra e crie a próxima versão."
                }
                existing.put("version", input.version)
                return@executeAuditedMutation
            }
            if (input.simpleTemplate == null) {
                val account = findById(next.getJSONArray("accounts"), input.accountId!!)
                    ?: throw IllegalArgumentException("Conta da série inexistente.")
                require(account.optString("kind") == "cash") { "Escolha uma conta de caixa para a série." }
                input.categoryId?.let { require(findById(next.getJSONArray("categories"), it) != null) { "Categoria inexistente." } }
                input.projectId?.let { validateProjectAssignment(next, it, input.anchorOn) }
            }
            rules.put(recurrenceRuleJson(input))
        }
    }

    /** Revises this and later cycles while retaining every operation and payment identity. */
    fun reviseRecurrence(ruleId: String, fromPosition: Long, amountMinor: Long, title: String, context: CommandContext): JSONObject {
        val command = JSONObject()
            .put("kind", "revise-recurrence")
            .put("ruleId", ruleId)
            .put("fromPosition", fromPosition)
            .put("amountMinor", amountMinor)
            .put("title", title)
        return executeAuditedMutation("revise-recurrence", "série", command, context) { next ->
            Exact.requireSafe(fromPosition)
            Exact.requireSafe(amountMinor, positive = true)
            require(fromPosition >= 0) { "Posição inválida." }
            require(title.isNotBlank()) { "Informe o título da série." }

            val rule = findById(next.getJSONArray("recurrenceRules"), ruleId)
                ?: throw IllegalArgumentException("Série inexistente.")
            val simple = rule.has("simpleTemplate") && !rule.isNull("simpleTemplate")
            if (simple) {
                val hasEditedFuture = rows(next, "movements").any { movement ->
                    val key = nullableString(movement, "recurrenceKey")
                    key != null && key.startsWith("$ruleId:") && movement.optString("nature") != "realized"
                        && key.substringAfterLast(':').toLongOrNull()?.let { it >= fromPosition } == true
                }
                require(!hasEditedFuture) {
                    "Altere as ocorrências já editadas individualmente antes de revisar a série."
                }
            }

            val revisions = rule.optJSONArray("revisions") ?: JSONArray()
            val revisedRows = JSONArray()
            for (index in 0 until revisions.length()) {
                val revision = revisions.getJSONObject(index)
                if (safeLong(revision, "fromPosition") != fromPosition) revisedRows.put(JSONObject(revision.toString()))
            }
            revisedRows.put(JSONObject()
                .put("fromPosition", fromPosition)
                .put("amountMinor", amountMinor)
                .put("title", title))
            rule.put("revisions", revisedRows)
                .put("version", safeSum(listOf(safeLong(rule, "version"), 1L)))

            val affectedOperations = rows(next, "operations").filter { operation ->
                val key = nullableString(operation, "recurrenceKey")
                key != null && key.startsWith("$ruleId:")
                    && key.substringAfterLast(':').toLongOrNull()?.let { it >= fromPosition } == true
            }
            val obligations = next.getJSONArray("obligations")
            for (operation in affectedOperations) {
                if (operationPaidMinor(next, operation.getString("id")) > 0L) continue
                val installments = (0 until obligations.length()).map { obligations.getJSONObject(it) }
                    .filter { it.optString("operationId") == operation.optString("id") }
                    .sortedBy { it.optInt("position") }
                require(installments.isNotEmpty()) { "A ocorrência não tem parcelas para revisar." }
                val allocations = Exact.allocateMinor(amountMinor, installments.size)
                operation.put("title", title).put("amountMinor", amountMinor)
                installments.forEachIndexed { index, obligation -> obligation.put("amountMinor", allocations[index]) }
            }
        }
    }

    fun completeRecurrence(ruleId: String, completedOn: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "complete-recurrence").put("ruleId", ruleId).put("completedOn", completedOn)
        return executeAuditedMutation("complete-recurrence", "execução da série", command, context) { next ->
            actualDate(completedOn, context.today)
            val rule = findById(next.getJSONArray("recurrenceRules"), ruleId)
                ?: throw IllegalArgumentException("Série inexistente.")
            require(rule.optString("kind").uppercase(Locale.ROOT).replace('-', '_') == RecurrenceKind.AFTER_COMPLETION.name) {
                "Esta série não depende de execução."
            }
            val count = nullableLong(rule, "count")
            val completedCount = safeLong(rule, "completedCount")
            require(count == null || completedCount < count) { "A série já atingiu a quantidade de ciclos definida." }
            rule.put("lastCompletedOn", completedOn)
                .put("completedCount", safeSum(listOf(completedCount, 1L)))
                .put("version", safeSum(listOf(safeLong(rule, "version"), 1L)))
        }
    }

    /** Materializes one non-simple forecast as an operation and obligation in a single commit. */
    fun materializeRecurrenceOccurrence(ruleId: String, position: Long, through: String, context: CommandContext): JSONObject {
        val command = JSONObject().put("kind", "materialize-occurrence").put("ruleId", ruleId)
            .put("position", position).put("through", through)
        return executeAuditedMutation("materialize-occurrence", "ocorrência", command, context) { next ->
            Movements.validateDate(through)
            Exact.requireSafe(position)
            require(position >= 0) { "Posição da ocorrência inválida." }
            val ruleRow = findById(next.getJSONArray("recurrenceRules"), ruleId)
                ?: throw IllegalArgumentException("Série inexistente.")
            val rule = recurrenceRuleFromJson(ruleRow)
            require(rule.simpleTemplate == null) { "Abra esta ocorrência pela lista de movimentações." }
            val exceptions = rows(next, "recurrenceExceptions").map(::recurrenceExceptionFromJson)
            val occurrence = Recurrences.expand(rule, exceptions, rule.anchorOn, through)
                .firstOrNull { it.position == position }
                ?: throw IllegalArgumentException("Ocorrência fora da janela ou encerrada.")
            val key = occurrence.key
            if ((rows(next, "operations") + rows(next, "movements")).any { nullableString(it, "recurrenceKey") == key }) return@executeAuditedMutation
            createRecurrenceOperation(next, rule, occurrence, context)
        }
    }

    private fun createRecurrenceOperation(
        book: JSONObject,
        rule: RecurrenceRule,
        occurrence: br.com.myfinance.domain.RecurrenceOccurrence,
        context: CommandContext,
    ): JSONObject {
        val key = occurrence.key
        val operation = OperationInput(
            id = "occurrence:$key", title = occurrence.title, direction = rule.direction,
            amountMinor = occurrence.amountMinor,
            nature = if (rule.contractual) Nature.COMMITMENT else Nature.FORECAST,
            occurredOn = null, expectedOn = occurrence.date, accountId = requireNotNull(rule.accountId),
            categoryId = rule.categoryId, projectId = rule.projectId, cardId = null,
            dueOn = occurrence.date, installmentCount = 1, shortMonthPolicy = rule.shortMonthPolicy,
        )
        validateOperation(operation, context, book)
        require(findById(book.getJSONArray("operations"), operation.id) == null) { "Esta ocorrência já foi registrada." }
        val saved = operationJson(operation).put("recurrenceKey", key)
        book.getJSONArray("operations").put(saved)
        book.getJSONArray("obligations").put(JSONObject()
            .put("id", "${operation.id}:installment:1")
            .put("operationId", operation.id)
            .put("position", 1)
            .put("amountMinor", occurrence.amountMinor)
            .put("dueOn", occurrence.date)
            .put("plannedOn", occurrence.date)
            .put("status", "open"))
        return saved
    }

    fun cancelRecurrence(
        ruleId: String,
        scope: RecurrenceScope,
        position: Long,
        from: String?,
        legalReleaseConfirmed: Boolean,
        context: CommandContext,
    ): JSONObject {
        val command = JSONObject().put("kind", "cancel-recurrence").put("ruleId", ruleId)
            .put("scope", scope.value).put("position", position)
            .put("from", from ?: JSONObject.NULL)
            .put("legalReleaseConfirmed", legalReleaseConfirmed)
        return executeAuditedMutation("cancel-recurrence", "série", command, context) { next ->
            val ruleRow = findById(next.getJSONArray("recurrenceRules"), ruleId)
                ?: throw IllegalArgumentException("Série inexistente.")
            val rule = recurrenceRuleFromJson(ruleRow)
            Recurrences.validate(rule)
            val exceptions = rows(next, "recurrenceExceptions").map(::recurrenceExceptionFromJson)
            val simple = rule.simpleTemplate != null
            val selectedOccurrence = if (scope == RecurrenceScope.THIS || scope == RecurrenceScope.FUTURE) {
                Exact.requireSafe(position)
                require(position >= 0) { "Posição da ocorrência inválida." }
                if (simple) validateSimpleOccurrence(ruleRow, position)
                val through = from?.also(Movements::validateDate)
                    ?: recurrenceScheduledDate(rule, position)
                Recurrences.expand(rule, exceptions, rule.anchorOn, maxOf(rule.anchorOn, through))
                    .firstOrNull { it.position == position }
                    ?: throw IllegalArgumentException("Ocorrência fora da janela, pulada ou encerrada.")
            } else null

            if (scope == RecurrenceScope.THIS && simple && position == 0L) {
                throw IllegalArgumentException("A primeira ocorrência permanece no histórico e deve ser alterada individualmente.")
            }

            fun included(occurrencePosition: Long): Boolean = when (scope) {
                RecurrenceScope.THIS -> occurrencePosition == position
                RecurrenceScope.FUTURE -> occurrencePosition >= position
                RecurrenceScope.PENDING, RecurrenceScope.RULE -> true
            }

            fun recurrencePosition(key: String): Long? {
                if (!key.startsWith("$ruleId:")) return null
                return key.substringAfterLast(':').toLongOrNull()
                    ?: throw IllegalArgumentException("Identificador de ocorrência inválido.")
            }

            val operations = rows(next, "operations")
            val selectedOperations = operations.filter { operation ->
                val key = nullableString(operation, "recurrenceKey") ?: return@filter false
                recurrencePosition(key)?.let(::included) == true
            }
            val selectedOperationIds = selectedOperations.map { it.getString("id") }.toSet()
            val obligations = rows(next, "obligations")
            val pendingObligations = obligations.filter { obligation ->
                if (obligation.optString("operationId") !in selectedOperationIds || obligation.optString("status") != "open") return@filter false
                BigInteger.valueOf(obligation.getLong("amountMinor"))
                    .subtract(BigInteger.valueOf(paidMinor(next, obligation.getString("id")))).signum() > 0
            }

            val movementRows = rows(next, "movements")
            val selectedPendingMovements = movementRows.filter { movement ->
                val key = nullableString(movement, "recurrenceKey") ?: return@filter false
                val occurrencePosition = recurrencePosition(key) ?: return@filter false
                occurrencePosition > 0 && included(occurrencePosition) && movement.optString("nature") != "realized"
            }
            val pendingVirtualOccurrences = if (scope != RecurrenceScope.PENDING) emptyList() else {
                val materializedKeys = (operations + movementRows).mapNotNull { nullableString(it, "recurrenceKey") }.toSet()
                if (simple) {
                    val count = requireNotNull(rule.count)
                    val finalDate = requireNotNull(Recurrences.addMonths(rule.anchorOn, count - 1, rule.shortMonthPolicy))
                    Recurrences.expand(rule, exceptions, rule.anchorOn, finalDate)
                        .filter { it.position > 0 && it.key !in materializedKeys }
                } else {
                    exceptions.filter { it.ruleId == ruleId && it.action == ExceptionAction.OVERRIDE }
                        .mapNotNull { exception ->
                            val scheduled = recurrenceScheduledDate(rule, exception.position, exception.date)
                            val through = maxOf(rule.anchorOn, exception.date ?: scheduled)
                            Recurrences.expand(rule, exceptions, rule.anchorOn, through)
                                .firstOrNull { it.position == exception.position && it.key !in materializedKeys }
                        }
                }
            }
            val pendingSelectedCount = pendingObligations.size + selectedPendingMovements.size + pendingVirtualOccurrences.size
            val hasContractualRemainder = pendingObligations.any { obligation ->
                selectedOperations.first { it.getString("id") == obligation.getString("operationId") }.optString("nature") == "commitment"
            } || selectedPendingMovements.any { it.optString("nature") == "commitment" }

            if (scope == RecurrenceScope.PENDING) {
                require(pendingSelectedCount > 0) { "A série não tem ocorrências materializadas pendentes para cancelar." }
            }
            if (scope != RecurrenceScope.THIS && rule.contractual && scope != RecurrenceScope.PENDING) {
                require(legalReleaseConfirmed) { "Confirme que o credor dispensou as obrigações futuras da série." }
            }
            val contractualCancellationRequiresRelease = hasContractualRemainder ||
                (rule.contractual && pendingVirtualOccurrences.isNotEmpty())
            require(!contractualCancellationRequiresRelease || legalReleaseConfirmed) {
                "Confirme que o credor dispensou as obrigações pendentes selecionadas."
            }
            require(!rule.contractual || selectedPendingMovements.isEmpty()) {
                "Uma ocorrência contratada deve estar registrada como operação e obrigação antes de ser dispensada."
            }

            pendingObligations.forEach { obligation ->
                val operation = selectedOperations.first { it.getString("id") == obligation.getString("operationId") }
                val contractual = operation.optString("nature") == "commitment"
                obligation.put("status", if (contractual) "waived" else "cancelled-forecast")
            }

            val selectedMovementIds = selectedPendingMovements.map { it.getString("id") }.toSet()
            if (selectedMovementIds.isNotEmpty()) {
                val kept = JSONArray()
                movementRows.filterNot { it.optString("id") in selectedMovementIds }.forEach(kept::put)
                next.put("movements", kept)
            }

            val ruleExceptions = next.getJSONArray("recurrenceExceptions")
            selectedPendingMovements.forEach { movement ->
                val key = requireNotNull(nullableString(movement, "recurrenceKey"))
                val occurrencePosition = requireNotNull(recurrencePosition(key))
                if (simple || scope == RecurrenceScope.THIS || scope == RecurrenceScope.PENDING) {
                    putRecurrenceException(ruleExceptions, RecurrenceException(
                        id = "$ruleId:exception:$occurrencePosition", ruleId = ruleId, position = occurrencePosition,
                        action = ExceptionAction.SKIP,
                    ))
                }
            }

            pendingVirtualOccurrences.forEach { occurrence ->
                if (rule.contractual) {
                    val operation = createRecurrenceOperation(next, rule, occurrence, context)
                    val obligation = findById(next.getJSONArray("obligations"), "${operation.getString("id")}:installment:1")
                        ?: throw IllegalStateException("A obrigação da ocorrência não foi criada.")
                    obligation.put("status", "waived")
                } else {
                    putRecurrenceException(ruleExceptions, RecurrenceException(
                        id = "$ruleId:exception:${occurrence.position}", ruleId = ruleId,
                        position = occurrence.position, action = ExceptionAction.SKIP,
                    ))
                }
            }

            if (scope == RecurrenceScope.THIS && selectedOperations.isEmpty() && selectedPendingMovements.isEmpty()) {
                val occurrence = requireNotNull(selectedOccurrence)
                if (rule.contractual) {
                    require(legalReleaseConfirmed) { "Confirme que o credor dispensou esta obrigação." }
                    val operation = createRecurrenceOperation(next, rule, occurrence, context)
                    val obligation = findById(next.getJSONArray("obligations"), "${operation.getString("id")}:installment:1")
                        ?: throw IllegalStateException("A obrigação da ocorrência não foi criada.")
                    obligation.put("status", "waived")
                } else {
                    putRecurrenceException(ruleExceptions, RecurrenceException(
                        id = "$ruleId:exception:$position", ruleId = ruleId, position = position,
                        action = ExceptionAction.SKIP,
                    ))
                }
            } else if (scope == RecurrenceScope.THIS && selectedOperations.isNotEmpty() && pendingObligations.isEmpty()) {
                throw IllegalArgumentException("Esta ocorrência já foi liquidada e não tem saldo pendente para cancelar.")
            }

            if (scope == RecurrenceScope.FUTURE || scope == RecurrenceScope.RULE) {
                val stop = if (scope == RecurrenceScope.RULE) rule.anchorOn
                    else recurrenceScheduledDate(rule, position, selectedOccurrence?.date)
                val oldStop = nullableString(ruleRow, "canceledFrom")
                ruleRow.put("canceledFrom", if (oldStop == null || stop < oldStop) stop else oldStop)
                    .put("version", safeSum(listOf(safeLong(ruleRow, "version"), 1L)))
            }
        }
    }

    fun cancelSimpleRecurrence(ruleId: String, scope: RecurrenceScope, position: Long, context: CommandContext): JSONObject =
        cancelRecurrence(ruleId, scope, position, null, legalReleaseConfirmed = false, context)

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
            if (!sameRequestContent(previous.getString("content"), content)) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }

        if (series != null && movement.projectId != null) {
            val anchorDate = movement.occurredOn ?: movement.expectedOn
                ?: throw IllegalArgumentException("Informe a data do fato para repetir.")
            val anchor = LocalDate.parse(anchorDate)
            val lastMonth = YearMonth.from(anchor).plusMonths((series.count - 1).toLong())
            val lastOccurrence = lastMonth.atDay(minOf(anchor.dayOfMonth, lastMonth.lengthOfMonth())).toString()
            validateProjectAssignment(current, movement.projectId, lastOccurrence)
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
            BookFinancialQueries.assertSafeAmounts(next, context.today)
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

    private fun executeOperation(
        input: OperationInput,
        context: CommandContext,
        stockLot: StockLotInput? = null,
        acquisitionPlanId: String? = null,
    ): JSONObject {
        validateContext(context)
        val current = database.loadBook() ?: throw IOException("O livro local ainda não foi inicializado.")
        validateOperation(input, context, current)
        val expectedRevision = current.getJSONArray("audit").length()
        require(stockLot == null || acquisitionPlanId == null) { "A compra não pode converter uma aquisição e um lote na mesma ação." }
        val command = when {
            stockLot != null -> JSONObject().put("kind", "purchase-stock").put("operation", operationInputJson(input)).put("lot", stockLotJson(stockLot))
            acquisitionPlanId != null -> JSONObject().put("kind", "convert-plan").put("planId", acquisitionPlanId).put("operation", operationInputJson(input))
            else -> operationCommandJson(input)
        }
        val content = canonical(JSONObject().put("command", command).put("context", contextJson(context)))
        val requests = current.getJSONArray("requests")
        for (index in 0 until requests.length()) {
            val previous = requests.getJSONObject(index)
            if (previous.getString("id") != context.requestId) continue
            if (!sameRequestContent(previous.getString("content"), content)) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }
        stockLot?.let { validateStockLot(input, it, context, current) }
        val acquisitionPlan = acquisitionPlanId?.let { planId ->
            findById(current.getJSONArray("plans"), planId) ?: throw IllegalArgumentException("Aquisição inexistente.")
        }
        require(acquisitionPlan == null || nullableString(acquisitionPlan, "convertedOperationId") == null) {
            "Essa aquisição já foi convertida."
        }

        val next = JSONObject(current.toString())
        appendOperationToBook(next, input, acquisitionPlanId)

        stockLot?.let { next.getJSONArray("stockLots").put(stockLotJson(it)) }
        acquisitionPlanId?.let { planId ->
            val plan = findById(next.getJSONArray("plans"), planId) ?: throw IllegalArgumentException("Aquisição inexistente.")
            plan.put("convertedOperationId", input.id)
        }

        val auditKind = when {
            stockLot != null -> "purchase-stock"
            acquisitionPlanId != null -> "convert-plan"
            else -> "create-operation"
        }
        appendAudit(current, next, context, auditKind, content)
        try {
            BookStructureChecks.check(next)
            BookFinancialQueries.assertSafeAmounts(next, context.today)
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

    private fun appendOperationToBook(next: JSONObject, input: OperationInput, acquisitionPlanId: String? = null) {
        val operations = next.getJSONArray("operations")
        require(findById(operations, input.id) == null && input.id.isNotBlank()) { "Este identificador já pertence a uma operação." }
        operations.put(operationJson(input, acquisitionPlanId))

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
        .put("operation", operationInputJson(input))

    /** Full command input for the idempotency record; operationJson is only the persisted row. */
    private fun operationInputJson(input: OperationInput): JSONObject = JSONObject()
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
        .apply { input.occurredTime?.let { put("occurredTime", it) } }
        .apply { input.settledOn?.let { put("settledOn", it) } }
        .apply { input.settledTime?.let { put("settledTime", it) } }

    private fun operationJson(input: OperationInput, planId: String? = null): JSONObject = JSONObject()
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
        .put("planId", planId ?: JSONObject.NULL)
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
            if (!sameRequestContent(previous.getString("content"), content)) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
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
            BookFinancialQueries.assertSafeAmounts(next, context.today)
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

    private fun invoicePaymentCommandJson(input: InvoicePaymentInput): JSONObject = JSONObject()
        .put("kind", "pay-invoice")
        .put("cardId", input.cardId)
        .put("month", input.month)
        .put("amountMinor", input.amountMinor)
        .put("accountId", input.accountId)
        .put("settledOn", input.settledOn)
        .apply { input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) } }

    private fun settlementJson(input: SettlementInput, includeNullSettledTime: Boolean = true): JSONObject = JSONObject()
        .put("id", input.id)
        .put("obligationId", input.obligationId)
        .put("amountMinor", input.amountMinor)
        .put("settledOn", input.settledOn)
        .put("accountId", input.accountId ?: JSONObject.NULL)
        .put("method", input.method.value)
        .put("creditRefundId", input.creditRefundId ?: JSONObject.NULL)
        .apply {
            if (input.settledTime != null || includeNullSettledTime) put("settledTime", input.settledTime ?: JSONObject.NULL)
            input.paymentMethod?.let { put("paymentMethod", paymentMethodJson(it)) }
        }

    private fun safeLong(row: JSONObject, key: String): Long {
        val number = row.get(key) as? Number ?: throw IllegalArgumentException("Número inválido")
        return try { BigDecimal(number.toString()).longValueExact().also { Exact.requireSafe(it) } }
        catch (_: ArithmeticException) { throw IllegalArgumentException("Número inválido") }
    }

    private fun paidMinor(book: JSONObject, obligationId: String): Long = safeSum(
        (0 until book.getJSONArray("settlements").length()).map { book.getJSONArray("settlements").getJSONObject(it) }
            .filter { it.optString("obligationId") == obligationId }
            .map { safeLong(it, "amountMinor") },
    )

    private fun operationPaidMinor(book: JSONObject, operationId: String): Long {
        val obligationIds = rows(book, "obligations").filter { it.optString("operationId") == operationId }
            .map { it.optString("id") }.toSet()
        return safeSum(rows(book, "settlements").filter { it.optString("obligationId") in obligationIds }
            .map { safeLong(it, "amountMinor") })
    }

    private fun validateSimpleOccurrence(rule: JSONObject, position: Long) {
        Exact.requireSafe(position)
        val count = safeLong(rule, "count")
        require(position >= 0 && position < count) { "Ocorrência da série inválida ou fora do término." }
        recurrenceOccurrenceDate(rule, position)
    }

    private fun recurrenceOccurrenceDate(rule: JSONObject, position: Long): String {
        val interval = safeLong(rule, "interval")
        val offset = Exact.safe(BigInteger.valueOf(position) * BigInteger.valueOf(interval))
        val policy = runCatching {
            ShortMonthPolicy.valueOf(rule.getString("shortMonthPolicy").uppercase(Locale.ROOT).replace('-', '_'))
        }.getOrElse { throw IllegalArgumentException("Política de mês curto inválida.") }
        return Recurrences.addMonths(rule.getString("anchorOn"), offset, policy)
            ?: throw IllegalArgumentException("Esta ocorrência não existe com a política de mês curto da série.")
    }

    private fun recurrenceScheduledDate(rule: RecurrenceRule, position: Long, fallback: String? = null): String {
        Exact.requireSafe(position)
        require(position >= 0) { "Posição da ocorrência inválida." }
        val anchor = if (rule.kind == RecurrenceKind.AFTER_COMPLETION) rule.lastCompletedOn ?: rule.anchorOn else rule.anchorOn
        val relativePosition = if (rule.kind == RecurrenceKind.AFTER_COMPLETION) position - rule.completedCount else position
        if (relativePosition < 0) return fallback?.also(Movements::validateDate)
            ?: throw IllegalArgumentException("A data-base da ocorrência histórica não está disponível.")
        val offsetPosition = if (rule.kind == RecurrenceKind.AFTER_COMPLETION && rule.lastCompletedOn != null) relativePosition + 1 else relativePosition
        val offset = Exact.safe(BigInteger.valueOf(offsetPosition) * BigInteger.valueOf(rule.interval))
        return when (rule.kind) {
            RecurrenceKind.INTERVAL -> Recurrences.addDays(anchor, offset)
            RecurrenceKind.MONTHLY, RecurrenceKind.AFTER_COMPLETION -> Recurrences.addMonths(anchor, offset, rule.shortMonthPolicy)
            RecurrenceKind.CONDITION -> null
        } ?: throw IllegalArgumentException("A ocorrência não tem uma data programada.")
    }

    private fun hasMaterializedSimpleOccurrence(book: JSONObject, key: String): Boolean {
        val movements = book.getJSONArray("movements")
        return (0 until movements.length()).any { index ->
            nullableString(movements.getJSONObject(index), "recurrenceKey") == key
        }
    }

    private fun putRecurrenceException(rows: JSONArray, input: RecurrenceException) {
        val duplicatePosition = (0 until rows.length()).firstOrNull { index ->
            val row = rows.getJSONObject(index)
            row.optString("ruleId") == input.ruleId && safeLong(row, "position") == input.position && row.optString("id") != input.id
        }
        require(duplicatePosition == null) { "Já existe outra exceção para esta ocorrência." }
        val encoded = recurrenceExceptionJson(input)
        val index = (0 until rows.length()).firstOrNull { rows.getJSONObject(it).optString("id") == input.id }
        if (index == null) rows.put(encoded) else rows.put(index, encoded)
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
            if (!sameRequestContent(previous.getString("content"), content)) throw IllegalArgumentException("Solicitação repetida com conteúdo diferente.")
            return current
        }

        val next = JSONObject(current.toString())
        mutation(next)
        appendAudit(current, next, context, command.optString("kind", kind), content)
        try {
            BookStructureChecks.check(next)
            BookFinancialQueries.assertSafeAmounts(next, context.today)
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

    private fun categoryJson(input: CategoryInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("type", input.type ?: "custom")

    private fun cardJson(input: CardInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name)

    private fun acquisitionPlanJson(input: AcquisitionPlanInput): JSONObject = JSONObject()
        .put("id", input.id).put("title", input.title).put("currency", "BRL")
        .put("estimatedMinor", input.estimatedMinor ?: JSONObject.NULL)
        .put("targetMinor", input.targetMinor ?: JSONObject.NULL)
        .put("notes", input.notes).put("projectId", input.projectId ?: JSONObject.NULL)
        .put("convertedOperationId", input.convertedOperationId ?: JSONObject.NULL)

    private fun toolJson(input: ToolInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("operationId", input.operationId)
        .put("attributedMinor", input.attributedMinor).put("residualMinor", input.residualMinor).put("uses", input.uses)

    private fun projectJson(input: ProjectInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("description", input.description)
        .put("effectiveFrom", input.effectiveFrom).put("closedOn", JSONObject.NULL)

    private fun projectEditJson(input: ProjectEditInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("description", input.description)

    private fun recurrenceExceptionJson(input: RecurrenceException): JSONObject = JSONObject()
        .put("id", input.id)
        .put("ruleId", input.ruleId)
        .put("position", input.position)
        .put("action", input.action.name.lowercase(Locale.ROOT))
        .put("date", input.date ?: JSONObject.NULL)
        .put("amountMinor", input.amountMinor ?: JSONObject.NULL)
        .put("title", input.title ?: JSONObject.NULL)

    private fun recurrenceRuleJson(input: RecurrenceRule): JSONObject {
        val json = JSONObject()
            .put("id", input.id)
            .put("title", input.title)
            .put("version", input.version)
            .put("kind", input.kind.name.lowercase(Locale.ROOT).replace('_', '-'))
            .put("anchorOn", input.anchorOn)
            .put("interval", input.interval)
            .put("endOn", input.endOn ?: JSONObject.NULL)
            .put("count", input.count ?: JSONObject.NULL)
            .put("shortMonthPolicy", input.shortMonthPolicy.name.lowercase(Locale.ROOT).replace('_', '-'))
            .put("canceledFrom", input.canceledFrom ?: JSONObject.NULL)
            .put("contractual", input.contractual)
            .put("amountMinor", input.amountMinor)
            .put("direction", input.direction.name.lowercase(Locale.ROOT))
            .put("accountId", input.accountId ?: JSONObject.NULL)
            .put("categoryId", input.categoryId ?: JSONObject.NULL)
            .put("projectId", input.projectId ?: JSONObject.NULL)
            .put("lastCompletedOn", input.lastCompletedOn ?: JSONObject.NULL)
            .put("completedCount", input.completedCount)
            .put("conditionNote", input.conditionNote ?: JSONObject.NULL)
            .put("revisions", JSONArray().apply {
                input.revisions.forEach { revision -> put(JSONObject()
                    .put("fromPosition", revision.fromPosition)
                    .put("amountMinor", revision.amountMinor)
                    .put("title", revision.title)) }
            })
        input.simpleTemplate?.let { json.put("simpleTemplate", movementJson(it)) }
        return json
    }

    private fun recurrenceRuleFromJson(row: JSONObject): RecurrenceRule {
        val revisions = if (!row.has("revisions") || row.isNull("revisions")) emptyList() else {
            val values = row.getJSONArray("revisions")
            (0 until values.length()).map { index ->
                val revision = values.getJSONObject(index)
                RecurrenceRevision(safeLong(revision, "fromPosition"), safeLong(revision, "amountMinor"), revision.getString("title"))
            }
        }
        val shortMonth = row.getString("shortMonthPolicy").uppercase(Locale.ROOT).replace('-', '_')
        return RecurrenceRule(
            id = row.getString("id"), title = row.getString("title"), version = safeLong(row, "version"),
            kind = RecurrenceKind.valueOf(row.getString("kind").uppercase(Locale.ROOT).replace('-', '_')),
            anchorOn = row.getString("anchorOn"), interval = safeLong(row, "interval"),
            endOn = nullableString(row, "endOn"), count = nullableLong(row, "count"),
            shortMonthPolicy = ShortMonthPolicy.valueOf(shortMonth), canceledFrom = nullableString(row, "canceledFrom"),
            contractual = row.getBoolean("contractual"), amountMinor = safeLong(row, "amountMinor"),
            direction = Direction.valueOf(row.getString("direction").uppercase(Locale.ROOT)),
            accountId = nullableString(row, "accountId"), categoryId = nullableString(row, "categoryId"),
            projectId = nullableString(row, "projectId"), lastCompletedOn = nullableString(row, "lastCompletedOn"),
            completedCount = safeLong(row, "completedCount"), conditionNote = nullableString(row, "conditionNote"),
            simpleTemplate = if (!row.has("simpleTemplate") || row.isNull("simpleTemplate")) null else parseMovement(row.getJSONObject("simpleTemplate")),
            revisions = revisions,
        )
    }

    private fun recurrenceExceptionFromJson(row: JSONObject): RecurrenceException = RecurrenceException(
        id = row.getString("id"), ruleId = row.getString("ruleId"), position = safeLong(row, "position"),
        action = ExceptionAction.valueOf(row.getString("action").uppercase(Locale.ROOT).replace('-', '_')),
        date = nullableString(row, "date"), amountMinor = nullableLong(row, "amountMinor"), title = nullableString(row, "title"),
    )

    private fun parseMovement(row: JSONObject): Movement = Movement(
        id = row.getString("id"), title = row.getString("title"),
        direction = Direction.valueOf(row.getString("direction").uppercase(Locale.ROOT)),
        moneyType = br.com.myfinance.domain.MoneyType.valueOf(row.getString("moneyType").uppercase(Locale.ROOT)),
        currency = row.optString("currency", "BRL"),
        amountMinor = safeLong(row, "amountMinor"),
        nature = Nature.valueOf(row.getString("nature").uppercase(Locale.ROOT)),
        occurredOn = nullableString(row, "occurredOn"), expectedOn = nullableString(row, "expectedOn"),
        plannedSettlementOn = nullableString(row, "plannedSettlementOn"), settledOn = nullableString(row, "settledOn"),
        occurredTime = nullableString(row, "occurredTime"), settledTime = nullableString(row, "settledTime"),
        cardId = nullableString(row, "cardId"), projectId = nullableString(row, "projectId"),
        paymentMethod = nullableString(row, "paymentMethod")?.let { br.com.myfinance.domain.PaymentMethod.valueOf(it.uppercase(Locale.ROOT).replace('-', '_')) },
        flowKind = nullableString(row, "flowKind")?.let { br.com.myfinance.domain.FlowKind.valueOf(it.uppercase(Locale.ROOT).replace('-', '_')) },
        displayOn = nullableString(row, "displayOn"),
        accountId = nullableString(row, "accountId"), categoryId = nullableString(row, "categoryId"),
        recurrenceKey = nullableString(row, "recurrenceKey"),
    )

    private fun investmentAssetJson(input: InvestmentAssetInput): JSONObject = JSONObject()
        .put("id", input.id).put("name", input.name).put("marketUnitPriceMinor", input.marketUnitPriceMinor)
        .put("valuedOn", input.valuedOn).apply {
            input.estimatedDividendPerUnitMinor?.let { put("estimatedDividendPerUnitMinor", it) }
            input.dividendPeriodMonths?.let { put("dividendPeriodMonths", it) }
            input.nextDividendOn?.let { put("nextDividendOn", it) }
        }

    private fun investmentTradeJson(input: InvestmentTradeInput): JSONObject = JSONObject()
        .put("id", input.id).put("assetId", input.assetId).put("kind", input.kind.value)
        .put("quantity", input.quantity).put("amountMinor", input.amountMinor)
        .put("costBasisMinor", input.costBasisMinor).put("accountId", input.accountId)
        .put("occurredOn", input.occurredOn)

    private fun investmentDividendJson(input: InvestmentDividendInput): JSONObject = JSONObject()
        .put("id", input.id).put("assetId", input.assetId).put("amountMinor", input.amountMinor)
        .put("receivedOn", input.receivedOn).put("expectedOn", input.expectedOn ?: JSONObject.NULL)
        .put("accountId", input.accountId)

    private fun budgetJson(input: BudgetInput): JSONObject = JSONObject()
        .put("id", input.id).put("categoryId", input.categoryId).put("month", input.month)
        .put("amountMinor", input.amountMinor).put("baselineMinor", input.baselineMinor)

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
            for (id in (beforeRows.keys + afterRows.keys).distinct()) {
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
        .put("accountId", m.accountId ?: JSONObject.NULL)
        .put("categoryId", m.categoryId ?: JSONObject.NULL)
        .put("recurrenceKey", m.recurrenceKey ?: JSONObject.NULL)
        .apply {
            m.displayOn?.let { put("displayOn", it) }
            m.paymentMethod?.let { put("paymentMethod", it.name.lowercase(Locale.ROOT).replace('_', '-')) }
        }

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
    private fun nullableLong(row: JSONObject, key: String): Long? = if (!row.has(key) || row.isNull(key)) null else safeLong(row, key)
    private fun rows(book: JSONObject, table: String): List<JSONObject> {
        val values = book.getJSONArray(table)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }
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

    private fun sameRequestContent(previous: String, current: String): Boolean = runCatching {
        fun comparable(content: String): String {
            val normalized = JSONObject(content)
            val command = normalized.optJSONObject("command") ?: return canonical(normalized)
            if (command.optString("kind") in setOf("create-operation", "convert-plan", "purchase-stock")) {
                val operation = command.optJSONObject("operation")
                if (operation != null) listOf("occurredTime", "settledOn", "settledTime").forEach { field ->
                    if (operation.has(field) && operation.isNull(field)) operation.remove(field)
                }
            }
            return canonical(normalized)
        }
        comparable(previous) == comparable(current)
    }.getOrDefault(false)

    private data class Series(val count: Int, val ruleId: String)

    companion object {
        private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
        private val TIME_PATTERN = Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$")
        private val TIMESTAMP_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$")
        private val UTC_MILLIS = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        private val STOCK_UNITS = setOf("kg", "g", "un", "L", "mL", "m")
        private val CATEGORY_TYPES = setOf("project", "unexpected", "leisure", "recurring", "extra", "custom")
        private val SAFE_HORIZONS = setOf("next-income", "30-days", "90-days")
    }

    private fun putById(rows: JSONArray, value: JSONObject) {
        val id = value.optString("id")
        require(id.isNotBlank()) { "Informe o identificador do registro." }
        for (index in 0 until rows.length()) {
            if (rows.getJSONObject(index).optString("id") == id) {
                rows.put(index, value)
                return
            }
        }
        rows.put(value)
    }
}

data class CommandContext(val requestId: String, val today: String, val recordedAt: String, val reason: String? = null)

data class ProjectInput(val id: String, val name: String, val description: String, val effectiveFrom: String)
data class ProjectEditInput(val id: String, val name: String, val description: String)
data class CategoryInput(val id: String, val name: String, val type: String? = "custom")
data class CardInput(val id: String, val name: String)
data class AcquisitionPlanInput(
    val id: String,
    val title: String,
    val estimatedMinor: Long?,
    val targetMinor: Long?,
    val notes: String,
    val projectId: String?,
    val convertedOperationId: String? = null,
)
data class ToolInput(
    val id: String,
    val name: String,
    val operationId: String,
    val attributedMinor: Long,
    val residualMinor: Long,
    val uses: Long,
)
data class BudgetInput(val id: String, val categoryId: String, val month: String, val amountMinor: Long, val baselineMinor: Long)
data class InvestmentAssetInput(
    val id: String,
    val name: String,
    val marketUnitPriceMinor: Long,
    val valuedOn: String,
    val estimatedDividendPerUnitMinor: Long? = null,
    val dividendPeriodMonths: Long? = null,
    val nextDividendOn: String? = null,
)
data class InvestmentTradeInput(
    val id: String,
    val assetId: String,
    val kind: InvestmentTradeKind,
    val quantity: Long,
    val amountMinor: Long,
    val costBasisMinor: Long,
    val accountId: String,
    val occurredOn: String,
)
data class InvestmentDividendInput(
    val id: String,
    val assetId: String,
    val amountMinor: Long,
    val receivedOn: String,
    val expectedOn: String?,
    val accountId: String,
)
enum class InvestmentTradeKind(val value: String) { BUY("buy"), SELL("sell") }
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

data class OperationConfirmationInput(
    val operationId: String,
    val amountMinor: Long,
    val occurredOn: String?,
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

data class InvoicePaymentInput(
    val cardId: String,
    val month: String,
    val amountMinor: Long,
    val accountId: String,
    val settledOn: String,
    val paymentMethod: PaymentMethod? = null,
)

enum class RefundStatus(val value: String) {
    PENDING("pending"), RECEIVED("received"), CANCELLED("cancelled"),
}

enum class RecurrenceScope(val value: String) {
    THIS("this"), FUTURE("future"), PENDING("pending"), RULE("rule"),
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
