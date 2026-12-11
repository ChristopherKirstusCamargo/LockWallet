# ADR 0006 — Allowlist parser, unknown transactions and Token-2022

- **Status:** Accepted (contract); implementation in Gate A4
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §13.5, §14; v2.1 §5; review: v2.0 accepted simple Token-2022 metadata, v2.1 denies everything.

## Decision
Closed allowlist: System Transfer (u32 2 LE + u64), legacy SPL Token TransferChecked (12 + u64 + u8), ATA CreateIdempotent (0x01), Compute Budget SetComputeUnitLimit (0x02+u32) and SetComputeUnitPrice (0x03+u64), at most one of each, before the business instructions. Legacy messages only; v0/v1 are refused with the message “format not supported by Lock Wallet (scope decision)” — the network does accept v1. **Token-2022: everything blocked** (erratum E-08; v2.1 prevails). Phase F adds instructions (Stake) only through a versioned extension of this allowlist, each one with fixtures checked against an oracle.

## Rejected alternatives
A blocklist; recognizing only the program ID; interpreting an unknown format as legacy.

## Consequences
Programs outside the allowlist are refused until they are modeled (no blind signing).

## Residual risk
Allowlisted programs may have bugs of their own.

## Evidence
IDs checked against solders (G6-IDS).

## Test
Gate A4: positive/negative vectors per instruction vs the Solana SDK/solders.

## Condition for reopening
A new instruction or the v1 format, with a parser and fixtures.
