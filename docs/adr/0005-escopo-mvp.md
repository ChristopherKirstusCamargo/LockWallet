# ADR 0005 — Scope, phases and delivery order

- **Status:** Accepted (updated with prompt 1.2)
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §2 and §18 (Devnet MVP A–E; staking F; audit I). The owner wants the complete product in a single delivery (wallet, sending, native staking).

## Decision
A single final delivery, built through internal gates in order A→I; each gate only advances with green tests. Mainnet stays disabled in every build until an external audit (non-negotiable requirement §2.3). See `docs/scope-debate.md`.

## Rejected alternatives
Skipping gates to save time; enabling mainnet before an audit.

## Consequences
The delivery is larger and arrives all at once; later-phase features inherit an already tested parser and custody layer.

## Residual risk
Later-phase features are not audited until phase I.

## Evidence
Product requirement, 2026-11-19; spec §18.

## Test
The `verifyForbiddenApis` guard prevents a mainnet endpoint in the code.

## Condition for reopening
A formal decision by the owner after the audit.
