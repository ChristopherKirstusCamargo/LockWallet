package com.lockwallet.core.crypto

import com.lockwallet.core.crypto.lwrp.LwrpCipher
import com.lockwallet.core.crypto.lwrp.LwrpHeader
import com.lockwallet.core.crypto.lwrp.LwrpKdfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L-47 regression tests (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * Finding: `COMPAT_V1` (Argon2id 19 MiB, t=2) is accepted forever with no warning and no
 * migration. `LwrpHeader.parseFile` accepts both versions, `LwrpCipher.seal()` always writes
 * `STRONG_V2` (64 MiB, t=3), and `openRecoveryPackage` opens v1 and hands over the material
 * without re-packaging, warning, or offering re-export. Offline brute-force against a v1
 * file costs ~3.4x less memory and 1.5x fewer iterations per attempt.
 *
 * The fix must make a legacy open VISIBLE to the caller (warning + migration offer/re-export),
 * without dropping readability of existing v1 backups. Because the exact signal API is the
 * fix's choice, the RED test below accepts any of the conventional signal names listed in
 * [LEGACY_SIGNAL_NAMES] as a member of the opened payload (a `Boolean` getter reporting
 * legacy, or a [LwrpKdfProfile] reporting `COMPAT_V1`), e.g. `LwrpPayload.sourceKdf` or
 * `LwrpPayload.needsMigration`. If the fix names the signal differently, update that list —
 * the contract is "a legacy open must be distinguishable from a STRONG_V2 open", not the name.
 */
class LwrpLegacyProfileRegressionTest {

    /**
     * Accepted names for the legacy/migration signal the fix adds. The fix agent may add a
     * name to this list if it chooses a different, equally explicit one.
     */
    private val LEGACY_SIGNAL_NAMES = setOf(
        "needsMigration", "isLegacy", "legacyKdf", "requiresMigration", "sourceKdf",
        "kdfProfile", "wasLegacy", "migrationRequired", "isLegacyProfile", "sourceKdfProfile",
    )

    private val v1Case = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases")[0].asJsonObject
    private val v1File: ByteArray get() = v1Case["file_hex"].asString.hex()
    private val v1Password: CharArray get() = v1Case["password"].asString.toCharArray()

    /** RED on 5.12.0: a v1 file opens with no legacy/migration signal of any kind. */
    @Test
    fun legacyV1OpenMustSurfaceMigrationSignal() {
        val file = v1File
        assertEquals("fixture must be a legacy v1 file", LwrpKdfProfile.COMPAT_V1, LwrpHeader.parseFile(file).kdf)
        LwrpCipher.open(file, v1Password).use { payload ->
            val members = payload.javaClass.methods.map { it.name } +
                payload.javaClass.declaredFields.map { it.name }
            val signal = members.firstOrNull { it in LEGACY_SIGNAL_NAMES }
            assertNotNull(
                "L-47: opening a COMPAT_V1 package must surface that it is legacy (warning/migration), " +
                    "so the UI can offer re-export as STRONG_V2; no signal found among $LEGACY_SIGNAL_NAMES",
                signal,
            )
            // If the signal is present, it must actually report "legacy" for this file.
            val value = runCatching {
                payload.javaClass.methods.firstOrNull { it.name == signal && it.parameterCount == 0 }
                    ?.invoke(payload)
                    ?: payload.javaClass.getDeclaredField(signal).apply { isAccessible = true }.get(payload)
            }.getOrNull()
            when (value) {
                is Boolean -> assertTrue("legacy signal must be true for a COMPAT_V1 file", value)
                is LwrpKdfProfile -> assertEquals(LwrpKdfProfile.COMPAT_V1, value)
                else -> Unit // any other explicit signal shape: presence is the contract
            }
        }
    }

    /** Guard (GREEN on 5.12.0, must stay green): v1 backups remain readable — the fix warns, it must not lock users out of old backups. */
    @Test
    fun legacyV1FileRemainsReadable() {
        LwrpCipher.open(v1File, v1Password).use { payload ->
            assertEquals(v1Case["material_hex"].asString.hex().size, payload.material.withBytes { it.size })
            assertEquals(
                v1Case["pubkey_hex"].asString,
                payload.expectedPubkey().joinToString("") { "%02x".format(it.toInt() and 0xff) },
            )
        }
    }

    /**
     * Guard (GREEN on 5.12.0, must stay green): the migration path already exists — re-sealing
     * an opened v1 payload produces STRONG_V2 and round-trips. The L-47 fix should use this path
     * (open → warn → re-seal → verify), not invent a new container.
     */
    @Test
    fun legacyV1PayloadReSealsAsStrongV2() {
        val strongPassword = "a sufficiently strong backup password".toCharArray()
        LwrpCipher.open(v1File, v1Password).use { opened ->
            val resealed = LwrpCipher.seal(opened, strongPassword)
            assertEquals(LwrpHeader.VERSION_STRONG, resealed[4])
            assertEquals(LwrpKdfProfile.STRONG_V2, LwrpHeader.parseFile(resealed).kdf)
            LwrpCipher.open(resealed, strongPassword).use { reopened ->
                assertEquals(
                    opened.material.withBytes { it.copyOf().toList() },
                    reopened.material.withBytes { it.copyOf().toList() },
                )
            }
        }
    }
}
