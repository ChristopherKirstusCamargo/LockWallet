package com.lockwallet.custody.local.keystore

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore AES-256-GCM KEK (ADR 0001/0002). StrongBox is *requested* when the device declares it and
 * the real level is read back from KeyInfo; nothing claims StrongBox unless KeyInfo confirms it.
 */
class AndroidKeystoreKekStore(private val context: Context) : KekStore {
    private val ks: KeyStore by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

    override fun create(aliasId: ByteArray, mode: AuthMode): KeySecurityLevel {
        val alias = KekStore.alias(aliasId)
        if (ks.containsAlias(alias)) throw KekException(KekException.Kind.UNAVAILABLE) // never overwrite a KEK
        val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        try {
            generate(alias, mode, strongBox)
        } catch (e: StrongBoxUnavailableException) {
            generate(alias, mode, false)
        } catch (e: Exception) {
            if (e is KekException) throw e
            throw KekException(KekException.Kind.UNAVAILABLE, e)
        }
        return securityLevel(aliasId) ?: KeySecurityLevel.UNKNOWN
    }

    private fun generate(alias: String, mode: AuthMode, strongBox: Boolean) {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val deviceSecure = keyguard?.isDeviceSecure == true
        if (deviceSecure) b.setUnlockedDeviceRequired(true)
        when (mode) {
            AuthMode.PIN_ONLY -> Unit // legacy only; new app-created vaults never choose this mode
            AuthMode.PIN_AND_BIOMETRIC -> {
                b.setUserAuthenticationRequired(true)
                b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                b.setInvalidatedByBiometricEnrollment(true)
            }
        }
        if (strongBox) b.setIsStrongBoxBacked(true)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(b.build()) }.generateKey()
    }

    override fun exists(aliasId: ByteArray): Boolean = try {
        ks.containsAlias(KekStore.alias(aliasId))
    } catch (_: Exception) {
        false
    }

    override fun securityLevel(aliasId: ByteArray): KeySecurityLevel? = try {
        val key = key(aliasId)
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeySecurityLevel.STRONGBOX
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeySecurityLevel.TRUSTED_ENVIRONMENT
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> KeySecurityLevel.UNKNOWN_SECURE
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeySecurityLevel.SOFTWARE
            else -> KeySecurityLevel.UNKNOWN
        }
    } catch (_: Exception) {
        null
    }

    override fun encryptor(aliasId: ByteArray): KekOperation = op(aliasId) { c, k -> c.init(Cipher.ENCRYPT_MODE, k) }

    override fun decryptor(aliasId: ByteArray, iv: ByteArray): KekOperation {
        require(iv.size == 12)
        return op(aliasId) { c, k -> c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv)) }
    }

    override fun createAttemptMacKey(aliasId: ByteArray) {
        val alias = KekStore.attemptMacAlias(aliasId)
        if (ks.containsAlias(alias)) throw KekException(KekException.Kind.UNAVAILABLE)
        val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val unlockedDeviceRequired = context.macUnlockedDeviceRequired()
        try {
            try {
                generateAttemptMacKey(alias, strongBox, unlockedDeviceRequired)
            } catch (e: StrongBoxUnavailableException) {
                generateAttemptMacKey(alias, false, unlockedDeviceRequired)
            }
        } catch (e: Exception) {
            throw KekException(KekException.Kind.UNAVAILABLE, e)
        }
    }

    private fun generateAttemptMacKey(alias: String, strongBox: Boolean, unlockedDeviceRequired: Boolean) {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
            .apply { init(buildMacKeySpec(alias, strongBox, unlockedDeviceRequired)) }
            .generateKey()
    }

    override fun attemptMac(aliasId: ByteArray, data: ByteArray): ByteArray = try {
        val key = ks.getKey(KekStore.attemptMacAlias(aliasId), null) as? SecretKey
            ?: throw KekException(KekException.Kind.NOT_FOUND)
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(data)
    } catch (e: KekException) {
        throw e
    } catch (e: Exception) {
        throw KekException(KekException.Kind.UNAVAILABLE, e)
    }

    override fun deleteAttemptMacKey(aliasId: ByteArray) {
        ks.deleteEntry(KekStore.attemptMacAlias(aliasId))
    }

    override fun delete(aliasId: ByteArray) {
        ks.deleteEntry(KekStore.alias(aliasId))
    }

    private fun key(aliasId: ByteArray): SecretKey = try {
        ks.getKey(KekStore.alias(aliasId), null) as? SecretKey ?: throw KekException(KekException.Kind.NOT_FOUND)
    } catch (e: UnrecoverableKeyException) {
        // The alias may still exist: this exception does not prove that the key is absent.
        // Preserve every wallet and surface a Keystore failure; only a null getKey result is NOT_FOUND.
        throw KekException(KekException.Kind.UNAVAILABLE, e)
    }

    private fun op(aliasId: ByteArray, init: (Cipher, SecretKey) -> Unit): KekOperation {
        val k = key(aliasId)
        val c = Cipher.getInstance(TRANSFORMATION)
        try {
            init(c, k)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KekException(KekException.Kind.INVALIDATED, e)
        } catch (e: UserNotAuthenticatedException) {
            throw KekException(KekException.Kind.AUTH_REQUIRED, e)
        } catch (e: Exception) {
            throw KekException(KekException.Kind.UNAVAILABLE, e)
        }
        val info = try {
            SecretKeyFactory.getInstance(k.algorithm, PROVIDER).getKeySpec(k, KeyInfo::class.java) as KeyInfo
        } catch (_: Exception) {
            null
        }
        val needsAuth = info?.isUserAuthenticationRequired ?: true // introspection failure fails towards prompting
        return object : KekOperation {
            override val cipher: Cipher = c
            override val requiresUserAuth: Boolean = needsAuth
            override fun iv(): ByteArray = c.iv.copyOf()
            override fun finish(aad: ByteArray, input: ByteArray): ByteArray = try {
                c.updateAAD(aad)
                c.doFinal(input)
            } catch (e: AEADBadTagException) {
                throw KekException(KekException.Kind.BAD_TAG, e)
            } catch (e: KeyPermanentlyInvalidatedException) {
                throw KekException(KekException.Kind.INVALIDATED, e)
            } catch (e: UserNotAuthenticatedException) {
                throw KekException(KekException.Kind.AUTH_REQUIRED, e)
            } catch (e: IllegalBlockSizeException) {
                // Keystore reports a missing per-use authorization as IllegalBlockSizeException wrapping KeyStoreException.
                throw KekException(KekException.Kind.AUTH_REQUIRED, e)
            } catch (e: Exception) {
                throw KekException(KekException.Kind.UNAVAILABLE, e)
            }
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * H-03: the exact Keystore spec of every HMAC key that authenticates app state (PIN-attempt
 * limiter, BioVault state, transaction journal, Lightning policy). The keys are:
 * - hardware-bound where available: StrongBox is requested when the device declares it
 *   (StrongBox KeyMint supports HMAC-SHA256, 8-64 byte keys; a 256-bit key fits), falling
 *   back to the TEE on [StrongBoxUnavailableException], mirroring the KEK rule;
 * - usable only while the device is unlocked, when [unlockedDeviceRequired] is set;
 * - deliberately NOT gated on per-use user authentication: all four states must be readable
 *   before any PIN/biometric exists to authorize the MAC (the unlock gate itself reads the
 *   limiter; the biometric gate reads the BioVault state), so `setUserAuthenticationRequired`
 *   would break the legitimate unlock flow. `setInvalidatedByBiometricEnrollment` is likewise
 *   unavailable: per the Android API reference it applies only to keys that require user
 *   authentication.
 * Residual (documented, not fixed by this spec): any code running as the app UID can still
 * compute MACs with these keys while the device is unlocked — a symmetric MAC cannot
 * authenticate state against in-process code. The durable fix is an auth-gated signature
 * scheme for the states written under authentication (see H-03 REPORT.md).
 */
internal fun buildMacKeySpec(alias: String, strongBox: Boolean, unlockedDeviceRequired: Boolean): KeyGenParameterSpec {
    val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setKeySize(256)
        .setDigests(KeyProperties.DIGEST_SHA256)
    if (unlockedDeviceRequired) b.setUnlockedDeviceRequired(true)
    if (strongBox) b.setIsStrongBoxBacked(true)
    return b.build()
}

/**
 * H-03: whether a no-auth HMAC key may be bound to the unlocked device. `setUnlockedDeviceRequired`
 * has platform bugs on Android 12-14 (API 31-34) — keys cannot be generated without a secure lock
 * screen, and removing the lock screen silently deletes them — fixed only in Android 15, so the
 * flag is set only on API 35+ and only when the device currently has a secure lock screen
 * (mirroring the KEK rule). All MAC uses run in the
 * foreground while the device is unlocked (unlock gate, biometric gate, send/journal flows),
 * so the flag cannot break a legitimate flow; keys created on API 31-34 simply keep the old
 * behaviour, as do keys created before this change (Keystore specs are immutable).
 */
internal fun Context.macUnlockedDeviceRequired(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
        getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
