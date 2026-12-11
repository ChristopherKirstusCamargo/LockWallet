# Architecture

> This page opens with an English overview. The detailed module notes below it are in Brazilian Portuguese.

## Overview

Lock Wallet is a multi-module Kotlin/Android project with a small Rust bridge. Dependencies flow in one direction, and the build fails if the layering is violated.

```mermaid
flowchart LR
  app[":app<br/>Compose UI, session, send policy"] --> custody[":custody:local<br/>vault, PIN, Keystore, journal"]
  app --> rpc[":data:rpc<br/>RPC coordinator"]
  app --> price[":data:price<br/>public SOL quote"]
  app -.-> backup[":data:backup<br/>optional encrypted cloud copy"]
  app --> solana[":core:solana<br/>codec, analyzer, state machine"]
  custody --> crypto[":core:crypto<br/>BIP-39, SLIP-0010, Argon2id, AES-GCM"]
  custody --> solana
  custody --> ring["native/privacy-ring<br/>Rust, JNI"]
  rpc --> solana
```

| Module | Responsibility |
|---|---|
| `:core:crypto` (JVM) | BIP-39 (English wordlist pinned by SHA-256), SLIP-0010, `SecretBytes`, Argon2id, AES-GCM, `.lwrp` backups |
| `:core:solana` (JVM) | Base58, public keys, transaction codec, allowlist analyzer, transaction state machine |
| `:custody:local` (Android) | LWLE envelope, Keystore/StrongBox key, PIN with progressive back-off, biometric view unlock, transaction journal, confidential-balance bridge |
| `:data:rpc` (JVM) | RPC coordinator: genesis-hash check, multiple endpoints, expiry only with dual evidence |
| `:data:price` (JVM) | SOL quote (Coinbase, then Kraken) with fresh / stale / unavailable states |
| `:data:backup` (JVM) | Optional cloud copy of an already-encrypted LWRP v2 package: provider contract, size and shape guards, retry and rate limits. No project dependencies; it never sees custody or crypto ([ADR 0026](adr/0026-backup-em-nuvem-opcional.md)) |
| `native/privacy-ring` (Rust) | Confidential-balance (Default Ring) operations with approval bound to the exact message bytes |
| `:app` | Compose UI, `AppController` (navigation and session), `ChainModel`, send protections (`policy/SendPolicy`) |

`:app` cannot see `:core:crypto`, and `:data:backup` cannot depend on any other module in any configuration; `verifyModuleBoundaries` enforces both.

## Cryptography and custody

- **Vault envelope (LWLE v2).** Argon2id (64 MiB, t=3, p=1) with its parameters authenticated in the header; an HKDF-SHA-256 key per write so each AES-256-GCM key encrypts exactly one message; a reserved `kek_gen` field for future key-encryption-key rotation; a non-exportable Android Keystore key wrapping the result. Upgrades from the previous format are two-phase and reversible. See [ADR 0024](adr/0024-envelope-lwle-v2-e-atualizacao.md).
- **Sealed app data.** Spending protections, contacts and recipient history are stored under a non-exportable Keystore AES-256-GCM key, and reads fail closed. See [ADR 0025](adr/0025-dados-do-app-selados.md).
- **Wallet standards.** BIP-39 phrases and SLIP-0010 Ed25519 derivation (`m/44'/501'/n'/0'`), so funds are never tied to this app. See [ADR 0003](adr/0003-bip39-slip10.md).
- **Signing.** Transactions go through a closed allowlist analyzer; the reviewed hash is the signed hash ([ADR 0006](adr/0006-parser-allowlist.md)).

## Continuous integration guards

`./gradlew ciCheck` runs module-boundary and forbidden-API guards (no logging, no floating-point money, no test-network endpoints, no Android or network code in the core modules), JVM and Robolectric tests, `assembleDebug`, release manifest inspection (aapt2) and release lint. [`ci.yml`](../.github/workflows/ci.yml) also runs the Rust tests. No workflow signs or publishes anything.

## Related documents

- [ADR index](adr/README.md): every significant design decision, with context and consequences.
- [Threat model](threat-model.md): adversaries, defenses, tests and residual risk.
- [Verification methodology](verification/methodology.md): deterministic fuzz and property campaign.
- [Release checklist](RELEASE-CHECKLIST.md): signing and provenance procedure.

---

# Arquitetura (detalhe em português)

