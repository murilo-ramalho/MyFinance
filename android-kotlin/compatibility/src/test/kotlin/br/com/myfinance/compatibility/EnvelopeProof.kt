package br.com.myfinance.compatibility

import br.com.myfinance.kotlin.compatibility.LegacyEnvelope
import com.google.gson.JsonParser
import com.google.gson.JsonObject
import org.bouncycastle.crypto.generators.SCrypt
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Test-only adapter; never prints passwords, envelopes or decrypted books. */
fun main() {
    generateSequence(::readlnOrNull).forEach { line ->
        val request = JsonParser.parseString(line).asJsonObject
        val password = request.get("password").asString.toCharArray()
        try {
            when (request.get("mode")?.asString ?: "open") {
                "open" -> {
                    val data = LegacyEnvelope.open(request.get("envelope").asString, request.get("purpose").asString, password)
                    try { println(MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }) }
                    finally { data.fill(0) }
                }
                "seal" -> {
                    val data = request.get("plaintext").asString.toByteArray(Charsets.UTF_8)
                    val expected = data.copyOf()
                    val verifyPassword = password.copyOf()
                    val hashPassword = password.copyOf()
                    try {
                        val envelope = LegacyEnvelope.seal(data, request.get("purpose").asString, password)
                        val reopened = LegacyEnvelope.open(envelope, request.get("purpose").asString, verifyPassword)
                        try { check(reopened.contentEquals(expected)) } finally { reopened.fill(0) }
                        val parsed = JsonParser.parseString(envelope).asJsonObject
                        val header = JsonObject()
                        listOf("format", "version", "algorithm", "purpose", "kdf", "salt", "iv").forEach { header.add(it, parsed.get(it)) }
                        val headerHash = MessageDigest.getInstance("SHA-256").digest(header.toString().toByteArray(Charsets.UTF_8))
                            .joinToString("") { "%02x".format(it) }
                        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(hashPassword))
                        val passwordBytes = ByteArray(encoded.remaining()).also(encoded::get)
                        val salt = ByteArray(parsed.get("salt").asString.length / 2) { i -> parsed.get("salt").asString.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
                        val key = SCrypt.generate(passwordBytes, salt, 131072, 8, 1, 32)
                        val keyHash = try { MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) } }
                            finally { passwordBytes.fill(0); salt.fill(0); key.fill(0) }
                        val payloadHash = MessageDigest.getInstance("SHA-256").digest(expected).joinToString("") { "%02x".format(it) }
                        println(JsonObject().apply { addProperty("envelope", envelope); addProperty("headerHash", headerHash); addProperty("keyHash", keyHash); addProperty("payloadHash", payloadHash) })
                    } finally { expected.fill(0); verifyPassword.fill('\u0000'); hashPassword.fill('\u0000') }
                }
                else -> error("Unsupported proof operation")
            }
        } catch (_: IllegalArgumentException) { println("rejected") }
        finally { password.fill('\u0000') }
    }
}
