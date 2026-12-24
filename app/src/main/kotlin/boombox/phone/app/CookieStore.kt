// CookieStore.kt - the Google login's cookies (YouTube Music's), sealed with a key of the Android keystore (AES-GCM,
// the key never leaves the phone's keystore) in the app's private files. Never logged, never sent but to YouTube.
package boombox.phone.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object CookieStore {
    private const val ALIAS = "boombox_phone_cookie"
    private fun file(c: Context) = File(c.filesDir, "account.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return g.generateKey()
    }

    fun save(c: Context, cookie: String) {
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, key())
        val sealed = ci.doFinal(cookie.toByteArray())
        file(c).writeBytes(byteArrayOf(ci.iv.size.toByte()) + ci.iv + sealed)
    }

    fun load(c: Context): String? = runCatching {
        val b = file(c).takeIf { it.isFile }?.readBytes() ?: return null
        val n = b[0].toInt()
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 1, n))
        String(ci.doFinal(b, 1 + n, b.size - 1 - n))
    }.getOrNull()

    fun clear(c: Context) {
        file(c).delete()
    }
}
