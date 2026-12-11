# ADR 0009 — Local back-off, rollback and anti-rollback limits

- **Status:** Accepted — implemented in Phase B (`PinAttemptLimiter`)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §11; prompt 1.2: 5 wrong PINs ⇒ 1 h lockout, persistent, never wipes the wallet.

## Decision
Write-ahead counter (persisted synchronously before Argon2id) in transactional storage; `elapsedRealtime` clock + boot count; after 5 failures: 1 h (prompt 1.2), then doubling up to 24 h. A write failure ⇒ authentication fails closed, data preserved. The wallet is never wiped. Recovery through the phrase/LWRP is always available.

**Implementation:** 1–4 ⇒ 0; 5 ⇒ 1 h; 6 ⇒ 2 h; 7 ⇒ 4 h; 8 ⇒ 8 h; 9 ⇒ 16 h; ≥ 10 ⇒ 24 h. Two checksummed copies (the more restrictive one wins); both missing/corrupted while a vault exists ⇒ “one attempt before lockout”; a reboot (different BOOT_COUNT) restarts the lockout for its full duration. A write failure ⇒ authentication refused.

## Rejected alternatives
Wiping the wallet after N failures (loss of funds); trusting the wall clock.

## Consequences
A locked-out user waits; they can restore on another device.

## Residual risk
Root/snapshots can restore an old counter — back-off is a UX defense, not a cryptographic boundary.

## Evidence
Spec §11.2.

## Test
Phase B: fake clock, crash between the increment and the KDF, removed/stale file.

## Condition for reopening
A public hardware monotonic-counter API.
