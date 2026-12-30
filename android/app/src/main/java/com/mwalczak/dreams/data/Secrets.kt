package com.mwalczak.dreams.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Closes short secrets, so that a copy of the app's files is of no use elsewhere. */
interface Seal {
    fun close(plain: ByteArray): ByteArray
    fun open(closed: ByteArray): ByteArray
}

/** With a key that never leaves the phone's secure hardware. */
object KeystoreSeal : Seal {
    private const val NAME = "dreams"
    private const val IV = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(NAME, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun close(plain: ByteArray): ByteArray = cipher().run {
        init(Cipher.ENCRYPT_MODE, key())
        iv + doFinal(plain)
    }

    override fun open(closed: ByteArray): ByteArray = cipher().run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, closed, 0, IV))
        doFinal(closed, IV, closed.size - IV)
    }
}

/** What only this app on this phone may read: the key of the journal and the session. */
class Secrets(context: Context, private val seal: Seal) {
    private val store = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    operator fun contains(name: String) = store.contains(name)

    /** Null when there is none. Throws when it is there and can't be opened. */
    operator fun get(name: String): String? = store.getString(name, null)?.let { String(seal.open(Base64.getDecoder().decode(it))) }

    /** Written before this returns. */
    operator fun set(name: String, value: String?) = store.edit(commit = true) {
        if (value == null) remove(name) else putString(name, Base64.getEncoder().encodeToString(seal.close(value.toByteArray())))
    }
}
