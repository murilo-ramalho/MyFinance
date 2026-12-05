package br.com.myfinance.compatibility

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.bouncycastle.crypto.generators.SCrypt
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Isolated compatibility proof. Authenticated plaintext is NOT a validated finance book. */
object LegacyEnvelope {
    private const val MAX_CHARACTERS = 20 * 1024 * 1024
    private val hex = Regex("^[0-9a-f]+$")
    private val keys = setOf("format", "version", "algorithm", "purpose", "kdf", "salt", "iv", "ciphertext", "tag")

    fun open(serialized: String, purpose: String, password: CharArray): ByteArray {
        require(serialized.length <= MAX_CHARACTERS && password.isNotEmpty()) { "Arquivo ou senha inválidos." }
        require(purpose == "backup" || purpose == "device-key")
        val values = mutableMapOf<String, String>()
        try {
            JsonReader(StringReader(serialized)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(name in keys && !values.containsKey(name))
                    require(reader.peek() == if (name == "version") JsonToken.NUMBER else JsonToken.STRING)
                    values[name] = reader.nextString()
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            require(values.keys == keys && values["format"] == "myfinance" && values["version"] == "1" &&
                values["algorithm"] == "AES-256-GCM" && values["purpose"] == purpose && values["kdf"] == "scrypt-131072-8-1")
            requireHex(values.getValue("salt"), 32); requireHex(values.getValue("iv"), 24); requireHex(values.getValue("tag"), 32)
            val ciphertext = values.getValue("ciphertext")
            require(ciphertext.isNotEmpty() && ciphertext.length % 2 == 0 && hex.matches(ciphertext))
        } catch (error: Exception) { throw IllegalArgumentException("Formato ou versão do arquivo inválidos.", error) }

        val salt = bytes(values.getValue("salt")); val iv = bytes(values.getValue("iv"))
        val ciphertext = bytes(values.getValue("ciphertext")); val tag = bytes(values.getValue("tag"))
        // This exact property order matches JSON.stringify(headerOf(envelope)).
        val header = "{\"format\":\"myfinance\",\"version\":1,\"algorithm\":\"AES-256-GCM\",\"purpose\":\"$purpose\",\"kdf\":\"scrypt-131072-8-1\",\"salt\":\"${values.getValue("salt")}\",\"iv\":\"${values.getValue("iv")}\"}"
        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password))
        val passwordBytes = ByteArray(encoded.remaining()).also(encoded::get)
        if (encoded.hasArray()) encoded.array().fill(0)
        var key: ByteArray? = null
        try {
            key = SCrypt.generate(passwordBytes, salt, 131072, 8, 1, 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(header.toByteArray(StandardCharsets.UTF_8))
            return cipher.doFinal(ByteBuffer.allocate(ciphertext.size + tag.size).put(ciphertext).put(tag).array())
        } catch (error: Exception) { throw IllegalArgumentException("Senha incorreta ou arquivo adulterado.", error) }
        finally { passwordBytes.fill(0); key?.fill(0) }
    }

    private fun requireHex(value: String, length: Int) { require(value.length == length && hex.matches(value)) }
    private fun bytes(value: String) = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
