package br.com.myfinance.kotlin.compatibility

import br.com.myfinance.kotlin.BookStructureChecks
import org.json.JSONObject
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Validated JSON book boundary for importing and exporting the legacy authenticated backup format. */
object LegacyBookBackup {
    private const val MAX_BOOK_BYTES = 8 * 1024 * 1024

    /** The password array is one-use and is cleared by the envelope codec. */
    fun encrypt(book: JSONObject, password: CharArray): String {
        BookStructureChecks.check(book)
        val serialized = book.toString().toByteArray(StandardCharsets.UTF_8)
        return try {
            require(serialized.size <= MAX_BOOK_BYTES)
            LegacyEnvelope.seal(serialized, "backup", password)
        } finally { serialized.fill(0) }
    }

    /** Returns a detached JSON tree only after strict parsing and full persisted-book validation. */
    fun decrypt(serialized: String, password: CharArray): JSONObject {
        val plaintext = LegacyEnvelope.open(serialized, "backup", password)
        try { return decode(plaintext) } finally { plaintext.fill(0) }
    }

    fun decode(plaintext: ByteArray): JSONObject {
        require(plaintext.isNotEmpty() && plaintext.size <= MAX_BOOK_BYTES)
        val text = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(plaintext)).toString()
        rejectDuplicateKeys(text)
        val book = JSONObject(text)
        BookStructureChecks.check(book)
        return JSONObject(book.toString())
    }

    private fun rejectDuplicateKeys(text: String) {
        JsonReader(StringReader(text)).use { reader ->
            reader.strictness = Strictness.STRICT
            consumeValue(reader)
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }

    private fun consumeValue(reader: JsonReader) {
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val names = mutableSetOf<String>()
                while (reader.hasNext()) {
                    require(names.add(reader.nextName()))
                    consumeValue(reader)
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) consumeValue(reader)
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> reader.nextNull()
            else -> throw IllegalArgumentException("Conteúdo JSON inválido.")
        }
    }
}
