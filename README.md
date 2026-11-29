# Lock Wallet

**Carteira Solana de autocustódia para Android, projetada com foco radical em segurança, transparência e design monocromático.**

[Português](#português) · [English](#english) · [Curva e Verificação (100.000 amostras)](#security-verification) · [Download Oficial (`v5.3.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest)

---

## Security Verification

![Curva cumulativa de verificação de segurança — Lock Wallet](docs/verification/verification-curve.svg)

> [!NOTE]
> **Status oficial: 100% APROVADO — ZERO FALHAS** no commit [`6c5ea80cbbe4cf949b8346938c2337685f64ff51`](https://github.com/ChristopherKirstusCamargo/LockWallet/commit/6c5ea80cbbe4cf949b8346938c2337685f64ff51) (`2026-11-29T14:58:16Z`). Todas as **100.000 amostras determinísticas**, todos os **5.619 testes JUnit/Robolectric** e todos os **4 testes nativos Rust** passaram integralmente nos servidores do GitHub Actions (`ubuntu-24.04`).

| Camada de verificação | Executados | Aprovados | Falhas | Pulados | Tempo total | Execução CI |
|---|---:|---:|---:|---:|---:|---|
| **Campanha Determinística (Fuzzing + Propriedades)** | **100.000** | **100.000** | **0** | **0** | 104,778 s | [Run `46274802834`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274802834) |
| **Testes JUnit / Robolectric (Android + JVM)** | **5.619** | **5.619** | **0** | **0** | 254,326 s | [Run `46274803001`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274803001) |
| **Testes Nativos Rust (`privacy-ring`)** | **4** | **4** | **0** | **0** | — | [Run `46274802834`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/runs/46274802834) |

### Detalhamento completo dos 6 domínios (100.000 / 100.000 aprovados)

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

---

### Release oficial e assinatura

| Propriedade | Detalhe |
|---|---|
| **Release** | [Lock Wallet `v5.3.0` (`versionCode 24`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · 29/11/2026 |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (API 31+, alvo API 36) |
| **Modelo de assinatura** | **Chave RSA-4096 offline (PKCS12)** — custodiada exclusivamente pelo mantenedor, ausente do Git, GitHub e CI Secrets; habilita atualizações no lugar verificadas por SHA-256 e pinning de certificado |
| **APK SHA-256** | `9f20b9e5cc1fa9c985a86072ee600979e9558429f8ea1d3f5297057ad6ccbf14` |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

> [!IMPORTANT]
> **Assinatura offline e atualizações verificadas:** cada APK oficial da Lock Wallet `v5.3.0` é assinado offline com chave **RSA-4096 PKCS12** mantida exclusivamente pelo mantenedor fora do repositório, fora de ferramentas e fora de Secrets de CI. O atualizador interno (`AppUpdater`) só aceita releases HTTPS do repositório oficial com incremento estrito de `versionCode`, conferência SHA-256 em tempo constante e **pinning em tempo constante do certificado SHA-256** acima.
>
> **Aviso honesto:** **não houve auditoria externa independente.** O software é fornecido “como está”, sem garantias (veja [LICENSE](LICENSE)). Transações em blockchain são irreversíveis — comece sempre com valores pequenos.

---

## Português

### Visão geral e princípios

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. As chaves permanecem no aparelho, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios.

Princípios inegociáveis:

- **Exclusivamente Solana Mainnet.** Sem pontes, sem redes de teste, sem faucets e sem swaps embutidos.
- **Zero assinatura às cegas.** O analisador aplica uma allowlist fechada de instruções; o hash SHA-256 exibido e revisado é exatamente o hash assinado na camada de custódia.
- **Zero backend, zero telemetria, zero logs.** O app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash*), cotações públicas do SOL (Coinbase/Kraken), verificações opcionais de atualização nas Releases do GitHub e, opcionalmente, um endpoint Helius dedicado configurado pelo próprio usuário para o saldo confidencial.
- **Chave offline e atualização autenticada.** Nenhuma chave privada de assinatura entra no Git, GitHub ou workflows; o atualizador valida origem HTTPS, SHA-256 do APK, *anti-downgrade* e certificado em tempo constante antes de acionar `PackageInstaller`.
- **Design Liquid Glass monocromático.** Dois temas de alto contraste verificado (preto e branco), animações fluidas com odômetro numérico coerente e ajuda contextual “?” em linguagem clara.

---

### Funcionalidades

- **Carteiras e custódia local:** criação ou restauração com frase de 12 ou 24 palavras (BIP-39 inglês fixado por SHA-256, derivação SLIP-0010 `m/44'/501'/n'/0'`, sugestões locais acima do teclado), importação de chave privada ou keypair JSON, múltiplas carteiras e contas, renomeação e exclusão protegida por PIN.
- **Cofre cifrado em camadas (LWLE v1):** entropia cifrada com AES-256-GCM + `DEK` cifrada com Argon2id (`STRONG_V2`: 64 MiB, 3 passagens) + encapsulamento final pela KEK não exportável do Android Keystore (TEE / StrongBox).
- **Envio e recebimento consolidados:** envio de SOL e tokens SPL / Token-2022 com leitura de QR local (CameraX + ZXing), atalhos rápidos (`25%`, `50%`, `75%`, `Máx`), equivalência fiduciária animada em tempo real, validação instantânea de saldo/formato, taxa máxima calculada localmente, simulação obrigatória e confirmação por PIN.
- **Envio Relâmpago (Carga Rápida):** atalho exclusivo na tela inicial (preservando a leitura de QR nas telas de envio convencional) para transferências rápidas exclusivamente para endereços confiáveis previamente cadastrados em `Ajustes → Envio Relâmpago`. Exige PIN + biometria para abrir configurações/administrar endereços, aplica intervalo obrigatório persistente de 1 hora entre novos cadastros usando relógio duplo (horário da rede Solana + monotonicidade local protegida por HMAC no Keystore), oferece multiplicadores reais de taxa de prioridade Compute Budget (`2x`/`3x`/`4x`/`5x`) isolados do envio tradicional e exige confirmação por biometria a cada transferência (ou confirmação por PIN limitada rígidamente a `0,5 SOL` em aparelhos sem biometria).
- **Atualizações verificadas no aplicativo:** verificação via GitHub Releases HTTPS com hosts fixados, comparação SHA-256 em tempo constante, regra *anti-downgrade* (`longVersionCode`), pinning do `packageName` e validação em tempo constante do certificado de assinatura via `PackageInstaller.Session`.
- **Saldo total inteligente:** soma SOL livre + contas de stake nativo em 10 moedas (BRL, USD, EUR, JPY, GBP, CNY, CAD, AUD, CHF, INR). Toque no saldo para alternar entre moeda e SOL; toque duas vezes para ocultar; toque longo para ver o valor exato completo.
- **Stake nativo:** 6 validadores recomendados conferidos ao vivo on-chain (segurança primeiro, depois retorno estimado pós-Alpenglow) + modo Avançado com a lista completa. Delegar, desativar, sacar, dividir e unir — autoridade sempre do usuário.
- **Saldo confidencial (Default Ring — Solana Privacy Rings):** aba dedicada **Privado** para depósitos, transferências confidenciais de SOL (valor oculto; endereços continuam públicos) e retiradas públicas via endpoint Helius dedicado.
- **Proteções opcionais de envio:** lista de contatos (até 200), modo **Somente contatos** (novo contato aguarda 24 h), **limite diário de SOL** em janela móvel de 24 h e **confirmação dos 4 últimos caracteres** de endereços novos. Endurecer vale na hora; afrouxar exige PIN e cooldown de 24 h usando o horário da rede.
- **Backup cifrado (`.lwrp`):** Recovery Package binário com senha independente sugerida de 8 palavras (~88 bits) e releitura verificada após exportação.
- **Biometria opcional somente-visualização (e autorização rápida do Envio Relâmpago):** desbloqueia a visualização dentro de uma janela configurável (1/4/24/72 h, padrão 24 h), com bloqueio por inatividade (1/2/5/10 min) e ação imediata **Bloquear agora**. Toda assinatura tradicional e operação administrativa sensível exige PIN; o Envio Relâmpago exige biometria dedicada por envio (ou PIN com teto rígido de 0,5 SOL quando não há biometria).
- **Fotografia de perfil local:** JPEG, PNG, WebP, HEIF ou GIF animado sanitizado (≤ 4 MB, ≤ 1024 px, ≤ 300 quadros, sem metadados nem cargas ocultas em extensões).
- **Central de Segurança:** exibe o estado real do aparelho (tela de bloqueio, biometria forte, Keystore/StrongBox, alerta específico para CVE-2025-48651, patch de segurança, ADB, heurísticas de root/hook e serviços de acessibilidade).

---

### Arquitetura e engenharia de segurança

```text
:app ──► :custody:local ──► :core:crypto
  │            ├──────────► :core:solana
  │            └──────────► native/privacy-ring (Rust, JNI)
  ├──► :data:rpc ─────────► :core:solana
  ├──► :data:price (JVM, sem dependências externas)
  └──► :core:solana
```

- **Isolamento de módulos verificado em CI:** `:app` nunca acessa `:core:crypto` diretamente (`verifyModuleBoundaries`), e APIs proibidas (`Log`, `println`, `Float`/`Double` em finanças, endpoints de teste) falham o build (`verifyForbiddenApis`).
- **PIN anti-wipe com contador autenticado:** erros de PIN nunca apagam a carteira; a espera cresce até 24 h em gravação *write-ahead* com duas cópias autenticadas por HMAC no Keystore.
- **Anti-pagamento duplo e RPC hostil:** transações são gravadas antes do envio, transmitidas aos RPCs configurados e só são marcadas como expiradas ou terminais com evidência concordante de **dois RPCs independentes** (tanto em mensagens Legacy quanto em V1 do Saldo Confidencial).
- **Proteção contra drenagem de taxa e Token-2022:** teto de prioridade própria em 0,001 SOL e bloqueio rígido acima de 0,005 SOL calculado diretamente sobre os bytes da mensagem; Token-2022 opera em *default deny* com verificação de mint em dois RPCs independentes.
- **Ponte nativa Rust isolada:** a semente nunca cruza o JNI; apenas a assinatura determinística `TSPP/derive/v1` é usada em memória e zerada (`zeroize`) ao encerrar. A simulação confere a variação do saldo público e recusa desvios acima de `depósito + taxa + 0,01 SOL`.
- **Endurecimento Android:** `FLAG_SECURE` travado no release, `setHideOverlayWindows(true)`, `filterTouchesWhenObscured`, rejeição de toques sob **sobreposição parcial** nas telas sensíveis, `ACCESSIBILITY_DATA_SENSITIVE_YES` (Android 14+), folhas desenhadas na própria janela (sem `Dialog`/`Popup`), `allowBackup=false`, regras de extração vazias e tráfego em claro bloqueado.

Detalhes completos: [`SECURITY.md`](SECURITY.md), [`docs/architecture.md`](docs/architecture.md), [`docs/threat-model.md`](docs/threat-model.md), [`docs/RELATORIO-SEGURANCA.md`](docs/RELATORIO-SEGURANCA.md), [`docs/REVISAO-SEGURANCA.md`](docs/REVISAO-SEGURANCA.md) e [`docs/adr/`](docs/adr/).

---

### Instalação e verificação

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial (`v5.3.0`)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
2. Confira a integridade do arquivo:
   ```bash
   sha256sum -c LockWallet.apk.sha256
   ```
3. Confira o certificado de assinatura (Android SDK `build-tools`):
   ```bash
   apksigner verify --print-certs LockWallet.apk
   ```
   O digest SHA-256 do certificado deve corresponder exatamente a `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
4. **Atualizações seguras no aplicativo:** novas versões publicadas nas Releases do GitHub e assinadas offline com a mesma chave do mantenedor podem ser verificadas e instaladas diretamente em `Ajustes → Sobre` (`AppUpdater`), com conferência SHA-256 em tempo constante, regra *anti-downgrade* e *pinning* do certificado de assinatura do pacote instalado. (Se instalar uma build compilada por terceiros com outro certificado, será necessário fazer backup e instalação limpa.)

---

### Limitações conhecidas

- **Sem auditoria externa independente:** todas as revisões foram internas, acompanhadas por 5.619 testes JUnit/Robolectric, 4 testes nativos em Rust e 100.000 amostras determinísticas de fuzzing/propriedades em CI.
- **Aparelho com root ou SO comprometido:** sinais de root/hook/acessibilidade são informativos; um sistema comprometido pode ler a tela ou alterar preferências locais (`SharedPreferences`).
- **Coação biométrica:** a biometria na janela de visualização abre apenas saldos; no **Envio Relâmpago**, a biometria autoriza somente transferências para endereços previamente cadastrados em `Ajustes → Envio Relâmpago` (cuja inclusão exige PIN + biometria + intervalo obrigatório de 1 hora).
- **RPCs em conluio e privacidade de rede:** RPCs coniventes podem exibir saldo ou simulação incorretos (mas não podem assinar). No saldo confidencial, o endpoint Helius enxerga IP, horários e endereços públicos.
- **Memória gerenciada (JVM/Compose):** campos de entrada de texto passam por `String` imutável; a limpeza de memória é *best-effort* ([ADR 0012](docs/adr/0012-memoria.md)).

---

### Compilar e testar

Requisitos: JDK 17+, Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust conforme [`rust-toolchain.toml`](rust-toolchain.toml) com `cargo-ndk` e Python 3.

```bash
git clone https://github.com/ChristopherKirstusCamargo/LockWallet.git
cd LockWallet
echo "sdk.dir=/caminho/para/Android/Sdk" > local.properties
./gradlew ciCheck
cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib
./gradlew :app:assembleRelease
```

- Sem `-Plockwallet.signingProps=...`, `:app:assembleRelease` gera um APK sem assinatura (inspeção). Qualquer build compilado por terceiros terá um certificado próprio e diferente.
- Campanha completa de verificação determinística (100.000 amostras):
  `./gradlew verificationCampaign -Plockwallet.campaign=true` seguido de `python3 tools/verification/generate_report.py --require-full`.
- Variante de inspeção (captura de tela liberada apenas em debug, pacote isolado `com.lockwallet.app.test`):
  `./gradlew -Plockwallet.testBuild=true -Plockwallet.inspectionBuild=true :app:assembleDebug`.
- O workflow [`.github/workflows/ci.yml`](.github/workflows/ci.yml) executa testes, lint, guardas de arquitetura e verificação do manifesto — sem armazenar chaves nem Secrets.

---

## English

**Lock Wallet** is a self-custody Solana-only wallet for Android (API 31+), engineered around fail-closed security, transparent transaction verification, and a monochrome Liquid Glass interface.

- **Key principles:** Solana Mainnet only; zero blind signing (closed instruction allowlist + mandatory simulation + SHA-256 hash binding inside custody); zero backend, telemetry, or logs; native staking only; monochrome Liquid Glass UI with WCAG-tested contrast and coherent odometer digit animations.
- **Offline signing key & verified updates:** Official `v5.3.0` releases are signed offline with an **RSA-4096 PKCS12 key** kept strictly outside Git, GitHub repositories, and CI Secrets. The built-in `AppUpdater` downloads over HTTPS only from pinned GitHub origins and enforces strict `longVersionCode` anti-downgrade, `packageName` matching, and constant-time SHA-256 digest and signing-certificate pinning via `PackageInstaller.Session`.
- **Core features:** BIP-39 (12/24 words) and private-key/JSON import, layered local vault (Argon2id 64 MiB + AES-256-GCM + Android Keystore/StrongBox KEK), consolidated SOL & SPL/Token-2022 send screen with quick fractions (`25%`/`50%`/`75%`/`Max`), **Envio Relâmpago (Carga Rápida)** fast transfer flow restricted to trusted addresses with PIN+biometric setup, mandatory persistent dual-clock 1-hour onboarding cooldown, isolated Compute Budget priority multipliers (`2x`–`5x`), biometric per-transfer authorization (or PIN capped strictly at `0.5 SOL` without biometrics), native staking with live-verified curated validators, confidential SOL balance (Default Ring via user-configured Helius endpoint), optional send protections, encrypted `.lwrp` Recovery Package, sanitized animated GIF profile photos, and Security Center.
- **Verification & honest disclaimer:** **100% passed (0 failures)** across **5,619 JUnit/Robolectric tests**, **4 Rust tests**, and the deterministic **100,000-sample** [Security Verification Campaign](docs/verification/final-report.json) on commit `6c5ea80c`. **No independent external security audit has been performed.** Start with small amounts.
- **Security & License:** Report vulnerabilities privately per [`SECURITY.md`](SECURITY.md). Licensed under [Apache-2.0](LICENSE) · [NOTICE](NOTICE).
