package br.com.myfinance.compatibility

import com.google.gson.JsonParser
import java.security.MessageDigest

/** Test-only adapter; never prints passwords, envelopes or decrypted books. */
fun main() {
    generateSequence(::readlnOrNull).forEach { line ->
        val request = JsonParser.parseString(line).asJsonObject
        val password = request.get("password").asString.toCharArray()
        try {
            val data = LegacyEnvelope.open(request.get("envelope").asString, request.get("purpose").asString, password)
            try { println(MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }) }
            finally { data.fill(0) }
        } catch (_: IllegalArgumentException) { println("rejected") }
        finally { password.fill('\u0000') }
    }
}
