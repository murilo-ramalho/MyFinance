package br.com.myfinance.kotlin

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.security.SecureRandom

/** Disposable synthetic proof, available only in the isolated debug build. */
class CipherProofActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this)
        view.text = "Executando prova sintética…"
        setContentView(view)
        Thread {
            val result = try { prove(); "SQLCIPHER_PROOF_PASSED" } catch (_: Throwable) { "SQLCIPHER_PROOF_FAILED" }
            runOnUiThread { view.text = result }
        }.start()
    }

    private fun prove() {
        System.loadLibrary("sqlcipher")
        val file = File.createTempFile("cipher-proof-", ".db", cacheDir)
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val wrong = ByteArray(32).also(SecureRandom()::nextBytes)
        fun rawKey(bytes: ByteArray): ByteArray = ("x'" + bytes.joinToString("") { "%02x".format(it) } + "'").toByteArray(Charsets.US_ASCII)
        val key = rawKey(random); val wrongKey = rawKey(wrong)
        // A wrong key must never trigger SQLCipher's default corruption handler, which may delete a database.
        val noDelete = DatabaseErrorHandler { _, _ -> }
        fun open(password: ByteArray): SQLiteDatabase = SQLiteDatabase.openDatabase(file.path, password, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, noDelete, null)
        fun scalar(db: SQLiteDatabase, query: String): String = db.rawQuery(query, emptyArray()).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        try {
            open(key).use { db ->
                check(scalar(db, "PRAGMA cipher_version").isNotBlank())
                db.execSQL("PRAGMA foreign_keys = ON")
                check(scalar(db, "PRAGMA foreign_keys") == "1")
                db.execSQL("CREATE TABLE proof (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("INSERT INTO proof VALUES (?, ?)", arrayOf<Any>(1, "ficticio"))
                db.beginTransaction()
                try { db.execSQL("INSERT INTO proof VALUES (?, ?)", arrayOf<Any>(2, "rollback")) } finally { db.endTransaction() }
                check(scalar(db, "SELECT count(*) FROM proof") == "1")
            }
            check(!file.readBytes().take(16).toByteArray().contentEquals("SQLite format 3\u0000".toByteArray()))
            val rejected = try { open(wrongKey).use { scalar(it, "SELECT count(*) FROM sqlite_master") }; false } catch (_: Exception) { true }
            check(rejected && file.exists())
            val noKeyRejected = try { open(byteArrayOf()).use { scalar(it, "SELECT count(*) FROM sqlite_master") }; false } catch (_: Exception) { true }
            check(noKeyRejected && file.exists())
            open(key).use { db ->
                check(scalar(db, "PRAGMA integrity_check") == "ok")
                check(scalar(db, "SELECT value FROM proof WHERE id = 1") == "ficticio")
                check(scalar(db, "SELECT count(*) FROM proof") == "1")
                val fixture = assets.open("legacy-schema-proof.json").bufferedReader().use { it.readText() }
                LegacySchemaProof.verify(db, fixture)
            }
            open(key).use { db ->
                db.execSQL("PRAGMA foreign_keys = ON")
                val fixture = assets.open("legacy-schema-proof.json").bufferedReader().use { it.readText() }
                LegacySchemaProof.verifySaved(db, fixture)
                db.execSQL("PRAGMA user_version = 4")
                val rejectedFuture = try { LegacySnapshotReader.read(db); false } catch (_: IllegalArgumentException) { true }
                check(rejectedFuture)
                db.execSQL("PRAGMA user_version = 3")
                LegacySchemaProof.verifySaved(db, fixture)
            }
        } finally {
            key.fill(0); wrongKey.fill(0); random.fill(0); wrong.fill(0)
            SQLiteDatabase.deleteDatabase(file)
        }
    }
}
