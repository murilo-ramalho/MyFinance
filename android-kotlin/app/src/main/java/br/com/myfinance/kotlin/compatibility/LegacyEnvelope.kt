package br.com.myfinance.kotlin.compatibility

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.bouncycastle.crypto.generators.SCrypt
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Reader/writer for the authenticated v1 envelope emitted by the TypeScript application. */
object LegacyEnvelope {
    private const val MAX_CHARACTERS = 20 * 1024 * 1024
    private const val MAX_PLAINTEXT_BYTES = 8 * 1024 * 1024
    private const val KDF = "scrypt-131072-8-1"
    private const val FORMAT = "myfinance"
    private const val ALGORITHM = "AES-256-GCM"
    private val hexPattern = Regex("^[0-9a-f]+$")
    private val envelopeKeys = setOf("format", "version", "algorithm", "purpose", "kdf", "salt", "iv", "ciphertext", "tag")
    private val random = SecureRandom()

    /** Encrypts and clears the caller-provided plaintext and one-use password array. */
    fun seal(plaintext: ByteArray, purpose: String, password: CharArray): String {
        var passwordBytes: ByteArray? = null
        var key: ByteArray? = null
        var salt: ByteArray? = null
        var iv: ByteArray? = null
        var combined: ByteArray? = null
        var ciphertext: ByteArray? = null
        var tag: ByteArray? = null
        try {
            require(purpose == "backup" || purpose == "device-key")
            require(plaintext.isNotEmpty() && plaintext.size <= MAX_PLAINTEXT_BYTES && password.size >= 12)
            val saltBytes = ByteArray(16).also(random::nextBytes); salt = saltBytes
            val ivBytes = ByteArray(12).also(random::nextBytes); iv = ivBytes
            val saltHex = toHex(saltBytes); val ivHex = toHex(ivBytes)
            val header = authenticatedHeader(purpose, saltHex, ivHex)
            passwordBytes = encodePassword(password)
            key = SCrypt.generate(passwordBytes, saltBytes, 131072, 8, 1, 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ivBytes))
            cipher.updateAAD(header.toByteArray(StandardCharsets.UTF_8))
            val encrypted = cipher.doFinal(plaintext); combined = encrypted
            val ciphertextBytes = encrypted.copyOfRange(0, encrypted.size - 16); ciphertext = ciphertextBytes
            val tagBytes = encrypted.copyOfRange(encrypted.size - 16, encrypted.size); tag = tagBytes
            val result = header.dropLast(1) + ",\"ciphertext\":\"${toHex(ciphertextBytes)}\",\"tag\":\"${toHex(tagBytes)}\"}"
            require(result.length <= MAX_CHARACTERS)
            return result
        } catch (_: Exception) {
            throw IllegalArgumentException("Não foi possível proteger os dados.")
        } finally {
            passwordBytes?.fill(0); key?.fill(0); salt?.fill(0); iv?.fill(0); combined?.fill(0)
            ciphertext?.fill(0); tag?.fill(0); password.fill('\u0000'); plaintext.fill(0)
        }
    }

    /** Opens only supported authenticated envelopes and clears the one-use password array. */
    fun open(serialized: String, purpose: String, password: CharArray): ByteArray {
        var passwordBytes: ByteArray? = null
        var key: ByteArray? = null
        var salt: ByteArray? = null
        var iv: ByteArray? = null
        var ciphertext: ByteArray? = null
        var tag: ByteArray? = null
        try {
            require(serialized.length <= MAX_CHARACTERS && password.isNotEmpty())
            val values = parseEnvelope(serialized)
            try {
                require(purpose == "backup" || purpose == "device-key")
                require(values.keys == envelopeKeys && values["format"] == FORMAT && values["version"] == "1"
                    && values["algorithm"] == ALGORITHM && values["purpose"] == purpose && values["kdf"] == KDF)
                requireHex(values.getValue("salt"), 32); requireHex(values.getValue("iv"), 24); requireHex(values.getValue("tag"), 32)
                val ciphertextHex = values.getValue("ciphertext")
                require(ciphertextHex.isNotEmpty() && ciphertextHex.length % 2 == 0 && hexPattern.matches(ciphertextHex))
                salt = fromHex(values.getValue("salt")); iv = fromHex(values.getValue("iv"))
                ciphertext = fromHex(ciphertextHex); tag = fromHex(values.getValue("tag"))
            } catch (_: Exception) {
                throw IllegalArgumentException("Formato ou versão do arquivo inválidos.")
            }
            try {
                passwordBytes = encodePassword(password)
                key = SCrypt.generate(passwordBytes, salt, 131072, 8, 1, 32)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                cipher.updateAAD(authenticatedHeader(purpose, values.getValue("salt"), values.getValue("iv")).toByteArray(StandardCharsets.UTF_8))
                val combined = ByteArray(ciphertext.size + tag.size)
                ciphertext.copyInto(combined); tag.copyInto(combined, ciphertext.size)
                val plaintext = cipher.doFinal(combined)
                combined.fill(0)
                if (plaintext.size > MAX_PLAINTEXT_BYTES) { plaintext.fill(0); throw IllegalArgumentException() }
                return plaintext
            } catch (_: Exception) {
                throw IllegalArgumentException("Senha incorreta ou arquivo adulterado.")
            }
        } finally {
            passwordBytes?.fill(0); key?.fill(0); salt?.fill(0); iv?.fill(0)
            ciphertext?.fill(0); tag?.fill(0); password.fill('\u0000')
        }
    }

    private fun parseEnvelope(serialized: String): Map<String, String> {
        val values = linkedMapOf<String, String>()
        try {
            JsonReader(StringReader(serialized)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(name in envelopeKeys && !values.containsKey(name))
                    require(reader.peek() == if (name == "version") JsonToken.NUMBER else JsonToken.STRING)
                    values[name] = reader.nextString()
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            return values
        } catch (_: Exception) {
            throw IllegalArgumentException("Formato ou versão do arquivo inválidos.")
        }
    }

    private fun authenticatedHeader(purpose: String, salt: String, iv: String): String =
        "{\"format\":\"$FORMAT\",\"version\":1,\"algorithm\":\"$ALGORITHM\",\"purpose\":\"$purpose\",\"kdf\":\"$KDF\",\"salt\":\"$salt\",\"iv\":\"$iv\"}"

    private fun encodePassword(password: CharArray): ByteArray {
        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password))
        return ByteArray(encoded.remaining()).also(encoded::get).also { if (encoded.hasArray()) encoded.array().fill(0) }
    }

    private fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) append(HEX[(byte.toInt() ushr 4) and 0x0f]).append(HEX[byte.toInt() and 0x0f])
    }

    private fun fromHex(value: String): ByteArray {
        require(value.isNotEmpty() && value.length % 2 == 0 && hexPattern.matches(value))
        return ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private fun requireHex(value: String, length: Int) { require(value.length == length && hexPattern.matches(value)) }
    private const val HEX = "0123456789abcdef"
}
