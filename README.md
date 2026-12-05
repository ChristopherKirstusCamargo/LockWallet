# Lock Wallet

**Carteira Solana Mainnet de autocustódia para Android, construída com foco em verificação local de transações, transparência de código e interface monocromática Liquid Glass.**

[Download Oficial (`v5.11.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · [Campanha de Testes](#campanha-de-testes-e-verificação-em-ci) · [Funcionalidades](#funcionalidades) · [Instalação e Atualizações](#instalação-verificação-e-atualizações) · [English](#english)

| Propriedade | Detalhe |
|---|---|
| **Versão no código (`main`)** | `5.11.0` (`versionCode 32`) |
| **Release oficial publicada** | [Lock Wallet `v5.11.0` (`versionCode 32`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · APK SHA-256 `35e9adb2895c9441cc776c65aca9fb50b8b46b17595841ea1baac4d2f3654f00` |
| **Build da branch `agent-tokyo-lockwallet-5.12.0`** | APK assinado offline pelo mantenedor · SHA-256 `09de2380bf8ca8d6fa21816372cd3847ebbeee6320d2bcc472afc927434d4d3b` · certificado SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` · versão no código `5.11.0` (`versionCode 32`) — ainda sem bump de versão |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (`minSdk 31`, `targetSdk 36`) |
| **Escopo funcional** | Solana Mainnet apenas (SOL, SPL Token, Token-2022 com allowlist, Stake nativo e Default Ring confidencial) — **sem** navegador dApp embutido, **sem** Mobile Wallet Adapter (MWA), **sem** swaps ou pontes |
| **Idiomas (10)** | Detecção automática (`LocaleList`) com fallback para inglês + seletor manual (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`), incluindo layout RTL nativo |
| **Assinatura** | **RSA-4096 PKCS12 offline persistente (APK Signature Scheme v3)** — chave mantida exclusivamente offline pelo mantenedor (ausente do Git, GitHub e Secrets de CI); assegura continuidade criptográfica no `AppUpdater` |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` |
| **Governança e manutenção** | Projeto independente mantido por um único mantenedor humano (**Zhar** / `@ChristopherKirstusCamargo`), com revisões assistidas por modelos de IA e ferramentas SAST — veja [`CONTRIBUTING.md`](CONTRIBUTING.md) e [`SECURITY.md`](SECURITY.md) |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

---

## Campanha de Testes e Verificação em CI

![Curva cumulativa da campanha automatizada de testes — Lock Wallet](docs/verification/verification-curve.svg)

> [!NOTE]
> **Escopo real da verificação automatizada:** as suítes abaixo são executadas em ambiente simulado de integração contínua (`ubuntu-24.04` no GitHub Actions: JVM, Robolectric e Rust host). Elas **não equivalem a auditoria externa independente contratada** e **não substituem testes automatizados em hardware físico TEE/StrongBox ou leitores biométricos reais**. Os artefatos brutos ficam consolidados em [`docs/verification/final-report.json`](docs/verification/final-report.json).

| Camada de verificação automatizada | Escopo medido no repositório | Execução CI |
|---|---|---|
| **Campanha Determinística (Fuzzing + Propriedades)** | **100.000 amostras** (`48.034` fuzzing + `51.966` propriedades) em 6 domínios | [`verification-campaign.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/verification-campaign.yml) |
| **Suíte JUnit / Robolectric (Android + JVM)** | **95 arquivos de teste** (~`11.750+` linhas de código de teste; `6.150+` casos parametrizados e unitários) | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |
| **Suíte Nativa Rust (`privacy-ring`)** | **5 testes unitários** cobrindo derivação TSPP, deserialização oficial V1 (`DepositIxData`/`TransactIxData`), compromissos e guardas anti-replay | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |
| **Documentação arquitetural e modelo de ameaças** | **23 ADRs** em [`docs/adr/`](docs/adr/) e modelo de ameaças (~`23 KB`) em [`docs/threat-model.md`](docs/threat-model.md) | Revisão contínua |

| Domínio | Módulo | Ambiente CI | Semente | Fuzzing | Propriedades | Total de amostras |
|---|---|---|---:|---:|---:|---:|
| **A. Cryptography** | `:core:crypto` | JVM | `0xA10C41` | 13.000 | 7.000 | **20.000** |
| **B. Custody & Auth** | `:custody:local` | Robolectric | `0xB20C42` | 9.334 | 10.666 | **20.000** |
| **C. Solana & TX Integrity** | `:core:solana` | JVM | `0xC30C43` | 13.200 | 8.800 | **22.000** |
| **D. RPC Communication** | `:data:rpc` | JVM | `0xD40C44` | 6.000 | 8.000 | **14.000** |
| **E. Policies & States** | `:app` | JVM / Robolectric | `0xE50C45` | 2.500 | 13.500 | **16.000** |
| **F. App & Integrity** | `:app` | JVM / Robolectric | `0xF60C46` | 4.000 | 4.000 | **8.000** |
| **TOTAL DA CAMPANHA** | Todos | JVM / Robolectric / Rust | Determinístico | **48.034** | **51.966** | **100.000** |

- Metodologia, invariantes e reprodução: [`docs/verification/methodology.md`](docs/verification/methodology.md) · Relatório bruto: [`docs/verification/final-report.json`](docs/verification/final-report.json).

> [!IMPORTANT]
> **Modelo de confiança e aviso honesto:** a chave privada de assinatura **RSA-4096 PKCS12** permanece exclusivamente offline sob guarda de um único mantenedor (fora do Git, do GitHub e de Secrets de CI). **Não houve auditoria externa independente contratada por empresa especializada**; revisões com apoio de modelos de IA e scanners SAST elevaram a cobertura defensiva, mas não substituem auditoria humana formal nem testes em laboratório físico. O software é fornecido “como está” ([LICENSE](LICENSE)). Comece sempre com valores pequenos.

---

## Visão geral e princípios

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. As chaves permanecem no aparelho, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios.

- **Exclusivamente Solana Mainnet:** sem pontes, sem redes de teste, sem faucets, sem swaps embutidos e sem conexão externa a dApps/MWA.
- **Zero assinatura às cegas:** o analisador aplica uma allowlist fechada de programas e instruções com severidade explícita por propriedade (`Finding.blocking`, imune à reordenação de enums); o hash SHA-256 revisado na tela é exatamente o hash assinado pela custódia (`signApproved` / `signLightningApproved` / `signPrivacyPrepared`).
- **Zero backend, zero telemetria, zero logs:** o app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash* e protegidos contra DNS rebinding diretamente na abertura do socket TCP/TLS em `PinnedIpSslSocketFactory`, sem segunda resolução DNS implícita), cotações públicas do SOL (Coinbase/Kraken), consulta opcional às Releases oficiais do GitHub e, opcionalmente, um endpoint Helius dedicado configurado pelo usuário para o saldo confidencial.
- **Design Liquid Glass translúcido e fluido:** superfícies translúcidas em camadas com contraste WCAG verificado por testes, física elástica de *overscroll* com *pull-to-refresh* na tela inicial, navegação lateral orgânica e suporte a 10 idiomas (incluindo layout RTL nativo para Árabe e Urdu com isolamento LTR para dados criptográficos).

---

## Destaques da `v5.11.0`: criptografia do próprio aplicativo

- **Envelope local LWLE v2 + atualização automática reversível:** custo do Argon2id autenticado no cabeçalho, chaves AES-GCM separadas por HKDF e cópia anterior mantida até a primeira abertura confirmada ([ADR 0024](docs/adr/0024-envelope-lwle-v2-e-atualizacao.md)).
- **Dados do app selados:** proteções de envio e histórico de destinatários cifrados com chave não exportável do Keystore, com leitura que falha fechada ([ADR 0025](docs/adr/0025-dados-do-app-selados.md)).

## `v5.12.0`: consolidação de design (branch `agent-tokyo-lockwallet-5.12.0`)

> [!NOTE]
> **Build da branch, sem release oficial na `main` ainda:** a `v5.11.0` continua sendo a release oficial publicada. Esta seção documenta o build assinado da branch de design, gerado e assinado offline pelo mantenedor em 2026-12-05, para revisão e teste antes de qualquer merge ou release futura. A versão no código continua `5.11.0` (`versionCode 32`) — não houve bump de versão neste build.

### O que muda no design

- **Movimento com uma só fonte de verdade:** `Motion` (em `ui/Theme.kt`) concentra as durações da escala — micro 120 / curto 200 / médio 280 / longo 380 ms — e `LwMotion` delega tudo a ele. Um só giro de carregamento (`Motion.spin()`, 1200 ms por volta) para o orbe de status e o ícone do atualizador; o cross-fade de tema respeita o teto de 380 ms; a transição de bloqueio, a folha e o scrim usam só durações da escala; a pílula da barra inferior usa o mesmo `chrome()` nas duas direções; e nenhuma animação escapa do interruptor “Animações”.
- **Heróis numéricos canônicos:** os valores grandes (40 sp) usam `HeroNumberText` como o `BalanceHero`; `AnimatedNumber` fica só para valores inline (15–16 sp).
- **Um só controle segmentado:** `Segmented` é o controle canônico em toda a app, incluindo o seletor 2x/3x/4x/5x do Envio Relâmpago; `ChipTabs` mantém o papel de abas de conteúdo com o mesmo spec.
- **Ícones mais profissionais, mesma grade:** conjunto vetorial 24u, traço 1,75u, monocromático — corrigidos HELP, SPARK, SEARCH, FINGER, RINGS, STAKE e WALLET, sem trocar nomes nem identidade.
- **Passos do onboarding no mesmo movimento das telas:** quiz e criação/confirmação do PIN usam o push/pop compartilhado (`LwMotion.step`), sem mudar passos, guardas ou fluxos.
- **Sem mudança de paleta, fluxos ou segurança:** monocromático preto/branco e Liquid Glass intactos; nada em criptografia, custódia, RPC, políticas, `FLAG_SECURE`, frase/PIN ou Keystore foi tocado.

### Build assinado da branch

| Propriedade | Detalhe |
|---|---|
| **Arquivo** | `LockWallet.apk` (23 MB) |
| **APK SHA-256** | `09de2380bf8ca8d6fa21816372cd3847ebbeee6320d2bcc472afc927434d4d3b` |
| **Assinatura** | APK Signature Scheme v3, 1 signatário, RSA-4096 PKCS12 offline |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` — o mesmo da `v5.11.0`, garantindo continuidade no `AppUpdater` |
| **Build** | `./gradlew assembleRelease` na branch `agent-tokyo-lockwallet-5.12.0`, JDK 21, SDK 36, build-tools 36.0.0, assinado offline com `apksigner` |
| **Verificação** | `apksigner verify --verbose --print-certs` → `Verifies`, v3 `true`; `aapt2 dump badging` → `application-label:'Lock Wallet'`, não-debuggable |

### Verificação desta branch

- **CI:** run #60 do workflow `ci.yml` no PR #9 — `completed / success`, incluindo `ciCheck` (testes, guardas de arquitetura, lint e manifesto release).
- **Revisão de segurança do diff:** **SEGURO** — 14 arquivos, só UI + README; `:core:crypto`, `:core:solana`, `:custody:local`, `:data:rpc`, `:data:price` e `native/privacy-ring` não foram tocados; nenhum segredo, log novo ou mudança de manifesto/Gradle no diff.
- **Observação conhecida, sem impacto de segurança:** `Motion.spin()` (1200 ms) ainda não respeita o interruptor de animações — comportamento pré-existente, o diff só unificou a duração.

## Funcionalidades e destaques da `v5.10.0`

- **Redesign visual completo (R4):** identidade monocromática escura e minimalista em todas as telas, com vidro apenas em elementos flutuantes.
  - *Saldo e perfil:* saldo ancorado com número que se ajusta sem quebrar ou truncar, abreviação consistente (`mi`, `bi`, `tri`) com valor exato por toque longo, cabeçalho de perfil compacto que recolhe ao rolar e ações rápidas idênticas.
  - *Componentes:* chaves, avatares, estados vazios e ícones de destaque escuros e consistentes; texto sem quebra no meio de palavras em qualquer largura (320–411 dp) e escala de fonte (1,0×–2,0×).
  - *Verificação visual:* suíte de layout (320/360/411 dp, fontes 1,0×/1,3×/2,0×, saldos normais e na casa dos bilhões) sem sobreposição, corte ou truncamento.
- **Correções de segurança (R4-S1, R4-S2, R4-S3):** o Envio Relâmpago passa a respeitar o modo somente contatos e o limite diário; o atualizador ganha proteção contra execução concorrente; versões antigas deixam de ser oferecidas como atualização. Revisão interna, sem auditoria externa.

### Destaques da `v5.9.0`

- **Atualizador interno estilo Play Store em segundo plano (`Ajustes → Sobre`):**
  - Download assíncrono em escopo de aplicação (continua baixando com barra animada e progresso em MB mesmo ao fechar a folha), verificação SHA-256 em *streaming* direto na `PackageInstaller.Session` (zero TOCTOU), anti-downgrade estrito (`longVersionCode`), rejeição de múltiplos signatários e pinning em tempo constante do certificado RSA-4096.
  - Sessões configuradas com `USER_ACTION_NOT_REQUIRED` (atualização direta no Android 12+ sempre que permitido pelo sistema), retorno rápido automático após conceder permissão de instalação e roteamento isolado de callbacks para o `UpdateStatusReceiver` privado (`android:exported="false"`) autenticado por token aleatório de 128 bits por sessão e sanitização `MATCH_SYSTEM_ONLY` de qualquer `Intent` de confirmação.
- **Transporte HTTPS/RPC com pinning real de múltiplos IPs públicos (`PinnedIpSslSocketFactory`):**
  - Resolve e valida todos os registros A/AAAA contra faixas privadas, loopback, link-local, CGNAT, ULA, multicast, documentação, IPv4-mapped e NAT64, retendo a lista ordenada de IPs públicos aprovados com *failover* direto sobre socket TCP conectado e verificação estrita de SNI + `HostnameVerifier` em todas as sobrecargas — eliminando o segundo lookup DNS implícito de `HttpsURLConnection`.
- **Validação semântica canônica no Saldo Confidencial (`native/privacy-ring`):**
  - Substitui buscas heurísticas de bytes pelos deserializadores oficiais do SDK (`DepositIxData::deserialize`, `TransactIxData::deserialize`, `settlement_accounts`, `validate_input_tree_contexts`, `fetch_tag`), amarrando criptograficamente os `SppProofInputs` pré-prova (`private_tx_hash`, `tx_viewing_pk`, `salt`, `nullifiers`, `outputs` e `owner_tag`) à mensagem Solana V1 exata antes da assinatura única em `verify_and_consume`.
- **Políticas de envio 100% independentes do relógio local (`SendPolicy`):**
  - Zero chamadas a `System.currentTimeMillis()`. Caso o relógio duplo da rede falhe após a confirmação on-chain de um envio, o valor é persistido imediatamente em `sp.unanchored` (bloqueando excesso de limite mesmo após reinício do app) e reconciliado no primeiro horário de rede validado (`settle`), assim como contatos salvos offline (`UNANCHORED_CONTACT_TIME`).
- **Custódia local endurecida (LWLE v1 / `STRONG_V2`):**
  - Entropia cifrada com `AES-256-GCM` + `Argon2id` (`64 MiB`, 3 passagens) + KEK não exportável do Android Keystore (TEE / StrongBox); `words()` valida explicitamente tipo de conta BIP-39, cabeçalho autenticado do envelope e tamanho de entropia sem vazamento de material em exceções.
- **Envio Relâmpago (Carga Rápida), Stake nativo curado, backup cifrado (`.lwrp` v1), fotografia sanitizada e Central de Segurança.**
- **Endurecimento Red Team `v5.9.0` (P1–P5) e UX do Envio Relâmpago:**
  - *Journal & RPC*: formato `LWTXJ2` com watermark monotônico `.epoch` anti-rollback, limite `MAX_REBROADCASTS = 45` contra RPC primário divergente, leitura incremental de 8 KiB com deadline de relógio em `HttpsRpcTransport.readFixedBody` e validação hexadecimal estrita (`\uXXXX`) em `MiniJson`.
  - *Sessão, atualização e custódia*: pinning em tempo de compilação de `OFFICIAL_SIGNING_CERT_SHA256` no `AppUpdater`, teto de 10 min (`PHRS-IDLE`) nas telas de frase, filtro de entrada física (`deviceId > 0`, `IDLE-SYN`), watchdog biométrico em dois níveis (`BIO-ARPS`), limpeza de clipboard em escopo de aplicação (`CLPR`), remoção de controles Bidi/Unicode (`CLIP-BIDI`), detecção *vanity* 4+2 (`Lookalike.ONE_END = 4`), `vaultLock` em `LocalSecureProvider` (`RAC-SEAL`) e soma saturante em `explicitOutflowLamports`.
  - *Cadeia de suprimentos e UI*: GitHub Actions pinadas por hash SHA-1 de 40 caracteres, `gitleaks v8.24.2` verificado por SHA-256 no CI, SBOM CycloneDX incluindo crates Rust (`Cargo.lock`) e barra segmentada Liquid Glass redesenhada para o seletor `2x · 3x · 4x · 5x` do Envio Relâmpago.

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

- **Fronteiras e APIs proibidas verificadas em CI:** `:app` não acessa `:core:crypto` diretamente (`verifyModuleBoundaries`), e APIs proibidas (`Log`, `println`, `Float`/`Double` em módulos financeiros/RPC, endpoints de teste) interrompem o build (`verifyForbiddenApis`).
- **Isolamento de taxas:** envio tradicional limitado a `0,001 SOL` de prioridade (`budgetFor`); Envio Relâmpago isolado até `0,005 SOL` (`lightningBudgetFor`); qualquer mensagem acima de `0,005 SOL` é bloqueada pelo analisador sobre os bytes serializados.
- **Superfície mínima de manifesto Android:** `MainActivity` é o único componente exportado; `UpdateStatusReceiver` permanece estritamente `android:exported="false"`; `FLAG_SECURE`, `setHideOverlayWindows(true)`, `filterTouchesWhenObscured`, `ACCESSIBILITY_DATA_SENSITIVE_YES` (Android 14+), `allowBackup=false`, regras de extração vazias e apenas 5 permissões, auditadas no APK compilado por [`tools/verify_apk_manifest.py`](tools/verify_apk_manifest.py).

Referências técnicas: [`SECURITY.md`](SECURITY.md), [`CONTRIBUTING.md`](CONTRIBUTING.md), [`CHANGELOG.md`](CHANGELOG.md), [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md), [`docs/architecture.md`](docs/architecture.md), [`docs/threat-model.md`](docs/threat-model.md) e [`docs/adr/`](docs/adr/).

---

## Instalação, verificação e atualizações

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial (`v5.11.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
2. Confira o hash SHA-256 do arquivo:
   ```bash
   sha256sum -c LockWallet.apk.sha256
   ```
3. Confira a assinatura v2/v3 e o certificado único (Android SDK `build-tools`):
   ```bash
   apksigner verify --verbose --print-certs LockWallet.apk
   ```
   O digest SHA-256 do certificado deve ser exatamente `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
4. **Atualizações seguras no aplicativo:** instalações oficiais podem ser atualizadas diretamente em `Ajustes → Sobre` com acompanhamento em tempo real em segundo plano, preservando carteiras, PIN e preferências sem desinstalar.

---

## Limitações conhecidas e riscos operacionais

- **Sem auditoria externa independente contratada:** revisões internas, modelos de IA e testes em CI não substituem auditoria humana formal nem ensaios físicos em TEE/StrongBox.
- **Risco operacional de mantenedor único (*bus factor = 1*):** a chave offline de assinatura pertence exclusivamente ao mantenedor. Caso essa chave seja perdida ou inutilizada, futuras atualizações *in-place* via `AppUpdater` deixarão de ser aceitas pelo pinning de certificado, exigindo exportação verificada da frase BIP-39 ou arquivo `.lwrp` pelo usuário e nova instalação limpa (procedimento documentado em [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md)).
- **Aparelho com root ou SO comprometido:** sinais de root/hook/acessibilidade na Central de Segurança são heurísticos e informativos.
- **RPCs em conluio e metadados de rede:** no Saldo Confidencial, o provedor Helius enxerga IP, horários e contas públicas de depósito/retirada; retiradas públicas diretas para terceiros podem correlacionar valor e tempo on-chain.

---

## Compilar, verificar reprodutibilidade e testar

Requisitos fixados: JDK 21 (toolchain Kotlin JVM 17), Gradle `8.14.3`, Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust `1.98.1` ([`rust-toolchain.toml`](rust-toolchain.toml)) com `cargo-ndk`, e Python 3 com [`tools/requirements-security.txt`](tools/requirements-security.txt).

```bash
git clone https://github.com/ChristopherKirstusCamargo/LockWallet.git
cd LockWallet
python3 -m pip install --user -r tools/requirements-security.txt
echo "sdk.dir=/caminho/para/Android/Sdk" > local.properties
cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib
./gradlew ciCheck
./gradlew :app:dependencies --configuration releaseRuntimeClasspath -q | python3 tools/sbom.py --version 5.11.0 --cargo-lock native/privacy-ring/Cargo.lock -o LockWallet-5.11.0.cdx.json
```

- **Build e proveniência:** `:app:assembleRelease` sem `-Plockwallet.signingProps` gera `app-release-unsigned.apk` no GitHub Actions, acompanhado do SBOM CycloneDX (`LockWallet-5.11.0.cdx.json`). Como o bloco de assinatura APK Signature Scheme v2/v3 é adicionado offline, terceiros podem comparar o conteúdo interno do APK assinado (`classes*.dex`, `lib/*/liblockwallet_privacy.so`, `AndroidManifest.xml` e `resources.arsc`) contra o `app-release-unsigned.apk` produzido pelo CI conforme descrito em [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md).

---

## English

**Lock Wallet** (`v5.11.0`, `versionCode 32`) is a self-custody Solana Mainnet wallet for Android (`minSdk 31`, `targetSdk 36`), focused on deterministic local transaction inspection, 10-language support (with automatic `LocaleList` detection, English fallback, and native RTL layout for Arabic and Urdu), and a translucent monochrome Liquid Glass interface. It intentionally excludes embedded dApp browsers, Mobile Wallet Adapter (MWA), bridges, and built-in swaps.

- **Release signing & Play Store-style self-updater:** Official releases are signed offline with a single persistent **RSA-4096 PKCS12** key kept strictly outside Git, GitHub, and CI Secrets (Cert SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`). Since `v5.5.0` and hardened through `v5.9.0`, `AppUpdater` downloads in an application-scoped background coroutine with live progress, verifies SHA-256 while streaming into `PackageInstaller.Session` (`USER_ACTION_NOT_REQUIRED`), enforces constant-time certificate pinning against both the installed key and compile-time `OFFICIAL_SIGNING_CERT_SHA256`, and routes installer callbacks exclusively to a non-exported `UpdateStatusReceiver` (`exported="false"`) guarded by a 128-bit per-session token and `MATCH_SYSTEM_ONLY` confirmation intent sanitization.
- **Hardened security architecture (`v5.9.0`):** Layered vault (`Argon2id` 64 MiB + `AES-256-GCM` + Android Keystore/StrongBox KEK with `vaultLock` concurrency guard), direct socket-pinned HTTPS JSON-RPC transport (`PinnedIpSslSocketFactory` + bounded 8 KiB incremental body reads), monotonic `LWTXJ2` journal epoch anti-rollback, `MAX_REBROADCASTS = 45` divergence cap, official SDK V1 instruction deserialization (`DepositIxData` / `TransactIxData` + pre-proof `SppProofInputs` witness binding), explicit `Finding.blocking` classification, and device-clock-free `SendPolicy` reconciliation (`sp.unanchored`).
- **Design consolidation (branch `agent-tokyo-lockwallet-5.12.0`, branch build):** one motion source of truth (`Motion`, 120/200/280/380 ms), one loading spin, canonical hero numbers, one segmented control, a professionalised monochrome 24-unit icon set, and shared push/pop transitions for the onboarding steps — with no change to the palette, flows or security boundaries. Branch build signed offline by the maintainer on 2026-12-05, APK SHA-256 `09de2380bf8ca8d6fa21816372cd3847ebbeee6320d2bcc472afc927434d4d3b`, cert SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`; code version remains `5.11.0` (`versionCode 32`), and `v5.11.0` remains the official release on `main`.
- **Honest disclaimer:** Maintained by a single independent developer (**Zhar**) with AI-assisted adversarial code review and automated CI suites (`100,000` deterministic fuzz/property samples, `95` Kotlin test files / `6,150+` unit & parameterized tests, `5` Rust unit tests, Gitleaks SAST, and CycloneDX SBOM including `Cargo.lock`). **No independent third-party human security audit has been performed**, and CI runs on simulated JVM/Robolectric/Rust environments rather than physical TEE/StrongBox hardware. Start with small amounts. Licensed under [Apache-2.0](LICENSE) · [NOTICE](NOTICE) · [`SECURITY.md`](SECURITY.md).
