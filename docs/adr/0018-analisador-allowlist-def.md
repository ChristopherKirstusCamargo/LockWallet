# ADR 0018 — Transaction Security Analyzer: closed allowlist for Phases D/E/F

Status: accepted (2026-11-19). Complements ADR 0006 (parser/allowlist) and ADR 0010 (state machine).

## Context
The spec forbids blind signing: the user approves exactly what the bytes say. Phases D (SOL), E (SPL/Token-2022) and F (native staking) need new instructions.

## Decision
1. The analyzer (`core/solana/analyzer`) decodes **only** legacy messages (v0/v1 refused: E-19) and accepts only this closed list:
   System Transfer(2), CreateAccountWithSeed(3 — owner must be Stake, space 200, address re-derived);
   ComputeBudget SetComputeUnitLimit(2)/SetComputeUnitPrice(3) (at most one of each; the app does not emit them by default);
   Token/Token-2022 TransferChecked(12) and CloseAccount(9); ATA CreateIdempotent(1);
   Stake Initialize(0)/Delegate(2)/Split(3)/Withdraw(4)/Deactivate(5)/Merge(7).
2. Exactly 1 signer, which is the fee payer = the wallet; every authority = the wallet; no lockup or custodian; no account writable without need; sysvars in a fixed position; Initialize/Split destinations created in the same transaction.
3. With context (read from the network before the review): mint/decimals/program/owner of every token account, Token-2022 policy (ADR/E-26), frozen account, delegate, validator list (`getVoteAccounts`).
4. Custody (`UnlockedWallet.signApproved`) **re-runs the static analyzer** and checks the hash of the reviewed message before signing; any divergence ⇒ `NOT_APPROVED`.
5. The text shown to the user is generated from the decoded operations (`TxText`), not from the app's intent.

## Consequences
Any instruction outside the list ⇒ block (not a warning). Oracle: `tools/oracle/generate_tx_fixtures.py` builds the messages with solders and **executes** them in LiteSVM (10 positive, 24 negative) — `fixtures/vectors/tx-oracle.json`.

## Phase E (tokens) — app rules
- The token list comes only from on-chain data (`getTokenAccountsByOwner` on both programs + `getMultipleAccounts` for the mints); name/symbol from Metaplex (legacy) or TokenMetadata inside the mint itself (Token-2022, pointer = the mint), always labeled "unverified"; a local monochrome avatar (no remote images).
- Sending: source and mint are re-read from the network at review time; destination = a wallet ⇒ derived ATA; missing ATA ⇒ `CreateIdempotent` in the same tx, shown in the review with the deposit; a pasted token account is accepted only if it belongs to the same mint; frozen destination ⇒ refused.
- Closing an account: only when empty (or wSOL), not frozen, with no other close authority; the deposit returns to the wallet.

## Phase F (native staking) — app rules
- Never liquid staking. Accounts are `createWithSeed(wallet, "stake:N", Stake)` (1 signer; discovered without `getProgramAccounts`, which is tried only as a complement).
- Create = CreateAccountWithSeed(amount + rent reserve from the RPC for 200 bytes) + Initialize(staker = withdrawer = wallet, no lockup) + Delegate. Amount ≥ `getStakeMinimumDelegation`.
- Validators only from `getVoteAccounts` (commission, active stake, delinquency); no invented APY; delinquent/high commission ⇒ warning; validator not in the list ⇒ block (analyzer with context re-read at review time).
- Deactivate (active/activating), withdraw everything (inactive/undelegated), split (new account with prepaid reserve; minimum on both sides), merge (same state and validator; simulation is the final arbiter). Accounts with another authority, a lockup or a custodian: read-only (we never change authorities — T-24).
- The per-epoch lifecycle (activating/active/deactivating/inactive) is an estimate without StakeHistory and is labeled as such; last-epoch rewards come from `getInflationReward`.
