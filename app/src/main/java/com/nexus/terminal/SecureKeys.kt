package com.nexus.terminal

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
 * Le chiavi API si salvano cifrate (AES-GCM) con una chiave custodita dall'Android Keystore,
 * che non si può estrarre dal telefono. Nel file delle preferenze c'è solo testo cifrato.
 */
object SecureKeys {
    private const val ALIAS = "nexus_api_keys"
    private const val PREFS = "nexus_secure"

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun save(context: Context, provider: Provider, key: String): Boolean = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val blob = cipher.iv + cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(provider.name, Base64.encodeToString(blob, Base64.NO_WRAP))
            .commit()
    } catch (_: Exception) {
        false
    }

    fun load(context: Context, provider: Provider): String? = try {
        val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(provider.name, null)
        if (text == null) {
            null
        } else {
            val blob = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secret(),
                GCMParameterSpec(128, blob.copyOfRange(0, 12))
            )
            String(cipher.doFinal(blob.copyOfRange(12, blob.size)), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    fun clear(context: Context, provider: Provider) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(provider.name)
            .apply()
    }
}
