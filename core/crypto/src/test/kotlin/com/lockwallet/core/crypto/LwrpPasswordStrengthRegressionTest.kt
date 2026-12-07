package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpPasswordException
import com.lockwallet.core.crypto.lwrp.LwrpPayload
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M-32 regression tests (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * Finding: [LwrpCipher.encodePassword] only checks NFC/UTF-8 and a byte-length window
 * (16–256 B; 20 B minimum for new exports). There is no entropy, repetition, sequence or
 * common-password check anywhere in `app/`/`core/`/`custody/`, so `aaaaaaaaaaaaaaaaaaaa`
 * (20 B) is accepted as an export password and the Argon2id output is used directly as the
 * AES-256-GCM key. Whoever obtains the `.lwrp` file can brute-force/dictionary-attack such a
 * password offline.
 *
 * The RED tests assert that trivially weak passwords are rejected by [LwrpCipher.encodePassword]
 * and by [LwrpCipher.seal]. They deliberately assert only the exception TYPE
 * ([LwrpPasswordException], any [com.lockwallet.core.crypto.lwrp.LwrpPasswordError]), so the
 * fix is free to implement the check as an entropy threshold, a blocklist, or a new
 * `LwrpPasswordError` value. The guard tests pin the existing contracts the fix must keep:
 * the generated 8-word password and the already-accepted mixed 16-byte password must still
 * be accepted (see also [LwrpCipherTest.passwordRules]).
 */
class LwrpPasswordStrengthRegressionTest {

    /** Passwords with ~0–20 bits of entropy that must never protect a wallet backup. */
    private val weakPasswords = listOf(
        "aaaaaaaaaaaaaaaaaaaa", // M-32's own example: 20 × 'a'
        "11111111111111111111", // 20 × '1'
        "passwordpasswordpassword", // repeated dictionary word, 24 B
        "12345678901234567890", // digit sequence, 20 B
        "qwertyqwertyqwerty12", // keyboard walk, 20 B
    )

    /** RED on 5.12.0: every weak password is accepted today. */
    @Test
    fun weakPasswordsAreRejectedByEncodePassword() {
        for (weak in weakPasswords) {
            val thrown = runCatching {
                LwrpCipher.encodePassword(weak.toCharArray()).close()
            }.exceptionOrNull()
            assertTrue(
                "M-32: weak password must be rejected: '$weak' (got ${thrown ?: "accepted"})",
                thrown is LwrpPasswordException,
            )
        }
    }

    /** RED on 5.12.0: a weak export password seals a backup today. */
    @Test
    fun weakPasswordIsRejectedWhenSealing() {
        val o = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases")[2].asJsonObject
        val material = o["material_hex"].asString.hex()
        val pub = o["pubkey_hex"].asString.hex()
        LwrpPayload.bip39(material, DerivationProfile.ofId(o["profile"].asInt)!!, o["account_index"].asInt, pub)
            .use { payload ->
                val thrown = runCatching {
                    LwrpCipher.seal(payload, "aaaaaaaaaaaaaaaaaaaa".toCharArray())
                }.exceptionOrNull()
                assertTrue(
                    "M-32: sealing with 'aaaaaaaaaaaaaaaaaaaa' must be rejected (got ${thrown ?: "sealed"})",
                    thrown is LwrpPasswordException,
                )
            }
    }

    /** Guard (GREEN on 5.12.0, must stay green): the generated 8-word password is accepted. */
    @Test
    fun generatedPasswordIsStillAccepted() {
        val pw = LwrpCipher.generatePassword()
        try {
            LwrpCipher.encodePassword(pw, LwrpCipher.MIN_EXPORT_PASSWORD_BYTES).close()
        } finally {
            pw.fill('\u0000')
        }
    }

    /** Guard (GREEN on 5.12.0, must stay green): already-accepted mixed passwords stay valid. */
    @Test
    fun strongMixedPasswordsAreStillAccepted() {
        // Pre-existing contract from LwrpCipherTest.passwordRules.
        LwrpCipher.encodePassword("sixteen chars!!!".toCharArray()).close()
        LwrpCipher.encodePassword("Blue-Fjord-88-harbor-tiger-mosaic!".toCharArray()).close()
        LwrpCipher.encodePassword("a sufficiently strong backup password".toCharArray()).close()
    }
}
