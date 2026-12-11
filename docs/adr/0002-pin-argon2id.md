# ADR 0002 — PIN, encoding, Argon2id, per-use authentication and limits without biometrics

- **Status:** Accepted — implemented in Phase B (`Pin`, `EnvelopeCrypto`, `AndroidKeystoreKekStore`)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §6.2–6.3, v2.1 §1–2, v2.2 SEC-02, prompt 1.2 (6-digit PIN + BIOMETRIC_STRONG preferred; 5 failures ⇒ 1 h lockout).

## Decision
- **PIN encoding:** ASCII digits `0`–`9` only (0x30–0x39); other Unicode digits (e.g. `٣`, `３`) are rejected at input, never converted. Bytes = ASCII. Length 6–12; default 6 (convenience), ≥ 8 recommended. Kept in a CharArray/ByteArray and wiped in `finally`.
- **KDF:** Argon2id v=0x13, 32-byte output, random 16-byte salt. Profile `0x01` (m=19456 KiB, t=2, p=1) remains only to read legacy vaults. New writes use `0x02` (m=65536 KiB, t=3, p=1), always through a fixed allowlist. The new profile raises the offline cost, but it does not turn a 6-digit PIN into a high-entropy secret; the per-use KEK remains a separate defense. Benchmarking on real Android devices is still mandatory.
- **New vaults:** a KEK with `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` (auth-per-use) is mandatory, released only through `BiometricPrompt.CryptoObject`. Creation also requires a secure screen lock and enrolled strong biometrics. There is no new `PIN_ONLY` option in the interface. **Compatibility:** old `PIN_ONLY` vaults remain readable, but the Security Center flags them as a risk; the KDF migration does not change the KEK or the authentication mode.
- **Generic error:** a wrong PIN, an invalid tag and a tampered blob produce the same result for the UI.

**Implementation:** the UI offers 6, 8, 10 or 12 digits, with 8 as the default for new vaults, and refuses sequences/repeated digits; the KEK uses `setUnlockedDeviceRequired` when a screen lock exists and `setInvalidatedByBiometricEnrollment(true)`; StrongBox is requested only if `FEATURE_STRONGBOX_KEYSTORE` is present, and the actual security level is read from `KeyInfo`. Unlock order: PIN entered → BiometricPrompt(CryptoObject) → write-ahead counter → KEK unwrap → Argon2id with the stored profile → DEK → material → pubkey. Adding a wallet requires two biometric confirmations (verify PIN + seal), because auth-per-use authorizes a single operation. For legacy `0x01` envelopes, the first successful open prepares `0x02` and only replaces it after validation and an atomic rename.

## Rejected alternatives
A mandatory alphanumeric password for everyone (hurts UX; offered as the optional “high-entropy secret”); normalizing Unicode digits (ambiguous); a weaker Argon2id for the sake of UX.

## Consequences
The Security Center distinguishes a “convenience PIN”, a “high-entropy secret” and “hardware-bound per-use authentication”.

## Residual risk
6 digits ≈ 20 bits: KDF profile `0x02` makes offline attempts more expensive, but it does not replace higher entropy or per-use authentication. Legacy `PIN_ONLY` vaults remain more exposed until they are restored into a new vault. The 64 MiB / 3-pass profile needs benchmarking on the A54 and on lower-end Android devices; there is no physical measurement yet.

## Evidence
OWASP Password Storage Cheat Sheet (G3-1); RFC 9106; Android Keystore auth docs (G2-1).

## Test
Existing tests cover rejection of non-ASCII digits, the RFC 9106 Argon2id vector + an independent oracle, and wrong PIN ≡ tampered blob. Tests were added for profile `0x02` and the v1→v2 migration, but they have not yet been run after this change. CI and physical-device validation (including Argon2id time/memory and the KEK being unusable outside BiometricPrompt) remain pending.

## Condition for reopening
Benchmarks showing unacceptable DoS/UX, or a new hardware API (e.g. a public Weaver).
