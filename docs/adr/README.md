# Architecture Decision Records

Each ADR records a decision, its context and consequences. The records are written in Brazilian Portuguese; the English summaries below are for navigation.

| ADR | Summary (English) | Título (pt-BR) |
|---|---|---|
| [0001](0001-envelope-local.md) | Local envelope, key hierarchy and binary contract (LWLE v1) | Envelope local, hierarquia de chaves e contrato binário (LWLE v1) |
| [0002](0002-pin-argon2id.md) | PIN, encoding, Argon2id, per-use authentication and limits without biometrics | PIN, codificação, Argon2id, autenticação por uso e limites sem biometria |
| [0003](0003-bip39-slip10.md) | BIP-39, SLIP-0010, derivation paths and compatibility | BIP-39, SLIP-0010, caminhos e compatibilidade |
| [0004](0004-lwrp-v1.md) | LWRP binary backup format, KDF, AAD and forward compatibility | LWRP binário v1, KDF, AAD e compatibilidade futura |
| [0005](0005-escopo-mvp.md) | Scope, phases and delivery order | Escopo, fases e ordem de entrega |
| [0006](0006-parser-allowlist.md) | Allowlist parser, unknown transactions and Token-2022 | Parser por allowlist, transações desconhecidas e Token-2022 |
| [0007](0007-distribuicao.md) | No telemetry or backend; distribution, signing and license | Sem telemetria/backend/updater; distribuição, assinatura e licença |
| [0008](0008-threat-model.md) | Threat model and adversaries | Threat model e adversários |
| [0009](0009-backoff.md) | Local back-off, rollback and anti-rollback limits | Backoff local, rollback e limites anti-rollback |
| [0010](0010-maquina-de-estados.md) | Unified state machine, signed bytes and expiry | Máquina de estados unificada, bytes assinados e expiração |
| [0011](0011-seguranca-base-dinamica.md) | Baseline and dynamic security by capability | Segurança base e dinâmica por capacidades |
| [0012](0012-memoria.md) | Memory policy and best-effort zeroization | Política de memória e zeroization best-effort |
| [0013](0013-cadeia-de-fornecimento-e-dependencias.md) | Supply chain, pinned versions and cryptographic library | Cadeia de fornecimento, versões fixadas e biblioteca criptográfica |
| [0014](0014-plataforma-android.md) | Gate 0 and platform hardening | Gate 0 e endurecimento de plataforma |
| [0015](0015-custodia-multiprovedor.md) | Custody, analyzer and network architecture | Arquitetura de custódia, analisador e rede |
| [0016](0016-preco-publico.md) | SOL market price (public source, no key, no telemetry) | Preço de mercado do SOL (fonte pública, sem chave, sem telemetria) |
| [0017](0017-ui-design.md) | UI system | Sistema de interface (Fase C+) |
| [0018](0018-analisador-allowlist-def.md) | Analyzer: closed allowlist | Analisador: allowlist fechada D/E/F |
| [0019](0019-rede-rpc-coordenador.md) | Network manager, RPC and transaction coordinator | Network Manager, RPC e coordenador de transações |
| [0020](0020-mainnet-dinheiro-real.md) | 2.0.0: mainnet (real funds), security review and new design | 2.0.0: Mainnet (dinheiro real), revisão de segurança e novo design |
| [0021](0021-desbloqueio-biometrico.md) | Biometric unlock (alternative to PIN) | Desbloqueio por biometria (alternativa ao PIN) |
| [0022](0022-validadores-curados.md) | Recommended validators (curated block) and advanced staking mode | Validadores recomendados (bloco curado) e modo avançado no stake |
| [0023](0023-privacy-rings-integracao.md) | Solana Privacy Rings: integration, custody, RPC and security gates | Solana Privacy Rings: integração, custódia, RPC e gates de segurança |
| [0024](0024-envelope-lwle-v2-e-atualizacao.md) | LWLE v2 envelope (authenticated KDF cost, per-file HKDF) and reversible automatic upgrade | Envelope LWLE v2 (custo KDF autenticado, HKDF por arquivo) e atualização automática reversível |
| [0025](0025-dados-do-app-selados.md) | Sealed application data (send protections and recipient history) | Dados do aplicativo selados (proteções de envio e histórico de destinatários) |
| [0026](0026-backup-em-nuvem-opcional.md) | Optional encrypted cloud backup (LWRP v2 only; Google Drive, OneDrive, GitHub; isolated `:data:backup`) | Backup criptografado opcional em nuvem (só LWRP v2; Google Drive, OneDrive, GitHub; `:data:backup` isolado) |
