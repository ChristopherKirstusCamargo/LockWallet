# ADR 0012 — Memory policy and best-effort zeroization

- **Status:** Accepted — applied in Phase A
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §8.

## Decision
`SecretBytes` (owns its buffer, redacted `toString`, `close()` zeroes it), secret APIs without `String` (enforced by a reflection test), exceptions without bytes/words, intermediate PBKDF2/HMAC/SLIP-0010 buffers wiped in `finally`. Wording: “reduces how long secrets stay in memory and attempts to wipe buffers”.

**Phase B/C:** material lives only in `:custody:local` (`PendingMaterial`/`UnlockedWallet`, `close()` zeroes it); the UI receives words as a `CharArray` and draws them on a Canvas (no `String`), the PIN lives in the keypad's own `CharArray`, and everything is wiped in `onDispose`/`onStop`. Accepted limitations: the Compose `TextField` (typed phrase/key/password) and `java.text.Normalizer` (non-NFC LWRP password) create a `String`.

## Rejected alternatives
Native code for zeroization.

## Consequences
A small cost from controlled copies.

## Residual risk
BC copies keys internally (`KeyParameter`); ART/GC can move data.

## Evidence
Spec §8.

## Test
`SecretHygieneTest`, `Bip39ValidationTest.exceptionMessagesNeverContainWords`.

## Condition for reopening
A library with controllable buffers.
