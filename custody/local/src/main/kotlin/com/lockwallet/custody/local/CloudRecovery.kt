package com.lockwallet.custody.local

import com.lockwallet.core.crypto.DerivationProfile
import com.lockwallet.core.crypto.lwrp.BackupPasswordPolicy
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict
import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpHeader
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.core.crypto.lwrp.LwrpPasswordException
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.DiscoveredAccount
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.storage.WalletState
import java.security.MessageDigest

/**
 * Custody side of the optional cloud backup (ADR 0026). Everything here runs locally: the cloud transport
 * (:data:backup) only ever receives the opaque LWRP v2 bytes returned by [exportCloudBackup] and hands
 * downloaded bytes back to [openCloudRecovery]. Seeds, keys, PIN and the backup password never leave custody.
 */

/** Result of the cloud-backup password policy, mirrored so :app does not need :core:crypto. */
enum class CloudPasswordVerdict(val accepted: Boolean) {
    GENERATED(true), CUSTOM_STRONG(true),
    TOO_SHORT(false), TOO_LONG(false), INVALID_UNICODE(false),
    ONLY_DIGITS(false), TOO_FEW_DISTINCT(false), REPEATED_BLOCK(false), PREDICTABLE(false),
}

/** The password was refused by the cloud-backup policy before any key derivation. */
class CloudBackupPasswordException(val verdict: CloudPasswordVerdict) : Exception("cloud backup password: $verdict")

object CloudBackupPasswords {
    /** 8 random BIP-39 words (88 bits), the recommended default. Caller wipes the result. */
    fun generate(): CharArray = LwrpCipher.generatePassword()

    /** Live strength hint 0..100 (100 = the policy's minimum estimate reached). Local only; [password] is not kept. */
    fun strength(password: CharArray): Int =
        if (password.isEmpty()) 0 else (BackupPasswordPolicy.estimateBits(password) * 100.0 / BackupPasswordPolicy.MIN_CUSTOM_BITS).toInt().coerceIn(0, 100)

    /** 100 % local evaluation; the caller keeps ownership of [password] (it is neither stored nor wiped here). */
    fun evaluate(password: CharArray): CloudPasswordVerdict = when (BackupPasswordPolicy.evaluate(password)) {
        BackupPasswordVerdict.GENERATED -> CloudPasswordVerdict.GENERATED
        BackupPasswordVerdict.CUSTOM_STRONG -> CloudPasswordVerdict.CUSTOM_STRONG
        BackupPasswordVerdict.TOO_SHORT -> CloudPasswordVerdict.TOO_SHORT
        BackupPasswordVerdict.TOO_LONG -> CloudPasswordVerdict.TOO_LONG
        BackupPasswordVerdict.INVALID_UNICODE -> CloudPasswordVerdict.INVALID_UNICODE
        BackupPasswordVerdict.ONLY_DIGITS -> CloudPasswordVerdict.ONLY_DIGITS
        BackupPasswordVerdict.TOO_FEW_DISTINCT -> CloudPasswordVerdict.TOO_FEW_DISTINCT
        BackupPasswordVerdict.REPEATED_BLOCK -> CloudPasswordVerdict.REPEATED_BLOCK
        BackupPasswordVerdict.PREDICTABLE -> CloudPasswordVerdict.PREDICTABLE
    }
}

/** Opaque LWRP v2 bytes ready for the transport, plus public data for local verification and display. */
class CloudBackupPackage internal constructor(bytes: ByteArray, val address: SolanaPublicKey) {
    private val data = bytes.copyOf()
    fun bytes(): ByteArray = data.copyOf()
    val size: Int get() = data.size
    /** Short display fingerprint of the address (domain-separated SHA-256); never uploaded as metadata. */
    val fingerprint: String get() = CloudRecovery.fingerprint(address)
    override fun toString() = "CloudBackupPackage(${data.size} B)"
}

/**
 * Decrypted, validated, NOT yet persisted recovery. The material is held in a wiped-on-close [PendingMaterial];
 * persistence only happens through the normal naming + PIN + [LocalSecureProvider.seal] flow, which refuses a
 * wallet that is already in the vault ([CustodyException.Reason.DUPLICATE_WALLET]) and never overwrites one.
 */
class CloudRecoveryPreview internal constructor(
    val material: PendingMaterial,
    val address: SolanaPublicKey,
    val alreadyInVault: Boolean,
) : AutoCloseable {
    val fingerprint: String get() = CloudRecovery.fingerprint(address)
    override fun close() = material.close()
    override fun toString() = "CloudRecoveryPreview(REDACTED)"
}

object CloudRecovery {
    private val DOMAIN = "LockWallet/CloudBackup/fingerprint/v1\u0000".toByteArray(Charsets.US_ASCII)

