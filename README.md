# Lock Wallet

**Carteira Solana Mainnet de autocustódia para Android, projetada com foco em segurança verificável, transparência e design monocromático Liquid Glass.**

[Download Oficial (`v5.3.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · [Verificação (100.000 amostras)](#verificação-de-segurança) · [Funcionalidades](#funcionalidades) · [Instalação e Atualizações](#instalação-verificação-e-atualizações) · [English](#english)

| Propriedade | Detalhe |
|---|---|
| **Release oficial** | [Lock Wallet `v5.3.0` (`versionCode 24`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · 29/11/2026 |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (`minSdk 31`, `targetSdk 36`) |
| **Assinatura** | **RSA-4096 PKCS12 offline (v3)** — chave mantida exclusivamente offline pelo mantenedor (ausente do Git, GitHub e CI Secrets); habilita atualizações no lugar via `AppUpdater` com pinning de certificado |
| **APK SHA-256** | `9f20b9e5cc1fa9c985a86072ee600979e9558429f8ea1d3f5297057ad6ccbf14` |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

---

## Verificação de Segurança

![Curva cumulativa de verificação de segurança — Lock Wallet](docs/verification/verification-curve.svg)

> [!NOTE]
> **Status oficial: 100% APROVADO — ZERO FALHAS** no commit [`6c5ea80cbbe4cf949b8346938c2337685f64ff51`](https://github.com/ChristopherKirstusCamargo/LockWallet/commit/6c5ea80cbbe4cf949b8346938c2337685f64ff51) (`2026-11-29T14:58:16Z`). Todas as **100.000 amostras determinísticas**, todos os **5.619 testes JUnit/Robolectric** e todos os **4 testes nativos Rust** passaram integralmente no GitHub Actions (`ubuntu-24.04`).

| Camada de verificação | Executados | Aprovados | Falhas | Pulados | Tempo total | Execução CI |
|---|---:|---:|---:|---:|---:|---|
| **Campanha Determinística (Fuzzing + Propriedades)** | **100.000** | **100.000** | **0** | **0** | 104,778 s | [Run `46274802834`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274802834) |
| **Testes JUnit / Robolectric (Android + JVM)** | **5.619** | **5.619** | **0** | **0** | 254,326 s | [Run `46274803001`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274803001) |
| **Testes Nativos Rust (`privacy-ring`)** | **4** | **4** | **0** | **0** | — | [Run `46274802834`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274802834) |

| Domínio | Módulo | Ambiente | Semente | Fuzzing | Propriedades | Total | JUnit módulo | Status |
|---|---|---|---:|---:|---:|---:|---:|---|
| **A. Cryptography** | `:core:crypto` | JVM | `0xA10C41` | 13.000 | 7.000 | **20.000** | **216 / 216** | Aprovado (0 falhas) |
| **B. Custody & Auth** | `:custody:local` | Robolectric | `0xB20C42` | 9.334 | 10.666 | **20.000** | **472 / 472** | Aprovado (0 falhas) |
| **C. Solana & TX Integrity** | `:core:solana` | JVM | `0xC30C43` | 13.200 | 8.800 | **22.000** | **835 / 835** | Aprovado (0 falhas) |
| **D. RPC Communication** | `:data:rpc` | JVM | `0xD40C44` | 6.000 | 8.000 | **14.000** | **1.307 / 1.307** | Aprovado (0 falhas) |
| **E. Policies & States** | `:app` | JVM | `0xE50C45` | 2.500 | 13.500 | **16.000** | **2.781 / 2.781** *(total `:app`)* | Aprovado (0 falhas) |
| **F. App & Integrity** | `:app` | JVM | `0xF60C46` | 4.000 | 4.000 | **8.000** | *incluído em `:app`* | Aprovado (0 falhas) |
| **Preços** | `:data:price` | JVM | — | — | — | — | **8 / 8** | Aprovado (0 falhas) |
| **TOTAL GERAL** | Todos | JVM / Robolectric / Rust | Determinístico | **48.034** | **51.966** | **100.000** | **5.619 / 5.619** (+4 Rust) | **100% Aprovado (0 falhas)** |

- Metodologia, invariantes e reprodução: [`docs/verification/methodology.md`](docs/verification/methodology.md) · Dados brutos em JSON: [`docs/verification/final-report.json`](docs/verification/final-report.json).
- **Limitações declaradas:** todos os testes automatizados rodam em JVM, Robolectric e Rust host (não em hardware físico com StrongBox/TEE ou leitor biométrico real); testes online na Mainnet (`:data:rpc:mainnetTest`) são separados das suítes offline; contagem de amostras não equivale a auditoria externa independente nem garante ausência absoluta de vulnerabilidades.

> [!IMPORTANT]
> **Modelo de confiança e aviso honesto:** a chave privada de assinatura **RSA-4096 PKCS12** permanece exclusivamente offline com o mantenedor (fora do Git, do GitHub e de Secrets de CI). O atualizador interno (`AppUpdater`) só aceita builds HTTPS da Release oficial com incremento estrito de `versionCode`, hash SHA-256 em tempo constante e **pinning em tempo constante do certificado SHA-256**. **Não houve auditoria externa independente**; o software é fornecido “como está” ([LICENSE](LICENSE)). Comece sempre com valores pequenos.

---

## Visão geral e princípios

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. As chaves permanecem no aparelho, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios.

- **Exclusivamente Solana Mainnet:** sem pontes, sem redes de teste, sem faucets e sem swaps embutidos.
- **Zero assinatura às cegas:** o analisador aplica uma allowlist fechada de instruções; o hash SHA-256 exibido e revisado é exatamente o hash assinado na camada de custódia (`signApproved` / `signLightningApproved`).
- **Zero backend, zero telemetria, zero logs:** o app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash*), cotações públicas do SOL (Coinbase/Kraken), verificação opcional de atualizações nas Releases do GitHub e, opcionalmente, um endpoint Helius dedicado configurado pelo próprio usuário para o saldo confidencial.
- **Chave offline e atualização autenticada:** nenhuma chave privada entra no repositório ou em workflows; atualizações no aplicativo passam por verificação criptográfica de origem, integridade, versão e certificado via `PackageInstaller.Session`.
- **Design Liquid Glass monocromático:** temas escuro e claro de alto contraste, animações numéricas coerentes e ajuda contextual em linguagem direta.

---

## Funcionalidades

- **Carteiras e custódia local:** criação ou restauração com frase BIP-39 inglesa de 12 ou 24 palavras (wordlist fixada por SHA-256, derivação SLIP-0010 `m/44'/501'/n'/0'`), importação de chave privada ou keypair JSON, múltiplas carteiras e contas, renomeação e exclusão protegida por PIN.
- **Cofre cifrado em camadas (LWLE v1):** entropia cifrada com AES-256-GCM + `DEK` cifrada com Argon2id (`STRONG_V2`: 64 MiB, 3 passagens) + encapsulamento final pela KEK não exportável do Android Keystore (TEE / StrongBox).
- **Envio tradicional e recebimento:** envio de SOL e tokens SPL / Token-2022 com leitura de QR local nas telas de envio e seleção de tokens (CameraX + ZXing), atalhos (`25%`, `50%`, `75%`, `Máx`), equivalência fiduciária em tempo real, validação de saldo/formato, simulação obrigatória e confirmação estritamente por **PIN**.
- **Envio Relâmpago (Carga Rápida):**
  - Substitui apenas o atalho `Ler QR` da **tela inicial** pelo botão **Envio Relâmpago** (preservando integralmente a leitura de QR nas telas convencionais de envio).
  - Configurado em `Ajustes → Envio Relâmpago` atrás de **PIN + biometria** antes de liberar acesso à taxa de prioridade e à gestão de endereços confiáveis.
  - **Endereços confiáveis com intervalo obrigatório de 1 hora:** valida formato canônico Base58 Solana, aceita apelido personalizado e impõe espera persistente de 1 hora (`3.600.000 ms`) entre novos cadastros em `lightning-policy.json` protegido por HMAC-SHA256 no Keystore (`LWLP1`) e **relógio duplo** (horário da rede Solana + `bootCount`/`elapsedRealtimeMs` monotônico resistente a alteração manual de hora, reinicialização ou fechamento do app).
  - **Envio restrito e verificação dupla:** no fluxo rápido não há campo livre de endereço — apenas seleção da lista confiável, com conferência final de destino também dentro da camada de custódia (`UnlockedWallet.signLightningApproved`).
  - **Prioridade real isolada:** multiplicadores `2x`, `3x`, `4x` e `5x` calculados sobre taxas reais do Compute Budget (`TxCoordinator.lightningBudgetFor`), completamente isolados do envio tradicional, exibindo custo estimado em SOL e conversão aproximada para BRL antes da assinatura (sem prometer confirmação em prazo fixo).
  - **Autorização por dispositivo:** com biometria utilizável, autoriza cada envio rápido com **biometria dedicada por transação** (sem pedir PIN novamente); sem biometria utilizável, exige **PIN por envio com limite rígido de `0,5 SOL`** (`500_000_000L` lamports) validado na política e na custódia.
- **Atualizações verificadas no aplicativo (`Ajustes → Sobre`):** consulta `releases/latest` apenas nos hosts fixados do GitHub sobre HTTPS (`api.github.com`, `github.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`), valida o `.sha256` e o certificado de assinatura em tempo constante (`MessageDigest.isEqual`), bloqueia downgrade (`longVersionCode`) e pacote divergente, e grava diretamente em `PackageInstaller.Session` sem exportar componentes nem `FileProvider`.
- **Saldo total inteligente:** soma SOL livre + contas de stake nativo em 10 moedas (BRL, USD, EUR, JPY, GBP, CNY, CAD, AUD, CHF, INR), com alternância toque/ocultar/valor exato.
- **Stake nativo:** 6 validadores recomendados conferidos ao vivo on-chain + modo Avançado completo (delegar, desativar, sacar, dividir e unir).
- **Saldo confidencial (Default Ring — Solana Privacy Rings):** aba dedicada **Privado** para depósitos, transferências confidenciais de SOL e retiradas públicas via endpoint Helius dedicado configurado pelo usuário.
- **Proteções opcionais de envio tradicional:** lista de contatos (até 200), modo **Somente contatos** (novo contato aguarda 24 h), **limite diário de SOL** em janela móvel de 24 h e confirmação dos 4 últimos caracteres de endereços novos (afrouxar exige PIN + cooldown de 24 h pelo relógio da rede).
- **Backup cifrado (`.lwrp`):** pacote binário com senha independente e releitura verificada após exportação.
- **Papéis claros da biometria:**
  1. **Desbloqueio de visualização (opcional):** libera apenas a visualização na janela configurada (`1/4/24/72 h`, padrão `24 h`) com bloqueio por inatividade (`1/2/5/10 min`) e botão **Bloquear agora** — não autoriza envio tradicional, stake nem exportação de frase.
  2. **2FA de configuração do Envio Relâmpago:** exigida junto com o PIN para abrir `Ajustes → Envio Relâmpago` e administrar endereços/multiplicador.
  3. **Autorização rápida do Envio Relâmpago:** confirmação dedicada por transferência apenas para endereços confiáveis já cadastrados.
- **Fotografia de perfil local sanitizada e Central de Segurança:** suporte a JPEG, PNG, WebP, HEIF e GIF sanitizado (≤ 4 MB, ≤ 1024 px, ≤ 300 quadros) e diagnóstico local real de segurança do dispositivo.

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

- **Isolamento de módulos e APIs verificados em CI:** `:app` nunca acessa `:core:crypto` diretamente (`verifyModuleBoundaries`), e APIs proibidas (`Log`, `println`, `Float`/`Double` financeiros, endpoints de teste) falham o build (`verifyForbiddenApis`).
- **PIN anti-wipe com contador autenticado:** erros de PIN nunca apagam a carteira; o atraso progressivo chega a 24 h em gravação *write-ahead* com duas cópias autenticadas por HMAC no Keystore.
- **Anti-pagamento duplo e RPC hostil:** transações são registradas antes da transmissão e só são encerradas com evidência concordante de **dois RPCs independentes** (mensagens Legacy e V1 do Saldo Confidencial).
- **Isolamento de taxas e proteção contra drenagem:** o envio tradicional mantém teto próprio de prioridade em `0,001 SOL` (`budgetFor` inalterado); o Envio Relâmpago usa orçamento dedicado (`lightningBudgetFor`) com teto de `0,005 SOL`; acima de `0,005 SOL` o analisador bloqueia diretamente sobre os bytes serializados da transação. Token-2022 opera em *default deny* com verificação de mint em dois RPCs independentes.
- **Ponte nativa Rust isolada:** a semente nunca cruza o JNI; apenas a assinatura determinística `TSPP/derive/v1` é usada em memória e zerada (`zeroize`) ao encerrar.
- **Endurecimento Android e manifesto mínimo:** `FLAG_SECURE` travado no release, `setHideOverlayWindows(true)`, `filterTouchesWhenObscured`, rejeição de sobreposição parcial em telas sensíveis, `ACCESSIBILITY_DATA_SENSITIVE_YES` (Android 14+), folhas desenhadas na própria janela, `allowBackup=false`, regras de extração vazias e apenas 5 permissões declaradas (`INTERNET`, `USE_BIOMETRIC`, `HIDE_OVERLAY_WINDOWS`, `CAMERA` para QR nas telas de envio e `REQUEST_INSTALL_PACKAGES` exclusivamente para a sessão `PackageInstaller` do `AppUpdater`), verificadas por [`tools/verify_apk_manifest.py`](tools/verify_apk_manifest.py).

Referências técnicas: [`SECURITY.md`](SECURITY.md), [`docs/architecture.md`](docs/architecture.md), [`docs/threat-model.md`](docs/threat-model.md), [`docs/RELATORIO-SEGURANCA.md`](docs/RELATORIO-SEGURANCA.md), [`docs/REVISAO-SEGURANCA.md`](docs/REVISAO-SEGURANCA.md) e [`docs/adr/`](docs/adr/).

---

## Instalação, verificação e atualizações

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial (`v5.3.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
2. Confira o hash do arquivo:
   ```bash
   sha256sum -c LockWallet.apk.sha256
   ```
3. Confira o certificado de assinatura (Android SDK `build-tools`):
   ```bash
   apksigner verify --print-certs LockWallet.apk
   ```
   O digest SHA-256 do certificado deve ser exatamente `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
4. **Atualizações seguras no aplicativo:** versões futuras publicadas em `releases/latest` e assinadas offline com a mesma chave do mantenedor podem ser verificadas e instaladas em `Ajustes → Sobre`, passando obrigatoriamente pelas checagens de host HTTPS, SHA-256, versão maior e mesmo certificado.

---

## Limitações conhecidas

- **Sem auditoria externa independente:** todas as revisões foram internas, apoiadas por 5.619 testes JUnit/Robolectric, 4 testes Rust e 100.000 amostras determinísticas em CI.
- **Aparelho com root ou SO comprometido:** os sinais de root/hook/acessibilidade são informativos; um sistema comprometido pode observar a tela ou alterar `SharedPreferences` (policies críticas como `lightning-policy.json` falham fechado quando o HMAC do Keystore é violado).
- **Coação biométrica:** o desbloqueio de visualização mostra apenas saldos; no Envio Relâmpago, a biometria só consegue assinar transferências para endereços confiáveis já cadastrados (cujo cadastro exige PIN + biometria + cooldown persistente de 1 hora).
- **RPCs em conluio e privacidade de rede:** RPCs coniventes podem exibir saldo ou simulação incorretos (mas nunca assinam); o endpoint Helius enxerga IP, horários e endereços públicos no saldo confidencial.
- **Memória gerenciada (JVM/Compose):** entradas de texto passam por `String` imutável; limpeza em memória gerenciada é *best-effort* ([ADR 0012](docs/adr/0012-memoria.md)).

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

- **Build e assinatura offline:** sem `-Plockwallet.signingProps=...`, `:app:assembleRelease` produz `app-release-unsigned.apk` (inspeção/CI). A assinatura oficial é feita localmente fora do repositório e dos servidores de CI.
- **Campanha determinística completa (100.000 amostras):**
  `./gradlew verificationCampaign -Plockwallet.campaign=true` seguido de `python3 tools/verification/generate_report.py --require-full`.
- **Variante de inspeção** (`FLAG_SECURE` liberado apenas em debug, `applicationId` isolado `com.lockwallet.app.test`):
  `./gradlew -Plockwallet.testBuild=true -Plockwallet.inspectionBuild=true :app:assembleDebug`.
- **Workflows no GitHub Actions:** [`.github/workflows/ci.yml`](.github/workflows/ci.yml) (testes, lint, guardas de arquitetura, manifesto release e APK unsigned) e [`.github/workflows/verification-campaign.yml`](.github/workflows/verification-campaign.yml) (campanha de 100.000 amostras e geração dos artefatos de verificação) — nenhum armazena chaves privadas ou Secrets.

---

## English

**Lock Wallet** is a self-custody Solana Mainnet wallet for Android (`minSdk 31`, `targetSdk 36`), engineered around fail-closed security, transparent transaction inspection, and a monochrome Liquid Glass interface.

- **Verified release (`v5.3.0`, `versionCode 24`):** Signed offline with an **RSA-4096 PKCS12** key kept strictly outside Git, GitHub repositories, and CI Secrets (APK SHA-256 `9f20b9e5cc1fa9c985a86072ee600979e9558429f8ea1d3f5297057ad6ccbf14`, Cert SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`). The built-in `AppUpdater` accepts only HTTPS releases from pinned GitHub hosts with strict `longVersionCode` anti-downgrade, `packageName` pinning, and constant-time SHA-256 + signing-certificate verification via `PackageInstaller.Session`.
- **Verification (100% passed · 0 failures):** Commit [`6c5ea80c`](https://github.com/ChristopherKirstusCamargo/LockWallet/commit/6c5ea80cbbe4cf949b8346938c2337685f64ff51) passed **5,619 / 5,619** JUnit/Robolectric tests ([CI Run `46274803001`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274803001)), **4 / 4** Rust tests, and **100,000 / 100,000** deterministic campaign samples across all 6 domains ([Campaign Run `46274802834`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274802834); raw data in [`docs/verification/final-report.json`](docs/verification/final-report.json)).
- **Core features:** BIP-39 (12/24 words) and private-key/JSON import, layered local vault (Argon2id 64 MiB + AES-256-GCM + Android Keystore/StrongBox KEK), consolidated SOL & SPL/Token-2022 send screen (`PIN`-only, strict `0.001 SOL` priority cap), **Envio Relâmpago (Carga Rápida)** fast transfer flow restricted to trusted addresses behind PIN+biometric setup, Keystore HMAC-protected dual-clock 1-hour address addition cooldown, isolated Compute Budget priority multipliers (`2x`–`5x`, `0.005 SOL` cap), per-transfer biometric authorization (or PIN capped at `0.5 SOL` on devices without biometrics), native staking, confidential SOL balance (Default Ring via user-configured Helius endpoint), optional send protections, encrypted `.lwrp` backups, and Security Center.
- **Honest disclaimer:** **No independent external security audit has been performed.** Automated suites run on JVM, Robolectric, and host Rust rather than physical TEE/StrongBox hardware. Start with small amounts. Licensed under [Apache-2.0](LICENSE) · [NOTICE](NOTICE) · [`SECURITY.md`](SECURITY.md).
