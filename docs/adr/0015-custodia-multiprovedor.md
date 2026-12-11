# ADR 0015 — Custody, analyzer and network architecture

- **Status:** Accepted (contract; prompt 1.2)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Prompt 1.2: custody contract, multiple wallets, Transaction Security Analyzer, Network Manager and native staking.

## Decision
- `KeyCustodyProvider` (in `:custody:local`, Phase B): `capabilities()`, `create(len: 12|24)`, `restore(material)`, `publicKeys()`, `sign(validatedMessage): Signature64` — it receives only bytes already approved by the analyzer; it never exposes the seed/key. Implementation: `LocalSecureProvider` (ADR 0001). The provider is recorded per wallet; there is no automatic migration.
- **Transaction Security Analyzer** = the `:core:solana` allowlist parser (ADR 0006) + state verification via RPC; no signature without a summary derived from the bytes.
- **Solana Network Manager** in `:data:rpc` (primary/secondary/custom, pinned genesis hash, back-off, commitments, divergence blocks).
- Native staking (Stake Program; never liquid) arrives as a versioned extension of the allowlist in phase F.

## Rejected alternatives
A single fixed provider with no interface (would make contract tests and review of the custody boundary harder).

## Consequences
The stable interface isolates custody from the rest of the app; signing only ever receives bytes that have already been analyzed.

## Residual risk
New attack surfaces require updating the threat model first.

## Evidence
Prompt 1.2; spec §23.2.

## Test
Contract tests per provider (fakes only in the test source set).

## Condition for reopening
A new custody provider or a change to the signing contract.