    /** True only for an LWRP v2 container of a valid size (cloud copies are always written as v2). */
    fun isCloudShape(file: ByteArray): Boolean =
        file.size in LwrpHeader.VALID_FILE_SIZES &&
            (0 until 4).all { file[it] == LwrpHeader.MAGIC[it] } &&
            file[4] == LwrpHeader.VERSION_STRONG

    /** Exposed for the transport cross-check test; equals the set of valid LWRP sizes. */
    val validPackageSizes: Set<Int> get() = LwrpHeader.VALID_FILE_SIZES

    fun fingerprint(address: SolanaPublicKey): String {
        val d = MessageDigest.getInstance("SHA-256").run { update(DOMAIN); digest(address.toByteArray()) }
        return (0 until 8).joinToString("") { "%02X".format(d[it].toInt() and 0xff) }.chunked(4).joinToString("-")
    }
}

/**
 * Seals the opened wallet for a cloud copy. PIN sessions only (biometric sessions are view-only).
 * Order: strict password policy → LWRP v2 seal (Argon2id STRONG_V2 + AES-256-GCM, pubkey verified before
 * sealing; plaintext payload wiped in `finally` inside [LwrpCipher.seal]) → shape check of the output.
 * Throws [CloudBackupPasswordException] for a refused password and [CustodyException] (AUTH_REQUIRED) without PIN.
 */
fun UnlockedWallet.exportCloudBackup(password: CharArray): CloudBackupPackage {
    val verdict = CloudBackupPasswords.evaluate(password)
    if (!verdict.accepted) throw CloudBackupPasswordException(verdict)
    val bytes = exportLwrp(password)
    check(CloudRecovery.isCloudShape(bytes)) { "unexpected package shape" }
    return CloudBackupPackage(bytes, info.address)
}

/**
 * Seals a wallet that is being created (not yet in the vault) for its first cloud copy, so onboarding with a cloud
 * account can store the encrypted package right after the local vault is sealed, without asking for the PIN again.
 * Same order and output as [exportCloudBackup]: strict password policy, then LWRP v2 (Argon2id STRONG_V2 +
 * AES-256-GCM) with [account] re-derived from the material and checked before sealing, then a shape check.
 * The caller keeps ownership of [password]; the plaintext payload is wiped inside [LwrpCipher.seal].
 */
fun PendingMaterial.exportCloudBackup(account: DiscoveredAccount, password: CharArray): CloudBackupPackage {
    val verdict = CloudBackupPasswords.evaluate(password)
    if (!verdict.accepted) throw CloudBackupPasswordException(verdict)
    if (publicKeyFor(account.profile, account.index) != account.address) {
        throw CustodyException(CustodyException.Reason.BAD_ACCOUNT)
    }
    val payload = secret.withBytes { m ->
        if (isMnemonic) {
            val profile = account.profile.takeIf { it != AccountProfile.NONE }
                ?: throw CustodyException(CustodyException.Reason.BAD_ACCOUNT)
            LwrpPayload.bip39(m, DerivationProfile.ofId(profile.id)!!, account.index, account.address.toByteArray())
        } else {
            LwrpPayload.keypair(m, account.address.toByteArray())
        }
    }
    val bytes = payload.use {
        try { LwrpCipher.seal(it, password) } catch (e: LwrpPasswordException) { throw RecoveryException.of(e) }
    }
    check(CloudRecovery.isCloudShape(bytes)) { "unexpected package shape" }
    return CloudBackupPackage(bytes, account.address)
}

/**
 * Opens a package downloaded from a cloud provider. Only LWRP v2 is accepted here (a v1 file in a cloud folder
 * means downgrade or tampering, so it is refused as NOT_A_PACKAGE before any KDF). Then the regular path runs:
 * exact structure before Argon2id, AES-GCM with the header as AAD, strict payload parse and public-key
 * re-derivation. No persistent state is changed.
 */
fun LocalSecureProvider.openCloudRecovery(file: ByteArray, password: CharArray): CloudRecoveryPreview {
    if (!CloudRecovery.isCloudShape(file)) throw RecoveryException(RecoveryException.Reason.NOT_A_PACKAGE)
    val material = openRecoveryPackage(file, password)
    try {
        val address = material.suggested?.address ?: throw RecoveryException(RecoveryException.Reason.OPEN_FAILED)
        val present = wallets().any { it.address == address && it.state == WalletState.ACTIVE }
        return CloudRecoveryPreview(material, address, present)
    } catch (e: Exception) {
        material.close()
        throw e
    }
}

/** Verify-after-upload: the bytes read back from the provider must be v2, open with [password] and match [expected]. */
fun LocalSecureProvider.verifyCloudBackup(readBack: ByteArray, password: CharArray, expected: SolanaPublicKey): Boolean =
    CloudRecovery.isCloudShape(readBack) && verifyRecoveryPackage(readBack, password, expected)
