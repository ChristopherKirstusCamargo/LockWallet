package com.lockwallet.custody.local.keystore

import javax.crypto.Cipher

/** How a vault KEK is gated (ADR 0002). Ids are the LWLE auth_mode byte. */
enum class AuthMode(val id: Int) {
    /**
     * KEK usable while the app runs, no per-use user auth. Offline PIN guessing possible if the KEK is abused on-device.
     * Legacy only: new vaults never use this mode, and a legacy vault can migrate to [PIN_AND_BIOMETRIC] via
     * `LocalSecureProvider.beginKekMigration` / `completeKekMigration` (H-01, 5.13.0) — the KEK itself is
     * never "upgraded" in place (Keystore key properties are immutable), it is replaced by a fresh key.
     */
    PIN_ONLY(0x01),
    /** KEK requires BIOMETRIC_STRONG per use, released only through BiometricPrompt.CryptoObject. */
    PIN_AND_BIOMETRIC(0x02);

    companion object { fun ofId(id: Int) = entries.firstOrNull { it.id == id } }
}

/** What KeyInfo actually reports — never inferred from a feature flag (StrongBox only if confirmed). */
enum class KeySecurityLevel { STRONGBOX, TRUSTED_ENVIRONMENT, UNKNOWN_SECURE, SOFTWARE, UNKNOWN }

class KekException(val kind: Kind, cause: Throwable? = null) : Exception("KEK: $kind", cause) {
    enum class Kind {
        /** KeyPermanentlyInvalidatedException (e.g. biometric enrollment changed / lock screen removed). Quarantine. */
        INVALIDATED,
        /** Alias missing or unrecoverable. Never recreated silently (spec §7.4). */
        NOT_FOUND,
        /** Operation attempted without the required biometric authentication. */
        AUTH_REQUIRED,
        /** The hardware wrap tag did not verify (tampered blob) — treated like a wrong PIN by the UI. */
        BAD_TAG,
        /** Keystore unavailable / other provider failure. Fail closed, data preserved. */
        UNAVAILABLE,
    }
}

/** One Keystore AES-GCM operation. [cipher] is what the UI hands to BiometricPrompt.CryptoObject when needed. */
interface KekOperation {
    val cipher: Cipher?
    val requiresUserAuth: Boolean
    /** IV chosen by the Keystore (encrypt) or given (decrypt). */
    fun iv(): ByteArray
    fun finish(aad: ByteArray, input: ByteArray): ByteArray
}

/** Hardware KEK store. Production: [AndroidKeystoreKekStore]. Tests use a software fake (test source set only). */
interface KekStore {
    fun create(aliasId: ByteArray, mode: AuthMode): KeySecurityLevel
    fun exists(aliasId: ByteArray): Boolean
    fun securityLevel(aliasId: ByteArray): KeySecurityLevel?
    fun encryptor(aliasId: ByteArray): KekOperation
    fun decryptor(aliasId: ByteArray, iv: ByteArray): KekOperation
    /**
     * Non-exportable HMAC key for PIN-attempt state, created with the vault and never biometric-gated.
     * H-03: the key is hardware-bound where available (StrongBox, else TEE) and usable only while the
     * device is unlocked (Android 15+ with a secure lock screen); it is deliberately NOT gated on
     * per-use user authentication, because the attempt state must be readable before any PIN/biometric
     * (the unlock gate itself). Residual: any code running as the app UID can still use the key while
     * the device is unlocked — a symmetric MAC cannot authenticate state against in-process code.
     * The same key creation also serves the app-scoped journal and Lightning-policy MACs.
     */
    fun createAttemptMacKey(aliasId: ByteArray)
    fun attemptMac(aliasId: ByteArray, data: ByteArray): ByteArray
    fun deleteAttemptMacKey(aliasId: ByteArray)

    /** Only on explicit user removal of a quarantined/empty vault, never as error recovery. */
    fun delete(aliasId: ByteArray)

    companion object {
        fun alias(aliasId: ByteArray): String = "lw.kek." + aliasId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        fun attemptMacAlias(aliasId: ByteArray): String = "lw.pinmac." + aliasId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
