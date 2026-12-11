# Architecture Decision Records

Each ADR records a decision, its context, the alternatives that were rejected, its consequences and residual risk, the supporting evidence and tests, and the condition under which it should be revisited.

File names keep their original slugs because source files, build files and external links reference them by path.

| ADR | Title |
|---|---|
| [0001](0001-envelope-local.md) | Local envelope, key hierarchy and binary contract (LWLE v1) |
| [0002](0002-pin-argon2id.md) | PIN, encoding, Argon2id, per-use authentication and limits without biometrics |
| [0003](0003-bip39-slip10.md) | BIP-39, SLIP-0010, derivation paths and compatibility |
| [0004](0004-lwrp-v1.md) | LWRP binary backup format, KDF, AAD and forward compatibility |
| [0005](0005-escopo-mvp.md) | Scope, phases and delivery order |
| [0006](0006-parser-allowlist.md) | Allowlist parser, unknown transactions and Token-2022 |
| [0007](0007-distribuicao.md) | No telemetry, backend or updater; distribution, signing and license |
| [0008](0008-threat-model.md) | Threat model and adversaries |
| [0009](0009-backoff.md) | Local back-off, rollback and anti-rollback limits |
| [0010](0010-maquina-de-estados.md) | Unified state machine, signed bytes and expiry |
| [0011](0011-seguranca-base-dinamica.md) | Baseline and dynamic security by capability |
| [0012](0012-memoria.md) | Memory policy and best-effort zeroization |
| [0013](0013-cadeia-de-fornecimento-e-dependencias.md) | Supply chain, pinned versions and cryptographic library |
| [0014](0014-plataforma-android.md) | Gate 0 and platform hardening |
| [0015](0015-custodia-multiprovedor.md) | Custody, analyzer and network architecture |
| [0016](0016-preco-publico.md) | SOL market price (public source, no key, no telemetry) |
| [0017](0017-ui-design.md) | UI system (Phase C+) |
| [0018](0018-analisador-allowlist-def.md) | Analyzer: closed D/E/F allowlist |
| [0019](0019-rede-rpc-coordenador.md) | Network manager, RPC and transaction coordinator |
| [0020](0020-mainnet-dinheiro-real.md) | 2.0.0: mainnet (real funds), security review and new design |
| [0021](0021-desbloqueio-biometrico.md) | Biometric unlock (alternative to PIN) |
| [0022](0022-validadores-curados.md) | Recommended validators (curated block) and advanced staking mode |
| [0023](0023-privacy-rings-integracao.md) | Solana Privacy Rings: integration, custody, RPC and security gates |
| [0024](0024-envelope-lwle-v2-e-atualizacao.md) | LWLE v2 envelope (authenticated KDF cost, per-file HKDF) and reversible automatic upgrade |
| [0025](0025-dados-do-app-selados.md) | Sealed application data (send protections and recipient history) |
| [0026](0026-backup-em-nuvem-opcional.md) | Optional encrypted cloud backup (LWRP v2 only; Google Drive, OneDrive, GitHub; isolated `:data:backup`) |
