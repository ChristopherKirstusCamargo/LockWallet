# ADR 0011 — Baseline and dynamic security by capability

- **Status:** Accepted
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §4; prompt 1.2 `DeviceSecurityCapabilityManager`.

## Decision
`DeviceSecurityCapabilityManager` (`:custody:local`, Phase B/C) produces observed facts: the KEK's actual securityLevel via `KeyInfo` (STRONGBOX/TRUSTED_ENVIRONMENT/SOFTWARE), `FEATURE_STRONGBOX_KEYSTORE`, BIOMETRIC_STRONG availability, secure screen lock, backup disabled, network, root/bootloader when detectable. Textual states (Available/Unavailable/Enabled/…); no numeric score. Already in Phase A: `FLAG_SECURE` and `filterTouchesWhenObscured` on the whole window; `HIDE_OVERLAY_WINDOWS` + `setHideOverlayWindows(true)` arrive with the phrase/signing screens (Phase C).

## Rejected alternatives
A 1–10 score; blocking withdrawals on rooted devices.

## Consequences
Honest, per-device messages.

## Residual risk
Root detection is heuristic.

## Evidence
Android Keystore (G1-1).

## Test
Robolectric `ManifestAndWindowSecurityTest`; a physical device for KeyInfo.

## Condition for reopening
A new attestation/integrity API.
