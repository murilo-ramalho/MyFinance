package br.com.myfinance.kotlin

import android.app.Activity
import android.database.sqlite.SQLiteDatabase as PlatformSQLiteDatabase
import android.os.Bundle
import android.widget.TextView
import br.com.myfinance.kotlin.persistence.SqlCipherBookDatabase
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/** Verifies that the production opener fails closed when a debug APK is built without libsqlcipher. */
class CipherUnavailableProofActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this).apply { text = "Prova sintética: startup" }
        setContentView(view)
        Thread {
            val passed = try { proveUnavailableCipherCannotOpenPlaintext(); true } catch (_: Throwable) { false }
            runOnUiThread { view.text = if (passed) "SQLCIPHER_ABSENCE_PROOF_PASSED" else "SQLCIPHER_ABSENCE_PROOF_FAILED" }
        }.start()
    }

    private fun proveUnavailableCipherCannotOpenPlaintext() {
        val file = File.createTempFile("cipher-absent-proof-", ".db", cacheDir)
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            PlatformSQLiteDatabase.openOrCreateDatabase(file.path, null).use { database ->
                database.execSQL("CREATE TABLE plaintext_probe (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                database.execSQL("INSERT INTO plaintext_probe VALUES (1, 'synthetic sentinel')")
            }
            val originalBytes = file.readBytes()
            val rejected = try { SqlCipherBookDatabase.open(file, key).close(); false } catch (_: IOException) { true }
            check(rejected && file.readBytes().contentEquals(originalBytes))
            PlatformSQLiteDatabase.openDatabase(file.path, null, PlatformSQLiteDatabase.OPEN_READONLY).use { database ->
                database.rawQuery("SELECT value FROM plaintext_probe WHERE id = 1", null).use { cursor ->
                    check(cursor.moveToFirst() && cursor.getString(0) == "synthetic sentinel")
                }
            }
        } finally {
            key.fill(0)
            file.delete()
        }
    }
}
