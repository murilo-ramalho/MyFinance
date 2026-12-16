package br.com.myfinance.kotlin.persistence

import org.json.JSONArray
import org.json.JSONObject

/** Matches the TypeScript emptyBook defaults without adding an account or opening balance. */
object EmptyBookFactory {
    private val emptyTables = listOf(
        "movements", "accounts", "projects", "cards", "operations", "obligations",
        "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules",
        "recurrenceExceptions", "stockItems", "stockLots", "stockUses", "productionCosts", "assets",
        "trades", "investmentDividends", "tools", "audit", "requests",
    )

    fun create(openingMonth: String): JSONObject {
        val book = JSONObject()
            .put("version", 1)
            .put("openingMonth", openingMonth)
            .put("cushionMinor", 0)
            .put("baselineMovements", JSONArray())
            .put("preferences", JSONArray()
                .put(JSONObject().put("id", "time-zone").put("value", "device"))
                .put(JSONObject().put("id", "safe-horizon").put("value", "next-income")))
            .put("categories", JSONArray()
                .put(category("system-category-project-v1", "Projeto", "project"))
                .put(category("system-category-unexpected-v1", "Imprevisto", "unexpected"))
                .put(category("system-category-leisure-v1", "Lazer (saideira)", "leisure"))
                .put(category("system-category-recurring-v1", "Recorrente", "recurring"))
                .put(category("system-category-extra-v1", "Extra", "extra")))
        for (table in emptyTables) book.put(table, JSONArray())
        return book
    }

    private fun category(id: String, name: String, type: String) = JSONObject().put("id", id).put("name", name).put("type", type)
}
