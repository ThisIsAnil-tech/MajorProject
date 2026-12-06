package com.guardiantour.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small key-value store whose values are encrypted with an AES-256-GCM key held in the
 * Android Keystore (the key never leaves secure hardware where available).
 * Used for the login token and the device's SOS signing key.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("gt_secure", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun putBytes(name: String, value: ByteArray?) {
        if (value == null) { prefs.edit().remove(name).apply(); return }
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val blob = c.iv + c.doFinal(value)
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    fun getBytes(name: String): ByteArray? {
        val text = prefs.getString(name, null) ?: return null
        return try {
            val blob = Base64.decode(text, Base64.NO_WRAP)
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12)) }
            c.doFinal(blob, 12, blob.size - 12)
        } catch (e: Exception) {
            null // key was reset (e.g. app data restored to a new phone): treat as missing
        }
    }

    fun putString(name: String, value: String?) = putBytes(name, value?.toByteArray())
    fun getString(name: String): String? = getBytes(name)?.toString(Charsets.UTF_8)
    fun clear() = prefs.edit().clear().apply()

    companion object {
        private const val ALIAS = "guardiantour_master"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
