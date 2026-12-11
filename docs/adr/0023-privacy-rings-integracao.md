# ADR 0023 — Solana Privacy Rings (Helius)

- **Status:** Accepted. Active in the final release (Mainnet, SOL only).
- **Date:** 2026-11-22, revised on 2026-11-26.

## Context

Lock Wallet is a self-custody Android wallet with no backend of its own, encrypted local custody and a transaction
analyzer with a closed allowlist: nothing is signed just because it came from an SDK.

The Solana Privacy Rings (Helius) Default Ring is a permissionless confidential ring. In a private transfer, the
asset and the amount are encrypted; the source and destination addresses remain public. Deposits (from the public balance
into the confidential one) and withdrawals (back to public) reveal the address, asset and amount. **This is amount
confidentiality, not anonymity.** Anonymous Custom Rings are not part of the integration.

## Decision

### Scope

- Mainnet only and SOL only. SPL and Token-2022 are out of scope.
- Operations: deposit, confidential transfer between Shielded Addresses and public withdrawal (including back
  to the wallet itself).
- A **dedicated** Helius endpoint, configured by the user in the **Private** tab: HTTPS, host `helius-rpc.com` (or a
  subdomain), a non-empty `api-key`, and the Mainnet genesis hash checked on the endpoint itself before saving. The
  `/v1/spr` traffic (indexer and prover) never uses the regular or the secondary RPC, and the regular RPC is never promoted to a
  privacy endpoint. Without an endpoint, the operation is refused before the PIN is requested. Saving or removing the endpoint closes the
  confidential session.
- The URL is stored in local preferences (excluded from Android backup). The interface shows only the host, never the key; the
  edit field is masked.

### Native bridge and custody

- The `native/privacy-ring` crate pins the Rust SDK at commit
  `helius-labs/privacy-rings@42de575202f07adf6cfe9194ae9227445797bd8e` (toolchain 1.98.1, `Cargo.lock`, build
  `--locked`) and is packaged as JNI for `arm64-v8a` and `x86_64`.
- Local custody signs the `TSPP/derive/v1` derivation message only after validating the wallet and requiring the PIN.
  Only that deterministic signature crosses the JNI boundary, never the seed or the private key. The Rust side checks the
  signature against the public key, derives the viewing and nullifier keys and keeps them only in memory
  while the session is open. Leaving the screen, locking the app or cancelling closes the native handle, discards prepared
  operations and zeroes the buffers.
- The bridge uses `UtxoScan`, `LocalShieldedKeys`, `ConfidentialTransaction` and `Submission::finish_unsigned_sync`. The
  SDK neither signs nor broadcasts. The viewing keys are never sent to any service.
- Proofs: Helius remote prover with `SignedTeePolicy::for_network(Mainnet)`; a missing, expired or invalid policy
  blocks.

### Review, signing and sending

- The result prepared by the bridge must match the request: same operation, same amount and, when applicable,
  the same public destination. For transfers, the typed destination is mandatory. Any difference discards the message.
- The Solana V1 message has its own path (it is not converted to Legacy), with a 4,096-byte limit. The displayed and
  capped fee is computed from the message bytes (base cost + declared priority), never from the RPC response
  alone.
- `TxCoordinator` checks Mainnet, blockhash, fee and simulation before authorization. The simulation must return the
  wallet balance after the operation: if the drop exceeds (deposit amount, or zero) + fee + a 0.01 SOL rent
  margin, the operation is refused; it is also refused if the simulated balance is missing.
- The final signature happens in `:custody:local`, with its own PIN prompt and native validation of the bytes, hash, operation and single
  use. The signed record is written before broadcast; the same bytes are sent to the configured endpoints.
- Send protections apply here: confidential transfers and withdrawals to third parties count toward the daily limit and
  respect “Contacts only”.
- The journal stores only public and operational data (signature, state, fee, blockhash); amount, asset and mint are
  null. The confidential balance is queried again from the indexer and decrypted locally; it is never stored.

### Interface

- A dedicated **Private** tab in the bottom bar: feature state, what is visible in each operation, endpoint
  configuration and access to the operations.
- The regular send forms state that the transfer is public. The review distinguishes deposit, confidential
  transfer and public withdrawal, without using “anonymous” or “fully private”.

## Failures

RPC, indexer, proof/TEE, simulation, blockhash or custody errors block signing. There is no fallback to a
public send and no balance presumed to be zero.

## Residual risks

- The Helius endpoint sees the addresses involved, the timing and the device's IP address.
- The remote prover depends on Helius's TEE policy.
- A colluding endpoint and secondary server can lie in the simulation.
- No external audit and no test with real funds on a physical device in this environment.

## Tests

`cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib`; `CoordinatorTest` (V1 fee, balance
change, missing simulated balance); flow and interface tests for the Private tab.