```
:app ──► :custody:local ──► :core:crypto
  │            ├──────────► :core:solana
  │            └──────────► native/privacy-ring (Rust, JNI)
  ├──► :data:rpc ─────────► :core:solana
  ├──► :data:price (JVM, sem dependências; cotação pública HTTPS, ADR 0016)
  ├──► :data:backup (JVM, sem dependências; só bytes LWRP v2 cifrados, ADR 0026)
  └──► :core:solana
```

`:app` não enxerga `:core:crypto` diretamente (guarda `verifyModuleBoundaries`).

| Módulo | Responsabilidade |
|---|---|
| `:core:crypto` (JVM) | BIP-39 (lista inglesa fixada por SHA-256), SLIP-0010, `SecretBytes`, Argon2id, AES-GCM, LWRP |
| `:core:solana` (JVM) | Base58, chaves públicas, codec de transações, analisador com allowlist, máquina de estados de transação |
| `:custody:local` (Android) | Envelope LWLE, chave no Keystore/StrongBox, PIN com espera crescente, biometria para visualização, journal, ponte do saldo confidencial |
| `:data:rpc` (JVM) | Coordenador de RPCs (genesis hash, vários servidores, expiração com evidência dupla) |
| `:data:price` (JVM) | Cotação do SOL (Coinbase → Kraken), estados fresco/desatualizado/indisponível |
| `:data:backup` (JVM) | Cópia opcional em nuvem do pacote LWRP v2 já cifrado: contrato de provedor, limites de tamanho e forma, retentativas e limite de taxa; não enxerga custódia nem criptografia (ADR 0026) |
| `native/privacy-ring` (Rust) | Operações do saldo confidencial (Default Ring), aprovação ligada aos bytes exatos |
| `:app` | Interface Compose, `AppController` (navegação e sessão), `ChainModel`, proteções de envio (`policy/SendPolicy`) |

## Peças do app

- **`policy/SendPolicy.kt`**: regras puras das proteções de envio (contatos, “Somente contatos”, limite diário em
  janela móvel de 24 h, confirmação de endereço novo, mudanças pendentes de 24 h). `ChainModel` aplica as regras na
  preparação, na autorização e antes da assinatura, com o horário da rede (`NetworkManager.networkTimeMs`).
- **`ui/Protections.kt`**: aba Privado (saldo confidencial), bloco de proteções de envio, limite diário e contatos.
- **`GifSanitizer.kt`** e **`ui/ProfileImage.kt`**: validação e limpeza do GIF, decodificação no tamanho de exibição
  (`ImageDecoder`), animação que pausa fora do primeiro plano ou com “Animações” desligado.
- **Bloqueio por inatividade**: `AppController.checkIdle`, chamado a cada 5 s com o app aberto e desbloqueado.
- **Variante de inspeção**: `BuildConfig.SCREENSHOT_CAPTURE_ALLOWED` só é `true` com
  `-Plockwallet.testBuild=true -Plockwallet.inspectionBuild=true` num build debug (pacote `com.lockwallet.app.test`).
  O release fixa `false`; `MainActivity.screenCaptureAllowed` exige as três condições.
- **`Motion`** (`ui/Theme.kt`): todas as animações passam por um único ponto e viram transição imediata quando o
  usuário desliga “Animações”.

## Persistência local

| Dado | Onde | Proteção |
|---|---|---|
| Semente / chave | envelope LWLE v2 | Argon2id + HKDF-SHA-256 + AES-GCM + chave do Keystore |
| Preferências de interface | `SharedPreferences` privadas | armazenamento privado do app; backup do Android desligado |
| Proteções de envio, contatos e histórico de destinatários | `SharedPreferences` privadas (valores `lwkv2:`) | AES-256-GCM com chave não exportável do Keystore (ADR 0025) |
| Fotografia de perfil | `files/` privado (`<hash>.webp` ou `<hash>.gif`) | armazenamento privado; removida com a carteira |

## Guardas de CI (`./gradlew ciCheck`)

Fronteiras de módulos, APIs proibidas (log, print, provider JCA, rede de teste, `Float`/`Double` em valores, Android
ou rede no core), testes JVM e Robolectric, `assembleDebug`, inspeção do manifest do APK release (aapt2) e lint
release. O workflow `.github/workflows/ci.yml` também roda os testes Rust. Nenhum workflow assina ou publica.
