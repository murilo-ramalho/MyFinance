package br.com.myfinance.kotlin

import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Replays only the bundled, synthetic fixture generated from the reference repository. */
object LegacySchemaProof {
    private val tables = listOf("movements", "accounts", "categories", "projects", "cards", "preferences", "operations", "obligations", "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules", "recurrenceExceptions", "stockItems", "stockLots", "stockUses", "productionCosts", "assets", "trades", "investmentDividends", "tools")

    private fun sameJson(left: Any?, right: Any?): Boolean = when {
        left is JSONObject && right is JSONObject -> {
            val names = left.keys().asSequence().toSet()
            names == right.keys().asSequence().toSet() && names.all { sameJson(left.get(it), right.get(it)) }
        }
        left is JSONArray && right is JSONArray -> left.length() == right.length() && (0 until left.length()).all { sameJson(left.get(it), right.get(it)) }
        left is Number && right is Number -> java.math.BigDecimal(left.toString()).compareTo(java.math.BigDecimal(right.toString())) == 0
        else -> left == right
    }

    fun verify(db: SQLiteDatabase, fixtureText: String) {
        val fixture = JSONObject(fixtureText)
        val fixtureTables = fixture.getJSONArray("tables")
        check(fixtureTables.length() == tables.size && tables.indices.all { fixtureTables.getString(it) == tables[it] })
        val statements = fixture.getJSONArray("commands")
        for (i in 0 until statements.length()) {
            val statement = statements.getJSONObject(i)
            val params = statement.getJSONArray("parameters")
            val args = Array<Any?>(params.length()) { index -> if (params.isNull(index)) null else params.get(index) }
            if (args.isEmpty()) db.execSQL(statement.getString("sql")) else db.execSQL(statement.getString("sql"), args)
        }
        verifySaved(db, fixtureText)
    }

    fun verifySaved(db: SQLiteDatabase, fixtureText: String) {
        val fixture = JSONObject(fixtureText)
        val expected = fixture.getJSONObject("book")
        val cases = fixture.getJSONArray("validationCases")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val accepted = try { BookStructureChecks.check(case.getJSONObject("book")); true } catch (_: Exception) { false }
            check(accepted == case.getBoolean("accepted"))
        }
        val snapshot = LegacySnapshotReader.read(db)
        check(snapshot.schemaVersion == 4 && sameJson(snapshot.content, expected))
        db.rawQuery("PRAGMA user_version", emptyArray()).use { check(it.moveToFirst() && it.getInt(0) == 4) }
        db.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { check(!it.moveToFirst()) }
        db.rawQuery("SELECT version, opening_month, cushion_minor, baseline_json, revision FROM book_meta WHERE id = 1", emptyArray()).use { c ->
            check(c.moveToFirst() && c.getInt(0) == expected.getInt("version") && c.getString(1) == expected.getString("openingMonth") && c.getLong(2) == expected.getLong("cushionMinor"))
            check(sameJson(JSONArray(c.getString(3)), expected.getJSONArray("baselineMovements")))
            check(c.getInt(4) == expected.getJSONArray("audit").length() && !c.moveToNext())
        }
        for (table in tables) {
            val rows = expected.getJSONArray(table)
            // Table names are the fixed allowlist above, never taken from the file or user input.
            db.rawQuery("SELECT id, payload FROM $table ORDER BY rowid", emptyArray()).use { cursor ->
                var index = 0
                while (cursor.moveToNext()) {
                    check(index < rows.length())
                    val item = rows.getJSONObject(index++)
                    check(cursor.getString(0) == item.getString("id") && sameJson(JSONObject(cursor.getString(1)), item))
                }
                check(index == rows.length())
            }
        }
        val requests = expected.getJSONArray("requests")
        db.rawQuery("SELECT id, content FROM book_requests ORDER BY rowid", emptyArray()).use { cursor ->
            var index = 0
            while (cursor.moveToNext()) {
                check(index < requests.length())
                val item = requests.getJSONObject(index++)
                check(cursor.getString(0) == item.getString("id") && cursor.getString(1) == item.getString("content"))
            }
            check(index == requests.length())
        }
        val audit = expected.getJSONArray("audit")
        db.rawQuery("SELECT request_id, payload FROM book_audit ORDER BY rowid", emptyArray()).use { cursor ->
            var index = 0
            while (cursor.moveToNext()) {
                check(index < audit.length())
                val item = audit.getJSONObject(index++)
                check(cursor.getString(0) == item.getString("requestId") && sameJson(JSONObject(cursor.getString(1)), item))
            }
            check(index == audit.length() && index == requests.length())
        }
    }

    fun verifyMigrated(db: SQLiteDatabase, fixtureText: String, onStage: (String) -> Unit = {}) {
        val expected = JSONObject(fixtureText).getJSONObject("migratedBook")
        onStage("migrated-snapshot-read")
        val snapshot = LegacySnapshotReader.read(db)
        onStage("migrated-version-check")
        check(snapshot.schemaVersion == 4)
        onStage("migrated-data-compare")
        check(sameJson(snapshot.content, expected))
        onStage("migrated-financial-validation")
        BookStructureChecks.check(expected)
    }

    fun verifyRestored(db: SQLiteDatabase, expected: JSONObject) {
        val snapshot = LegacySnapshotReader.read(db)
        check(snapshot.schemaVersion == 4 && sameJson(snapshot.content, expected))
        BookStructureChecks.check(snapshot.content)
    }

    fun verifyBookJson(actual: JSONObject, expected: JSONObject) {
        check(sameJson(actual, expected))
    }
}
