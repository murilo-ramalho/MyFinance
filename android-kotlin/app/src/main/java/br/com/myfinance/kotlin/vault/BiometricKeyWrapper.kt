package br.com.myfinance.kotlin.vault

import android.content.Context
import android.os.Build
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONObject
import java.io.IOException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** BiometricPrompt CryptoObject wrapper. The SQLCipher key is never stored as a biometric boolean or plaintext preference. */
class BiometricKeyWrapper(context: Context, private val vault: VaultService) {
    private val appContext = context.applicationContext
    private val keyAlias = "${appContext.packageName}.vault.biometric.v1"
    private val aad = "myfinance-biometric-profile-v1:${appContext.packageName}".toByteArray(StandardCharsets.UTF_8)

    fun isAvailable(): Boolean = BiometricManager.from(appContext)
        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Call this before presenting the system prompt; only the returned CryptoObject may use the key. */
    fun prepareEnrollmentCipher(): Cipher {
        if (!isAvailable()) throw IOException("Configure uma biometria forte no aparelho para ativar o desbloqueio.")
        var cipher = Cipher.getInstance(TRANSFORMATION)
        try { cipher.init(Cipher.ENCRYPT_MODE, loadOrCreateKey()) }
        catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) {
            deleteKeystoreKey()
            cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, createKey())
        }
        return cipher
    }

    /** Must receive the cipher returned by a successful BiometricPrompt CryptoObject callback. */
    fun saveEnrollment(cipher: Cipher, profilePayload: ByteArray) {
        var encrypted: ByteArray? = null
        var iv: ByteArray? = null
        try {
            iv = cipher.iv.copyOf()
            require(iv.size == GCM_IV_BYTES && profilePayload.size in MIN_PROFILE_BYTES..MAX_PROFILE_BYTES)
            cipher.updateAAD(aad)
            encrypted = cipher.doFinal(profilePayload)
            val wrapper = JSONObject().put("version", 1)
                .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .put("ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            vault.saveBiometricEnvelope(wrapper.toString())
        } catch (_: Exception) {
            throw IOException("Não foi possível ativar o desbloqueio biométrico.")
        } finally {
            encrypted?.fill(0); iv?.fill(0); profilePayload.fill(0)
        }
    }

    /** The returned cipher must be passed to BiometricPrompt.authenticate(CryptoObject(cipher)). */
    fun prepareUnlock(): PreparedUnlock {
        if (!isAvailable()) throw IOException("A biometria está indisponível. Use a senha local.")
        val serialized = vault.biometricEnvelope() ?: throw IOException("A biometria não está ativada. Use a senha local.")
        val wrapper = parseWrapper(serialized)
        var iv: ByteArray? = null
        var encrypted: ByteArray? = null
        try {
            iv = decodeBase64(wrapper.getString("iv"))
            encrypted = decodeBase64(wrapper.getString("ciphertext"))
            require(iv.size == GCM_IV_BYTES && encrypted.size in (MIN_PROFILE_BYTES + GCM_TAG_BYTES)..(MAX_PROFILE_BYTES + GCM_TAG_BYTES))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, loadKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val result = PreparedUnlock(cipher, encrypted)
            encrypted = null
            return result
        } catch (_: Exception) {
            throw IOException("A biometria está bloqueada, indisponível ou foi alterada. Use a senha local.")
        } finally { iv?.fill(0); encrypted?.fill(0) }
    }

    fun finishUnlock(cipher: Cipher, encryptedProfile: ByteArray): ByteArray {
        try {
            cipher.updateAAD(aad)
            return cipher.doFinal(encryptedProfile)
        } catch (_: Exception) {
            throw IOException("Não foi possível autenticar o material biométrico. Use a senha local.")
        } finally { encryptedProfile.fill(0) }
    }

    fun prompt(activity: androidx.fragment.app.FragmentActivity, callback: BiometricPrompt.AuthenticationCallback): BiometricPrompt {
        val prompt = BiometricPrompt(activity, androidx.core.content.ContextCompat.getMainExecutor(activity), callback)
        return prompt
    }

    fun promptInfo(title: String = "Desbloquear registros locais"): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("A chave do cofre será liberada pelo aparelho")
            .setNegativeButtonText("Usar senha local")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

    /** Removes only the optional biometric wrapper and its Keystore key. Password access remains available. */
    fun disable() {
        vault.clearBiometricEnvelope()
        try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE)
            store.load(null)
            if (store.containsAlias(keyAlias)) store.deleteEntry(keyAlias)
        } catch (_: Exception) {
            throw IOException("Não foi possível remover a proteção biométrica. Use a senha local para abrir o cofre.")
        }
    }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE)
        store.load(null)
        val existing = try { store.getKey(keyAlias, null) as? SecretKey }
        catch (_: UnrecoverableKeyException) { store.deleteEntry(keyAlias); null }
        if (existing != null) return existing
        return createKey()
    }

    private fun createKey(): SecretKey {
        val builder = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(builder.build())
            generateKey()
        }
    }

    private fun deleteKeystoreKey() {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE)
        store.load(null)
        if (store.containsAlias(keyAlias)) store.deleteEntry(keyAlias)
    }

    private fun loadKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE)
        store.load(null)
        return store.getKey(keyAlias, null) as? SecretKey ?: throw IOException("Chave biométrica indisponível.")
    }

    private fun decodeBase64(value: String): ByteArray {
        require(value.isNotEmpty() && value.length <= MAX_WRAPPER_CHARACTERS && value.matches(BASE64_PATTERN))
        return Base64.decode(value, Base64.NO_WRAP)
    }

    class PreparedUnlock internal constructor(val cipher: Cipher, val encryptedProfile: ByteArray) : AutoCloseable {
        override fun close() { encryptedProfile.fill(0) }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BYTES = 16
        private const val GCM_TAG_BITS = 128
        private const val MAX_WRAPPER_CHARACTERS = 1024
        private const val MIN_PROFILE_BYTES = 4 + 2 + 1 + 7 + 32
        private const val MAX_PROFILE_BYTES = 4 + 2 + 200 + 7 + 32
        private val BASE64_PATTERN = Regex("^[A-Za-z0-9+/]+={0,2}$")

        internal fun parseWrapper(serialized: String): JSONObject {
            require(serialized.length <= MAX_WRAPPER_CHARACTERS)
            JsonReader(StringReader(serialized)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.beginObject()
                val names = mutableSetOf<String>()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(name in setOf("version", "iv", "ciphertext") && names.add(name))
                    require(reader.peek() == if (name == "version") JsonToken.NUMBER else JsonToken.STRING)
                    val token = reader.nextString()
                    if (name == "version") require(token == "1")
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT && names == setOf("version", "iv", "ciphertext"))
            }
            val wrapper = JSONObject(serialized)
            require(wrapper.getInt("version") == 1)
            return wrapper
        }
    }
}
