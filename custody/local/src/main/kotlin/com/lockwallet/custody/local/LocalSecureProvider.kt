package com.lockwallet.custody.local

import com.lockwallet.core.crypto.Argon2Params
import com.lockwallet.core.crypto.SecretBytes
import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpFormatException
import com.lockwallet.core.crypto.lwrp.LwrpOpenException
import com.lockwallet.core.crypto.lwrp.LwrpPasswordException
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import com.lockwallet.core.crypto.lwrp.MaterialKind
import com.lockwallet.core.crypto.DerivationProfile
import com.lockwallet.core.crypto.wipe
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.custody.local.privacy.PrivacyRingNative
import com.lockwallet.custody.local.api.CustodyProviderId
import com.lockwallet.custody.local.api.KeyCustodyProvider
import com.lockwallet.custody.local.api.ProviderCapabilities
import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.envelope.EnvelopeAuthException
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.envelope.EnvelopeError
import com.lockwallet.custody.local.envelope.EnvelopeFormatException
import com.lockwallet.custody.local.envelope.LocalEnvelope
import com.lockwallet.custody.local.envelope.LocalEnvelopeV2
import com.lockwallet.custody.local.envelope.SealRandomnessV2
import com.lockwallet.custody.local.envelope.StoredEnvelope
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KekOperation
import com.lockwallet.custody.local.keystore.KekStore
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.DiscoveredAccount
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.AttemptClock
import com.lockwallet.custody.local.pin.AttemptGate
import com.lockwallet.custody.local.pin.Pin
import com.lockwallet.custody.local.pin.PinAttemptLimiter
import com.lockwallet.custody.local.storage.AtomicFiles
import com.lockwallet.custody.local.storage.VaultConfig
import com.lockwallet.custody.local.storage.WalletEntry
import com.lockwallet.custody.local.storage.WalletRegistry
import com.lockwallet.custody.local.storage.WalletState
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher

/** Failure classes the UI can act on. Messages are generic by design. */
class CustodyException(val reason: Reason) : Exception("custody: $reason") {
    enum class Reason {
        NO_VAULT, VAULT_EXISTS, UNKNOWN_WALLET, QUARANTINED, KEY_INVALIDATED, KEY_MISSING, AUTH_REQUIRED,
        UNSUPPORTED_VERSION, CORRUPTED, DUPLICATE_WALLET, BAD_NAME, BAD_PIN_FORMAT, WEAK_PIN,
        BAD_ACCOUNT, STORAGE, KEYSTORE, NOT_APPROVED,
        BAD_SIGNATURE,
        /** The proposed new PIN is identical to the current PIN (H-02 PIN change). */
        SAME_PIN,
        /** The vault cannot be re-sealed right now (H-02): a legacy v1 envelope is present (migrate it
         * first), the KEK generation is already at the supported maximum, envelope generations/aliases
         * disagree, or a KEK rotation is already in progress (restart the app so recovery can settle it). */
        RESEAL_NOT_POSSIBLE,
        /** Biometric unlock: PIN required now (restart, 72 h, PIN errors), not set up for this wallet, or the OS invalidated it. */
        BIO_PIN_REQUIRED, BIO_NOT_ENROLLED, BIO_INVALIDATED,
    }
}

/** A pending Keystore operation. If [needsBiometric], pass [cipher] to BiometricPrompt.CryptoObject first. */
class KekTicket internal constructor(internal val op: KekOperation, internal val walletId: String?, internal val newVault: NewVault?) {
    val cipher: Cipher? get() = op.cipher
    val needsBiometric: Boolean get() = op.requiresUserAuth
    internal class NewVault(val vaultId: ByteArray, val aliasId: ByteArray, val mode: AuthMode)
}

/** A pending biometric unlock: pass [cipher] to BiometricPrompt.CryptoObject, then call completeBiometricUnlock. */
class BioTicket internal constructor(internal val op: com.lockwallet.custody.local.keystore.BioOperation, internal val walletId: String, internal val record: com.lockwallet.custody.local.bio.BioRecord) {
    val cipher: Cipher get() = op.cipher
}

/**
 * One-shot upgrade of a legacy LWLE v1 envelope to the current LWLE v2 format (ADR 0024). Issued by a successful PIN
 * unlock; the secrets it holds are wiped whether the upgrade commits, fails or is deferred to the next unlock.
 * (The class keeps its historical name: the UI flow that confirms it with the Keystore is unchanged.)
 */
class KdfMigrationTicket internal constructor(
    internal val walletId: String,
    internal val originalEnvelope: ByteArray,
    internal val envelope: StoredEnvelope,
    internal val material: SecretBytes,
    internal val master: SecretBytes,
    internal val op: KekOperation,
) : AutoCloseable {
    val needsUserAuth: Boolean get() = op.requiresUserAuth
    val cipher: Cipher? get() = op.cipher
    override fun close() {
        originalEnvelope.wipe(); material.close(); master.close()
    }
}

/** Durable steps of a KEK migration, exposed so tests can interrupt the process at each one. */
enum class KekMigrationStep { PREVIOUS_SAVED, PROMOTED, REGISTRY_COMMITTED }

/**
 * One-shot vault-wide migration of a legacy `PIN_ONLY` vault to a per-use `PIN_AND_BIOMETRIC` KEK
 * (H-01). Issued by [LocalSecureProvider.beginKekMigration] from a session opened with the PIN just now;
 * the new KEK already exists when the ticket is issued, and [completeKekMigration] re-seals every active
 * envelope under it. One authorised encryptor per wallet ([ops], in registry order): a Keystore cipher can
 * only be used once, so the UI authorises each cipher with its own BiometricPrompt before completing.
 * Closing an uncommitted ticket deletes the new KEK and its attempt-MAC key and wipes the copies — the
 * old vault is untouched. After a successful commit the ticket must not delete anything.
 */
class KekMigrationTicket internal constructor(
    internal val oldAliasId: ByteArray,
    internal val newAliasId: ByteArray,
    /** Wallet ids in registry order; [ops] is aligned with this list. */
    internal val walletIds: List<String>,
    internal val originalEnvelopes: List<ByteArray>,
    internal val envelopes: List<StoredEnvelope>,
    internal val ops: List<KekOperation>,
) : AutoCloseable {
    internal var committed: Boolean = false
    /** Ciphers for BiometricPrompt.CryptoObject, one per wallet, in [walletIds] order. Null when no auth is needed (never for this migration). */
    val ciphers: List<Cipher?> get() = ops.map { it.cipher }
    val needsUserAuth: Boolean get() = ops.any { it.requiresUserAuth }
    override fun close() {
        originalEnvelopes.forEach { it.wipe() }
    }
    override fun toString() = "KekMigrationTicket(REDACTED)"
}

/**
 * A PIN change in progress (H-02). Issued by [LocalSecureProvider.beginPinChange] from a session opened with
 * the current PIN; it holds the old and new Argon2id masters (both wiped on [close]) and the wallet list
 * snapshotted at begin time. The caller authorizes one [PinChangeWalletTicket] per wallet, then commits
 * with [LocalSecureProvider.finishPinChange] or abandons with [LocalSecureProvider.cancelPinChange].
 * Never close the plan before every wallet ticket has completed: the wallet tickets borrow its masters.
 */
class PinChangeTicket internal constructor(
    internal val walletIds: List<String>,
    internal val oldSalt: ByteArray,
    internal val oldMaster: SecretBytes,
    internal val newSalt: ByteArray,
    internal val newMaster: SecretBytes,
    internal val newPinLength: Int,
) : AutoCloseable {
    override fun close() { oldMaster.close(); newMaster.close() }
    override fun toString() = "PinChangeTicket(REDACTED)"
}

/**
 * One wallet's half of a PIN change: the KEK decryptor for the current envelope and the KEK encryptor for
 * the re-sealed one (same KEK — only the PIN changes). In a `PIN_AND_BIOMETRIC` vault each cipher needs its
 * own biometric authorization, so the UI authorizes [decryptCipher] and then [encryptCipher] (two prompts
 * per wallet, the same per-operation pattern as unlock + KDF migration) before calling
 * [LocalSecureProvider.completePinChangeWallet]. In a `PIN_ONLY` vault both finish without a prompt.
 */
class PinChangeWalletTicket internal constructor(
    internal val plan: PinChangeTicket,
    internal val walletId: String,
    internal val decryptOp: KekOperation,
    internal val encryptOp: KekOperation,
) {
    val decryptCipher: Cipher? get() = decryptOp.cipher
    val encryptCipher: Cipher? get() = encryptOp.cipher
    val needsUserAuth: Boolean get() = decryptOp.requiresUserAuth || encryptOp.requiresUserAuth
    override fun toString() = "PinChangeWalletTicket(REDACTED)"
}

/**
 * A KEK rotation in progress (H-02). Issued by [LocalSecureProvider.beginKekRotation] from a session opened
 * with the current PIN; the new KEK (and its attempt-MAC key) already exist in the Keystore and the intent
 * is durably recorded in `envelopes/kek-rotation.pending` before any envelope is touched, so a crash at any
 * point is settled by [LocalSecureProvider.recoverInterruptedUpgrades] at the next start (complete the
 * rotation when every envelope already carries the new alias, roll the promoted ones back otherwise).
 * The PIN — and therefore the master — does not change; only the hardware wrap moves to the new KEK.
 */
class KekRotationTicket internal constructor(
    internal val walletIds: List<String>,
    internal val oldAlias: ByteArray,
    internal val newAlias: ByteArray,
    internal val newGen: Int,
    internal val master: SecretBytes,
    internal val pinSalt: ByteArray,
) : AutoCloseable {
    override fun close() { master.close() }
    override fun toString() = "KekRotationTicket(REDACTED)"
}

/** One wallet's half of a KEK rotation: decryptor on the old KEK, encryptor on the new KEK. Same two-prompt pattern as [PinChangeWalletTicket]. */
class KekRotationWalletTicket internal constructor(
    internal val plan: KekRotationTicket,
    internal val walletId: String,
    internal val decryptOp: KekOperation,
    internal val encryptOp: KekOperation,
) {
    val decryptCipher: Cipher? get() = decryptOp.cipher
    val encryptCipher: Cipher? get() = encryptOp.cipher
    val needsUserAuth: Boolean get() = decryptOp.requiresUserAuth || encryptOp.requiresUserAuth
    override fun toString() = "KekRotationWalletTicket(REDACTED)"
}

/** Single-use proof that the vault PIN was just verified: the derived pin_key for the vault salt. */
class PinVerification internal constructor(
    internal val pinKey: SecretBytes, internal val pinSalt: ByteArray, internal val kdfParams: Argon2Params = Argon2Params.STRONG,
) : AutoCloseable {
    override fun close() = pinKey.close()
    override fun toString() = "PinVerification(REDACTED)"
}

sealed class UnlockResult {
    class Success(val session: UnlockedWallet, val migration: KdfMigrationTicket? = null) : UnlockResult()
    /** Wrong PIN *or* tampered envelope (indistinguishable). */
    data class Failed(val failures: Int, val attemptsBeforeLockout: Int, val lockoutMs: Long) : UnlockResult()
    data class LockedOut(val remainingMs: Long) : UnlockResult()
}

