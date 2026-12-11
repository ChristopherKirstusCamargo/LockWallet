# ADR 0021 — Biometric unlock (alternative to the PIN)

- Status: accepted (3.0.0)
- Context: product requirement — unlock with a fingerprint instead of typing the PIN, without giving up security.

## Decision

1. **Dedicated Keystore key**: an RSA key pair (3072 bits; 2048 on StrongBox), `PURPOSE_DECRYPT`, OAEP-SHA-256,
   `setUserAuthenticationRequired(true)` + `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` (authentication
   **per use**, strong biometrics only, no device credential), `setInvalidatedByBiometricEnrollment(true)`,
   `setUnlockedDeviceRequired(true)` when a screen lock exists. A new random alias on every activation; never
   silently overwritten or recreated.
2. **Per-wallet record** (`bio/<id>.lwbio`): a random AES-256 key encrypted with the **public** key (no prompt,
   which is why it can be written right after a PIN unlock) and the material encrypted with AES-GCM; the AAD binds the record to
   the wallet, the current alias and the hash of the LWLE envelope header (changing the PIN ⇒ the old record is discarded).
   A strict exact-size parser; any error ⇒ the record is ignored and deleted, and the PIN keeps working.
3. **A single prompt**: `BiometricPrompt` with `CryptoObject(Cipher RSA)`; the private key only decrypts the AES key after
   the biometric check. The opened material is verified by re-deriving the public key (same as the PIN path).
4. **Policy** (state `bio/state.lwbs`, authenticated with HMAC-SHA256 under a companion Keystore key — editing the
   file disables the feature, never extends it): biometrics only replace the PIN if
   - it is the same boot as the last correct PIN (reboot ⇒ PIN) and the monotonic clock has not gone backwards;
   - at most **72 h** have passed since the last PIN (the same rule Android uses for “strong authentication”);
   - there is no pending PIN failure and no attempt lockout.
5. **Current scope (revised on 2026-11-21)**: biometrics only unlock viewing the app.
   **Every signature** (send, stake and confidential balance), as well as viewing the phrase, exporting LWRP, adding
   an account, creating/sealing a wallet and enabling biometrics itself, requires the PIN. The rule is enforced in custody:
   biometric sessions are refused by `signApproved` and by confidential-balance signing, as well as by
   `words/exportLwrp/toPending/pinVerification`; it does not depend on the UI alone.
6. **Failures never delete anything**: cancel, wrong biometric, invalidated key ⇒ back to the PIN keypad; this does not count
   as a PIN attempt. Invalidation (new fingerprint enrolled, screen lock removed) ⇒ the feature is turned off with a
   notice; the PIN keeps working.
7. **Off by default**; the update from 2.0.0 arrives disabled (no record exists). Turning it on requires the PIN at that moment.

## Trade-off

- The material now also exists encrypted under a second (biometric) key. An attacker needs the user's biometrics
  **or** a compromise of the TEE/StrongBox — the same level that already protects the KEK. In exchange, the PIN is typed less
  often just to view the wallet.
- Biometrics are “something you are”: they can be coerced (duress, a sleeping user). In the current behavior, this authorization
  only opens the view; it does not sign transactions. The default window is 24 h (configurable, see the addendum), “Lock
  now” requires the PIN until the next correct PIN, and every signature remains PIN-only. Even so, coercion can expose
  balances and displayed data; anyone who finds that unacceptable should keep biometrics turned off.
- Rejected alternative: wrapping the PIN key with a biometric AES key — in PIN+biometric mode it would require two
  prompts; and a key with `AUTH_DEVICE_CREDENTIAL` would allow the device PIN in place of the wallet PIN.

## Addendum (final version) — configurable window and “Lock now”

- The maximum time without a PIN is now configurable: **1, 4, 24 (default) or 72 h**. Shortening takes effect immediately; **lengthening requires the
  PIN** (enforced in custody: a longer `setWindow(viaPin=false)` ⇒ `SecurityException`).
- **“Lock now”** (Settings) writes `lockdown=true` to the policy state and locks the app; biometrics are
  refused (`PIN_LOCKDOWN`) until the next correct PIN.
- State v2 (36-byte body: + window + flag), sealed by the same Keystore HMAC; edited ⇒ biometrics disabled;
  state v1 (no window) is read with the 24 h default.
- Boot counter unavailable (−1) ⇒ always `PIN_AFTER_RESTART` (previously only the uptime check applied).
