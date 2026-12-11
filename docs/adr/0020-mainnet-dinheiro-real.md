# ADR 0020 — 2.0.0: Mainnet (real funds), security review and new design

- **Status:** Accepted
- **Date:** 2026-11-19
- **Spec:** v2.0 §17 (gates), §20 (network); ADRs 0010, 0018, 0019; errata E-36..E-45.
- **Project decision:** enable the main network for real funds, with no test networks, after an aggressive security review.

## Decision
1. **Mainnet only in the app.** Devnet/Testnet, faucet and airdrop are removed from the app (`Cluster.usable` is MAINNET only). The CI rule
   `TEST_CLUSTER` prevents test endpoints, `requestAirdrop` or faucets from returning to production code.
2. **Default endpoints:** primary `https://api.mainnet-beta.solana.com`, secondary `https://solana-rpc.publicnode.com`
   (public, keyless, no telemetry). Reads with fallback (also on `RPC_ERROR` and on rate limits, with a
   900 ms wait); **sends go to every endpoint** (same bytes). Custom RPC: HTTPS only, genesis hash checked
   (Mainnet), nothing is saved if it diverges; “Restore default”.
3. **Fee and compute budget (own transactions):** `SetComputeUnitLimit` (simulated units + margin; plain SOL
   = 1,500 CU) + `SetComputeUnitPrice` = p75 of `getRecentPrioritizationFees`, clamped to [20,000, 2,000,000]
   µlamports/CU and to **0.001 SOL** of total priority fee. Displayed fee = max(local calculation, `getFeeForMessage`).
4. **Fee ceiling in the analyzer:** priority > 0.005 SOL (5,000,000 lamports) ⇒ `FEE_TOO_HIGH` (block); a fee that cannot be
   calculated ⇒ block. The review shows “Maximum fee”.
5. **Evidence-based expiry (anti double payment):** EXPIRED only if the primary says `isBlockhashValid=false` **and**, when there is
   a secondary, it is reachable and confirms: null signature status, height > `lastValidBlockHeight` and an invalid
   blockhash. Otherwise the state stays UNKNOWN (the user is not invited to resend).
6. **JSON-RPC responses:** `id` is checked; responses to another request are rejected.
7. **App:** package `com.lockwallet.app`, `versionCode 2` — installs as a **new** app (1.0.0 data does not migrate; 1.0.0
   was test-network only).
8. **2.0 design (ADR 0017 revised):** two monochrome themes (black glass / light), green/red only for price
   changes; bottom sheets **inside the window** (never Dialog/Popup: separate windows inherit neither FLAG_SECURE nor
   `filterTouchesWhenObscured`); a “?” icon on every option that may raise questions (what it is / what it is for / example);
   a strict lock gate at the top of the UI; pasting the phrase clears the clipboard.

## Why enable it
The review (CHANGELOG 2.0.0, threat model T-48..T-57) found and fixed every known high/medium/low issue;
`ciCheck` is green; adversarial tests (lying RPC, malformed responses, fuzzing, races, process death,
lockout, overlays, logs) pass; a real Mainnet simulation against the public RPC validated the message format and the fee.

## Residual risks (stated honestly)
- **No external audit** (spec §17.4 recommends one before real funds) and **no physical-device test with real funds
  in this environment**. Recommendation: start with small amounts.
- An RPC can lie about balance, rent and simulation (T-34); the analyzer checks local bytes, not the truth of the network.
- A custom RPC without a secondary ⇒ expiry depends on it alone.
- Token-2022 ATA rent is estimated; the keyboard (IME) may learn text (we use a password keyboard); phrase strings
  in `TextField` (ADR 0012).