/** Opened wallet. Holds the material until [close]; the UI must close it as soon as the action is done. */
class UnlockedWallet internal constructor(
    val info: WalletInfo,
    private val material: SecretBytes,
    /** Null when opened by biometrics: such a session cannot vouch for the PIN (no sealing / adding accounts). */
    private val pinKey: SecretBytes?,
    private val pinSalt: ByteArray,
    header: ByteArray = ByteArray(0),
    private val kdfParams: Argon2Params = Argon2Params.STRONG,
) : AutoCloseable {
    companion object {
        /**
         * Hard cap (0.5 SOL) on a single Envio Relâmpago transfer signed by a biometric
         * (non-PIN) session. Enforced inside custody from the session type, so no caller can
         * lift it by passing `maxLamports = null` (M-14). Must stay equal to
         * `LightningPolicy.MAX_LAMPORTS_PER_TRANSFER` in `:app`, which enforces the same cap
         * at prepare time and re-checks it under `spendMutex` before signing.
         */
        const val BIOMETRIC_LIGHTNING_MAX_LAMPORTS = 500_000_000L
         * Hard cap (0.5 SOL) on Lightning transfers from a PIN-only session. Mirrors
         * `LightningPolicy.PIN_ONLY_MAX_LAMPORTS`; custody cannot depend on :app, so the value
         * is duplicated here and enforced inside custody (L-26) — a caller passing a wrong or
         * absent [signLightningApproved] cap can no longer lift it.
         */
        const val PIN_ONLY_MAX_LAMPORTS = 500_000_000L
    }

    internal var header: ByteArray = header
        private set
    @Volatile private var privacyHandle: Long = 0L

    /** Opens the Default Ring's in-memory key session using only the TSPP derivation signature. */
    @Synchronized
    fun privacyShieldedAddress(): String = PrivacyRingNative.shieldedAddress(requirePrivacyHandle())

    @Synchronized
    fun privacyScanSol(rpcUrl: String): String = PrivacyRingNative.scanSol(requirePrivacyHandle(), rpcUrl)

    @Synchronized
    fun privacyPrepareDepositSol(rpcUrl: String, amountLamports: Long): ByteArray {
        require(amountLamports > 0)
        return PrivacyRingNative.prepareDepositSol(requirePrivacyHandle(), rpcUrl, amountLamports)
    }

    @Synchronized
    fun privacyPrepareTransferSol(rpcUrl: String, shieldedRecipient: String, amountLamports: Long): ByteArray {
        require(amountLamports > 0 && shieldedRecipient.isNotBlank())
        return PrivacyRingNative.prepareTransferSol(requirePrivacyHandle(), rpcUrl, shieldedRecipient, amountLamports)
    }

    @Synchronized
    fun privacyPrepareWithdrawSol(rpcUrl: String, publicRecipient: String, amountLamports: Long): ByteArray {
        require(amountLamports > 0 && publicRecipient.isNotBlank())
        return PrivacyRingNative.prepareWithdrawSol(requirePrivacyHandle(), rpcUrl, publicRecipient, amountLamports)
    }

    @Synchronized
    fun privacyPreparedReview(): String = PrivacyRingNative.preparedReview(requirePrivacyHandle())

    @Synchronized
    fun privacyCancelPrepared() = PrivacyRingNative.cancelPrepared(requirePrivacyHandle())

    @Synchronized
    fun privacySessionHandle(): Long = requirePrivacyHandle()

    /**
     * Only the message held in the native session may cross this boundary.
     * The native side matches the exact bytes, hash and operation before this
     * custody session signs; no arbitrary V1 message signing is exposed.
     */
    @Synchronized
    fun signPrivacyPrepared(
        handle: Long,
        message: ByteArray,
        approvedHash: ByteArray,
        operation: String,
        expectedAmountLamports: Long,
        expectedCounterparty: String,
    ): ByteArray {
        requirePin()
        if (message.isEmpty() || (message[0].toInt() and 0xff) != 0x81 || approvedHash.size != 32 ||
            expectedAmountLamports <= 0L || expectedCounterparty.isBlank()
        ) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        if (!PrivacyRingNative.verifyAndConsume(
                handle,
                message,
                approvedHash,
                operation,
                expectedAmountLamports,
                expectedCounterparty,
            )
        ) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        val pending = PendingMaterial.fromEnvelope(
            if (info.isMnemonic) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR,
            material.copy(),
        )
        return pending.use { it.signWith(info.profile, info.accountIndex, info.address, message) }
    }

    private fun requirePrivacyHandle(): Long {
        requirePin()
        privacyHandle.takeIf { it > 0L }?.let { return it }
        val publicKey = info.address.toByteArray()
        val derivationMessage = PrivacyRingNative.derivationMessage(publicKey)
        val derivationSignature = try {
            val pending = PendingMaterial.fromEnvelope(
                if (info.isMnemonic) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR,
                material.copy(),
            )
            pending.use { it.signWith(info.profile, info.accountIndex, info.address, derivationMessage) }
        } finally {
            derivationMessage.fill(0)
        }
        return try {
            PrivacyRingNative.openWallet(publicKey, derivationSignature).also { privacyHandle = it }
        } finally {
            derivationSignature.fill(0)
        }
    }

    /** True when opened with the PIN (not with biometrics). */
    val viaPin: Boolean get() = pinKey != null
    val isMnemonic: Boolean get() = info.isMnemonic

    /**
     * Biometric sessions are view-only, with one narrow exception: [signLightningApproved] may
     * sign a single SOL transfer to a pre-registered trusted destination, capped at 0.5 SOL per
     * transfer for biometric sessions ([BIOMETRIC_LIGHTNING_MAX_LAMPORTS] — a caller-supplied
     * `maxLamports` can only lower that cap, never raise it). Every other signature and secret
     * operation requires a PIN session.
     */
    internal fun hasPin(): Boolean = pinKey != null
    private fun requirePin() { if (pinKey == null) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED) }

    /**
     * Phrase words for re-view (each CharArray must be wiped by the caller). PIN sessions only.
     * Explicitly rejects non-mnemonic / private-key wallets and corrupted envelope headers (R6).
     */
    fun words(): List<CharArray> {
        requirePin()
        if (!info.isMnemonic || info.profile == AccountProfile.NONE) {
            throw CustodyException(CustodyException.Reason.BAD_ACCOUNT)
        }
        if ((header.size != LocalEnvelope.HEADER_LEN && header.size != LocalEnvelopeV2.HEADER_LEN) ||
            (header[38].toInt() and 0xff) != LocalEnvelope.KIND_BIP39 ||
            material.size !in LocalEnvelope.BIP39_LENGTHS
        ) {
            throw CustodyException(CustodyException.Reason.CORRUPTED)
        }
        return try {
            PendingMaterial.fromEnvelope(PendingMaterial.KIND_BIP39, material.copy()).use { it.words() }
        } catch (e: CustodyException) {
            throw e
        } catch (_: Exception) {
            throw CustodyException(CustodyException.Reason.CORRUPTED)
        }
    }

    /** Copy of the material, e.g. to derive another account of the same seed. */
    fun toPending(): PendingMaterial = requirePin().let { PendingMaterial }.fromEnvelope(
        if (info.isMnemonic) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR, material.copy())

    /** Single-use proof for sealing another wallet into this vault without asking the PIN twice. */
    fun pinVerification(): PinVerification =
        PinVerification((pinKey ?: throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)).copy(), pinSalt.copyOf(), kdfParams)

    internal fun materialCopy(): SecretBytes = material.copy()
    internal fun replaceHeader(value: ByteArray) { header = value.copyOf() }

    /** Encrypted LWRP v1 for this wallet (password independent of the PIN). */
    fun exportLwrp(password: CharArray): ByteArray {
        requirePin()
        val payload = material.withBytes { m ->
            if (info.isMnemonic) LwrpPayload.bip39(m, DerivationProfile.ofId(info.profile.id)!!, info.accountIndex, info.address.toByteArray())
            else LwrpPayload.keypair(m, info.address.toByteArray())
        }
        return payload.use {
            try { LwrpCipher.seal(it, password) } catch (e: LwrpPasswordException) { throw RecoveryException.of(e) }
        }
    }

    /**
     * Signs a Lightning (Envio Relâmpago) SOL transfer without requiring a PIN session when opened via
     * biometric unlock (devices with biometrics) or with a PIN session (devices without biometrics).
     *
     * Security invariants enforced inside custody before signing:
     *  - The exact message bytes must match [approvedHash] and pass [TransactionAnalyzer.analyze] with
     *    this wallet as the sole signer and fee payer.
     *  - Decoded ops may contain ONLY one [Op.SolTransfer] (from this wallet to [expectedDestination],
     *    positive lamports) plus optional [Op.ComputeUnitLimit] / [Op.ComputeUnitPrice].
     *  - Transfers above [maxLamports] (when set) are refused. Biometric sessions are additionally
     *    capped at [BIOMETRIC_LIGHTNING_MAX_LAMPORTS] (0.5 SOL) per transfer, even when [maxLamports]
     *    is null or larger — a caller-supplied cap can only lower it, never raise it (M-14).
     *  - [context] (M-20) is the on-chain context re-read immediately before signing; Lightning ops
     *    are SOL-only so no context-dependent check applies, but a supplied context is still enforced.
     */
    fun signLightningApproved(
        message: ByteArray,
        approvedHash: ByteArray,
        expectedDestination: SolanaPublicKey,
        maxLamports: Long? = null,
        context: AnalysisContext? = null,
    ): ByteArray {
        val a = TransactionAnalyzer.analyze(message, info.address, context)
        if (!a.messageHash.contentEquals(approvedHash)) throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        if (!a.signable) throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        var transfer: com.lockwallet.core.solana.analyzer.Op.SolTransfer? = null
        for (op in a.ops) {
            when (op) {
                is com.lockwallet.core.solana.analyzer.Op.ComputeUnitLimit,
                is com.lockwallet.core.solana.analyzer.Op.ComputeUnitPrice -> {}
                is com.lockwallet.core.solana.analyzer.Op.SolTransfer -> {
                    if (transfer != null) throw CustodyException(CustodyException.Reason.NOT_APPROVED)
                    transfer = op
                }
                else -> throw CustodyException(CustodyException.Reason.NOT_APPROVED)
            }
        }
        val tx = transfer ?: throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        if (tx.from != info.address || tx.to != expectedDestination || tx.lamports <= 0L) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        // M-14: a biometric session must never sign an uncapped Lightning transfer. The cap is
        // bound to the session type here, inside custody — passing maxLamports = null (or a
        // larger value) cannot lift it. PIN sessions keep caller-driven capping only.
        val effectiveCap = if (viaPin) maxLamports else minOf(maxLamports ?: Long.MAX_VALUE, BIOMETRIC_LIGHTNING_MAX_LAMPORTS)
        if (effectiveCap != null && tx.lamports > effectiveCap) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        // L-26: the cap is enforced from the session itself, not from the caller's boolean:
        // a PIN-only session (no biometrics) never signs a Lightning transfer above 0.5 SOL,
        // whatever maxLamports the caller passed (including null). Biometric sessions have no cap.
        if (viaPin && tx.lamports > PIN_ONLY_MAX_LAMPORTS) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        val pending = PendingMaterial.fromEnvelope(if (info.isMnemonic) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR, material.copy())
        return pending.use { it.signWith(info.profile, info.accountIndex, info.address, message) }
    }

    /**
     * Signs exactly the bytes the user approved (ADR 0015/0018). Defence in depth inside custody: the hash must
     * match the approval, the analyzer must accept the message with this wallet as the only signer and fee
     * payer, and the derived key must equal the registered address. No blind signing: any doubt throws.
     *
     * M-20: [context] is the on-chain context ([AnalysisContext]) re-read by the app layer immediately
     * before signing — never the stale prepare-time copy. It is passed to the analyzer so the
     * context-dependent checks (frozen token accounts, delegate set, mint policy/decimals, validator
     * health) actually run on the last line of defence. A context-dependent operation (token
     * transfer/close, ATA creation, stake delegation) presented without any context is refused:
     * there is nothing to re-validate it against.
     */
    fun signApproved(message: ByteArray, approvedHash: ByteArray, context: AnalysisContext? = null): ByteArray {
        requirePin()
        val a = TransactionAnalyzer.analyze(message, info.address, context)
        if (!a.messageHash.contentEquals(approvedHash)) throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        if (!a.signable) throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        if (context == null && a.ops.any { it is Op.TokenTransfer || it is Op.TokenClose || it is Op.CreateAta || it is Op.StakeDelegate }) {
            throw CustodyException(CustodyException.Reason.NOT_APPROVED)
        }
        val pending = PendingMaterial.fromEnvelope(if (info.isMnemonic) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR, material.copy())
        return pending.use { it.signWith(info.profile, info.accountIndex, info.address, message) }
    }

    override fun close() { synchronized(this) { PrivacyRingNative.closeWallet(privacyHandle); privacyHandle = 0L }; material.close(); pinKey?.close() }
    override fun toString() = "UnlockedWallet(${info.id}, REDACTED)"
}

/** Durable steps of an envelope upgrade, exposed so tests can interrupt the process at each one. */
enum class UpgradeStep { PREVIOUS_SAVED, PROMOTED, HARDWARE_VERIFIED, PREVIOUS_DISCARDED }

/**
 * Local secure custody (ADR 0001/0002/0009/0015). Blocking API: call off the main thread.
 * Layout under [dir]: `registry.lwreg`, `envelopes/<id>.lwle`, `attempts.bin`, `attempts.mirror`.
 */
