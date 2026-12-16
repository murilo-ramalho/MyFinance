package br.com.myfinance.kotlin.persistence

import android.content.Context
import br.com.myfinance.kotlin.BookStructureChecks
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale

internal fun requireSqlCipherVersion(version: String) {
    check(version.isNotBlank()) { "SQLCipher não está disponível neste build." }
}

/** SQLCipher-backed database and immutable v1-v4 schema migrations for the isolated native app. */
class SqlCipherBookDatabase private constructor(private val database: SQLiteDatabase) : AutoCloseable {
    val schemaVersion: Int
        get() = scalar("PRAGMA user_version").toInt()

    fun initialize() {
        database.execSQL("PRAGMA foreign_keys = ON")
        check(scalar("PRAGMA foreign_keys") == "1") { "Chaves estrangeiras indisponíveis." }
        var version = schemaVersion
        require(version >= 0) { "Versão de banco inválida." }
        require(version <= LATEST_VERSION) { "O banco foi criado por uma versão mais recente do aplicativo." }
        while (version < LATEST_VERSION) {
            val next = version + 1
            database.beginTransaction()
            try {
                when (next) {
                    1 -> migrateV1()
                    2 -> migrateV2()
                    3 -> migrateV3()
                    4 -> migrateV4()
                    else -> error("Migration não registrada")
                }
                database.execSQL("PRAGMA user_version = $next")
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            version = next
        }
        check(scalar("PRAGMA integrity_check") == "ok") { "Falha de integridade do banco." }
        check(noRows("PRAGMA foreign_key_check")) { "Vínculos inválidos." }
    }

    fun currentRevision(): Int? = database.rawQuery("SELECT revision FROM book_meta WHERE id = 1", emptyArray()).use { cursor ->
        if (!cursor.moveToFirst()) null else cursor.getInt(0).also { check(!cursor.moveToNext()) }
    }

    /** Loads a detached, validated book for the application layer; UI code never queries SQL. */
    fun loadBook(): JSONObject? {
        requireSqlCipherVersion(scalar("PRAGMA cipher_version"))
        check(scalar("PRAGMA integrity_check") == "ok")
        check(noRows("PRAGMA foreign_key_check"))
        val book = JSONObject()
        val revision: Int
        database.rawQuery("SELECT version, opening_month, cushion_minor, baseline_json, revision FROM book_meta WHERE id = 1", emptyArray()).use { cursor ->
            if (!cursor.moveToFirst()) return null
            book.put("version", cursor.getInt(0))
                .put("openingMonth", cursor.getString(1))
                .put("cushionMinor", cursor.getLong(2))
                .put("baselineMovements", JSONArray(cursor.getString(3)))
            revision = cursor.getInt(4)
            check(revision >= 0 && !cursor.moveToNext())
        }
        for (table in TABLES) {
            val rows = JSONArray()
            database.rawQuery("SELECT id, payload FROM $table ORDER BY rowid", emptyArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONObject(cursor.getString(1))
                    check(cursor.getString(0) == row.getString("id"))
                    rows.put(row)
                }
            }
            book.put(table, rows)
        }
        val requests = JSONArray()
        database.rawQuery("SELECT id, content FROM book_requests ORDER BY rowid", emptyArray()).use { cursor ->
            while (cursor.moveToNext()) requests.put(JSONObject().put("id", cursor.getString(0)).put("content", cursor.getString(1)))
        }
        val audit = JSONArray()
        database.rawQuery("SELECT request_id, payload FROM book_audit ORDER BY rowid", emptyArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val row = JSONObject(cursor.getString(1))
                check(cursor.getString(0) == row.getString("requestId"))
                audit.put(row)
            }
        }
        check(requests.length() == revision && audit.length() == revision)
        book.put("requests", requests).put("audit", audit)
        BookStructureChecks.check(book)
        return JSONObject(book.toString())
    }

    /** Atomic whole-book replacement; the caller supplies the revision it reviewed before confirmation. */
    fun restoreBook(book: JSONObject, expectedRevision: Int?) {
        val candidate = JSONObject(book.toString())
        // Older authenticated backups predate v4 and contain no dividend receipt collection.
        if (!candidate.has("investmentDividends")) candidate.put("investmentDividends", JSONArray())
        try {
            BookStructureChecks.check(candidate)
        } catch (_: Exception) {
            throw IOException("O backup não passou na validação do livro.")
        }
        try {
            database.beginTransaction()
            try {
                check(currentRevision() == expectedRevision)
                for (table in TABLES) database.execSQL("DELETE FROM $table")
                database.execSQL("DELETE FROM book_audit")
                database.execSQL("DELETE FROM book_requests")
                database.execSQL("DELETE FROM book_meta")
                for (table in TABLES) insertRows(table, candidate.getJSONArray(table))
                insertRequests(candidate.getJSONArray("requests"))
                insertAudit(candidate.getJSONArray("audit"))
                val meta = database.compileStatement("""INSERT INTO book_meta (id, version, opening_month, cushion_minor, baseline_json, revision)
                    VALUES (1, ?, ?, ?, ?, ?)""".trimIndent())
                try {
                    meta.bindLong(1, candidate.getLong("version"))
                    meta.bindString(2, candidate.getString("openingMonth"))
                    meta.bindLong(3, candidate.getLong("cushionMinor"))
                    meta.bindString(4, candidate.getJSONArray("baselineMovements").toString())
                    meta.bindLong(5, candidate.getJSONArray("audit").length().toLong())
                    check(meta.executeInsert() != -1L)
                } finally { meta.close() }
                check(noRows("PRAGMA foreign_key_check"))
                check(scalar("PRAGMA integrity_check") == "ok")
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        } catch (_: Exception) {
            throw IOException("A restauração não foi concluída; o livro anterior foi preservado.")
        }
    }

    private fun insertRows(table: String, rows: JSONArray) {
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val statement = database.compileStatement("INSERT INTO $table (id, payload) VALUES (?, ?)")
            try {
                statement.bindString(1, row.getString("id"))
                statement.bindString(2, row.toString())
                check(statement.executeInsert() != -1L)
            } finally { statement.close() }
        }
    }

    private fun insertRequests(rows: JSONArray) {
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val statement = database.compileStatement("INSERT INTO book_requests (id, content) VALUES (?, ?)")
            try {
                statement.bindString(1, row.getString("id"))
                statement.bindString(2, row.getString("content"))
                check(statement.executeInsert() != -1L)
            } finally { statement.close() }
        }
    }

    private fun insertAudit(rows: JSONArray) {
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val statement = database.compileStatement("INSERT INTO book_audit (request_id, payload) VALUES (?, ?)")
            try {
                statement.bindString(1, row.getString("requestId"))
                statement.bindString(2, row.toString())
                check(statement.executeInsert() != -1L)
            } finally { statement.close() }
        }
    }

    private fun migrateV1() {
        database.execSQL("""CREATE TABLE book_meta (
            id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL CHECK(version = 1),
            opening_month TEXT NOT NULL, cushion_minor INTEGER NOT NULL CHECK(cushion_minor >= 0),
            baseline_json TEXT NOT NULL CHECK(json_valid(baseline_json)), revision INTEGER NOT NULL CHECK(revision >= 0)
        )""".trimIndent())
        for (table in V1_TABLES) createPayloadTable(table)
        database.execSQL("CREATE TABLE book_requests (id TEXT PRIMARY KEY NOT NULL, content TEXT NOT NULL)")
        database.execSQL("""CREATE TABLE book_audit (request_id TEXT PRIMARY KEY NOT NULL
            REFERENCES book_requests(id) DEFERRABLE INITIALLY DEFERRED, payload TEXT NOT NULL CHECK(json_valid(payload)))""".trimIndent())
    }

    private fun migrateV2() {
        val rows = readPairs("SELECT id, payload FROM categories ORDER BY rowid")
        val byId = rows.associate { it.first to JSONObject(it.second) }
        val byName = rows.associate { (_, payload) -> categoryName(JSONObject(payload)) to JSONObject(payload) }
        for (preset in DEFAULT_CATEGORIES) {
            val existing = byName[categoryName(preset)]
            if (existing != null) {
                if (categoryTypeMissing(existing)) {
                    existing.put("type", preset.getString("type"))
                    updatePayload("categories", existing)
                }
                continue
            }
            val sameId = byId[preset.getString("id")]
            if (sameId != null) {
                if (categoryTypeMissing(sameId)) {
                    sameId.put("type", preset.getString("type"))
                    updatePayload("categories", sameId)
                }
                continue
            }
            insertPayload("categories", preset)
        }
    }

    private fun migrateV3() {
        for ((id, payload) in readPairs("SELECT id, payload FROM projects ORDER BY rowid")) {
            val project = JSONObject(payload)
            if (project.has("effectiveFrom") && project.has("closedOn")) continue
            if (!project.has("effectiveFrom") || project.isNull("effectiveFrom")) project.put("effectiveFrom", JSONObject.NULL)
            if (!project.has("closedOn") || project.isNull("closedOn")) project.put("closedOn", JSONObject.NULL)
            val statement = database.compileStatement("UPDATE projects SET payload = ? WHERE id = ?")
            try {
                statement.bindString(1, project.toString())
                statement.bindString(2, id)
                statement.executeUpdateDelete()
            } finally { statement.close() }
        }
    }

    /** Empty additive table: old assets, trades, movements and audit rows are untouched. */
    private fun migrateV4() = createPayloadTable("investmentDividends")

    private fun createPayloadTable(table: String) {
        val relations = (RELATIONS[table] ?: emptyMap()).map { (field, target) ->
            "$field TEXT GENERATED ALWAYS AS (json_extract(payload, '$.$field')) STORED REFERENCES $target(id) DEFERRABLE INITIALLY DEFERRED"
        }
        val moneyField = MONEY_FIELDS[table]
        val constraints = if (moneyField == null) emptyList() else listOf(
            "CHECK(json_extract(payload, '$.$moneyField') IS NULL OR (typeof(json_extract(payload, '$.$moneyField')) = 'integer' AND json_extract(payload, '$.$moneyField') BETWEEN 0 AND 9007199254740991))",
        )
        val extra = (relations + constraints).joinToString("") { ", $it" }
        database.execSQL("""CREATE TABLE $table (id TEXT PRIMARY KEY NOT NULL,
            payload TEXT NOT NULL CHECK(json_valid(payload)) CHECK(json_extract(payload, '$.id') = id)$extra)""".trimIndent())
    }

    private fun categoryName(row: JSONObject): String = row.getString("name").trim().lowercase(Locale.forLanguageTag("pt-BR"))
    private fun categoryTypeMissing(row: JSONObject): Boolean {
        if (!row.has("type") || row.isNull("type")) return true
        val value = row.get("type")
        return value == false || value == 0 || value == ""
    }

    private fun updatePayload(table: String, row: JSONObject) {
        val statement = database.compileStatement("UPDATE $table SET payload = ? WHERE id = ?")
        try {
            statement.bindString(1, row.toString())
            statement.bindString(2, row.getString("id"))
            check(statement.executeUpdateDelete() == 1)
        } finally { statement.close() }
    }

    private fun insertPayload(table: String, row: JSONObject) {
        val statement = database.compileStatement("INSERT INTO $table (id, payload) VALUES (?, ?)")
        try {
            statement.bindString(1, row.getString("id"))
            statement.bindString(2, row.toString())
            statement.executeInsert()
        } finally { statement.close() }
    }

    private fun readPairs(sql: String): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        database.rawQuery(sql, emptyArray()).use { cursor ->
            while (cursor.moveToNext()) rows += cursor.getString(0) to cursor.getString(1)
        }
        return rows
    }

    private fun scalar(sql: String): String = database.rawQuery(sql, emptyArray()).use { cursor ->
        check(cursor.moveToFirst()) { "Consulta sem resultado." }
        cursor.getString(0)
    }

    private fun noRows(sql: String): Boolean = database.rawQuery(sql, emptyArray()).use { cursor -> !cursor.moveToFirst() }

    override fun close() = database.close()

    companion object {
        const val DATABASE_NAME = "myfinance-local-v1.db"
        private const val LATEST_VERSION = 4
        private val noDeleteOnError = DatabaseErrorHandler { _, _ -> }
        private val V1_TABLES = listOf("movements", "accounts", "categories", "projects", "cards", "preferences", "operations", "obligations",
            "settlements", "refunds", "transfers", "reserves", "plans", "budgets", "recurrenceRules", "recurrenceExceptions",
            "stockItems", "stockLots", "stockUses", "productionCosts", "assets", "trades", "tools")
        private val TABLES = V1_TABLES.dropLast(1) + listOf("investmentDividends", V1_TABLES.last())
        private val RELATIONS = mapOf(
            "movements" to mapOf("accountId" to "accounts", "categoryId" to "categories", "projectId" to "projects", "cardId" to "cards"),
            "operations" to mapOf("accountId" to "accounts", "categoryId" to "categories", "projectId" to "projects", "cardId" to "cards", "planId" to "plans"),
            "obligations" to mapOf("operationId" to "operations"),
            "settlements" to mapOf("obligationId" to "obligations", "accountId" to "accounts", "creditRefundId" to "refunds"),
            "refunds" to mapOf("operationId" to "operations", "accountId" to "accounts", "cardId" to "cards"),
            "transfers" to mapOf("fromAccountId" to "accounts", "toAccountId" to "accounts"),
            "reserves" to mapOf("accountId" to "accounts"), "plans" to mapOf("projectId" to "projects", "convertedOperationId" to "operations"),
            "budgets" to mapOf("categoryId" to "categories"),
            "recurrenceRules" to mapOf("accountId" to "accounts", "categoryId" to "categories", "projectId" to "projects"),
            "recurrenceExceptions" to mapOf("ruleId" to "recurrenceRules"),
            "stockLots" to mapOf("itemId" to "stockItems", "operationId" to "operations"),
            "stockUses" to mapOf("itemId" to "stockItems", "projectId" to "projects"),
            "productionCosts" to mapOf("projectId" to "projects", "saleOperationId" to "operations"),
            "trades" to mapOf("assetId" to "assets", "accountId" to "accounts"),
            "investmentDividends" to mapOf("assetId" to "assets", "accountId" to "accounts"),
            "tools" to mapOf("operationId" to "operations"),
        )
        private val MONEY_FIELDS = mapOf(
            "movements" to "amountMinor", "operations" to "amountMinor", "obligations" to "amountMinor", "settlements" to "amountMinor",
            "refunds" to "amountMinor", "transfers" to "amountMinor", "reserves" to "amountMinor", "plans" to "estimatedMinor",
            "budgets" to "amountMinor", "stockLots" to "costMinor", "productionCosts" to "amountMinor", "trades" to "amountMinor",
            "investmentDividends" to "amountMinor",
        )
        private val DEFAULT_CATEGORIES = listOf(
            JSONObject().put("id", "system-category-project-v1").put("name", "Projeto").put("type", "project"),
            JSONObject().put("id", "system-category-unexpected-v1").put("name", "Imprevisto").put("type", "unexpected"),
            JSONObject().put("id", "system-category-leisure-v1").put("name", "Lazer (saideira)").put("type", "leisure"),
            JSONObject().put("id", "system-category-recurring-v1").put("name", "Recorrente").put("type", "recurring"),
            JSONObject().put("id", "system-category-extra-v1").put("name", "Extra").put("type", "extra"),
        )

        /** Opens only encrypted SQLCipher databases. It never retries with plain SQLite and suppresses file deletion on errors. */
        fun open(context: Context, key: ByteArray): SqlCipherBookDatabase {
            require(key.size == 32) { "Material de chave inválido." }
            val file = context.getDatabasePath(DATABASE_NAME)
            return open(file, key)
        }

        /** Explicit file overload is intended for isolated native tests and the app-private database path. */
        fun open(file: File, key: ByteArray): SqlCipherBookDatabase {
            require(key.size == 32) { "Material de chave inválido." }
            if (file.exists() && file.length() == 0L) throw IOException("O arquivo local está vazio; o cofre permanece intacto.")
            file.parentFile?.let { parent -> if (!parent.exists() && !parent.mkdirs()) throw IOException("Pasta local indisponível.") }
            var database: SQLiteDatabase? = null
            val password = sqlCipherRawKey(key)
            try {
                System.loadLibrary("sqlcipher")
                database = SQLiteDatabase.openDatabase(file.path, password, null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, noDeleteOnError, null)
                password.fill(0)
                requireSqlCipherVersion(scalar(database, "PRAGMA cipher_version"))
                check(scalar(database, "PRAGMA integrity_check") == "ok") { "Falha de integridade do banco." }
                val store = SqlCipherBookDatabase(database)
                store.initialize()
                return store
            } catch (_: Throwable) {
                try { database?.close() } catch (_: Throwable) { }
                throw IOException("Não foi possível abrir o banco cifrado ou validar sua integridade.")
            } finally {
                password.fill(0)
            }
        }

        private fun sqlCipherRawKey(key: ByteArray): ByteArray {
            val out = ByteArray(67)
            out[0] = 'x'.code.toByte(); out[1] = '\''.code.toByte()
            for (i in key.indices) {
                val value = key[i].toInt() and 0xff
                out[2 + i * 2] = HEX[value ushr 4].code.toByte()
                out[3 + i * 2] = HEX[value and 0x0f].code.toByte()
            }
            out[66] = '\''.code.toByte()
            return out
        }

        private fun scalar(database: SQLiteDatabase, sql: String): String = database.rawQuery(sql, emptyArray()).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }
        private const val HEX = "0123456789abcdef"
    }
}
