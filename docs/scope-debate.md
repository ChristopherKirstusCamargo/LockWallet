# Agreed scope plan

**Decision:** the wallet ships as **a single delivery** with the complete feature set. Internally it is built in stages, and a stage only starts once the previous one passes every test. **Mainnet stays disabled** in every build until an external audit. This is the only rule in the specification that does not change.

| Order | What it includes | Condition to proceed |
|---|---|---|
| A ✅ | Modules, secure manifest, ADRs, threat model, BIP-39/SLIP-0010 vectors, LWRP contract, state machine | Done: 43 green tests, the 3 addresses match |
| B | Local vault (envelope, 6-digit PIN, strong biometrics, Keystore/StrongBox), 1 h lockout after 5 failures, encrypted LWRP | Crypto, tampering and failure tests |
| C | Create a wallet (12 or 24 words, quiz) and restore (phrase, LWRP, private key, JSON), Security Center, multiple wallets | Restoring reproduces the same address |
| D | Devnet SOL: balance, receive (QR), send, history, fees, Network Manager | Rent, fee, Unknown and expiry tests |
| E | SPL tokens (Token-2022 blocked), idempotent ATA, hide token/unverified token | Mint/account tests |
| F | Complete native staking (create, delegate, deactivate, withdraw, split/merge), never liquid | Devnet tests |
| I | SBOM, hardening and audit preparation | Findings fixed |

Out of scope: trading, DEX, card purchases, ads, social features. LOCK AIRGAP is deferred until after stage I.
