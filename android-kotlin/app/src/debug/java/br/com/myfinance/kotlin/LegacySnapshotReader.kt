package br.com.myfinance.kotlin

import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Transport only: not a validated book and never suitable for publishing as live state. */
data class UnvalidatedLegacySnapshot(val schemaVersion: Int, val content: JSONObject)

/** Read-only inspection for migration proofs. This class never creates, upgrades or writes a book. */
object LegacySnapshotReader {
    private val tables = listOf("movements", "accounts", "categories", "projects", "cards", "preferences", "operations", "obligations", "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules", "recurrenceExceptions", "stockItems", "stockLots", "stockUses", "productionCosts", "assets", "trades", "investmentDividends", "tools")

    fun read(db: SQLiteDatabase): UnvalidatedLegacySnapshot {
        fun scalar(query: String): String = db.rawQuery(query, emptyArray()).use { c -> check(c.moveToFirst()); c.getString(0) }
        check(scalar("PRAGMA cipher_version").isNotBlank())
        check(scalar("PRAGMA integrity_check") == "ok")
        val schema = scalar("PRAGMA user_version").toInt()
        require(schema in 1..4) { "Versão de banco desconhecida." }
        db.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { check(!it.moveToFirst()) }
        val book = JSONObject()
        val revision: Int
        db.rawQuery("SELECT version, opening_month, cushion_minor, baseline_json, revision FROM book_meta WHERE id = 1", emptyArray()).use { c ->
            check(c.moveToFirst())
            book.put("version", c.getInt(0)); book.put("openingMonth", c.getString(1)); book.put("cushionMinor", c.getLong(2))
            book.put("baselineMovements", JSONArray(c.getString(3))); revision = c.getInt(4)
            check(revision >= 0 && !c.moveToNext())
        }
        for (table in tables) {
            val rows = JSONArray()
            // The identifiers are static program constants, not imported data.
            if (table != "investmentDividends" || schema >= 4) {
                db.rawQuery("SELECT id, payload FROM $table ORDER BY rowid", emptyArray()).use { cursor ->
                    while (cursor.moveToNext()) {
                        val row = JSONObject(cursor.getString(1))
                        check(cursor.getString(0) == row.getString("id"))
                        rows.put(row)
                    }
                }
            }
            book.put(table, rows)
        }
        val requests = JSONArray()
        db.rawQuery("SELECT id, content FROM book_requests ORDER BY rowid", emptyArray()).use { c ->
            while (c.moveToNext()) requests.put(JSONObject().put("id", c.getString(0)).put("content", c.getString(1)))
        }
        val audit = JSONArray()
        db.rawQuery("SELECT request_id, payload FROM book_audit ORDER BY rowid", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val row = JSONObject(c.getString(1)); check(c.getString(0) == row.getString("requestId")); audit.put(row)
            }
        }
        check(requests.length() == revision && audit.length() == revision)
        book.put("requests", requests); book.put("audit", audit)
        return UnvalidatedLegacySnapshot(schema, book)
    }
}