class LocalSecureProvider(
    private val dir: File,
    private val kek: KekStore,
    private val clock: AttemptClock,
    private val random: SecureRandom = SecureRandom(),
    private val atomic: AtomicFiles = AtomicFiles(),
    private val now: () -> Long = System::currentTimeMillis,
    /** Biometric unlock key store (ADR 0021). Null = feature unavailable. */
    bioKeys: com.lockwallet.custody.local.keystore.BioKeyStore? = null,
    /** Test seam: called after each durable step of an envelope upgrade; a throw simulates a crash at that point. */
    private val upgradeHook: (UpgradeStep) -> Unit = {},
    /** Test seam: same, for a KEK migration ([KekMigrationStep]); a throw simulates a crash at that point. */
    private val kekMigrationHook: (KekMigrationStep) -> Unit = {},
) : KeyCustodyProvider {
    private val envDir = File(dir, "envelopes")
    private val registry = WalletRegistry(File(dir, "registry.lwreg"), atomic)
    private val vaultLock = Any()
    val attempts = PinAttemptLimiter(
        File(dir, "attempts.bin"), File(dir, "attempts.mirror"), clock, atomic,
        vaultExists = { hasVault() },
        hmac = { data ->
            val vault = snapshot().vault ?: throw KekException(KekException.Kind.NOT_FOUND)
            kek.attemptMac(hex(vault.aliasIdHex), data)
        },
    )
    private val bio = bioKeys?.let { com.lockwallet.custody.local.bio.BioVault(File(dir, "bio"), it, clock, atomic, random) }

    init {
        if (dir.exists()) { atomic.cleanup(dir); if (envDir.exists()) atomic.cleanup(envDir) }
        runCatching { recoverInterruptedUpgrades() }
    }

    override val id = CustodyProviderId.LOCAL_SECURE

    override fun capabilities(): ProviderCapabilities {
        val v = snapshot().vault
        val level = v?.let { kek.securityLevel(hex(it.aliasIdHex)) }
        return ProviderCapabilities(id, true, null, true, level)
    }

    override fun wallets(): List<WalletInfo> = snapshot().wallets.map { it.toInfo() }

    fun hasVault(): Boolean = snapshot().let { s -> s.vault != null && s.wallets.any { it.state == WalletState.ACTIVE } }

    fun vaultAuthMode(): AuthMode? = if (hasVault()) AuthMode.ofId(snapshot().vault!!.authModeId) else null

    /** The vault stores one PIN length for every wallet; old registry records default to six. */
    fun pinLength(): Int = snapshot().vault?.pinLength ?: Pin.LENGTH

    fun keySecurityLevel(): KeySecurityLevel? = snapshot().vault?.let { kek.securityLevel(hex(it.aliasIdHex)) }

    /** Number of active local envelopes not yet in the current LWLE format (v1 files); read from the headers on disk. */
    fun legacyKdfWalletCount(): Int = snapshot().wallets.count {
        it.state == WalletState.ACTIVE && !loadEnvelope(it).isCurrent
    }

    fun attemptClock(): AttemptClock = clock

    /**
     * Keystore HMAC for the application-wide transaction journal. This key is deliberately independent
     * of the current vault: deleting the last wallet and creating a new vault must not strand old journal data.
     * The HMAC key is non-exportable and is lazily created once per app installation.
     * H-03: the key is created by [KekStore.createAttemptMacKey], hence hardware-bound where available
     * (StrongBox, else TEE) and usable only while the device is unlocked (Android 15+); it is not
     * per-use auth-gated, because journal reads happen without a fresh authentication. Residual: code
     * running as the app UID can still forge journal entries while the device is unlocked.
     */
    fun transactionJournalMac(payload: ByteArray): ByteArray =
        appScopedMac(TX_JOURNAL_KEY_ID, TX_JOURNAL_MAC_DOMAIN + payload)

    /**
     * Keystore HMAC for the Envio Relâmpago (Lightning) policy store (trusted recipients, 1 h cooldown anchor,
     * and isolated priority multiplier). Separate key + domain from the transaction journal.
     * H-03: same creation and residual as [transactionJournalMac]; the durable fix for policy forgery is
     * an auth-gated signature at write time (see H-03 REPORT.md).
     */
    fun lightningPolicyMac(payload: ByteArray): ByteArray =
        appScopedMac(LIGHTNING_POLICY_KEY_ID, LIGHTNING_POLICY_MAC_DOMAIN + payload)

    private fun appScopedMac(aliasId: ByteArray, domainPayload: ByteArray): ByteArray {
        return try {
            try {
                kek.attemptMac(aliasId, domainPayload)
            } catch (missing: KekException) {
                if (missing.kind != KekException.Kind.NOT_FOUND) throw missing
                // Only NOT_FOUND may create the stable app-scoped key. Other failures fail closed.
                try {
                    kek.createAttemptMacKey(aliasId)
                } catch (createFailure: KekException) {
                    // A concurrent first use may have created it; accept only if the follow-up MAC succeeds.
                    try {
                        return kek.attemptMac(aliasId, domainPayload)
                    } catch (_: Exception) {
                        throw createFailure
                    }
                }
                kek.attemptMac(aliasId, domainPayload)
            }
        } catch (e: KekException) {
            throw mapKek(e)
        }
    }

    // ------------------------------------------------------------------ sealing

    /** First wallet: creates a fresh KEK (new alias, never reusing one) and returns the encrypt ticket. */
    fun beginNewVault(mode: AuthMode): KekTicket {
        if (hasVault()) throw CustodyException(CustodyException.Reason.VAULT_EXISTS)
        val vaultId = rand(16); val aliasId = rand(16)
        try {
            kek.create(aliasId, mode)
            try {
                kek.createAttemptMacKey(aliasId)
            } catch (e: Exception) {
                runCatching { kek.delete(aliasId) }
                throw e
            }
            return KekTicket(kek.encryptor(aliasId), null, KekTicket.NewVault(vaultId, aliasId, mode))
        } catch (e: KekException) {
            throw mapKek(e)
        }
    }

    /** Abandons a ticket. A KEK created by [beginNewVault] that never sealed anything is deleted (nothing references it). */
    fun cancel(ticket: KekTicket) {
        val nv = ticket.newVault ?: return
        if (snapshot().vault?.aliasIdHex != hexOf(nv.aliasId)) {
            runCatching { kek.deleteAttemptMacKey(nv.aliasId) }
            runCatching { kek.delete(nv.aliasId) }
        }
    }

    /** Additional wallet into the existing vault; needs a [PinVerification] at [seal]. */
    fun beginSealExisting(): KekTicket {
        val v = snapshot().vault?.takeIf { hasVault() } ?: throw CustodyException(CustodyException.Reason.NO_VAULT)
        try {
            return KekTicket(kek.encryptor(hex(v.aliasIdHex)), null, null)
        } catch (e: KekException) {
            if (e.kind == KekException.Kind.INVALIDATED || e.kind == KekException.Kind.NOT_FOUND) quarantineAll()
            throw mapKek(e)
        }
    }

    /**
     * Seals one account of [material] into a new envelope. For a new vault pass [newPin] (6–12 ASCII digits);
     * otherwise pass [verification] from a just-opened wallet of this vault. Writes envelope then registry,
     * each atomically; a crash between them leaves an orphan envelope that no entry references (never a
     * dangling entry) — the startup sweep reclaims it (M-04).
     */
    fun seal(
        ticket: KekTicket, material: PendingMaterial, account: DiscoveredAccount, name: String,
        newPin: CharArray? = null, verification: PinVerification? = null, enableBiometric: Boolean = false,
    ): WalletInfo = synchronized(vaultLock) {
        val cleanName = validName(name)
        val snap = snapshot()
        val pub = material.publicKeyFor(account.profile, account.index)
        if (pub != account.address) throw CustodyException(CustodyException.Reason.BAD_ACCOUNT)
        if (account.index < 0) throw CustodyException(CustodyException.Reason.BAD_ACCOUNT)
        val active = snap.wallets.filter { it.state == WalletState.ACTIVE }
        if (active.any { it.publicKeyHex == hexOf(pub.toByteArray()) }) throw CustodyException(CustodyException.Reason.DUPLICATE_WALLET)
        val group = hexOf(material.groupFingerprint())

        val vault: VaultConfig
        val pinKey: SecretBytes
        val kdfParams: Argon2Params
        val salt: ByteArray
        val nv = ticket.newVault
        if (nv != null) {
            val pin = newPin ?: throw CustodyException(CustodyException.Reason.BAD_PIN_FORMAT)
            if (!Pin.isValid(pin)) throw CustodyException(CustodyException.Reason.BAD_PIN_FORMAT)
            if (Pin.isTrivial(pin)) throw CustodyException(CustodyException.Reason.WEAK_PIN)
            vault = VaultConfig(hexOf(nv.vaultId), hexOf(nv.aliasId), nv.mode.id, pin.size)
            salt = rand(16)
            kdfParams = Argon2Params.STRONG
            pinKey = Pin.encode(pin).use { EnvelopeCrypto.derivePinMaster(it, salt, kdfParams) }
        } else {
            val ver = verification ?: throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
            vault = snap.vault ?: throw CustodyException(CustodyException.Reason.NO_VAULT)
            salt = ver.pinSalt.copyOf()
            kdfParams = ver.kdfParams
            pinKey = ver.pinKey.copy()
            ver.close()
            // A PIN change supersedes earlier proofs (H-02): a verification whose salt no longer matches any
            // active envelope belongs to a retired PIN and must not seal a wallet under it. Unreadable
            // envelopes are skipped (fail closed below if none matches at all).
            val currentSalts = snap.wallets.filter { it.state == WalletState.ACTIVE }.mapNotNull { w ->
                runCatching { loadEnvelope(w).pinSalt() }.getOrNull()
            }
            if (currentSalts.none { it.contentEquals(salt) }) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        }
        val materialId = rand(16)
        val idHex = hexOf(materialId)
        val rnd = SealRandomnessV2(rand(32), rand(12), rand(12), rand(16))
        try {
            val env = material.copySecret().use { secret ->
                EnvelopeCrypto.sealV2(hex(vault.vaultIdHex), materialId, material.kind, account.profile.id, account.index,
                    pub.toByteArray(), kdfParams, salt, hex(vault.aliasIdHex), vault.authModeId, secret, pinKey, rnd, ticket.op)
            }
            val bytes = env.encode()
            atomic.write(envFile(idHex), bytes) { b ->
                val back = EnvelopeCodec.parse(b)
                check(back.version == LocalEnvelopeV2.VERSION)
                check(back.expectedPubkey().contentEquals(pub.toByteArray()))
                // Full read-back verification of the PIN + material layers (the KEK layer is checked by the tag at open).
            }
            val entry = WalletEntry(idHex, cleanName, material.kind, account.profile.id, account.index,
                hexOf(pub.toByteArray()), group, id.code, now(), WalletState.ACTIVE)
            registry.save(WalletRegistry.Snapshot(vault, snap.wallets.filter { nv == null || it.state != WalletState.ACTIVE } + entry))
            if (nv != null) { attempts.recordSuccess(); runCatching { bio?.disable() } } // a new vault never inherits old biometric records
            val b = bio
            if (nv != null && enableBiometric && b != null) runCatching { b.enable() }
            if (b != null && b.enabled()) runCatching { material.copySecret().use { b.write(materialId, env.header(), it) } }
            return entry.toInfo()
        } catch (e: KekException) {
            throw mapKek(e)
        } catch (e: CustodyException) {
            throw e
        } catch (e: Exception) {
            throw CustodyException(CustodyException.Reason.STORAGE)
        } finally {
            rnd.wipe(); pinKey.close()
        }
    }

    // ------------------------------------------------------------------ unlocking

    fun beginUnlock(walletId: String): KekTicket {
        // L-13: the init-time recovery is swallowed (runCatching) and never retried during the life of
        // the process. Retry it on every unlock attempt: a wallet whose upgrade was interrupted and
        // whose recovery failed at boot (e.g. a transient write failure) becomes readable again
        // without waiting for the next launch.
        runCatching { recoverInterruptedUpgrades() }
        val e = entry(walletId)
        if (e.state != WalletState.ACTIVE) throw CustodyException(CustodyException.Reason.QUARANTINED)
        val env = loadEnvelope(e)
        try {
            return KekTicket(kek.decryptor(env.aliasId(), env.hwIv()), walletId, null)
        } catch (x: KekException) {
            if (x.kind == KekException.Kind.INVALIDATED || x.kind == KekException.Kind.NOT_FOUND) quarantineAll()
            throw mapKek(x)
        }
    }

    /** Any active wallet — used to unlock the app and to verify the PIN before sealing another wallet. */
    fun beginUnlockAny(): KekTicket {
        val first = snapshot().wallets.firstOrNull { it.state == WalletState.ACTIVE } ?: throw CustodyException(CustodyException.Reason.NO_VAULT)
        return beginUnlock(first.walletIdHex)
    }

    /** L-05 recovery: recreate the vault-scoped PIN-attempt MAC key (lost Keystore entry). Never touches the KEK. */
    private fun recreateAttemptMacKey() {
        val vault = snapshot().vault ?: throw CustodyException(CustodyException.Reason.NO_VAULT)
        try { kek.createAttemptMacKey(hex(vault.aliasIdHex)) } catch (e: KekException) { throw mapKek(e) }
    }

    /**
     * Write-ahead attempt accounting, then hardware unwrap (already biometric-authorised if required),
     * Argon2id(PIN), DEK, material, pubkey check. Any cryptographic failure ⇒ [UnlockResult.Failed].
     *
     * A legacy (v1) envelope opens with its own recorded KDF cost and yields an upgrade ticket. A v2 envelope whose
     * previous-format copy is still on disk (upgrade not yet confirmed) either confirms it on success or, on any
     * failure, reverts to the old ciphertext for the next attempt (never a lock-out caused by the upgrade).
     *
     * Serialized on [vaultLock] like seal/migration/remove (L-15): two concurrent unlocks of an unconfirmed
     * wallet must not interleave confirmation and reversion and leave a session with a header diverging from
     * disk. The UI already serializes via launchOp; this is the provider-level guarantee for direct callers.
     */
    fun completeUnlock(ticket: KekTicket, pin: CharArray): UnlockResult = synchronized(vaultLock) {
        val walletId = ticket.walletId ?: throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        if (!Pin.isValid(pin)) throw CustodyException(CustodyException.Reason.BAD_PIN_FORMAT)
        val e = entry(walletId)
        val env = loadEnvelope(e)
        // The limiter is keyed by the vault's KEK alias: a KEK migration switches that key, so the gate
        // and the success reset run under vaultLock, never interleaved with the switch.
        // L-05: the vault-scoped attempt-MAC key can be lost (Keystore entry deleted/corrupted) while
        // the KEK survives; without it every PIN unlock fails permanently. Recreate the key once and
        // retry: the persisted attempt state still fails its MAC under the new key, so the limiter
        // answers with the maximum lockout instead of granting free guesses
        // (PinAttemptLimiter.current()). The KEK itself is never recreated.
        val gate = synchronized(vaultLock) {
            try { attempts.gate() } catch (_: Exception) {
                try { recreateAttemptMacKey() } catch (_: Exception) { throw CustodyException(CustodyException.Reason.STORAGE) }
                try { attempts.gate() } catch (_: Exception) { throw CustodyException(CustodyException.Reason.STORAGE) }
            }
        }
        if (gate is AttemptGate.LockedOut) return UnlockResult.LockedOut(gate.remainingMs)
        gate as AttemptGate.Allowed
        val failed = UnlockResult.Failed(gate.failuresIfWrong, (PinAttemptLimiter.FREE_ATTEMPTS - gate.failuresIfWrong).coerceAtLeast(0), gate.lockoutIfWrongMs)
        val dekPin = try {
            EnvelopeCrypto.unwrapHardware(env, ticket.op)
        } catch (x: KekException) {
            // M-06: a BAD_TAG on the hardware layer used to revert to the previous (weaker-KDF)
            // ciphertext unconditionally — even for a wrong PIN, and even when the damage was
            // inflicted by tampering. The revert now needs proof: only when this PIN actually
            // opens the previous copy is the v2 file the damaged side. Otherwise the v2 file
            // stays untouched (a genuine corruption is still recovered at the next launch by
            // recoverInterruptedUpgrades, which restores an unreadable active file).
            if (x.kind == KekException.Kind.BAD_TAG) {
                if (pinOpensPreviousCopy(walletId, env, ticket.op.requiresUserAuth, pin)) revertUnconfirmedUpgrade(walletId, env)
                return failed
            }
            if (x.kind == KekException.Kind.INVALIDATED || x.kind == KekException.Kind.NOT_FOUND) quarantineAll()
            throw mapKek(x) // auth missing / keystore error: not a PIN failure — the counted attempt stays (fail closed)
        }
        try {
            // The envelope's own KDF cost (header for v2, recorded profile for v1) derives the Argon2id master key.
            val unlockMaster = Pin.encode(pin).use { EnvelopeCrypto.deriveMasterFor(env, it) }
            val material = try {
                EnvelopeCrypto.openWithPinKey(env, dekPin, unlockMaster)
            } catch (_: EnvelopeAuthException) {
                unlockMaster.close()
                // A wrong PIN is indistinguishable from a damaged PIN layer unless the previous copy accepts this PIN.
                if (pinOpensPreviousCopy(walletId, env, ticket.op.requiresUserAuth, pin) ||
                    pinOpensPreviousKekCopy(walletId, env, pin)
                ) revertUnconfirmedUpgrade(walletId, env)
                return failed
            }
            try {
                synchronized(vaultLock) { attempts.recordSuccess() }
            } catch (_: Exception) {
                material.close()
                unlockMaster.close()
                throw CustodyException(CustodyException.Reason.STORAGE)
            }
            // The session always carries a master at the current write cost, so a newly sealed wallet is written
            // in the current format even when this envelope is a legacy one.
            val sessionMaster = try {
                if (env.kdfParams == Argon2Params.STRONG) unlockMaster
                else Pin.encode(pin).use { EnvelopeCrypto.derivePinMaster(it, env.pinSalt(), Argon2Params.STRONG) }
            } catch (x: Exception) {
                material.close()
                throw x
            } finally {
                if (env.kdfParams != Argon2Params.STRONG) unlockMaster.close()
            }
            // The full path (hardware layer, PIN layer, seed layer, public key) just succeeded on a v2 file:
            // the previous-format copy has served its purpose.
            if (env.version == LocalEnvelopeV2.VERSION) confirmUpgrade(walletId)
            bio?.let { b -> runCatching { b.notePin(); if (b.enabled() && !b.has(walletId)) b.write(env.materialId(), env.header(), material) } }
            val session = UnlockedWallet(e.toInfo(), material, sessionMaster, env.pinSalt(), env.header(), Argon2Params.STRONG)
            val migration = if (env.isCurrent || upgradeBlocked()) null else {
                var copiedMaster: SecretBytes? = null
                var copiedMaterial: SecretBytes? = null
                try {
                    copiedMaster = sessionMaster.copy()
                    copiedMaterial = material.copy()
                    val migrationOp = kek.encryptor(env.aliasId())
                    KdfMigrationTicket(walletId, env.encode(), env, copiedMaterial, copiedMaster, migrationOp)
                        .also { copiedMaster = null; copiedMaterial = null }
                } catch (_: Exception) {
                    copiedMaster?.close(); copiedMaterial?.close()
                    null // The PIN unlock remains valid; a failed optional upgrade is retried next time.
                }
            }
            return UnlockResult.Success(session, migration)
        } finally {
            dekPin.wipe()
        }
    }

    /**
     * Upgrade one legacy LWLE v1 envelope to v2 after the PIN has already been verified (ADR 0024).
     * Order of durable steps (a crash between any two leaves a readable vault; see [recoverInterruptedUpgrades]):
     *  1. the complete v2 envelope is built and software-verified in memory (PIN layer, seed layer, public key);
     *  2. the previous ciphertext is saved next to it (`<id>.lwle.prev`), atomically;
     *  3. the v2 file replaces the active file (temp → fsync → read-back → validate → atomic rename);
     *  4. if the hardware layer needs no user authentication it is verified immediately and the old copy is
     *     discarded; otherwise the old copy stays until the next successful PIN unlock proves the whole path
     *     (a real Keystore authorization cannot be spent twice without a second prompt).
     * Failure or cancellation is non-destructive; the next PIN unlock retries.
     */
    fun completeKdfMigration(ticket: KdfMigrationTicket, session: UnlockedWallet): Boolean {
        try {
            if (session.info.id != ticket.walletId || !session.viaPin) return false
            synchronized(vaultLock) {
                val current = entry(ticket.walletId)
                if (current.state != WalletState.ACTIVE) return false
                val target = envFile(ticket.walletId)
                if (!target.isFile || !target.readBytes().contentEquals(ticket.originalEnvelope)) return false
                val old = ticket.envelope

                val upgraded = EnvelopeCrypto.upgradeToV2(old, ticket.material, ticket.master, ticket.op, random)
                val bytes = upgraded.encode()
                val prev = prevFile(ticket.walletId)
                atomic.write(prev, ticket.originalEnvelope) { b ->
                    check(EnvelopeCodec.parse(b).materialId().contentEquals(old.materialId()))
                }
                upgradeHook(UpgradeStep.PREVIOUS_SAVED)
                atomic.write(target, bytes) { readBack ->
                    val parsed = EnvelopeCodec.parse(readBack)
                    check(parsed.version == LocalEnvelopeV2.VERSION)
                    check(parsed.materialId().contentEquals(old.materialId()))
                    check(parsed.expectedPubkey().contentEquals(old.expectedPubkey()))
                    check(parsed.aliasId().contentEquals(old.aliasId()))
                    check(parsed.vaultId().contentEquals(old.vaultId()))
                    check(parsed.authMode == old.authMode)
                    check(parsed.header().contentEquals(upgraded.header()))
                }
                upgradeHook(UpgradeStep.PROMOTED)
                session.replaceHeader(upgraded.header())
                // A biometric view record is bound to the envelope header: recreate it for the new AAD; if that
                // optional write fails the wallet remains usable by PIN.
                bio?.let { b -> runCatching { if (b.enabled()) b.write(hex(ticket.walletId), upgraded.header(), ticket.material) } }
                if (!ticket.needsUserAuth) {
                    // No second authorization needed: prove the hardware layer now, then drop the old copy.
                    // M-11: a Keystore failure is not proof the new envelope is bad. Only a BAD_TAG (or a
                    // PIN-layer failure) proves it; any other Keystore error (UNAVAILABLE / AUTH_REQUIRED /
                    // NOT_FOUND / INVALIDATED) is transient or environmental, so the v2 file and its previous
                    // copy stay untouched for the next PIN unlock to retry — reverting here would burn a
                    // strike (M-01) and destroy the fallback for a defect that was never in the envelope.
                    // The session header was already replaced with the v2 header above, and the disk is v2,
                    // so the transient path keeps them consistent by doing nothing.
                    val proven = try {
                        val op = kek.decryptor(upgraded.aliasId(), upgraded.hwIv())
                        val dekPin = EnvelopeCrypto.unwrapHardware(upgraded, op)
                        try { EnvelopeCrypto.openWithPinKey(upgraded, dekPin, ticket.master).use { m ->
                            m.withBytes { got -> ticket.material.withBytes { want -> java.security.MessageDigest.isEqual(got, want) } }
                        } } finally { dekPin.wipe() }
                    } catch (e: KekException) {
                        if (e.kind != KekException.Kind.BAD_TAG) return false
                        false
                    } catch (_: EnvelopeAuthException) {
                        false
                    }
                    upgradeHook(UpgradeStep.HARDWARE_VERIFIED)
                    if (proven) confirmUpgrade(ticket.walletId)
                    else {
                        // M-11: only claim the old header when the revert actually happened. If the revert
                        // failed the disk is still v2, so the session must stay v2 too — never a session
                        // alleging a header the disk does not have.
                        if (revertToPrevious(ticket.walletId)) session.replaceHeader(old.header())
                        return false
                    }
                }
            }
            return true
        } catch (_: Exception) {
            return false
        } finally {
            ticket.close()
        }
    }

    // ------------------------------------------------------------------ KEK migration (H-01)

    /**
     * Whether this vault can be migrated from the legacy `PIN_ONLY` KEK to a per-use
     * `PIN_AND_BIOMETRIC` KEK right now. False when the vault is already migrated, when any active
     * envelope is still v1 (run the KDF upgrade first — a v1 PIN layer needs the PIN at its own cost,
     * which a session master cannot provide), when the envelopes disagree on the PIN salt, when an
     * upgrade copy is still pending confirmation, or after repeated reverts paused the migration.
     * Never throws; the UI offers the migration only when this is true and the device has biometrics.
     */
    fun kekMigrationAvailable(): Boolean = runCatching {
        if (!hasVault() || vaultAuthMode() != AuthMode.PIN_ONLY || legacyKdfWalletCount() != 0) return false
        if (kekMigrationBlocked()) return false
        if (envDir.listFiles { f -> f.name.endsWith(".lwle.prev") }?.isNotEmpty() == true) return false
        val salts = snapshot().wallets.filter { it.state == WalletState.ACTIVE }
            .map { hexOf(loadEnvelope(it).pinSalt()) }.toSet()
        if (salts.size != 1) return false
        snapshot().wallets.filter { it.state == WalletState.ACTIVE }
            .all { loadEnvelope(it).kdfParams == Argon2Params.STRONG }
    }.getOrDefault(false)

    /**
     * Starts a KEK migration from a session opened with the PIN just now. Creates the new
     * `PIN_AND_BIOMETRIC` KEK (fresh random alias, never reused) and one encryptor per active wallet;
     * the UI authorises each cipher with its own BiometricPrompt and then calls [completeKekMigration].
     * Returns null when the vault cannot migrate right now (see [kekMigrationAvailable]); throws only
     * when the Keystore cannot create the new key, in which case nothing was created and the old vault
     * is untouched. Cancel with [cancelKekMigration]: the new key is deleted and the old vault is
     * exactly as it was.
     */
    fun beginKekMigration(session: UnlockedWallet): KekMigrationTicket? {
        if (!session.viaPin) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        if (!kekMigrationAvailable()) return null
        val snap = snapshot()
        val vault = snap.vault ?: return null
        val active = snap.wallets.filter { it.state == WalletState.ACTIVE }
        val (originals, envelopes) = try {
            active.map { envFile(it.walletIdHex).readBytes() } to active.map { loadEnvelope(it) }
        } catch (e: CustodyException) {
            throw e
        } catch (_: Exception) {
            throw CustodyException(CustodyException.Reason.STORAGE)
        }
        val newAliasId = rand(16)
        try {
            kek.create(newAliasId, AuthMode.PIN_AND_BIOMETRIC)
            try {
                kek.createAttemptMacKey(newAliasId)
            } catch (e: Exception) {
                runCatching { kek.delete(newAliasId) }
                throw e
            }
            val ops = try {
                active.map { kek.encryptor(newAliasId) }
            } catch (e: Exception) {
                runCatching { kek.deleteAttemptMacKey(newAliasId) }
                runCatching { kek.delete(newAliasId) }
                throw e
            }
            return KekMigrationTicket(hex(vault.aliasIdHex), newAliasId, active.map { it.walletIdHex },
                originals, envelopes, ops)
        } catch (e: KekException) {
            throw mapKek(e)
        }
    }

    // ------------------------------------------------------------------ PIN change + KEK rotation (H-02)

    /**
     * Begins a PIN change from a session opened with the current PIN (proof of knowledge; a biometric
     * session cannot vouch for the PIN). Validates the new PIN (format, triviality, differs from the
     * current one — checked by deriving the current-salt master for the new PIN and comparing it with
     * the session master in constant time) and derives the new salt + master. The caller then authorizes
     * one wallet ticket per wallet ([beginPinChangeWallet]), commits with [finishPinChange], or abandons
     * with [cancelPinChange]. The KEK, auth mode and KEK generation do not change; every envelope is
     * re-sealed under the new salt/master. A wallet whose envelope is still legacy v1 refuses the change
     * (migrate it first); see [RESEAL_NOT_POSSIBLE].
     */
    fun beginPinChange(session: UnlockedWallet, newPin: CharArray): PinChangeTicket {
        if (!session.viaPin) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        if (!Pin.isValid(newPin)) throw CustodyException(CustodyException.Reason.BAD_PIN_FORMAT)
        if (Pin.isTrivial(newPin)) throw CustodyException(CustodyException.Reason.WEAK_PIN)
        var oldMaster: SecretBytes? = null
        var newMaster: SecretBytes? = null
        try {
            val verification = session.pinVerification()
            try {
                oldMaster = verification.pinKey.copy()
                val oldSalt = verification.pinSalt.copyOf()
                val same = Pin.encode(newPin).use { enc ->
                    EnvelopeCrypto.derivePinMaster(enc, oldSalt, Argon2Params.STRONG).use { candidate ->
                        oldMaster!!.withBytes { a -> candidate.withBytes { b -> java.security.MessageDigest.isEqual(a, b) } }
                    }
                }
                if (same) throw CustodyException(CustodyException.Reason.SAME_PIN)
                val newSalt = rand(16)
                newMaster = Pin.encode(newPin).use { EnvelopeCrypto.derivePinMaster(it, newSalt, Argon2Params.STRONG) }
                val ids = synchronized(vaultLock) {
                    if (!hasVault()) throw CustodyException(CustodyException.Reason.NO_VAULT)
                    val envs = activeEnvelopes()
                    if (envs.any { it.second !is LocalEnvelopeV2 }) throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE)
                    envs.map { it.first.walletIdHex }
                }
                val ticket = PinChangeTicket(ids, oldSalt, oldMaster!!, newSalt, newMaster!!, newPin.size)
                oldMaster = null; newMaster = null
                return ticket
            } finally {
                verification.close()
            }
        } catch (e: CustodyException) {
            oldMaster?.close(); newMaster?.close()
            throw e
        } catch (e: KekException) {
            oldMaster?.close(); newMaster?.close()
            throw mapKek(e)
        } catch (e: Exception) {
            oldMaster?.close(); newMaster?.close()
            throw CustodyException(CustodyException.Reason.STORAGE)
        }
    }

    /** One wallet's KEK operations for a PIN change (same KEK for unwrap and re-wrap). See [PinChangeWalletTicket]. */
    fun beginPinChangeWallet(ticket: PinChangeTicket, walletId: String): PinChangeWalletTicket {
        if (walletId !in ticket.walletIds) throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        val env = parseEnvelopeFile(walletId)
        try {
            val decryptOp = kek.decryptor(env.aliasId(), env.hwIv())
            val encryptOp = kek.encryptor(env.aliasId())
            return PinChangeWalletTicket(ticket, walletId, decryptOp, encryptOp)
        } catch (e: KekException) {
            throw mapKek(e)
        }
    }

    /** Abandons a migration ticket. The new KEK (and its attempt-MAC key) are deleted; the old vault is untouched. */
    fun cancelKekMigration(ticket: KekMigrationTicket) {
        try {
            ticket.close()
        } finally {
            if (!ticket.committed) {
                runCatching { kek.deleteAttemptMacKey(ticket.newAliasId) }
                runCatching { kek.delete(ticket.newAliasId) }
            }
        }
    }

    /**
     * Re-seals one wallet under the new PIN. Returns true when the wallet now (or already) carries the new
     * salt; false when it cannot be re-sealed from this ticket (wrong salt/alias/generation, legacy or
     * damaged envelope, KEK or PIN-layer failure) — the vault is left untouched for that wallet and the
     * caller may retry it, finish the others, or cancel. [session] is the initiating session, if it belongs
     * to this wallet: its header is updated to the new envelope (its PIN proof is stale afterwards — the
     * caller must close it once the change commits; [seal] refuses verifications from a retired PIN).
     */
    fun completePinChangeWallet(ticket: PinChangeWalletTicket, session: UnlockedWallet? = null): Boolean {
        val plan = ticket.plan
        return synchronized(vaultLock) {
            val vault = snapshot().vault ?: return false
            val gen = currentGeneration() ?: return false
            resealWallet(
                walletId = ticket.walletId,
                oldSalt = plan.oldSalt, oldMaster = plan.oldMaster,
                newSalt = plan.newSalt, newMaster = plan.newMaster,
                oldAlias = hex(vault.aliasIdHex), newAlias = hex(vault.aliasIdHex),
                oldGen = gen, newGen = gen,
                decryptOp = ticket.decryptOp, encryptOp = ticket.encryptOp, session = session,
            )
        }
    }

    /**
     * Commits a PIN change once every wallet carries the new salt: records the new PIN length in the
     * registry. Returns false (without committing) when any wallet is still on the old salt, was added or
     * removed mid-change, or cannot be read. Consumes (closes) the ticket either way.
     */
    fun finishPinChange(ticket: PinChangeTicket): Boolean {
        try {
            synchronized(vaultLock) {
                val snap = snapshot()
                val vault = snap.vault ?: return false
                val envs = activeEnvelopes()
                if (envs.size != ticket.walletIds.size) return false
                if (envs.any { it.second !is LocalEnvelopeV2 || !it.second.pinSalt().contentEquals(ticket.newSalt) }) return false
                registry.save(snap.copy(vault = vault.copy(pinLength = ticket.newPinLength)))
                // The re-seals were hardware-proven at complete time in a PIN_ONLY vault, so the previous
                // copies have served their purpose; in a biometric vault they stay until the next unlock
                // proves the new hardware layer (the existing KDF-migration discipline).
                if (vault.authModeId == AuthMode.PIN_ONLY.id) {
                    for (id in ticket.walletIds) confirmUpgrade(id)
                }
                return true
            }
        } catch (_: Exception) {
            return false
        } finally {
            ticket.close()
        }
    }

    /**
     * Abandons a PIN change: every wallet already re-sealed is restored from its previous copy (the old
     * PIN keeps working everywhere). Returns false when a wallet cannot be restored — the vault is then in
     * a mixed state (each wallet opens with its own PIN) and the change must be re-run from a wallet still
     * on the old PIN. Consumes (closes) the ticket either way.
     */
    fun cancelPinChange(ticket: PinChangeTicket): Boolean {
        try {
            synchronized(vaultLock) {
                // A PIN change never moves the KEK alias, so the sealed and old aliases are both the vault alias.
                val alias = snapshot().vault?.aliasIdHex?.let { hex(it) } ?: return false
                var ok = true
                for (id in ticket.walletIds) {
                    if (!rollbackReseal(id, ticket.newSalt, ticket.oldSalt, alias, alias)) ok = false
                }
                return ok
            }
        } catch (_: Exception) {
            return false
        } finally {
            ticket.close()
        }
    }

    /**
     * Begins a KEK rotation from a session opened with the current PIN. Creates the new KEK (same auth
     * mode, fresh random alias) and its attempt-MAC key, then durably records the intent in
     * `envelopes/kek-rotation.pending` before any envelope moves. The caller then authorizes one wallet
     * ticket per wallet ([beginKekRotationWallet]) and commits with [finishKekRotation], or abandons with
     * [cancelKekRotation]. A crash at any point is settled at the next start by [recoverInterruptedUpgrades].
     * Refuses when a legacy v1 envelope is present, envelopes disagree on alias/generation, the generation
     * is already at [LocalEnvelopeV2.MAX_KEK_GENERATION] (one rotation per vault lifetime until a future
     * format revision raises the cap), or another rotation is already in progress.
     */
    fun beginKekRotation(session: UnlockedWallet): KekRotationTicket {
        if (!session.viaPin) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        var master: SecretBytes? = null
        try {
            val verification = session.pinVerification()
            try {
                master = verification.pinKey.copy()
                val pinSalt = verification.pinSalt.copyOf()
                synchronized(vaultLock) {
                    val vault = snapshot().vault ?: throw CustodyException(CustodyException.Reason.NO_VAULT)
                    if (rotationPendingFile().isFile) throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE)
                    val envs = activeEnvelopes()
                    if (envs.isEmpty()) throw CustodyException(CustodyException.Reason.NO_VAULT)
                    val v2s = envs.map { it.second as? LocalEnvelopeV2 ?: throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE) }
                    if (v2s.map { hexOf(it.aliasId()) }.toSet() != setOf(vault.aliasIdHex)) throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE)
                    val gen = v2s.map { it.kekGeneration }.toSet().singleOrNull()
                        ?: throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE)
                    if (gen >= LocalEnvelopeV2.MAX_KEK_GENERATION) throw CustodyException(CustodyException.Reason.RESEAL_NOT_POSSIBLE)
                    val newGen = gen + 1
                    val oldAlias = hex(vault.aliasIdHex)
                    val newAlias = rand(16)
                    try {
                        kek.create(newAlias, AuthMode.ofId(vault.authModeId) ?: throw CustodyException(CustodyException.Reason.CORRUPTED))
                        try {
                            kek.createAttemptMacKey(newAlias)
                        } catch (e: Exception) {
                            runCatching { kek.delete(newAlias) }
                            throw e
                        }
                        try {
                            writeRotationPending(oldAlias, newAlias, newGen)
                        } catch (e: Exception) {
                            runCatching { kek.deleteAttemptMacKey(newAlias) }
                            runCatching { kek.delete(newAlias) }
                            throw CustodyException(CustodyException.Reason.STORAGE)
                        }
                    } catch (e: KekException) {
                        throw mapKek(e)
                    }
                    val ticket = KekRotationTicket(envs.map { it.first.walletIdHex }, oldAlias, newAlias, newGen, master!!, pinSalt)
                    master = null
                    return ticket
                }
            } finally {
                verification.close()
            }
        } catch (e: CustodyException) {
            master?.close()
            throw e
        } catch (e: KekException) {
            master?.close()
            throw mapKek(e)
        } catch (e: Exception) {
            master?.close()
            throw CustodyException(CustodyException.Reason.STORAGE)
        }
    }

    /** One wallet's KEK operations for a rotation: decryptor on the old KEK, encryptor on the new KEK. */
    fun beginKekRotationWallet(ticket: KekRotationTicket, walletId: String): KekRotationWalletTicket {
        if (walletId !in ticket.walletIds) throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        val env = parseEnvelopeFile(walletId)
        try {
            val decryptOp = kek.decryptor(ticket.oldAlias, env.hwIv())
            val encryptOp = kek.encryptor(ticket.newAlias)
            return KekRotationWalletTicket(ticket, walletId, decryptOp, encryptOp)
        } catch (e: KekException) {
            throw mapKek(e)
        }
    }

    /** Re-wraps one wallet's DEK under the new KEK. Same idempotent true/false contract as [completePinChangeWallet]. */
    fun completeKekRotationWallet(ticket: KekRotationWalletTicket, session: UnlockedWallet? = null): Boolean {
        val plan = ticket.plan
        return synchronized(vaultLock) {
            resealWallet(
                walletId = ticket.walletId,
                oldSalt = plan.pinSalt, oldMaster = plan.master,
                newSalt = plan.pinSalt, newMaster = plan.master,
                oldAlias = plan.oldAlias, newAlias = plan.newAlias,
                oldGen = plan.newGen - 1, newGen = plan.newGen,
                decryptOp = ticket.decryptOp, encryptOp = ticket.encryptOp, session = session,
            )
        }
    }

    /**
     * Completes a KEK migration: re-seals every active envelope under the new KEK (fresh DEK, nonces and
     * wrap salt per envelope; new alias + `PIN_AND_BIOMETRIC` in the header) and commits the vault to the
     * new alias. The KEK generation of each envelope is preserved (pass-through): a gen-2
     * vault stays gen-2, so the one-rotation cap is not reset. Order of durable steps (a crash between any two leaves a readable vault):
     *  1. every new envelope is built and software-verified in memory — any envelope the PIN cannot open
     *     aborts the whole migration before a single byte is written;
     *  2. the previous ciphertext of each wallet is saved next to it (`<id>.lwle.prev`), atomically;
     *  3. the new files replace the active files (same atomic write + read-back validation);
     *  4. the registry is committed to the new alias and `PIN_AND_BIOMETRIC` — this is the commit point;
     *  5. the PIN-attempt counter is re-keyed to the new alias (exported under the old HMAC key before
     *     the commit, imported under the new one after it, both under [vaultLock] so no unlock can
     *     observe a counter MACed with the other key);
     *  6. biometric view records are rebound to the new headers (best effort; the PIN still works).
     * The old KEK is NOT deleted here: the previous copies stay until one successful unlock per wallet
     * proves the new hardware path ([confirmUpgrade] deletes the old key when the last copy is confirmed).
     * Any failure reverts the whole vault to the old KEK (previous copies + old registry) and returns
     * false; the next PIN unlock retries. The session header follows the wallet it belongs to.
     */
    fun completeKekMigration(ticket: KekMigrationTicket, session: UnlockedWallet): Boolean {
        // No finally-based key deletion here: a Crash (Error) simulates process death, and a real
        // death runs no cleanup at all — deleting the new KEK on that path would orphan a vault
        // whose registry was already committed to it. Cleanup runs only on normal control flow.
        val completed: Boolean = try {
            synchronized(vaultLock) {
                if (!session.viaPin) return@synchronized false
                val snap = snapshot()
                val vault = snap.vault ?: return@synchronized false
                if (vault.aliasIdHex != hexOf(ticket.oldAliasId) || vault.authModeId != AuthMode.PIN_ONLY.id) return@synchronized false
                val active = snap.wallets.filter { it.state == WalletState.ACTIVE }
                if (active.map { it.walletIdHex } != ticket.walletIds) return@synchronized false
                for ((id, orig) in ticket.walletIds.zip(ticket.originalEnvelopes)) {
                    val f = envFile(id)
                    if (!f.isFile || !f.readBytes().contentEquals(orig)) return@synchronized false
                }
                val verification = session.pinVerification()
                val materials = mutableListOf<SecretBytes>()
                try {
                    // Export the attempt counter under the OLD key before the registry switches keys.
                    val savedAttempts = runCatching { attempts.exportState() }.getOrNull()
                    val rebuilt = active.mapIndexed { i, e ->
                        val old = ticket.envelopes[i] as? LocalEnvelopeV2 ?: return@synchronized false
                        if (!old.pinSalt().contentEquals(verification.pinSalt)) return@synchronized false
                        // The old KEK needs no per-use auth: unwrap every dek_pin and prove the PIN opens
                        // each envelope before writing anything.
                        val dekPin = EnvelopeCrypto.unwrapHardware(old, kek.decryptor(old.aliasId(), old.hwIv()))
                        try {
                            val material = EnvelopeCrypto.openWithPinKey(old, dekPin, verification.pinKey)
                            materials += material
                            // Pass-through of the KEK generation (validator v1 fix): a gen-2 vault
                            // must stay gen-2 — sealing it back to 0x01 would reset the
                            // one-rotation cap. migrateKek takes the generation as a parameter
                            // (see EnvelopeCrypto.migrateKek); the check below fails the migration
                            // before anything is written if it ever comes back changed.
                            val env = EnvelopeCrypto.migrateKek(old, material, verification.pinKey, ticket.ops[i], ticket.newAliasId, random, kekGen = old.kekGeneration)
                            check(env.kekGeneration == old.kekGeneration) { "KEK generation changed by migration" }
                            e.walletIdHex to env
                        } finally {
                            dekPin.wipe()
                        }
                    }
                    for ((id, orig) in ticket.walletIds.zip(ticket.originalEnvelopes)) {
                        atomic.write(prevFile(id), orig) { b ->
                            check(EnvelopeCodec.parse(b).materialId().contentEquals(hex(id)))
                        }
                    }
                    kekMigrationHook(KekMigrationStep.PREVIOUS_SAVED)
                    for ((id, env) in rebuilt) {
                        atomic.write(envFile(id), env.encode()) { readBack ->
                            val parsed = EnvelopeCodec.parse(readBack)
                            check(parsed.version == LocalEnvelopeV2.VERSION)
                            check(parsed.materialId().contentEquals(hex(id)))
                            check(parsed.expectedPubkey().contentEquals(env.expectedPubkey()))
                            check(parsed.aliasId().contentEquals(ticket.newAliasId))
                            check(parsed.vaultId().contentEquals(env.vaultId()))
                            check(parsed.authMode == LocalEnvelope.AUTH_PIN_BIOMETRIC)
                            check(parsed.header().contentEquals(env.header()))
                        }
                    }
                    kekMigrationHook(KekMigrationStep.PROMOTED)
                    registry.save(WalletRegistry.Snapshot(
                        vault.copy(aliasIdHex = hexOf(ticket.newAliasId), authModeId = AuthMode.PIN_AND_BIOMETRIC.id),
                        snap.wallets,
                    ))
                    kekMigrationHook(KekMigrationStep.REGISTRY_COMMITTED)
                    val fresh = savedAttempts ?: PinAttemptLimiter.State(0, 0, 0, clock.bootCount())
                    attempts.importState(fresh)
                    bio?.let { b ->
                        if (b.enabled()) rebuilt.forEachIndexed { i, (id, env) ->
                            runCatching { b.write(id, env.header(), materials[i]) }
                        }
                    }
                    rebuilt.firstOrNull { it.first == session.info.id }?.let { session.replaceHeader(it.second.header()) }
                    ticket.committed = true
                    true
                } catch (_: Exception) {
                    runCatching { revertKekMigration(ticket.oldAliasId, ticket.newAliasId) }
                    false
                } finally {
                    materials.forEach { runCatching { it.close() } }
                    verification.close()
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!ticket.committed) {
            runCatching { kek.deleteAttemptMacKey(ticket.newAliasId) }
            runCatching { kek.delete(ticket.newAliasId) }
        }
        ticket.close()
        return completed
    }

    /**
     * Vault-wide revert of a KEK migration: every previous copy is restored, the registry goes back to
     * the old alias and the auth mode the restored envelopes carry, the attempt counter is re-keyed back,
     * and the new KEK is deleted. Works both before the commit (registry untouched — only files and keys
     * are undone) and after it. Best effort throughout; [recoverInterruptedUpgrades] re-applies the same
     * rule at startup for anything a crash left behind.
     * The auth mode is read from the restored envelopes, never assumed (validator v1 fix): after a KEK
     * rotation in a biometric vault, a damaged envelope must not rewrite the registry to `PIN_ONLY`
     * while the envelopes and the KEK stay biometric — that bricks the vault until a phrase restore.
     * When the envelopes disagree on the mode (or cannot be read) the registry keeps its current mode.
     * The limiter re-key follows the KEK-rotation pattern (validator v1 fix): the state is captured
     * before the registry moves and imported in its own step afterwards; if the import fails the
     * registry move is rolled back and the new keys are kept, so the counter is never silently lost
     * between the two writes.
     */
    private fun revertKekMigration(oldAliasId: ByteArray, newAliasId: ByteArray) {
        val snap = runCatching { snapshot() }.getOrNull() ?: return
        val committed = snap.vault?.aliasIdHex == hexOf(newAliasId)
        // Capture the limiter state before the registry moves: after the move the state is MACed
        // under a key the old alias cannot verify.
        val savedAttempts = if (committed) runCatching { attempts.exportState() }.getOrNull() else null
        var revertedAnything = committed
        // The auth mode comes from the envelopes being restored, not from an assumption about the
        // migration: a rotation in a biometric vault reverts to biometric, a migration to PIN_ONLY.
        val restoredModes = mutableSetOf<Int>()
        envDir.listFiles { f -> f.name.endsWith(".lwle.prev") }?.forEach { prev ->
            val id = prev.name.removeSuffix(".lwle.prev")
            runCatching { EnvelopeCodec.parse(prev.readBytes()).authMode }.getOrNull()?.let { restoredModes += it }
            runCatching { if (revertToPrevious(id, countRevert = false)) revertedAnything = true }
        }
        // True while the registry still names the new KEK: only then must the new keys be kept
        // (an import failure rolls the registry back to the new alias, so the new keys stay live).
        var registryOnNewAlias = committed
        if (committed) {
            val vault = snap.vault ?: return
            val restoredMode = restoredModes.singleOrNull() ?: vault.authModeId
            val moved = runCatching {
                registry.save(WalletRegistry.Snapshot(
                    vault.copy(aliasIdHex = hexOf(oldAliasId), authModeId = restoredMode), snap.wallets))
            }.isSuccess
            if (moved) {
                registryOnNewAlias = false
                if (savedAttempts != null) {
                    runCatching { attempts.importState(savedAttempts) }.onFailure {
                        runCatching {
                            registry.save(WalletRegistry.Snapshot(
                                vault.copy(aliasIdHex = hexOf(newAliasId), authModeId = vault.authModeId), snap.wallets))
                        }.onSuccess { registryOnNewAlias = true }
                    }
                }
            }
        }
        if (!registryOnNewAlias) {
            runCatching { kek.deleteAttemptMacKey(newAliasId) }
            runCatching { kek.delete(newAliasId) }
        }
        // Only an actual rollback counts towards the pause: a failure before any durable step
        // (e.g. an expired biometric authorisation) must not silence the offer.
        if (revertedAnything) noteKekRevert()
    }

    /** Migrations are paused after repeated reverts so a defect can never turn into a prompt loop. */
    private fun kekMigrationBlocked(): Boolean = runCatching {
        val f = kekBlockFile()
        f.isFile && (f.readText().trim().toIntOrNull() ?: MAX_REVERTS) >= MAX_REVERTS
    }.getOrDefault(true)

    private fun noteKekRevert() {
        runCatching {
            val f = kekBlockFile()
            val n = (if (f.isFile) f.readText().trim().toIntOrNull() ?: MAX_REVERTS else 0) + 1
            atomic.write(f, n.toString().toByteArray(Charsets.US_ASCII)) { }
        }
    }

    private fun kekBlockFile() = File(envDir, "kek-migration.blocked")

    /**
     * Commits a KEK rotation once every wallet carries the new alias and generation: moves the registry to
     * the new alias, carries the PIN-attempt limiter state across to the new attempt-MAC key (its HMAC key
     * is bound to the alias — without the carry-over the next unlock would see both copies undecodable and
     * fail closed with the maximum 24 h lockout), removes the pending intent and deletes the old KEK and
     * its attempt-MAC key. Returns false (without committing) when any wallet is still on the old KEK.
     * Consumes (closes) the ticket either way. If the limiter re-key fails after the registry moved, the
     * registry is restored and the rotation is left uncommitted for recovery to settle.
     */
    fun finishKekRotation(ticket: KekRotationTicket): Boolean {
        try {
            synchronized(vaultLock) {
                val snap = snapshot()
                val vault = snap.vault ?: return false
                val envs = activeEnvelopes()
                if (envs.size != ticket.walletIds.size) return false
                if (envs.any {
                    val v2 = it.second as? LocalEnvelopeV2 ?: return false
                    !v2.aliasId().contentEquals(ticket.newAlias) || v2.kekGeneration != ticket.newGen
                }) return false
                // The limiter state is MAC'd under the old alias's key: capture it before the registry moves.
                val limiterState = attempts.readableState()
                registry.save(snap.copy(vault = vault.copy(aliasIdHex = hexOf(ticket.newAlias))))
                try {
                    if (limiterState != null) attempts.persistState(limiterState)
                } catch (_: Exception) {
                    runCatching { registry.save(snap.copy(vault = vault)) }
                    return false
                }
                runCatching { rotationPendingFile().delete() }
                runCatching { kek.delete(ticket.oldAlias) }
                runCatching { kek.deleteAttemptMacKey(ticket.oldAlias) }
                if (vault.authModeId == AuthMode.PIN_ONLY.id) {
                    for (id in ticket.walletIds) confirmUpgrade(id)
                }
                return true
            }
        } catch (_: Exception) {
            return false
        } finally {
            ticket.close()
        }
    }

    /**
     * Abandons a KEK rotation: every wallet already re-wrapped is restored from its previous copy, the
     * pending intent is removed and the new KEK and its attempt-MAC key are deleted. Same mixed-state
     * caveat as [cancelPinChange] when a wallet cannot be restored. Consumes (closes) the ticket either way.
     */
    fun cancelKekRotation(ticket: KekRotationTicket): Boolean {
        try {
            synchronized(vaultLock) {
                var ok = true
                for (id in ticket.walletIds) {
                    if (!rollbackReseal(id, ticket.pinSalt, ticket.pinSalt, ticket.newAlias, ticket.oldAlias)) ok = false
                }
                runCatching { rotationPendingFile().delete() }
                runCatching { kek.delete(ticket.newAlias) }
                runCatching { kek.deleteAttemptMacKey(ticket.newAlias) }
                return ok
            }
        } catch (_: Exception) {
            return false
        } finally {
            ticket.close()
        }
    }

    /**
     * The shared re-seal engine behind PIN change and KEK rotation. The caller must hold [vaultLock].
     * Opens one wallet with the old parameters (KEK unwrap + PIN layer + public-key check), then seals it
     * afresh under the new parameters with a fresh DEK, fresh nonces and a fresh wrap salt — nothing from
     * the old ciphertext is reused — and promotes it with the same `.prev` + read-back + confirm/revert
     * discipline as the KDF migration ([completeKdfMigration]): the previous ciphertext stays on disk until
     * the new envelope's hardware layer is proven (immediately for `PIN_ONLY`, at the next successful PIN
     * unlock otherwise), so a failure never leaves a wallet without a readable envelope.
     * Returns true when the wallet now carries the new parameters (or already did — a re-run after an
     * interruption is a no-op for finished wallets); false on any per-wallet failure. Never throws for a
     * per-wallet failure. Does not close [oldMaster]/[newMaster] (owned by the ticket).
     */
    private fun resealWallet(
        walletId: String,
        oldSalt: ByteArray,
        oldMaster: SecretBytes,
        newSalt: ByteArray,
        newMaster: SecretBytes,
        oldAlias: ByteArray,
        newAlias: ByteArray,
        oldGen: Int,
        newGen: Int,
        decryptOp: KekOperation,
        encryptOp: KekOperation,
        session: UnlockedWallet?,
    ): Boolean {
        val target = envFile(walletId)
        val originalBytes = try { target.readBytes() } catch (_: Exception) { return false }
        val env = try { EnvelopeCodec.parse(originalBytes) } catch (_: Exception) { return false }
        if (env !is LocalEnvelopeV2) return false
        if (env.pinSalt().contentEquals(newSalt) && env.aliasId().contentEquals(newAlias) && env.kekGeneration == newGen) return true
        if (!env.pinSalt().contentEquals(oldSalt) || !env.aliasId().contentEquals(oldAlias) || env.kekGeneration != oldGen) return false
        val entry = try { entry(walletId) } catch (_: Exception) { return false }
        if (entry.state != WalletState.ACTIVE) return false
        if (hexOf(env.materialId()) != walletId || hexOf(env.expectedPubkey()) != entry.publicKeyHex) return false
        val dekPin = try { EnvelopeCrypto.unwrapHardware(env, decryptOp) } catch (_: Exception) { return false }
        try {
            val material = try { EnvelopeCrypto.openWithPinKey(env, dekPin, oldMaster) } catch (_: Exception) { return false }
            try {
                val vault = snapshot().vault ?: return false
                val rnd = SealRandomnessV2(rand(32), rand(12), rand(12), rand(16))
                val resealed = try {
                    EnvelopeCrypto.sealV2(hex(vault.vaultIdHex), env.materialId(), env.materialKind, env.derivationProfile,
                        env.accountIndex, env.expectedPubkey(), env.kdfParams, newSalt, newAlias, env.authMode,
                        material, newMaster, rnd, encryptOp, kekGen = newGen)
                } catch (_: Exception) {
                    return false
                } finally {
                    rnd.wipe()
                }
                val bytes = resealed.encode()
                val prev = prevFile(walletId)
                try {
                    atomic.write(prev, originalBytes) { b -> check(EnvelopeCodec.parse(b).materialId().contentEquals(env.materialId())) }
                } catch (_: Exception) {
                    return false
                }
                upgradeHook(UpgradeStep.PREVIOUS_SAVED)
                try {
                    atomic.write(target, bytes) { readBack ->
                        val parsed = EnvelopeCodec.parse(readBack)
                        check(parsed.version == LocalEnvelopeV2.VERSION)
                        check(parsed.materialId().contentEquals(env.materialId()))
                        check(parsed.expectedPubkey().contentEquals(env.expectedPubkey()))
                        check(parsed.aliasId().contentEquals(newAlias))
                        check(parsed.vaultId().contentEquals(env.vaultId()))
                        check(parsed.authMode == env.authMode)
                        check((parsed as LocalEnvelopeV2).kekGeneration == newGen)
                        check(parsed.pinSalt().contentEquals(newSalt))
                        check(parsed.header().contentEquals(resealed.header()))
                    }
                } catch (_: Exception) {
                    return false
                }
                upgradeHook(UpgradeStep.PROMOTED)
                bio?.let { b -> runCatching { if (b.enabled()) b.write(hex(walletId), resealed.header(), material) } }
                if (session != null && session.info.id == walletId) session.replaceHeader(resealed.header())
                if (!decryptOp.requiresUserAuth && !encryptOp.requiresUserAuth) {
                    // PIN_ONLY: prove the new hardware layer now, but do NOT discard the previous copy yet.
                    // It stays until finishPinChange/finishKekRotation commits (or the next unlock confirms),
                    // because cancel and crash recovery roll back through it. The old PIN cannot trigger that
                    // rollback: pinOpensPreviousCopy only reverts within the same PIN salt.
                    val proven = runCatching {
                        val op = kek.decryptor(resealed.aliasId(), resealed.hwIv())
                        val freshDekPin = EnvelopeCrypto.unwrapHardware(resealed, op)
                        try {
                            EnvelopeCrypto.openWithPinKey(resealed, freshDekPin, newMaster).use { m ->
                                m.withBytes { got -> material.withBytes { want -> java.security.MessageDigest.isEqual(got, want) } }
                            }
                        } finally {
                            freshDekPin.wipe()
                        }
                    }.getOrDefault(false)
                    upgradeHook(UpgradeStep.HARDWARE_VERIFIED)
                    if (!proven) {
                        revertToPrevious(walletId)
                        if (session != null && session.info.id == walletId) session.replaceHeader(env.header())
                        return false
                    }
                }
                return true
            } finally {
                material.close()
            }
        } finally {
            dekPin.wipe()
        }
    }

    /**
     * Best-effort undo of one wallet's re-seal: if the active envelope carries the sealed parameters and a
     * previous copy with the old parameters exists, restore it. Returns true when the wallet is back on the
     * old parameters (or never left them). Does not count towards the KDF-migration revert budget.
     */
    private fun rollbackReseal(idHex: String, sealedSalt: ByteArray, oldSalt: ByteArray, sealedAlias: ByteArray, oldAlias: ByteArray): Boolean {
        val active = runCatching { EnvelopeCodec.parse(envFile(idHex).readBytes()) }.getOrNull() ?: return false
        if (active.pinSalt().contentEquals(oldSalt) && active.aliasId().contentEquals(oldAlias)) return true
        if (!active.pinSalt().contentEquals(sealedSalt) || !active.aliasId().contentEquals(sealedAlias)) return false
        val prev = prevFile(idHex)
        if (!prev.isFile) return false
        val old = runCatching { EnvelopeCodec.parse(prev.readBytes()) }.getOrNull() ?: return false
        if (!old.pinSalt().contentEquals(oldSalt) || !old.aliasId().contentEquals(oldAlias)) return false
        return revertToPrevious(idHex, countRevert = false)
    }

    // ------------------------------------------------------------------ KEK rotation: durable intent + crash recovery

    private fun rotationPendingFile() = File(envDir, "kek-rotation.pending")

    private data class RotationPending(val oldAlias: ByteArray, val newAlias: ByteArray, val newGen: Int)

    /** Durable rotation intent: old alias, new alias, new generation, one per line. Written before any envelope moves. */
    private fun writeRotationPending(oldAlias: ByteArray, newAlias: ByteArray, newGen: Int) {
        val text = "${hexOf(oldAlias)}\n${hexOf(newAlias)}\n$newGen\n"
        atomic.write(rotationPendingFile(), text.toByteArray(Charsets.US_ASCII)) { b ->
            check(readRotationPendingBytes(b)?.newGen == newGen)
        }
    }

    private fun readRotationPending(): RotationPending? {
        val f = rotationPendingFile()
        if (!f.isFile) return null
        return runCatching { readRotationPendingBytes(f.readBytes()) }.getOrNull()
    }

    private fun readRotationPendingBytes(b: ByteArray): RotationPending? {
        val lines = String(b, Charsets.US_ASCII).split("\n")
        if (lines.size != 4 || lines[3] != "") return null
        if (lines[0].length != 32 || lines[1].length != 32) return null
        if (!lines[0].all { it in '0'..'9' || it in 'a'..'f' } || !lines[1].all { it in '0'..'9' || it in 'a'..'f' }) return null
        val gen = lines[2].toIntOrNull() ?: return null
        if (gen !in LocalEnvelopeV2.MIN_KEK_GENERATION..LocalEnvelopeV2.MAX_KEK_GENERATION) return null
        return RotationPending(hex(lines[0]), hex(lines[1]), gen)
    }

    /**
     * Settles a KEK rotation interrupted by a crash (called from [recoverInterruptedUpgrades] at startup).
     * The pending file names both aliases, so recovery can always tell which side is committed:
     *  - registry already on the new alias ⇒ the rotation committed; heal the limiter state if the crash
     *    landed between the registry move and the limiter re-key, then drop the intent and the old keys;
     *  - registry still on the old alias and every envelope already re-wrapped ⇒ complete the rotation
     *    (registry move + limiter re-key + cleanup);
     *  - registry still on the old alias and only some envelopes re-wrapped ⇒ roll those back from their
     *    previous copies and delete the new keys;
     *  - nothing re-wrapped ⇒ just drop the intent and the new keys.
     * Anything it cannot prove leaves the pending file in place (fail closed; the next start retries).
     * An undecodable intent file carries no authority and is deleted.
     */
    private fun recoverInterruptedRotation() {
        val pendingFile = rotationPendingFile()
        if (!pendingFile.isFile) return
        val pending = readRotationPending()
        if (pending == null) {
            runCatching { pendingFile.delete() }
            return
        }
        val snap = runCatching { snapshot() }.getOrNull() ?: return
        val vault = snap.vault
        if (vault == null) {
            runCatching { pendingFile.delete() }
            runCatching { kek.delete(pending.newAlias) }
            runCatching { kek.deleteAttemptMacKey(pending.newAlias) }
            return
        }
        val envs = readActiveEnvelopesLenient() ?: return
        val allNew = envs.all { it.second is LocalEnvelopeV2 && (it.second as LocalEnvelopeV2).aliasId().contentEquals(pending.newAlias) && (it.second as LocalEnvelopeV2).kekGeneration == pending.newGen }
        val anyNew = envs.any { it.second is LocalEnvelopeV2 && (it.second as LocalEnvelopeV2).aliasId().contentEquals(pending.newAlias) }
        when {
            vault.aliasIdHex == hexOf(pending.newAlias) -> {
                if (!allNew) return // committed registry but an envelope disagrees: do not touch anything
                if (!healLimiterAfterRotation(pending.oldAlias, pending.newAlias)) return
                runCatching { pendingFile.delete() }
                runCatching { kek.delete(pending.oldAlias) }
                runCatching { kek.deleteAttemptMacKey(pending.oldAlias) }
                if (vault.authModeId == AuthMode.PIN_ONLY.id) {
                    for ((id, _) in envs) confirmUpgrade(id)
                }
            }
            vault.aliasIdHex == hexOf(pending.oldAlias) -> {
                if (allNew) {
                    val limiterState = attempts.readableState()
                    runCatching { registry.save(snap.copy(vault = vault.copy(aliasIdHex = hexOf(pending.newAlias)))) }.onFailure { return }
                    try {
                        if (limiterState != null) attempts.persistState(limiterState)
                    } catch (_: Exception) {
                        runCatching { registry.save(snap.copy(vault = vault)) }
                        return
                    }
                    runCatching { pendingFile.delete() }
                    runCatching { kek.delete(pending.oldAlias) }
                    runCatching { kek.deleteAttemptMacKey(pending.oldAlias) }
                    if (vault.authModeId == AuthMode.PIN_ONLY.id) {
                        for ((id, _) in envs) confirmUpgrade(id)
                    }
                } else if (anyNew) {
                    var ok = true
                    for ((id, _) in envs) {
                        val env = runCatching { EnvelopeCodec.parse(envFile(id).readBytes()) }.getOrNull()
                        if (env == null) {
                            ok = false
                            continue
                        }
                        val salt = env.pinSalt()
                        if (!rollbackReseal(id, salt, salt, pending.newAlias, pending.oldAlias)) ok = false
                    }
                    if (!ok) return
                    runCatching { pendingFile.delete() }
                    runCatching { kek.delete(pending.newAlias) }
                    runCatching { kek.deleteAttemptMacKey(pending.newAlias) }
                } else {
                    runCatching { pendingFile.delete() }
                    runCatching { kek.delete(pending.newAlias) }
                    runCatching { kek.deleteAttemptMacKey(pending.newAlias) }
                }
            }
            else -> Unit // registry names a third alias: unknown state, leave the intent for inspection
        }
    }

    /**
     * Repairs the limiter state after a crash between the registry move and the limiter re-key of a KEK
     * rotation: the state is still MAC'd under the old alias's key, which the provider only resolves while
     * the registry names the old alias — so the registry is briefly moved back, the state captured, and
     * moved forward again before re-persisting. Returns true when the state is readable under the new key
     * afterwards (or was already readable). False leaves the pending file in place for the next retry.
     */
    private fun healLimiterAfterRotation(oldAlias: ByteArray, newAlias: ByteArray): Boolean {
        if (attempts.readableState() != null) return true
        val snap = runCatching { snapshot() }.getOrNull() ?: return false
        val vault = snap.vault ?: return false
        return runCatching {
            registry.save(snap.copy(vault = vault.copy(aliasIdHex = hexOf(oldAlias))))
            val state = attempts.readableState()
            try {
                registry.save(snap.copy(vault = vault.copy(aliasIdHex = hexOf(newAlias))))
            } catch (_: Exception) {
                registry.save(snap.copy(vault = vault.copy(aliasIdHex = hexOf(newAlias)))) // one retry; a throw here fails the heal
            }
            if (state != null) attempts.persistState(state)
            attempts.readableState() != null
        }.getOrDefault(false)
    }

    /** Active envelopes parsed directly from disk (no registry-alias binding — the caller may be mid-rotation). Null when any active envelope is missing or unparseable. */
    private fun readActiveEnvelopesLenient(): List<Pair<String, StoredEnvelope>>? {
        val snap = runCatching { snapshot() }.getOrNull() ?: return null
        return snap.wallets.filter { it.state == WalletState.ACTIVE }.map { e ->
            val env = runCatching { EnvelopeCodec.parse(envFile(e.walletIdHex).readBytes()) }.getOrNull() ?: return null
            e.walletIdHex to env
        }
    }

    /** Active envelopes with the full registry binding (material id, public key, vault, alias). */
    private fun activeEnvelopes(): List<Pair<WalletEntry, StoredEnvelope>> {
        val snap = snapshot()
        return snap.wallets.filter { it.state == WalletState.ACTIVE }.map { e -> e to loadEnvelope(e) }
    }

    /** KEK generation shared by every active v2 envelope, or null when they disagree / a legacy envelope is present / anything is unreadable. */
    private fun currentGeneration(): Int? {
        val envs = runCatching { activeEnvelopes() }.getOrNull() ?: return null
        val gens = envs.map { it.second as? LocalEnvelopeV2 ?: return null }.map { it.kekGeneration }.toSet()
        return gens.singleOrNull()
    }

    /** Parses one envelope file without the registry-alias binding (rotation changes the alias mid-flight). */
    private fun parseEnvelopeFile(walletId: String): StoredEnvelope {
        val bytes = try { envFile(walletId).readBytes() } catch (_: Exception) { throw CustodyException(CustodyException.Reason.CORRUPTED) }
        return try { EnvelopeCodec.parse(bytes) } catch (_: Exception) { throw CustodyException(CustodyException.Reason.CORRUPTED) }
    }

    // ------------------------------------------------------------------ envelope upgrade: previous copy, recovery

    private fun prevFile(idHex: String) = File(envDir, "$idHex.lwle.prev")
    private fun blockFile() = File(envDir, "upgrade.blocked")

    /** Upgrades are paused after repeated reverts so a hypothetical defect can never turn into a prompt loop. */
    private fun upgradeBlocked(): Boolean = runCatching {
        val f = blockFile()
        if (!f.isFile) return false
        val count = f.readText().trim().toIntOrNull() ?: MAX_REVERTS
        if (count < MAX_REVERTS) return false
        // M-01: the pause is a circuit breaker, not a life sentence. After UPGRADE_BLOCK_TTL_MS
        // without a new revert the counter resets, so a vault stuck on the legacy KDF can retry
        // the upgrade once instead of being pinned to v1 forever. The marker's last-modified
        // time is the last revert (every noteRevert() rewrites the file).
        if (now() - f.lastModified() > UPGRADE_BLOCK_TTL_MS) {
            runCatching { f.delete() }
            false
        } else true
    }.getOrDefault(true)

    private fun noteRevert() {
        runCatching {
            val f = blockFile()
            val n = (if (f.isFile) f.readText().trim().toIntOrNull() ?: MAX_REVERTS else 0) + 1
            atomic.write(f, n.toString().toByteArray(Charsets.US_ASCII)) { }
        }
    }

    /**
     * M-07: overwrites with zeros, syncs, verifies the overwrite and deletes (see [AtomicFiles.shred]).
     * Returns true only when the file is actually gone and the overwrite was verified. Callers treat a
     * false as "not proven gone": the envelope is already unlisted (or a stale previous copy), and the
     * startup orphan/previous-copy sweep retries the shred at the next launch.
     */
    internal fun shred(f: File): Boolean = atomic.shred(f)

    /** The upgraded file just passed a full open: the previous-format copy is no longer needed. */
    private fun confirmUpgrade(idHex: String) = synchronized(vaultLock) {
        val prev = prevFile(idHex)
        if (!prev.exists()) return@synchronized
        val prevAlias = runCatching { EnvelopeCodec.parse(prev.readBytes()).aliasId() }.getOrNull()
        shred(prev)
        upgradeHook(UpgradeStep.PREVIOUS_DISCARDED)
        // KEK-migration confirmation: the deleted copy was wrapped by a *different* (old) KEK. The old
        // key is unreferenced only once no previous copy remains anywhere in the vault.
        runCatching {
            if (prevAlias != null) {
                val currentAlias = loadEnvelope(entry(idHex)).aliasId()
                if (!prevAlias.contentEquals(currentAlias)) {
                    val remaining = envDir.listFiles { f -> f.name.endsWith(".lwle.prev") }?.isNotEmpty() == true
                    if (!remaining) {
                        runCatching { kek.deleteAttemptMacKey(prevAlias) }
                        runCatching { kek.delete(prevAlias) }
                    }
                }
            }
        }
    }

    /**
     * Restores the previous-format ciphertext as the active file (atomically) when the v2 file is not confirmed good.
     * Returns true when the active file now is the old, readable envelope. [countRevert] charges the KDF-migration
     * revert budget (an upgrade that failed); PIN-change / KEK-rotation rollbacks pass false — they are explicit
     * undos, not failed upgrades.
     *
     * L-14: the previous copy is read exactly once and those bytes are validated and reused — no second read
     * can swap the bytes between validation and promotion — and the copy must be this wallet's backup, not
     * merely a file with the right name: vault, KEK alias, expected public key, material kind, derivation
     * profile and account index are all checked against the registry. A copy that fails the binding check is
     * provably not this wallet's backup, so it is shredded instead of kept.
     */
    private fun revertToPrevious(idHex: String, countRevert: Boolean = true): Boolean = synchronized(vaultLock) {
        val prev = prevFile(idHex)
        if (!prev.isFile) return false
        val prevBytes = runCatching { prev.readBytes() }.getOrNull() ?: return false
        val old = runCatching { EnvelopeCodec.parse(prevBytes) }.getOrNull() ?: return false
        if (hexOf(old.materialId()) != idHex) return false
        val snap = runCatching { snapshot() }.getOrNull()
        val entry = snap?.wallets?.firstOrNull { it.walletIdHex == idHex }
        val vault = snap?.vault
        if (entry == null || vault == null ||
            hexOf(old.vaultId()) != vault.vaultIdHex || hexOf(old.aliasId()) != vault.aliasIdHex ||
            hexOf(old.expectedPubkey()) != entry.publicKeyHex || old.materialKind != entry.materialKind ||
            old.derivationProfile != entry.derivationProfile || old.accountIndex != entry.accountIndex
        ) {
            shred(prev)
            return false
        }
        return try {
            atomic.write(envFile(idHex), prevBytes) { b -> check(b.contentEquals(prevBytes)) }
            runCatching { bio?.remove(idHex) } // header-bound record would not match the restored file; rewritten at the next PIN unlock
            shred(prev)
            if (countRevert) noteRevert()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * True only when an unconfirmed v2 file exists, its previous copy can be opened without another user
     * authorization, and that copy accepts [pin]: then the PIN is right and the v2 file is the damaged side.
     * The previous copy must share the active envelope's PIN salt: after a PIN change (H-02) the old copy
     * opens with the retired PIN while the active file needs the new one — entering the old PIN must fail,
     * never silently undo the change.
     */
    private fun pinOpensPreviousCopy(idHex: String, env: StoredEnvelope, needsUserAuth: Boolean, pin: CharArray): Boolean {
        if (needsUserAuth || env.version != LocalEnvelopeV2.VERSION) return false
        val prev = prevFile(idHex)
        if (!prev.isFile) return false
        return try {
            val old = EnvelopeCodec.parse(prev.readBytes())
            if (hexOf(old.materialId()) != idHex) return false
            if (!old.pinSalt().contentEquals(env.pinSalt())) return false
            val dekPin = EnvelopeCrypto.unwrapHardware(old, kek.decryptor(old.aliasId(), old.hwIv()))
            try {
                Pin.encode(pin).use { enc ->
                    EnvelopeCrypto.deriveMasterFor(old, enc).use { m -> EnvelopeCrypto.openWithPinKey(old, dekPin, m).close() }
                }
                true
            } finally { dekPin.fill(0) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * KEK-migration analogue of [pinOpensPreviousCopy]: true only when the previous copy was wrapped by
     * a *different* KEK than the active file (i.e. a KEK migration is pending confirmation) and the PIN
     * opens that copy — then the PIN is right and the new-KEK file is the damaged side. The old KEK
     * needs no per-use auth, so no biometric prompt is spent here.
     */
    private fun pinOpensPreviousKekCopy(idHex: String, env: StoredEnvelope, pin: CharArray): Boolean {
        if (env.version != LocalEnvelopeV2.VERSION) return false
        val prev = prevFile(idHex)
        if (!prev.isFile) return false
        return try {
            val old = EnvelopeCodec.parse(prev.readBytes())
            if (hexOf(old.materialId()) != idHex) return false
            if (old.aliasId().contentEquals(env.aliasId())) return false // same KEK: a KDF copy, not a migration
            val dekPin = EnvelopeCrypto.unwrapHardware(old, kek.decryptor(old.aliasId(), old.hwIv()))
            try {
                Pin.encode(pin).use { enc ->
                    EnvelopeCrypto.deriveMasterFor(old, enc).use { m -> EnvelopeCrypto.openWithPinKey(old, dekPin, m).close() }
                }
                true
            } finally { dekPin.fill(0) }
        } catch (_: Exception) {
            false
        }
    }

    /** A failure on a not-yet-confirmed v2 file reverts to the old ciphertext; a confirmed file is never touched. */
    private fun revertUnconfirmedUpgrade(idHex: String, env: StoredEnvelope) = synchronized(vaultLock) {
        if (env.version != LocalEnvelopeV2.VERSION || !prevFile(idHex).exists()) return@synchronized
        val prevAlias = runCatching { EnvelopeCodec.parse(prevFile(idHex).readBytes()).aliasId() }.getOrNull()
        if (prevAlias != null && !prevAlias.contentEquals(env.aliasId())) {
            // A KEK migration is pending confirmation: the registry holds a single alias, so one wallet
            // cannot go back alone — the whole vault reverts to the old KEK.
            revertKekMigration(prevAlias, env.aliasId())
        } else {
            revertToPrevious(idHex)
        }
    }

    /**
     * Startup reconciliation after a crash or kill during an upgrade. For every `<id>.lwle.prev`:
     *  - active file unreadable but the old copy is valid ⇒ restore the old copy (the vault stays readable);
     *  - active file is still the legacy envelope ⇒ the copy is stale (crash before promotion) ⇒ remove it;
     *  - active file is a valid v2 file ⇒ upgrade awaiting confirmation ⇒ keep the copy, unless it is older
     *    than [PREV_TTL_MS] (M-06: the safety net must not become a permanent downgrade path);
     *  - old copy unreadable, or no registry entry references it ⇒ remove it.
     * KEK migration (H-01) adds one rule: an active file whose KEK alias differs from the registry's
     * (promoted but never committed, because the registry is only switched after every promotion) is
     * restored from its previous copy. A torn vault-wide revert — envelopes restored, registry still
     * pointing at the new alias, no previous copy left — is reconciled afterwards by rolling the
     * registry back to the one alias every active envelope agrees on (with the attempt counter
     * re-keyed across the switch). Idempotent: running it again changes nothing.
     * Precedence: the rotation pending file is settled first ([recoverInterruptedRotation]);
     * the migration branch below skips any wallet whose envelope carries either rotation alias
     * while the rotation is still unsettled, so the migration never undoes rotation work.
     * Also reclaims orphan envelopes (M-04): a `<id>.lwle` with no registry entry — a crash between the
     * envelope write and the registry write in [seal], or between the registry write and the shred in
     * [removeWallet] — is ciphertext no wallet references, so it is shredded. Readers only ever open
     * envelopes through registry entries, so reclaiming cannot touch a live wallet; every envelope
     * writer holds [vaultLock], as does this sweep, so a seal in flight can never look like an orphan.
     */
    internal fun recoverInterruptedUpgrades() = synchronized(vaultLock) {
        recoverInterruptedRotation()
        // The rotation is settled first; when it could not be settled the pending file stays
        // and the migration branch below must not touch the rotation's wallets (see there).
        val pendingRotation = readRotationPending()
        val prevs = envDir.listFiles { f -> f.name.endsWith(".lwle.prev") } ?: return@synchronized
        val known = runCatching { snapshot().wallets.map { it.walletIdHex }.toSet() }.getOrNull()
        val vaultAlias = runCatching { snapshot().vault?.aliasIdHex }.getOrNull()
        for (prev in prevs) {
            val id = prev.name.removeSuffix(".lwle.prev")
            if (known != null && id !in known) { shred(prev); continue }
            val old = runCatching { EnvelopeCodec.parse(prev.readBytes()) }.getOrNull()
            if (old == null || hexOf(old.materialId()) != id) { shred(prev); continue }
            val active = runCatching { EnvelopeCodec.parse(envFile(id).readBytes()) }.getOrNull()
            when {
                active == null -> revertToPrevious(id)
                vaultAlias != null && !hexOf(active.aliasId()).equals(vaultAlias, ignoreCase = true) -> {
                    // KEK migration promoted but never committed: go back to the old KEK. This counts
                    // as a KEK revert, not a KDF one, so the KDF pause counter is untouched.
                    // A rotation that is still pending owns its wallets: an envelope carrying
                    // either rotation alias is the rotation's, not an uncommitted migration's —
                    // leave it for the next start's rotation recovery instead of undoing it.
                    val ownedByRotation = pendingRotation != null &&
                        (active.aliasId().contentEquals(pendingRotation.oldAlias) ||
                            active.aliasId().contentEquals(pendingRotation.newAlias))
                    if (!ownedByRotation && revertToPrevious(id, countRevert = false)) noteKekRevert()
                }
                active.version == LocalEnvelope.VERSION -> shred(prev)
                // M-06: valid v2 awaiting confirmation. A live user confirms at the next PIN unlock
                // anyway (biometrics force a PIN at least every 72 h), so a copy older than the TTL
                // can only belong to a dormant vault — drop it rather than keep a downgrade path
                // to the weaker KDF around indefinitely.
                now() - prev.lastModified() > PREV_TTL_MS -> shred(prev)
                else -> Unit // valid v2, fresh copy: pending confirmation at the next PIN unlock
            }
        }
        // M-04: reclaim orphan envelopes — a `<id>.lwle` with no registry entry is ciphertext
        // no wallet references (crash between envelope write and registry write, or between
        // registry write and shred in removeWallet), so it is shredded.
        if (known != null) {
            envDir.listFiles { f -> f.name.endsWith(".lwle") }
                ?.filter { it.name.removeSuffix(".lwle") !in known }
                ?.forEach { shred(it) }
        }
        reconcileKekAlias()
    }

    /**
     * Rolls the registry back to the KEK alias every active envelope agrees on, when the registry
     * disagrees and no previous copy is left to restore from (torn vault-wide revert). The attempt
     * counter is carried across the switch; when its state cannot be read under the current key the
     * registry is left untouched instead (fail closed — the vault stays unreadable rather than
     * silently dropping a lockout).
     */
    private fun reconcileKekAlias() {
        if (envDir.listFiles { f -> f.name.endsWith(".lwle.prev") }?.isNotEmpty() == true) return
        val snap = runCatching { snapshot() }.getOrNull() ?: return
        val vault = snap.vault ?: return
        val active = snap.wallets.filter { it.state == WalletState.ACTIVE }
        if (active.isEmpty()) return
        val envs = active.mapNotNull { runCatching { EnvelopeCodec.parse(envFile(it.walletIdHex).readBytes()) }.getOrNull() }
        if (envs.size != active.size) return
        val aliases = envs.map { hexOf(it.aliasId()) }.toSet()
        val modes = envs.map { it.authMode }.toSet()
        if (aliases.size != 1 || modes.size != 1) return
        val alias = aliases.single()
        if (alias.equals(vault.aliasIdHex, ignoreCase = true)) return
        val savedAttempts = runCatching { attempts.exportState() }.getOrNull() ?: return
        registry.save(WalletRegistry.Snapshot(vault.copy(aliasIdHex = alias, authModeId = modes.single()), snap.wallets))
        runCatching { attempts.importState(savedAttempts) }
    }

    // ------------------------------------------------------------------ biometric unlock (ADR 0021)

    /** Whether biometrics can replace the PIN right now. Never READY with PIN errors pending, after a restart, after the window (24 h default) or in lockdown. */
    fun biometricGate(): com.lockwallet.custody.local.bio.BioGate {
        val b = bio ?: return com.lockwallet.custody.local.bio.BioGate.OFF
        if (!hasVault()) return com.lockwallet.custody.local.bio.BioGate.OFF
        val failures = runCatching { attempts.failures() }.getOrDefault(Int.MAX_VALUE)
        val lock = runCatching { attempts.lockoutRemainingMs() }.getOrDefault(Long.MAX_VALUE)
        return b.gate(failures, lock)
    }

    fun biometricEnabled(): Boolean = bio?.enabled() == true

    /** Whether biometric storage exists at all (a null BioKeyStore means the feature is unavailable). */
    fun hasBiometricStore(): Boolean = bio != null

    /** Whether a biometric record exists for [walletId] (L-07: seal() may have failed to write it). */
    fun hasBiometricRecord(walletId: String): Boolean = bio?.has(walletId) == true

    /** Turns biometric unlock on. Only from a session opened with the PIN just now (proof of knowledge). */
    fun enableBiometricUnlock(session: UnlockedWallet) {
        val b = bio ?: throw CustodyException(CustodyException.Reason.KEYSTORE)
        if (!session.viaPin) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        try {
            b.enable()
            session.materialCopy().use { b.write(hex(session.info.id), session.header, it) }
        } catch (e: KekException) { runCatching { b.disable() }; throw mapKek(e) }
        catch (e: CustodyException) { throw e }
        catch (e: Exception) { runCatching { b.disable() }; throw CustodyException(CustodyException.Reason.STORAGE) }
    }

    /** "Bloquear agora": persist the PIN-only state; never report success if the authenticated write fails. */
    fun biometricLockdown() {
        try { bio?.lockdown() }
        catch (_: Exception) { throw CustodyException(CustodyException.Reason.STORAGE) }
    }

    fun biometricWindowHours(): Int? = runCatching { bio?.windowHours() }.getOrNull()

    /** Shorter: always. Longer: only with a session opened by the PIN (a biometric session cannot extend itself). */
    fun setBiometricWindow(hours: Int, session: UnlockedWallet?) {
        val b = bio ?: throw CustodyException(CustodyException.Reason.KEYSTORE)
        try { b.setWindow(hours, viaPin = session?.viaPin == true) }
        catch (_: SecurityException) { throw CustodyException(CustodyException.Reason.AUTH_REQUIRED) }
        catch (_: IllegalArgumentException) { throw CustodyException(CustodyException.Reason.STORAGE) }
    }

    /** Turns it off: records, policy state and the bio key are deleted (the PIN keeps working; wallets untouched). */
    fun disableBiometricUnlock() { bio?.disable() }

    /** Biometric unlock of [walletId] (or any enrolled active wallet). The ticket's cipher must go to BiometricPrompt. */
    fun beginBiometricUnlock(walletId: String?): BioTicket {
        runCatching { recoverInterruptedUpgrades() } // L-13: same retry as beginUnlock (see above)
        val b = bio ?: throw CustodyException(CustodyException.Reason.BIO_NOT_ENROLLED)
        if (biometricGate() != com.lockwallet.custody.local.bio.BioGate.READY) throw CustodyException(CustodyException.Reason.BIO_PIN_REQUIRED)
        val candidates = snapshot().wallets.filter { it.state == WalletState.ACTIVE && (walletId == null || it.walletIdHex == walletId) }
        for (e in candidates) {
            val env = try { loadEnvelope(e) } catch (_: CustodyException) { continue }
            val rec = b.record(e.walletIdHex, env.header()) ?: continue
            val op = try { b.decryptor() } catch (x: KekException) {
                if (x.kind == KekException.Kind.INVALIDATED || x.kind == KekException.Kind.NOT_FOUND) {
                    runCatching { b.disable() }; throw CustodyException(CustodyException.Reason.BIO_INVALIDATED)
                }
                throw mapKek(x)
            }
            return BioTicket(op, e.walletIdHex, rec)
        }
        throw CustodyException(CustodyException.Reason.BIO_NOT_ENROLLED)
    }

    /** After a successful BiometricPrompt: unwraps and verifies the material (public key re-derived). Not a PIN attempt. */
    fun completeBiometricUnlock(t: BioTicket): UnlockedWallet {
        val b = bio ?: throw CustodyException(CustodyException.Reason.BIO_NOT_ENROLLED)
        if (biometricGate() != com.lockwallet.custody.local.bio.BioGate.READY) throw CustodyException(CustodyException.Reason.BIO_PIN_REQUIRED)
        val e = entry(t.walletId)
        if (e.state != WalletState.ACTIVE) throw CustodyException(CustodyException.Reason.QUARANTINED)
        val env = loadEnvelope(e)
        val material = try { b.open(t.op, t.record) } catch (x: KekException) {
            if (x.kind == KekException.Kind.INVALIDATED) { runCatching { b.disable() }; throw CustodyException(CustodyException.Reason.BIO_INVALIDATED) }
            throw mapKek(x)
        } catch (_: Exception) {
            b.remove(t.walletId); throw CustodyException(CustodyException.Reason.BIO_NOT_ENROLLED) // tampered record: dropped, PIN still works
        }
        if (material.size != env.materialLength || !EnvelopeCrypto.pubkeyMatches(env, material)) {
            material.close(); b.remove(t.walletId); throw CustodyException(CustodyException.Reason.BIO_NOT_ENROLLED)
        }
        return UnlockedWallet(e.toInfo(), material, null, env.pinSalt(), env.header())
    }

    // ------------------------------------------------------------------ LWRP import

    /**
     * Opens an LWRP file (exact size/structure before KDF). Password errors are reported before the KDF;
     * everything after the KDF is one generic failure.
     */
    fun openRecoveryPackage(file: ByteArray, password: CharArray): PendingMaterial {
        val payload = try {
            LwrpCipher.open(file, password)
        } catch (e: LwrpPasswordException) {
            throw RecoveryException.of(e)
        } catch (_: LwrpFormatException) {
            throw RecoveryException(RecoveryException.Reason.NOT_A_PACKAGE)
        } catch (_: LwrpOpenException) {
            throw RecoveryException(RecoveryException.Reason.OPEN_FAILED)
        }
        payload.use { p ->
            val kind = if (p.kind == MaterialKind.BIP39_ENTROPY) PendingMaterial.KIND_BIP39 else PendingMaterial.KIND_KEYPAIR
            val profile = if (kind == PendingMaterial.KIND_BIP39) AccountProfile.ofId(p.derivationProfile!!.id)!! else AccountProfile.NONE
            val acct = DiscoveredAccount(profile, p.accountIndex, SolanaPublicKey.of(p.expectedPubkey()))
            return PendingMaterial.fromLwrp(kind, p.material.copy(), acct)
        }
    }

    /** Verify-after-export: re-open the bytes read back from the destination and compare the public key. */
    fun verifyRecoveryPackage(readBack: ByteArray, password: CharArray, expected: SolanaPublicKey): Boolean = try {
        openRecoveryPackage(readBack, password).use { it.suggested?.address == expected }
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------------ management

    fun rename(walletId: String, name: String) = synchronized(vaultLock) {
        val clean = validName(name)
        val s = snapshot()
        if (s.wallets.none { it.walletIdHex == walletId }) throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        registry.save(s.copy(wallets = s.wallets.map { if (it.walletIdHex == walletId) it.copy(name = clean) else it }))
    }

    /**
     * Deletes the wallet [session] belongs to, on explicit user request, with a PIN session only (never biometrics).
     * Order is crash-safe: the registry entry goes first (atomic rename), then the envelope is overwritten and deleted.
     * Dying in between leaves an orphan ciphertext that no entry references — never a listed wallet without material;
     * the startup sweep reclaims it (M-04).
     * Other wallets are untouched. Biometrics are disabled with the last active wallet. M-05: when the registry
     * becomes empty the vault itself is torn down — the vault line is dropped from the registry in the same save,
     * and the KEK, the PIN-attempt MAC key, the attempt state (MAC'd under the deleted key) and the upgrade-block
     * marker are deleted — so a restored snapshot of the old files cannot resurrect the deleted wallet.
     */
    fun removeWallet(session: UnlockedWallet) = synchronized(vaultLock) {
        if (!session.hasPin()) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        val id = session.info.id
        val s = snapshot()
        val e = s.wallets.firstOrNull { it.walletIdHex == id } ?: throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        val remaining = s.wallets - e
        val empty = remaining.isEmpty()
        registry.save(s.copy(vault = if (empty) null else s.vault, wallets = remaining))
        shred(envFile(id)); shred(prevFile(id))
        runCatching { bio?.remove(id) }
        if (remaining.none { it.state == WalletState.ACTIVE }) runCatching { bio?.disable() }
        if (empty) teardownEmptyVault(s.vault)
    }

    /**
     * Removes a QUARANTINED wallet entry and its unusable envelope, on explicit user request only.
     *
     * M-08: this used to destroy the wallet with no authentication and no [vaultLock]. A quarantined wallet
     * cannot vouch for the PIN itself (its KEK is invalidated or missing, so no session can be opened for
     * it), but while any ACTIVE wallet of the vault remains, [session] must be a live PIN session for one
     * of them — proof that whoever is deleting knows the vault PIN. Only when no active wallet is left
     * (nothing to prove against; the vault is already dead) is a session-less removal accepted. The
     * removal itself is serialized on [vaultLock] like every other vault mutation. When the registry
     * becomes empty the vault is torn down as in [removeWallet] (M-05).
     */
    fun removeQuarantined(session: UnlockedWallet?, walletId: String) = synchronized(vaultLock) {
        val s = snapshot()
        val e = s.wallets.firstOrNull { it.walletIdHex == walletId } ?: throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
        if (e.state != WalletState.QUARANTINED) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
        if (s.wallets.any { it.state == WalletState.ACTIVE }) {
            val sess = session ?: throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
            if (!sess.hasPin()) throw CustodyException(CustodyException.Reason.AUTH_REQUIRED)
            if (s.wallets.none { it.walletIdHex == sess.info.id && it.state == WalletState.ACTIVE }) {
                throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)
            }
        }
        val remaining = s.wallets - e
        val empty = remaining.isEmpty()
        registry.save(s.copy(vault = if (empty) null else s.vault, wallets = remaining))
        shred(envFile(walletId)); shred(prevFile(walletId))
        runCatching { bio?.remove(walletId) }
        if (empty) teardownEmptyVault(s.vault)
    }

    /**
     * M-05: deletes everything that could make a deleted vault come back. Only called when the registry
     * has no wallet entries left. The app-scoped MAC keys (transaction journal, Lightning policy) are
     * deliberately NOT touched: they are independent of the vault by design, so old journal data stays
     * readable after the vault is gone. Best effort throughout: the wallet is already unlisted, and a
     * Keystore failure here must not resurrect it in the UI. Residual: a crash in the milliseconds
     * between the registry save and the Keystore deletes would orphan the KEK (unreferenced, unusable
     * without a restored pre-deletion snapshot); there is no registry entry left that names it.
     */
    private fun teardownEmptyVault(vault: VaultConfig?) {
        val v = vault ?: return
        val alias = hex(v.aliasIdHex)
        runCatching { kek.deleteAttemptMacKey(alias) }
        runCatching { kek.delete(alias) }
        runCatching { File(dir, "attempts.bin").delete() }
        runCatching { File(dir, "attempts.mirror").delete() }
        runCatching { blockFile().delete() }
    }

    // ------------------------------------------------------------------ internals

    private fun snapshot(): WalletRegistry.Snapshot = try {
        registry.load()
    } catch (_: Exception) {
        throw CustodyException(CustodyException.Reason.CORRUPTED)
    }

    private fun entry(id: String) = snapshot().wallets.firstOrNull { it.walletIdHex == id } ?: throw CustodyException(CustodyException.Reason.UNKNOWN_WALLET)

    private fun loadEnvelope(e: WalletEntry): StoredEnvelope {
        val f = envFile(e.walletIdHex)
        if (!f.exists()) throw CustodyException(CustodyException.Reason.CORRUPTED)
        val env = try {
            EnvelopeCodec.parse(f.readBytes())
        } catch (x: EnvelopeFormatException) {
            // A newer envelope version is refused without touching the file (no downgrade rewrite).
            throw CustodyException(if (x.error == EnvelopeError.UNSUPPORTED_VERSION) CustodyException.Reason.UNSUPPORTED_VERSION else CustodyException.Reason.CORRUPTED)
        }
        val v = snapshot().vault
        // Binding checks: the file must belong to this registry entry (no swapping/mixing of envelopes).
        if (hexOf(env.materialId()) != e.walletIdHex || hexOf(env.expectedPubkey()) != e.publicKeyHex ||
            env.materialKind != e.materialKind || env.derivationProfile != e.derivationProfile || env.accountIndex != e.accountIndex ||
            (e.state == WalletState.ACTIVE && v != null && (hexOf(env.vaultId()) != v.vaultIdHex || hexOf(env.aliasId()) != v.aliasIdHex))
        ) throw CustodyException(CustodyException.Reason.CORRUPTED)
        return env
    }

    private fun quarantineAll() = synchronized(vaultLock) {
        val s = snapshot()
        registry.save(s.copy(wallets = s.wallets.map { if (it.state == WalletState.ACTIVE) it.copy(state = WalletState.QUARANTINED) else it }))
    }

    private fun mapKek(e: KekException) = CustodyException(
        when (e.kind) {
            KekException.Kind.INVALIDATED -> CustodyException.Reason.KEY_INVALIDATED
            KekException.Kind.NOT_FOUND -> CustodyException.Reason.KEY_MISSING
            KekException.Kind.AUTH_REQUIRED -> CustodyException.Reason.AUTH_REQUIRED
            KekException.Kind.BAD_TAG -> CustodyException.Reason.CORRUPTED
            KekException.Kind.UNAVAILABLE -> CustodyException.Reason.KEYSTORE
        },
    )

    private fun WalletEntry.toInfo() = WalletInfo(
        walletIdHex, name, CustodyProviderId.entries.first { it.code == providerId }, materialKind == PendingMaterial.KIND_BIP39,
        AccountProfile.ofId(derivationProfile) ?: AccountProfile.NONE, accountIndex, SolanaPublicKey.of(hex(publicKeyHex)),
        seedGroupHex, createdAtMs, state,
    )

    private fun envFile(idHex: String) = File(envDir, "$idHex.lwle")
    private fun rand(n: Int) = ByteArray(n).also(random::nextBytes)

    private fun validName(name: String): String {
        val t = name.trim()
        if (t.isEmpty() || t.length > WalletRegistry.MAX_NAME || t.any { it.isISOControl() }) throw CustodyException(CustodyException.Reason.BAD_NAME)
        return t
    }

    companion object {
        /** Reserved 16-byte alias ID, independent of random per-vault aliases. */
        private val TX_JOURNAL_KEY_ID = "lw.tx.journal.v1".toByteArray(Charsets.US_ASCII)
        private val TX_JOURNAL_MAC_DOMAIN = "LockWallet/TxJournal/v1\u0000".toByteArray(Charsets.US_ASCII)
        /** After this many reverts the upgrade is paused (the legacy envelope keeps working). */
        private const val MAX_REVERTS = 2
        /** M-01: the upgrade-block pause expires after 30 days without a new revert (see [upgradeBlocked]). */
        private const val UPGRADE_BLOCK_TTL_MS = 30L * 24 * 60 * 60 * 1000
        /** M-06: an unconfirmed `.lwle.prev` older than this is dropped at startup (see [recoverInterruptedUpgrades]). */
        private const val PREV_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private val LIGHTNING_POLICY_KEY_ID = "lw.lightning.v1!".toByteArray(Charsets.US_ASCII)
        private val LIGHTNING_POLICY_MAC_DOMAIN = "LockWallet/LightningPolicy/v1\u0000".toByteArray(Charsets.US_ASCII)

        internal fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        internal fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
