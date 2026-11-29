# Lock Wallet

**Carteira Solana Mainnet de autocustódia para Android, projetada com foco em segurança verificável, transparência e design monocromático Liquid Glass.**

[Download Oficial (`v5.4.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · [Verificação (100.000 amostras)](#verificação-de-segurança) · [Funcionalidades](#funcionalidades) · [Instalação e Atualizações](#instalação-verificação-e-atualizações) · [English](#english)

| Propriedade | Detalhe |
|---|---|
| **Release oficial** | [Lock Wallet `v5.4.0` (`versionCode 25`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · 29/11/2026 |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (`minSdk 31`, `targetSdk 36`) |
| **Idiomas (10)** | Detecção automática (`LocaleList`) com fallback para inglês + seletor manual (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`), incluindo suporte RTL nativo |
| **Assinatura** | **RSA-4096 PKCS12 offline persistente (v2 + v3)** — chave mantida exclusivamente offline pelo mantenedor (ausente do Git, GitHub e CI Secrets); garante continuidade criptográfica no `AppUpdater` |
| **APK SHA-256** | `612e5d0a173b59a2af3b3caf2d07e428cab0c09037bcdf9548708b6621af03ba` ([`LockWallet.apk.sha256`](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest)) |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

---

## Verificação de Segurança

![Curva cumulativa de verificação de segurança — Lock Wallet](docs/verification/verification-curve.svg)

> [!NOTE]
> **Status oficial: 100% APROVADO — ZERO FALHAS** na campanha determinística de **100.000 amostras**, suíte completa JUnit/Robolectric e suíte nativa Rust (`privacy-ring`) executadas em `ubuntu-24.04` no GitHub Actions. Os hashes de commit e IDs de execução da `v5.4.0` são consolidados em [`docs/verification/final-report.json`](docs/verification/final-report.json).

| Camada de verificação | Executados | Aprovados | Falhas | Pulados | Execução CI |
|---|---:|---:|---:|---:|---|
| **Campanha Determinística (Fuzzing + Propriedades)** | **100.000** | **100.000** | **0** | **0** | [`verification-campaign.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/verification-campaign.yml) |
| **Testes JUnit / Robolectric (Android + JVM)** | **5.620+** | **100%** | **0** | **0** | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |
| **Testes Nativos Rust (`privacy-ring`)** | **5** | **5** | **0** | **0** | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |

| Domínio | Módulo | Ambiente | Semente | Fuzzing | Propriedades | Total | Status |
|---|---|---|---:|---:|---:|---:|---|
| **A. Cryptography** | `:core:crypto` | JVM | `0xA10C41` | 13.000 | 7.000 | **20.000** | Aprovado (0 falhas) |
| **B. Custody & Auth** | `:custody:local` | Robolectric | `0xB20C42` | 9.334 | 10.666 | **20.000** | Aprovado (0 falhas) |
| **C. Solana & TX Integrity** | `:core:solana` | JVM | `0xC30C43` | 13.200 | 8.800 | **22.000** | Aprovado (0 falhas) |
| **D. RPC Communication** | `:data:rpc` | JVM | `0xD40C44` | 6.000 | 8.000 | **14.000** | Aprovado (0 falhas) |
| **E. Policies & States** | `:app` | JVM | `0xE50C45` | 2.500 | 13.500 | **16.000** | Aprovado (0 falhas) |
| **F. App & Integrity** | `:app` | JVM | `0xF60C46` | 4.000 | 4.000 | **8.000** | Aprovado (0 falhas) |
| **TOTAL GERAL** | Todos | JVM / Robolectric / Rust | Determinístico | **48.034** | **51.966** | **100.000** | **100% Aprovado (0 falhas)** |

- Metodologia, invariantes e reprodução: [`docs/verification/methodology.md`](docs/verification/methodology.md) · Dados brutos em JSON: [`docs/verification/final-report.json`](docs/verification/final-report.json).
- **Limitações declaradas:** os testes automatizados rodam em JVM, Robolectric e Rust host (não em hardware físico com StrongBox/TEE ou leitor biométrico real); testes online na Mainnet (`:data:rpc:mainnetTest`) são separados das suítes offline; contagem de amostras e auditorias internas/assistidas não equivalem a auditoria externa independente contratada nem garantem ausência absoluta de vulnerabilidades.

> [!IMPORTANT]
> **Modelo de confiança e aviso honesto:** a chave privada de assinatura **RSA-4096 PKCS12** permanece exclusivamente offline com o mantenedor (fora do Git, do GitHub e de Secrets de CI). O atualizador interno (`AppUpdater`) só aceita builds HTTPS da Release oficial com incremento estrito de `longVersionCode`, verificação de hash SHA-256 em *streaming* direto na sessão `PackageInstaller` (zero TOCTOU), rejeição de múltiplos signatários e **pinning em tempo constante do certificado SHA-256**. **Não houve auditoria externa independente contratada**; o software é fornecido “como está” ([LICENSE](LICENSE)). Comece sempre com valores pequenos.

---

## Visão geral e princípios

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. As chaves permanecem no aparelho, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios.

- **Exclusivamente Solana Mainnet:** sem pontes, sem redes de teste, sem faucets e sem swaps embutidos.
- **Zero assinatura às cegas:** o analisador aplica uma allowlist fechada de instruções; o hash SHA-256 exibido e revisado é exatamente o hash assinado na camada de custódia (`signApproved` / `signLightningApproved` / `signPrivacyApproved`).
- **Zero backend, zero telemetria, zero logs:** o app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash* e protegidos contra DNS rebinding por pinning de IP validado no socket TLS), cotações públicas do SOL (Coinbase/Kraken), verificação opcional de atualizações nas Releases do GitHub e, opcionalmente, um endpoint Helius dedicado configurado pelo próprio usuário para o saldo confidencial.
- **Design Liquid Glass translúcido e fluido:** superfícies translúcidas em camadas com contraste WCAG verificado, física elástica de *overscroll* (efeito mola) com *pull-to-refresh* na tela inicial, navegação lateral e ajustes reorganizados de forma orgânica e suporte a 10 idiomas (incluindo layout espelhado RTL para Árabe e Urdu com preservação LTR estrita para dados criptográficos).

---

## Funcionalidades

- **Carteiras e custódia local:** criação ou restauração com frase BIP-39 inglesa canônica de 12 ou 24 palavras (wordlist de 2.048 palavras fixada por SHA-256 em qualquer idioma da interface, derivação SLIP-0010 `m/44'/501'/n'/0'`), importação de chave privada Base58 (preservando maiúsculas/minúsculas) ou keypair JSON, múltiplas carteiras e contas, renomeação e exclusão protegida por PIN.
- **Cofre cifrado em camadas (LWLE v1):** entropia cifrada com AES-256-GCM + `DEK` cifrada com Argon2id (`STRONG_V2`: 64 MiB, 3 passagens) + encapsulamento final pela KEK não exportável do Android Keystore (TEE / StrongBox).
- **Envio tradicional e recebimento:** envio de SOL e tokens SPL / Token-2022 com leitura de QR local segura (CameraX + ZXing), atalhos exatos (`25%`, `50%`, `75%`, `Máx` em aritmética `BigInteger` sem dupla truncagem), validação cruzada de saldo em dois RPCs independentes, simulação obrigatória e confirmação estritamente por **PIN**.
- **Envio Relâmpago (Carga Rápida):**
  - Configurado em `Ajustes → Envio Relâmpago` atrás de **PIN + biometria forte**, com seletor persistente de prioridade (`2x`, `3x`, `4x`, `5x`) e tabela comparativa ao vivo de taxas (`base`, `prioridade`, `total` e `diferença vs 2x`) mesmo antes de cadastrar endereços.
  - **Endereços confiáveis com intervalo obrigatório de 1 hora:** valida formato canônico Base58 Solana e impõe espera persistente de 1 hora (`3.600.000 ms`) em `lightning-policy.json` autenticado por HMAC-SHA256 no Keystore (`LWLP1`) e **relógio duplo** (horário validado em dois RPCs independentes + `bootCount`/`elapsedRealtimeMs` monotônico).
  - **Confirmação contextual e verificação em múltiplas camadas:** exibe o endereço completo de 44 caracteres na tela e no `BiometricPrompt` (junto ao valor exato e apelido), revalida o limite diário móvel de 24 h imediatamente antes da assinatura sob mutex e confere o destinatário dentro da custódia (`signLightningApproved`). Sem biometria utilizável, exige **PIN por envio com teto rígido de `0,5 SOL`**.
- **Saldo confidencial endurecido (Default Ring — Solana Privacy Rings):**
  - Valida e vincula os **97 bytes canônicos completos** de cada `ShieldedAddress` (`SendPolicy.checkShielded`), impedindo spoofing por chave pública de 32 bytes embutida.
  - Exige simulação de taxa e variação máxima de saldo público em **dois RPCs independentes** (`TxCoordinator.preparePrivacyV1`), verificação local da prova Groth16 e guarda semântica nativa das instruções V1 em Rust, além de alerta explícito de correlação ao sacar para terceiros.
- **Atualizações verificadas no aplicativo (`Ajustes → Sobre`):** baixa apenas de hosts HTTPS fixados do GitHub, valida SHA-256 em *streaming* dentro de `PackageInstaller.Session`, rejeita múltiplos certificados, fixa o certificado oficial em tempo constante e confirma o status da instalação via `PendingIntent` explícito restrito ao pacote.
- **Internacionalização (10 idiomas):** seleção automática pela `LocaleList` do sistema (com fallback para `English`) ou escolha manual imediata em `Ajustes → Aparência → Idioma` entre `English`, `简体中文`, `हिन्दी`, `Español`, `العربية`, `Français`, `বাংলা`, `Português (Brasil)`, `Bahasa Indonesia` e `اردو`.
- **Stake nativo, proteções opcionais de envio, backup cifrado (`.lwrp`), fotografia sanitizada (leitura limitada ≤ 10 MiB) e Central de Segurança.**

---

## Arquitetura e engenharia de segurança

```text
:app ──► :custody:local ──► :core:crypto
  │            ├──────────► :core:solana
  │            └──────────► native/privacy-ring (Rust, JNI)
  ├──► :data:rpc ─────────► :core:solana
  ├──► :data:price (JVM, sem dependências externas)
  └──► :core:solana
```

- **Isolamento de módulos e APIs verificados em CI:** `:app` nunca acessa `:core:crypto` diretamente (`verifyModuleBoundaries`), e APIs proibidas (`Log`, `println`, `Float`/`Double` em módulos financeiros, endpoints de teste) falham o build (`verifyForbiddenApis`).
- **Defesa contra RPC hostil e DNS rebinding:** `PinnedIpSslSocketFactory` impede *rebinding* para IPs internos após a validação DNS; `networkTimeMs()` exige concordância entre dois domínios RPC independentes (≤ `600 s`); `preparePrivacyV1` e reconciliação de expiração/falha exigem evidência concordante de dois RPCs independentes.
- **Isolamento de taxas:** o envio tradicional mantém teto próprio de prioridade em `0,001 SOL` (`budgetFor`); o Envio Relâmpago usa orçamento isolado (`lightningBudgetFor`) com teto de `0,005 SOL`; acima de `0,005 SOL` o analisador bloqueia diretamente sobre os bytes serializados.
- **Endurecimento Android e manifesto mínimo:** `FLAG_SECURE` travado no release, `setHideOverlayWindows(true)`, `filterTouchesWhenObscured`, `ACCESSIBILITY_DATA_SENSITIVE_YES` (Android 14+), `allowBackup=false`, regras de extração vazias, `localeConfig` declarado para os 10 idiomas e apenas 5 permissões (`INTERNET`, `USE_BIOMETRIC`, `HIDE_OVERLAY_WINDOWS`, `CAMERA`, `REQUEST_INSTALL_PACKAGES`), inspecionadas por [`tools/verify_apk_manifest.py`](tools/verify_apk_manifest.py).

Referências técnicas: [`SECURITY.md`](SECURITY.md), [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md), [`docs/architecture.md`](docs/architecture.md), [`docs/threat-model.md`](docs/threat-model.md), [`docs/RELATORIO-SEGURANCA.md`](docs/RELATORIO-SEGURANCA.md), [`docs/REVISAO-SEGURANCA.md`](docs/REVISAO-SEGURANCA.md) e [`docs/adr/`](docs/adr/).

---

## Instalação, verificação e atualizações

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial (`v5.4.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
2. Confira o hash do arquivo:
   ```bash
   sha256sum -c LockWallet.apk.sha256
   ```
3. Confira o certificado de assinatura (Android SDK `build-tools`):
   ```bash
   apksigner verify --print-certs LockWallet.apk
   ```
   O digest SHA-256 do certificado deve ser exatamente `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
4. **Atualizações seguras no aplicativo:** instalações assinadas com essa chave oficial podem ser atualizadas diretamente em `Ajustes → Sobre`, preservando carteiras, PIN e preferências sem desinstalar.

---

## Limitações conhecidas

- **Sem auditoria externa independente contratada:** as revisões combinam auditoria interna, varredura adversária automatizada e 100.000 amostras determinísticas em CI, sem substituir auditoria formal em hardware físico.
- **Aparelho com root ou SO comprometido:** sinais de root/hook/acessibilidade são informativos; um sistema comprometido pode observar a tela ou interagir com a janela ativa.
- **Coação biométrica:** o desbloqueio de visualização é somente leitura (e “Bloquear agora” exige PIN imediatamente); no Envio Relâmpago, a biometria só autoriza transferências para endereços previamente cadastrados com PIN + biometria + espera de 1 h, respeitando o limite diário de SOL.
- **RPCs em conluio e privacidade de rede:** no Saldo Confidencial, o provedor Helius enxerga IP, horários e contas públicas de depósito/retirada; retiradas diretamente para terceiros podem correlacionar valor e tempo on-chain.

---

## Compilar e testar

Requisitos: JDK 17+, Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust conforme [`rust-toolchain.toml`](rust-toolchain.toml) com `cargo-ndk` e Python 3.

```bash
git clone https://github.com/ChristopherKirstusCamargo/LockWallet.git
cd LockWallet
echo "sdk.dir=/caminho/para/Android/Sdk" > local.properties
./gradlew ciCheck
cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib
./gradlew :app:assembleRelease
```

- **Build e assinatura offline:** sem `-Plockwallet.signingProps=...`, `:app:assembleRelease` produz `app-release-unsigned.apk` (inspeção/CI). A assinatura oficial é feita offline fora do repositório e dos servidores de CI.
- **Campanha determinística completa (100.000 amostras):**
  `./gradlew verificationCampaign -Plockwallet.campaign=true` seguido de `python3 tools/verification/generate_report.py --require-full`.

---

## English

**Lock Wallet** is a self-custody Solana Mainnet wallet for Android (`minSdk 31`, `targetSdk 36`), engineered around fail-closed security, transparent transaction inspection, 10-language support (with automatic `LocaleList` detection, English fallback, and native RTL layout for Arabic and Urdu), and a translucent monochrome Liquid Glass interface.

- **Verified release (`v5.4.0`, `versionCode 25`):** Signed offline with a persistent **RSA-4096 PKCS12** key kept strictly outside Git, GitHub repositories, and CI Secrets (Cert SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`). The built-in `AppUpdater` streams APK verification directly into `PackageInstaller.Session` (zero TOCTOU), enforces single-signer certificate pinning, rejects downgrades, and verifies installation status via package-pinned `PendingIntent`s.
- **Hardened security architecture:** Layered vault (`Argon2id` 64 MiB + `AES-256-GCM` + Android Keystore/StrongBox KEK), IP-pinned custom RPC transport against DNS rebinding, slot-reconciled dual-RPC balance/account reads, dual-independent-RPC anti-coercion clock, contextual per-transfer biometric prompt for Envio Relâmpago restricted to HMAC-protected trusted addresses (with pre-signing rolling 24h daily limit enforcement), full 97-byte canonical `ShieldedAddress` binding, dual-RPC V1 confidential balance-drain simulation, and native Rust Groth16 + V1 semantic instruction guards.
- **Honest disclaimer:** **No contracted third-party external security audit has been performed.** Automated suites run on JVM, Robolectric, and host Rust rather than physical TEE/StrongBox hardware. Start with small amounts. Licensed under [Apache-2.0](LICENSE) · [NOTICE](NOTICE) · [`SECURITY.md`](SECURITY.md).
