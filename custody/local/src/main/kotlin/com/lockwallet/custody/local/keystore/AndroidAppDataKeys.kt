package com.lockwallet.custody.local.keystore

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Android Keystore implementation of [AppDataKeys] (ADR 0025): AES-256-GCM, non-exportable, no user authentication. */
class AndroidAppDataKeys : AppDataKeys {
    private val ks: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun dataKey(create: Boolean): SecretKey {
        (ks.getKey(DATA_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) throw AppDataException("app data key missing")
        generate(DATA_ALIAS)
        return ks.getKey(DATA_ALIAS, null) as? SecretKey ?: throw AppDataException("app data key unavailable")
    }

    private fun generate(alias: String) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, dataKey(create = true))
        c.updateAAD(aad)
        c.iv + c.doFinal(plaintext)
    } catch (e: AppDataException) {
        throw e
    } catch (e: Exception) {
        throw AppDataException("seal failed", e)
    }

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray = try {
        if (sealed.size < 12 + 16) throw AppDataException("too short")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, dataKey(create = false), GCMParameterSpec(128, sealed, 0, 12))
        c.updateAAD(aad)
        c.doFinal(sealed, 12, sealed.size - 12)
    } catch (e: AppDataException) {
        throw e
    } catch (e: Exception) {
        throw AppDataException("open failed", e)
    }

    override fun markerPresent(): Boolean = ks.containsAlias(MARKER_ALIAS)

    override fun createMarker() {
        if (!ks.containsAlias(MARKER_ALIAS)) generate(MARKER_ALIAS)
    }

    companion object {
        const val DATA_ALIAS = "lw.appdata.v1"
        const val MARKER_ALIAS = "lw.appdata.sealed"
    }
}
