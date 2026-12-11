# ADR 0022 — Recommended validators (curated block) and advanced staking mode

- Status: accepted (4.0.0)
- Context: product requirement — “New stake” should not start with a search across ~1,000 validators, but with a block of at
  least five established, safe options; the full list/search/paste-address flow sits behind “Advanced”.
  Still **native staking only** (the Solana Stake program; never liquid staking, pools or receipt tokens).

## Objective criteria (all required at review time)

| # | Criterion | How it was measured | Threshold |
|---|---|---|---|
| C1 | Long track record | epoch of first stake (`first_epoch_with_stake`, Stakewiz) | ≤ epoch 350 (≈ 2 years or more; current epoch 1091) |
| C2 | Online, not delinquent | `getVoteAccounts` (`current` list, not `delinquent`); Stakewiz `uptime` and `vote_success` | present in `current`; uptime ≥ 99.9%; votes ≥ 99.8% |
| C3 | Reasonable, stable commission | `commission` from `getVoteAccounts` (percentage) | ≤ 5% |
| C4 | Does not concentrate the network | outside the superminority (the smallest group of the largest validators that adds up to > 1/3 of active stake), computed by us from `getVoteAccounts`; Stakewiz `above_halt_line=false` | outside; weight ≤ 1% |
| C5 | Known operator | operator website and public identity; consistent on-chain name | yes |
| C6 | Diversity | different country/data center (ASN) from each other; ASN concentration (Stakewiz) | < 5% per ASN |

Excluded by criterion (examples): Helius, Figment, Galaxy, Binance, Staking Facilities (superminority or weight > 1%);
Everstake, P2P.org, Kiln, Coinbase, Kraken (5–10% commission and/or high weight); Laine and Block Logic (good, but both on the
same TeraSwitch ASN with ~27% concentration); pools/LSTs (JitoSOL etc.) because they are liquid staking.

## Selected list (verified on-chain on 2026-11-19, epoch 1091)

| Validator | Vote account | Identity (node) | Commission | Active stake | % of network | Since | Location |
|---|---|---|---|---|---|---|---|
| Shinobi Systems | `BLADE1qNA1uNjRgER6DtUFf7FU3c1TWLLdpPeEcKatZ2` | `Ninja1spj6n9t5hVYgF3PdnYz2PLnkt7rvaw3firmjs` | 0% | 1,381,585 SOL | 0.32% | epoch 160 | USA (Hurricane Electric) |
| Solana Compass | `EARNynHRWg6GfyJCmrrizcZxARB3HVzcaasvNa8kBS72` | `CMPSSdrTnRQBiBGTyFpdCc3VMNuLWYWaSkE8Zh5z6gbd` | 0% | 1,451,664 SOL | 0.34% | epoch 242 | Germany |
| Chainflow | `CAf8jfgqhia5VNrEF4A7Y9VLD3numMq9DVSceq7cPhNY` | `2mMGsb5uy1Q4Dvezr8HK2E8SJoChcb2X7b61tJPaVHHd` | 5% | 547,696 SOL | 0.13% | epoch 67 | Sweden |
| Overclock | `AS3nKBQfKs8fJ8ncyHrdvo4FDT6S8HMRhD75JjCcyr1t` | `C1ocKDYMCm2ooWptMMnpd5VEB2Nx4UMJgRuYofysyzcA` | 0% | 1,000,565 SOL | 0.23% | epoch 318 | USA (Datacamp) |
| Stakeconomy | `GNZ1PAAS33davY4Q1BMEpZEpVBtRtGvSpcTH5wYVkkVt` | `4QNekaDqrLmUENqkVhGCJrgHziPxkX9kridbKwunx9su` | 2% | 164,317 SOL | 0.04% | epoch 174 | Luxembourg |
| Nansen | `2NxEEbhqqj1Qptq5LXLbDTP5tLa9f7PqkU8zNgxbGU9P` | `CoG8d9Fp2TFJRkAmrPMiPsGhQWHzdTTVoegEp9svRgmJ` | 0% | 1,610,989 SOL | 0.38% | epoch 302 | Netherlands |

Superminority cutoff at the time: 4,091,807 SOL (all six well below it). All six were in `current` (none in
`delinquent`) with full vote credits over the latest epochs.

Why each one:
- **Shinobi Systems** — veteran independent operator (since epoch 160, ≈ early 2021), author of stakeview.app; 0%, ASN without concentration.
- **Solana Compass** — operator and educational site well known in the community; 0%, 99.99% uptime.
- **Chainflow** — long-standing professional multi-network operator, on Solana since epoch 67 (one of the oldest outside the
  superminority); stable 5%.
