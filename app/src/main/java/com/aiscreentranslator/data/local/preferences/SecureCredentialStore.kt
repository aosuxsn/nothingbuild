package com.aiscreentranslator.data.local.preferences

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts user AI API Keys and per-server MCP Auth Tokens at rest using Android Keystore (AES-256-GCM).
 * Never logs or exposes raw secrets.
 */
class SecureCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _hasApiKey = MutableStateFlow(getApiKey().isNotBlank())
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    fun saveApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return
        }
        val encryptedPayload = encryptWithKeystore(cleaned)
        prefs.edit().putString(KEY_API_CIPHERTEXT, encryptedPayload).apply()
        _hasApiKey.value = true
    }

    fun getApiKey(): String {
        val payload = prefs.getString(KEY_API_CIPHERTEXT, null) ?: return ""
        return runCatching { decryptWithKeystore(payload) }.getOrDefault("")
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_CIPHERTEXT).apply()
        _hasApiKey.value = false
    }

    // Encrypted per-server MCP authentication tokens
    fun saveMcpToken(serverId: Long, rawToken: String) {
        val key = "$KEY_MCP_TOKEN_PREFIX$serverId"
        val cleaned = rawToken.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        prefs.edit().putString(key, encryptWithKeystore(cleaned)).apply()
    }

    fun getMcpToken(serverId: Long): String {
        val payload = prefs.getString("$KEY_MCP_TOKEN_PREFIX$serverId", null) ?: return ""
        return runCatching { decryptWithKeystore(payload) }.getOrDefault("")
    }

    fun clearMcpToken(serverId: Long) {
        prefs.edit().remove("$KEY_MCP_TOKEN_PREFIX$serverId").apply()
    }

    // Encrypted Bearer Token & sharing preferences for THIS app's own Embedded MCP Server
    fun getOrCreateOwnMcpServerToken(): String {
        val existing = prefs.getString(KEY_OWN_MCP_TOKEN, null)
            ?.let { runCatching { decryptWithKeystore(it) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        return regenerateOwnMcpServerToken()
    }

    fun regenerateOwnMcpServerToken(): String {
        val bytes = ByteArray(18)
        java.security.SecureRandom().nextBytes(bytes)
        val token = "mcp_" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        runCatching {
            prefs.edit().putString(KEY_OWN_MCP_TOKEN, encryptWithKeystore(token)).apply()
        }
        return token
    }

    fun isOwnMcpLanEnabled(): Boolean = prefs.getBoolean(KEY_OWN_MCP_LAN, false)

    fun setOwnMcpLanEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OWN_MCP_LAN, enabled).apply()
    }

    fun isOwnMcpAuthEnabled(): Boolean = prefs.getBoolean(KEY_OWN_MCP_AUTH, true)

    fun setOwnMcpAuthEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OWN_MCP_AUTH, enabled).apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptWithKeystore(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    private fun decryptWithKeystore(payload: String): String {
        val parts = payload.split(':')
        if (parts.size != 2) return ""
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "ai_screen_translator_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "secure_ai_credentials"
        private const val KEY_API_CIPHERTEXT = "encrypted_api_key"
        private const val KEY_MCP_TOKEN_PREFIX = "encrypted_mcp_token_"
        private const val KEY_OWN_MCP_TOKEN = "encrypted_own_mcp_server_token"
        private const val KEY_OWN_MCP_LAN = "own_mcp_lan_enabled"
        private const val KEY_OWN_MCP_AUTH = "own_mcp_auth_enabled"
    }
}
