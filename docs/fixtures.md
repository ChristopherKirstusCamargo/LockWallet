# Fixtures (v2.1 §9)

All fixtures live in `fixtures/vectors/` and are generated/extracted by `tools/oracle/` (Python, versions pinned in `requirements.txt`). CI regenerates them and requires an empty `git diff`. No address from these vectors may ever receive funds.

| File | ID | Source | Use |
|---|---|---|---|
| `bip39-trezor-vectors.json` | TREZOR-BIP39-EN | trezor/python-mnemonic `vectors.json` (MIT), verbatim | 24 entropy→phrase→seed vectors |
| `slip10-ed25519-official.json` | SLIP10-ED25519-OFFICIAL | slip-0010.md TV1/TV2, cross-checked with bip_utils | key, chain code, pubkey, fingerprint |
| `lockwallet-spec-23-1.json` | LW-SPEC-23.1 | spec §23.1 + 2 oracles | every step + 3 addresses |
| `oracle-derivations.json` | LW-ORACLE-DERIV-1 | python-mnemonic + bip_utils + solders | 15 entropies (5 sizes, incl. 3 with 24 words), 2 profiles, indices 0/1/7/2^31−1 |
| `base58-oracle.json` | LW-ORACLE-B58-1 | bip_utils + solders | Base58 with leading zeros |
| `solana-program-ids.json` | LW-ORACLE-PROGRAM-IDS-1 | solders | MVP allowlist |
| `lwrp-v1-structure.json` | LW-LWRP-V1-STRUCT | independent Python `struct` implementation | 11 positive payloads, 24 negative, 36 files |
| `argon2id-v13.json` | LW-ORACLE-ARGON2ID-1 | libsodium (PyNaCl) | 3 passwords, profile 0x01 (m 19456, t 2, p 1); + RFC 9106 vector in the test |
| `aes-256-gcm.json` | LW-ORACLE-AESGCM-1 | pycryptodome (+ JDK in the test) | 5 cases, AAD/plaintext from 0 to 64 B |
| `lwrp-v1-encrypted.json` | LW-LWRP-V1-ENC | libsodium + pycryptodome + solders | 12 words, 24 words (NFD password), keypair |
| `lwle-v1.json` | LW-LWLE-V1 | Python `struct` + libsodium + pycryptodome (software KEK in place of the Keystore) | 3 positive envelopes byte for byte, 21 structural negatives |
| `tx-oracle.json` | LW-ORACLE-TX-1 | solders 0.29.0 + LiteSVM (real execution of the System/Token/Token-2022/ATA/Stake programs) | 10 positive messages, byte for byte and executed, 24 negative, ATA/createWithSeed/Metaplex PDA, curve, account dumps; sha256 `0c352f05…751b9f` |