- **Overclock** — Overclock Labs, an ecosystem contributor; 0%, 100% uptime.
- **Stakeconomy** — European operator since epoch 174; 2%, 100% uptime.
- **Nansen** — publicly known on-chain analytics company; 0%, no delinquency.

## Live rules (in the app)

1. The list is **a constant in the code** (`Curated.LIST`): name, vote account, node identity and reference commission.
   There is no server and no downloaded list (no backend).
2. Health is **re-read from `getVoteAccounts`** when “New stake” opens and every 60 s while the screen is open (off the
   main thread), and **again at review time** — the decision never relies on what is on screen.
3. Per-validator state:
   - **offline** (`delinquent` list) or **absent** ⇒ removed from the block; notice “N recommended validators hidden”.
   - **node identity different** from the reviewed one, **duplicated vote account** in the response, **impossible commission** ⇒
     treated as absent (a contradictory/hostile response fails closed).
   - **commission increased** (> reference + 2 points, or > 10%) ⇒ shown marked “commission increased” and **cannot be
     chosen**; the review refuses with a clear message.
   - **joined the superminority** ⇒ marked “concentrated” (can still be chosen; explained in the “?” sheet).
4. **Advanced**: opens the full list (top 40 by stake), prefix search and pasting a vote address, with a strong
   warning; a choice outside the block also produces an extra warning in the review (“outside the recommended list”). The analyzer and the
   earlier rules (the validator must exist on the network, warnings for delinquency and for commission ≥ 10%) still apply.
5. Explanations live only in the “?” sheets (Recommended validators, Concentration, Advanced mode).

## Sources (accessed on 2026-11-19, America/Campo_Grande)

- `getVoteAccounts` (commitment `finalized`) on `https://solana-rpc.publicnode.com` — vote accounts, identity,
  commission, active stake, `current`/`delinquent`, `epochCredits`. (The Solana Foundation public RPC returned 429 at
  that moment.)
- Stakewiz public API `https://api.stakewiz.com/validators` — on-chain name, website, first epoch with stake, uptime,
  vote rate, ASN/country, superminority flag (`above_halt_line`).
- Operator websites: shinobi-systems.com, solanacompass.com/staking, solana.chainflow.io, overclock.one,
  stakeconomy.com, nansen.ai.

## Review

Re-evaluate the list on every release: run `getVoteAccounts`, check C1–C6 and update the table and `Curated.LIST`
(the `CuratedValidatorsTest` test fails if the list has < 5 entries, invalid/duplicate keys or a reference
commission above the ceiling).

## Consequences

- Regular users choose between six reviewed options; returns do not depend on finding a validator in a long list.
- A validator can raise its commission **after** you have delegated: the app shows the current commission on the stake account,
  but it does not move the stake on its own (moving requires deactivating and delegating again — the user's decision).
- Curation is an informed opinion, not a guarantee: it is documented here and in the security report.

## Addendum (final version) — ordering by safety and return

Block order: (1) **safety level** — healthy before “concentrated”; offline, absent, changed identity
or increased commission stay hidden/blocked and never move up because of returns; (2) **known estimated return** before
unknown; (3) higher **return index** first; tie-breakers: lower effective commission, higher credits, position
in the list.

- **Effective commission** = the larger of `commission` (%) and `inflationRewardsCommissionBps` from `getVoteAccounts`.
- **Performance** — since Alpenglow (epoch 1064, 2026-10-21) the vote account's `epochCredits` field records
  **reward lamports** (voter share + leader share), which grow with stake; they are no longer vote credits.
  Performance is therefore **reward ÷ active stake** for each of the last 3 complete epochs, divided by the network's
  **stake-weighted median** (healthy validators, at least 3 samples), clamped to 0..1. Epochs up to
  1064 (a different unit; u64::MAX sentinel row during the migration) are ignored. Missing, negative or repeated-epoch data
  ⇒ “no data” (never an advantage). Current active stake approximates the previous epoch's snapshot (the same for everyone).
- **Index** = (1 − effective commission) × performance. It is a relative estimate, not a promise of yield.
- **MEV is not included**: the MEV (Jito) commission is not exposed by standard RPC; inventing it or fetching it from a third-party service
  would violate “no backend/no invented data”. Explained in the ordering “?” sheet.
