# ADR 0010 — Unified state machine, signed bytes and expiry

- **Status:** Accepted — implemented (`TransactionStateMachine`)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
v2.0 §13.1 had no transition to Expired and did not define Cancelled; v2.2 §7.1 had a different machine (erratum E-05).

## Decision
A single machine (`core:solana/tx`). States: DRAFT, PREPARED, SIMULATED, AWAITING_AUTHORIZATION, SIGNED, SUBMITTED, PROCESSED, CONFIRMED, FINALIZED, FAILED, EXPIRED, UNKNOWN, CANCELLED. CANCELLED only before signing. SIGNED → SUBMITTED/UNKNOWN. EXPIRED only from SUBMITTED/UNKNOWN with evidence: height > lastValidBlockHeight **and** a historical lookup (`searchTransactionHistory=true`) without inclusion **and** no divergence between RPCs. Rebroadcast only of the same bytes while height ≤ lastValidBlockHeight. A new transfer only after FAILED/EXPIRED/CANCELLED and a new confirmation. AIRGAP mapping: INTENT→DRAFT, READY_TO_RELAY→SIGNED(+flag), CONSUMED/INVALIDATED reserved (J6). Expiry = 150 **blocks** after the blockhash, measured by lastValidBlockHeight (not slots or time).

## Rejected alternatives
Two machines; a 60 s timer.

## Consequences
Persistence (Phase D) applies the table with compare-and-set and uniqueness (genesis, signature).

## Residual risk
RPCs can collude to lie.

## Evidence
Solana RPC docs (Gate 5, to be revalidated in Phase D).

## Test
`TransactionStateMachineTest`.

## Condition for reopening
A new authorization provider (J6).
