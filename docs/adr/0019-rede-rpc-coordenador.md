# ADR 0019 — Network Manager, RPC client and transaction coordinator

Status: accepted (2026-11-19).

## Decision
- `:data:rpc`: JSON-RPC 2.0 over HTTPS only, no redirects, byte-limited responses, strict JSON (depth 32, exact integers — no floating point). No secret ever leaves the device: only public addresses and already-signed transactions.
- Networks: Devnet and Testnet (Solana Labs public presets). **Mainnet visible but locked** (`Cluster.locked`, `NetworkConfig` refuses to build it; a CI guard forbids mainnet URLs in the code). Every URL (preset or custom) is checked with `getGenesisHash` (10 min cache); a genesis from another network ⇒ refused; the mainnet genesis ⇒ "locked".
- Optional secondary RPC: used only on transport failure and for reconciliation (never to "pick" the most convenient answer).
- Coordinator (`TxCoordinator`): built → analyzed → fee (`getFeeForMessage`, mandatory) → simulated (`simulateTransaction`, mandatory; failure/unavailable ⇒ block) → authorized (PIN/biometrics) → **SIGNED written to disk (atomic journal) before the first send** → sent → confirmed/finalized/failed/expired.
- A `sendTransaction` error (even preflight) ⇒ UNKNOWN, never FAILED: a hostile RPC cannot induce a resend. Rebroadcast only of the SAME bytes while `blockHeight ≤ lastValidBlockHeight`. EXPIRED only with evidence (height > lvbh, null status with history, secondary without divergence). While the wallet has an unresolved tx, a new tx ⇒ BUSY (no double send).
- Blockhash expired between the review and the PIN ⇒ nothing is signed; "Review again" builds a new tx and shows it again.

## Consequences
No in-house backend, no telemetry. The RPC operator sees the IP address and public addresses (stated on the Network screen).
