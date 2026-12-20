package com.mek.carmusic

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts WebDAV usernames/passwords with an app-only Android Keystore key. Never logs or backs them up. */
internal class WebDavCredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun save(mountId: Long, credentials: WebDavCredentials) {
        val key = "${PREFIX}$mountId"
        if (!credentials.usesAuthentication) {
            prefs.edit().remove(key).apply()
            return
        }
        val payload = JSONObject().put("username", credentials.username).put("password", credentials.password).toString()
        val encrypted = encrypt(payload.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(key, encrypted).apply()
    }

    @Synchronized
    fun load(mountId: Long): WebDavCredentials {
        val encrypted = prefs.getString("${PREFIX}$mountId", null) ?: return WebDavCredentials()
        return runCatching {
            val bytes = decrypt(encrypted)
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            WebDavCredentials(json.optString("username"), json.optString("password"))
        }.getOrElse {
            prefs.edit().remove("${PREFIX}$mountId").apply()
            WebDavCredentials()
        }
    }

    @Synchronized
    fun remove(mountId: Long) {
        prefs.edit().remove("${PREFIX}$mountId").apply()
    }

    private fun encrypt(plain: ByteArray): String {
        val key = key(false) ?: key(true) ?: error("无法创建凭据加密密钥")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(plain)
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return "$iv:$body"
    }

    private fun decrypt(value: String): ByteArray {
        val parts = value.split(':', limit = 2)
        require(parts.size == 2) { "凭据格式错误" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val body = Base64.decode(parts[1], Base64.NO_WRAP)
        val key = key(false) ?: error("凭据密钥不可用")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(body)
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        runCatching { store.deleteEntry(ALIAS) }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "localmusic.webdav.credentials"
        const val PREFS = "music_webdav_credentials"
        const val PREFIX = "credentials_"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}