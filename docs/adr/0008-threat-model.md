# ADR 0008 — Threat model and adversaries

- **Status:** Accepted — see `docs/threat-model.md`
- **Date:** 2026-11-19
- **Spec:** LOCK WALLET v2.0 + v2.1 + v2.2 (+ owner prompt 1.2); see `docs/errata.md`.

## Context
Spec §3, v2.2 §9/SEC-03 and external reviews.

## Decision
A living matrix in `docs/threat-model.md`, updated before each gate that adds attack surface (RPC, staking, confidential balance).

## Rejected alternatives
A list of controls without adversaries.

## Consequences
Every control has a test and an owner (gate).

## Residual risk
See the matrix.

## Evidence
Spec §3; v2.2 §9.

## Test
Review at each gate.

## Condition for reopening
New attack surface.
