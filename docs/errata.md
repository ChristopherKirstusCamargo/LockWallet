# Consolidated errata v2.0 / v2.1 / v2.2 (+ prompt 1.2)

Precedence: non-negotiable requirements v2.0 → v2.1 → v2.2 → ADRs → official docs. Each row is a closed decision.

| ID | Conflict / old text | Decided resolution | Where |
|---|---|---|---|
| E-01 | LWRP v2.0: size 62 B–1 MiB × fixed payload in v2.1 | Exact size = 110 + material_length ∈ {126,130,134,138,142,174}; validated before the KDF | ADR 0004, `Lwrp.kt` |
| E-02 | account_index u32 without a limit | Reject ≥ 2^31 (hardened index) in LWRP, the envelope and derivation | ADR 0003/0004 |
| E-03 | Entropy only 16/32 B (v2.0 §6.1) | 16/20/24/28/32 B for restore/LWRP; creation with 12 or 24 words (prompt 1.2) | ADR 0003 |
| E-04 | LWRP password of 8 characters; PIN “recommend 8 digits” as protection | Password ≥ 16 NFC code points, UTF-8 ≤ 256 B, 8 words (88 bits) suggested; the PIN is a convenience | ADR 0002/0004 |
| E-05 | Two state machines (v2.0 §13.1 without Expired/Cancelled; v2.2 §7.1) | A single machine with an AIRGAP mapping; EXPIRED only with evidence | ADR 0010, `TransactionState.kt` |
| E-06 | “getFeeForMessage + add the priority fee” (v2.0 §12.6) | Revoked: fee = getFeeForMessage of the final message (already including Compute Budget); null ⇒ block; CU ceiling 1,400,000 to be revalidated; default priority fee 0 | ADR 0006/0010 |
| E-07 | Passphrase “when supported” | No passphrase in the MVP; internal API only for vectors | ADR 0003 |
| E-08 | Token-2022 “simple metadata” accepted (v2.0) × everything blocked (v2.1) | v2.1 prevails: Token-2022 entirely blocked in the MVP | ADR 0006 |
| E-09 | Mandatory simulation (v2.0 §13.4) × offline signing without RPC (v2.2) | Online: simulation is mandatory (the machine requires SIMULATED). Offline (AIRGAP, phase J): the signer shows “not simulated”, native SOL only, reinforced confirmation; the relay simulates before sending | ADR 0010 |
| E-10 | Fee payer set by the coordinator (v2.2 §4.2) × must be the signing wallet (§2.3) | The signer verifies fee payer = active wallet; it never accepts the one it is given | ADR 0006 |
| E-11 | Offline signer “validates the cluster” — a legacy message does not contain the genesis hash | The signer cannot tell devnet from mainnet by the blockhash; mitigation: cluster fixed in the build (devnet-only app id), blockhash context labeled as external and reinforced confirmation | ADR 0014, threat model T-15 |
| E-12 | “150 slots” | Validity = a recent blockhash within the last 150 **blocks**; use lastValidBlockHeight | ADR 0010 |
| E-13 | “Gate A/C” × gates numbered 0–8 | Letters = phases; numbers = research gates; A1–A6 = v2.1 gates | this document |
| E-14 | First task: Phase A × Gate A1 × J0 | Order: Phase A (includes contractual A1/A2) → A3–A6 → B…I; J0 only after A1–A6 | ADR 0005 |
| E-15 | `SolanaRpc` interface without sendTransaction/getSignatureStatuses/getFeeForMessage | The final interface (Gate A5) includes all three + getGenesisHash | `:data:rpc` (Phase D) |
| E-16 | ADRs V22-AIR-01..10 cited but not defined | Created in Gate J0 (after A1–A6) | ADR 0005 |
| E-17 | J6 (durable-nonce replacement program uses v1 messages) × legacy-only | J6 requires an approved v1 parser as a prerequisite | ADR 0006 |
| E-18 | Durable Nonce | Being deprecated (SIMD-0437 reported active on mainnet since 2026-09-03, external review — to be revalidated in Gate J6); do not use | v2.2 §3.2 |
| E-19 | v0/v1 refusal message | “Format not supported by Lock Wallet (scope decision)” — the network does accept v1 | ADR 0006 |
| E-20 | Compute Budget program ID | `ComputeBudget111111111111111111111111111111` checked against solders | `ProgramIds.kt` |
| E-21 | Back-off v2.0 (1 min…24 h after 5 failures) × prompt 1.2 (5 failures ⇒ 1 h) | 5 failures ⇒ 1 h, then doubling up to 24 h; the wallet is never wiped | ADR 0009 |
| E-22 | ADRs in `architecture/decisions` (prompt 1.2) × `docs/adr` (spec) | `docs/adr` (normative spec) | — |
| E-23 | ADR 0001 (Phase A) stored `dek_pin‖tag` in the clear in addition to the KEK wrap | Field removed; `dek_pin` only inside `dek_pin_blob`; size = material_length + 236 | ADR 0001, `LocalEnvelope.kt` |
| E-24 | Prompt 1.2: “no network before Phase D” × new requirement for a live price | `INTERNET` arrives in Phase C only for the public HTTPS price (ADR 0016); RPC remains in Phase D | ADR 0016 |
| E-25 | Multi-account restore in one go × auth-per-use (1 operation per biometric check) | One account is chosen at a time; “Add account (same phrase)” creates the following ones | ADR 0002 |
| E-26 | E-08 (“Token-2022 entirely blocked in the MVP”) × Phase E (§18 Token-2022 gate) | Token-2022 supported with **default deny**: mint only with MetadataPointer(18)/TokenMetadata(19); account only with ImmutableOwner(7); any other extension (transfer hook, permanent delegate, transfer fee, confidential, pausable, default state, non-transferable, etc.) is shown with its risk and blocks sending; unknown extension ⇒ block | `TokenPolicy`, ADR 0018 |
| E-27 | Spec: staking outside the MVP × product requirement (Phase F) | **Native** staking only (never liquid), derived accounts `createWithSeed(owner,"stake:N",Stake)`, authorities = the wallet, no lockup | ADR 0018 |
| E-28 | Devnet airdrop through the public RPC | On 2026-11-19 the public RPC faucet responds HTTP 410 “The RPC faucet is closed on this cluster” (Devnet and Testnet). The button tries `requestAirdrop`; on 410 it points to faucet.solana.com (copy address / open) | verification log G5-3 |
| E-29 | Prompt: “Devnet only” × Phase D “Devnet/Testnet” | Both, each one checked by genesis hash; Mainnet locked | ADR 0019 |
| E-30 | A second wallet asks for 2 authentications | Kept: they are 2 distinct Keystore operations with auth-per-use; merging them would require loosening the KEK validity (not “trivially safe”) | ADR 0002 |
| E-35 | Address QR | Local CameraX + ZXing (no Google Play services), CAMERA requested only when tapping “Scan QR”; only the address is read; Solana Pay transaction requests are refused | ADR 0014 |
| E-36 | E-29 (“Devnet/Testnet; Mainnet locked”) × 2.0.0 project decision | Mainnet only; Devnet/Testnet/faucet/airdrop removed from the app; CI rule `TEST_CLUSTER` | ADR 0020 |
| E-37 | E-28 (airdrop) | Removed (does not exist on Mainnet) | ADR 0020 |
| E-39 | No priority fee in 1.0.0 (transactions do not land on a congested Mainnet) | Automatic compute budget, p75, 0.001 SOL ceiling | ADR 0020 |
| E-41 | EXPIRED decided by the primary RPC alone | Requires evidence from the secondary (anti double payment) | ADR 0020 |
| E-42 | 1.0.0 package × 2.0.0 | `com.lockwallet.app`, installs as a new app, no migration | ADR 0020 |
| E-43 | ADR 0017 (UI 1.0) × 2.0 redesign | Two monochrome themes, sheets inside the window itself, “?” help in pt-BR, animations | ADR 0020 |
| E-44 | Push notifications | Not implemented: they would require a backend/third parties (forbidden); explained in Help | ADR 0007 |
| E-45 | Token logos | Not loaded (the metadata URL is controlled by the issuer: tracking/phishing); monochrome initials | ADR 0020 |
| E-46 | “Biometrics never replace the PIN” (v1/v2) × 3.0.0 product requirement | Optional biometrics to unlock/sign, with the PIN required after reboot, 72 h, failures and invalidation; phrase/export/creation only with the PIN | ADR 0021 |
| E-47 | USD/BRL currencies × 10 currencies | USD, EUR, JPY, GBP, CNY, BRL, CAD, AUD, CHF, INR; Coinbase + Kraken (5 pairs) | ADR 0016 |
| E-48 | 24 h change = SOL price change | Value-weighted wallet change; zero balance ⇒ no change | CHANGELOG 3.0.0 |
| E-50 | Validator picker by search (Phase F) × 4.0.0 product requirement | Curated block of 6 validators verified on-chain; search/paste address under “Advanced” with warnings; native only | ADR 0022 |
| E-51 | 3.0 glass (sheets ~92–94%) × 4.0.0 product requirement “more transparent” | Panels 6%, sheets ~78% over a 28 dp blur; contrast locked by a test | CHANGELOG 4.0.0 |
| E-52 | Curated block ordered by the fixed list × product requirement (final) | Safety first; then estimated return (on-chain effective commission × performance = reward per staked SOL, post-Alpenglow); MEV not included (RPC does not report it) | ADR 0022 |
| E-53 | Balance = free SOL only × product requirement (final) | Main balance = free + all of your stake; Available/Staked breakdown; last-epoch reward only if consistent; “Max” uses only the free balance | CHANGELOG 5.0.0 |
| E-54 | Biometrics: fixed 72 h window × product requirement (final) | Default 24 h, choices 1/4/24/72 h, lengthening requires the PIN, “Lock now” | ADR 0021 |
| E-55 | Version visible in “About” × product requirement (final) | No version in the interface; versionName 5.0.0 internal only | CHANGELOG 5.0.0 |
| E-56 | Stake: `nextStakeSeed` did not check whether the derived address is a valid Ed25519 curve point (`createAccountWithSeed` refused in a chain; ~50% of owners in the 5.5.0/5.6.0 campaigns) | Candidates filtered by `Ed25519Curve.isOnCurve` (the same decompression test as the Solana runtime); account discovery still scans the 16 seeds + a withdrawer scan | Red team 5.6.0 (V-07 STKC), CHANGELOG 5.7.0 |
| E-57 | EXPIRED unreachable with an absurd `lastValidBlockHeight` declared by a hostile RPC in `getLatestBlockhash` (immortal record, endless rebroadcast, permanent `PrepBlocker.BUSY`) | Window bounded to the real block height + 500 blocks in `prepare`/`preparePrivacyV1`; legacy records with an implausible window retire only when the blockhash is dead on both independent endpoints (`blockhashInvalidEverywhere`) | Red team 5.6.0 (V-06 LVBI), CHANGELOG 5.7.0 |
| E-58 | Updater: `externalPicker`, raised by the system screens of the update flow, was never reset on return — `lockForBackground` and `checkIdle` disabled forever (severity 7.8) | Flag cleared in `onResume`; `checkIdle` stops honoring it after 3 continuous minutes in the foreground | Red team 5.6.0 (V-05 EXTU), CHANGELOG 5.8.0 |
| E-59 | Contacts: create/rename/delete without the PIN, and a swapped contact exempt from new-address confirmation (severity 7.2) | Edits require the PIN (`AuthPurpose.*Contact`); a contact created/renamed less than 24 h ago again requires acknowledgment + the 4-character tail (fails closed without a verified clock); chips show name + abbreviated address | Red team 5.6.0 (V-02 CTSW), CHANGELOG 5.8.0 |
| E-60 | Privacy: confidential withdrawal (`withdraw_sol`) without a look-alike warning, new-destination acknowledgment or tail check (severity 4.8) | `withdrawProtections` applies the same destination defenses as a normal send; the review requires the check before enabling “Authorize with PIN” | Red team 5.6.0 (V-17 WDLQ), CHANGELOG 5.8.0 |
| E-61 | Biometrics: a `BiometricPrompt` callback that was never delivered (ROM bug) left the vault open in the background (severity 5.8) | A watchdog locks the wallet after 60 s out of the foreground; a late success does not restore the session (`lifecycleEpoch`) | Red team 5.6.0 (V-14 ARPS), CHANGELOG 5.8.0 |
| E-62 | Quick Send: the `networkMs` fallback captured at request time could backdate the 1 h cooldown anchor (severity 3.8) | Floor `max(fallback, lastNetworkTimeMs)` for the network anchor | Red team 5.6.0 (V-15 CDFB), CHANGELOG 5.8.0 |
| E-63 | Network: a custom primary on the same registrable domain as the secondary silently disabled it — no dual evidence for expiry/UNKNOWN (severity 3.0) | Explicit warning on the network server screen while `secondarySuppressedByPrimary` persists | Red team 5.6.0 (V-16 NTPR), CHANGELOG 5.8.0 |
