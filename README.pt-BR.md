<p align="center">
  <img src="docs/assets/banner.svg" alt="Lock Wallet" width="100%">
</p>

<p align="center"><a href="README.md">English</a> · <strong>Português (Brasil)</strong></p>


**Carteira Solana Mainnet de autocustódia para Android, construída com foco em verificação local de transações, transparência de código e interface monocromática Liquid Glass.**

[Download Oficial](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · [Campanha de Testes](#campanha-de-testes-e-verificação-em-ci) · [Visão geral](#visão-geral-e-princípios) · [Instalação e Atualizações](#instalação-verificação-e-atualizações) · [Changelog](CHANGELOG.md)

| Propriedade | Detalhe |
|---|---|
| **Versão (`main`)** | **LockWallet 5.XVI** (`versionName` `5.XVI`, `versionCode` 37) — APK assinado publicado na release `v5.XVI` |
| **Última release assinada** | [LockWallet `5.XVI`](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/tag/v5.XVI) · APK SHA-256 `aec8bcdd5dbc21b2cfc1b323f8839b03d2e2e5dd1ce6efdc37c8016e38332812` |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (`minSdk 31`, `targetSdk 36`) |
| **Escopo funcional** | Solana Mainnet apenas (SOL, SPL Token, Token-2022 com allowlist, Stake nativo e Default Ring confidencial) — **sem** navegador dApp embutido, **sem** Mobile Wallet Adapter (MWA), **sem** swaps ou pontes |
| **Idiomas (10)** | Detecção automática (`LocaleList`) com fallback para inglês + seletor manual (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`), incluindo layout RTL nativo |
| **Assinatura** | **RSA-4096 PKCS12 offline persistente (APK Signature Scheme v3)** — chave mantida exclusivamente offline pelo mantenedor (ausente do Git, GitHub e Secrets de CI); assegura continuidade criptográfica no `AppUpdater` |
| **Certificado (SHA-256)** | `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` |
| **Governança e manutenção** | Projeto independente mantido por um único mantenedor humano, com revisões assistidas por modelos de IA e ferramentas SAST — veja [`CONTRIBUTING.md`](CONTRIBUTING.md) e [`SECURITY.md`](SECURITY.md) |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

---

## Campanha de Testes e Verificação em CI

![Curva cumulativa da campanha automatizada de testes — Lock Wallet](docs/verification/verification-curve.svg)

> [!NOTE]
> **Escopo real da verificação automatizada:** as suítes abaixo são executadas em ambiente simulado de integração contínua (`ubuntu-24.04` no GitHub Actions: JVM, Robolectric e Rust host). Elas **não equivalem a auditoria externa independente contratada** e **não substituem testes automatizados em hardware físico TEE/StrongBox ou leitores biométricos reais**. Os artefatos brutos ficam consolidados em [`docs/verification/final-report.json`](docs/verification/final-report.json).

| Camada de verificação automatizada | Escopo medido no repositório | Execução CI |
|---|---|---|
| **Campanha Determinística (Fuzzing + Propriedades)** | **100.000 amostras** (`48.034` fuzzing + `51.966` propriedades) em 6 domínios | [`verification-campaign.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/verification-campaign.yml) |
| **Suíte JUnit / Robolectric (Android + JVM)** | **113 arquivos de teste** (~`15.500+` linhas de código de teste; `6.000+` casos parametrizados e unitários) | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |
| **Suíte Nativa Rust (`privacy-ring`)** | **5 testes unitários** cobrindo derivação TSPP, deserialização oficial V1 (`DepositIxData`/`TransactIxData`), compromissos e guardas anti-replay | [`ci.yml`](https://github.com/ChristopherKirstusCamargo/LockWallet/actions/workflows/ci.yml) |
| **Documentação arquitetural e modelo de ameaças** | **26 ADRs** em [`docs/adr/`](docs/adr/) e modelo de ameaças (~`23 KB`) em [`docs/threat-model.md`](docs/threat-model.md) | Revisão contínua |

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

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. Sementes e chaves privadas nunca saem do aparelho em texto claro, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios. O padrão é local: o backup criptografado em nuvem é opcional e só existe se você mesmo conectar um provedor.

- **Exclusivamente Solana Mainnet:** sem pontes, sem redes de teste, sem faucets, sem swaps embutidos e sem conexão externa a dApps/MWA.
- **Zero assinatura às cegas:** o analisador aplica uma allowlist fechada de programas e instruções com severidade explícita por propriedade (`Finding.blocking`, imune à reordenação de enums); o hash SHA-256 revisado na tela é exatamente o hash assinado pela custódia (`signApproved` / `signLightningApproved` / `signPrivacyPrepared`).
- **Backup criptografado em nuvem, opcional (5.XV):** versões anteriores apresentavam "zero backup em nuvem" como recurso — e, para quem nunca conectar um provedor, continua sendo: nada é sincronizado, enviado ou agendado automaticamente. Para quem prefere não depender de uma única folha de papel, a 5.XV oferece uma cópia opt-in na pasta de app do OneDrive do próprio usuário ou em um Gist secreto do GitHub, além da pasta oculta de app do Google Drive com login nativo do Android. A primeira tela também permite continuar direto com uma conta Google ou GitHub: se houver um backup nela, a carteira é restaurada; se não houver, uma carteira nova é criada no aparelho e a cópia criptografada é enviada depois que a carteira é selada localmente. Só sai do aparelho um pacote LWRP v2 cifrado no cliente (Argon2id 64 MiB + AES-256-GCM); sementes e chaves privadas em texto claro nunca saem, e o cofre local (LWLE v2) nunca é enviado. Sem servidor próprio, sem `client_secret` no APK e com tokens apenas em memória ([ADR 0026](docs/adr/0026-backup-em-nuvem-opcional.md), [configuração gratuita](docs/cloud-backup-setup.md)).
- **Zero backend, zero telemetria, zero logs, zero sincronização automática:** o app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash* e protegidos contra DNS rebinding diretamente na abertura do socket TCP/TLS em `PinnedIpSslSocketFactory`, sem segunda resolução DNS implícita), cotações públicas do SOL (Coinbase/Kraken), consulta opcional às Releases oficiais do GitHub e, opcionalmente, um endpoint Helius dedicado configurado pelo usuário para o saldo confidencial.
- **Design Liquid Glass translúcido e fluido:** superfícies translúcidas em camadas com contraste WCAG verificado por testes, física elástica de *overscroll* com *pull-to-refresh* na tela inicial, navegação lateral orgânica e suporte a 10 idiomas (incluindo layout RTL nativo para Árabe e Urdu com isolamento LTR para dados criptográficos).

---

## Arquitetura e engenharia de segurança

```text
:app ──► :custody:local ──► :core:crypto
  │            ├──────────► :core:solana
  │            └──────────► native/privacy-ring (Rust, JNI)
  ├──► :data:rpc ─────────► :core:solana
  ├──► :data:price (JVM, sem dependências externas)
  ├──► :data:backup (JVM, transporte opcional de backup cifrado, sem dependências externas)
  └──► :core:solana
```

- **Fronteiras e APIs proibidas verificadas em CI:** `:app` não acessa `:core:crypto` diretamente (`verifyModuleBoundaries`), e APIs proibidas (`Log`, `println`, `Float`/`Double` em módulos financeiros/RPC, endpoints de teste) interrompem o build (`verifyForbiddenApis`).
- **Isolamento de taxas:** envio tradicional limitado a `0,001 SOL` de prioridade (`budgetFor`); Envio Relâmpago isolado até `0,005 SOL` (`lightningBudgetFor`); qualquer mensagem acima de `0,005 SOL` é bloqueada pelo analisador sobre os bytes serializados.
- **Recuperação segura em nuvem (5.XV):** backup criptografado opcional (OneDrive com OAuth 2.0 PKCE, GitHub Gist secreto com Device Flow e aviso prévio, transporte do Google Drive `appDataFolder`), política de senha LWRP v2 com normalização NFC, restauração pelo onboarding que nunca substitui uma carteira existente, 159.808 amostras determinísticas de fuzzing dedicadas e correções da revisão adversarial interna (não houve auditoria externa).
- **Endurecimento de segurança (5.XIV):** a partir de uma revisão interna somente leitura (não houve auditoria externa): teto de 10 SOL por transferência do Envio Relâmpago aplicado dentro da custódia, chaves novas do cofre e da biometria obrigatoriamente em hardware, sessão deixada atrás de seletor de arquivos ou instalador bloqueia após 2 minutos em segundo plano, telas de frase e segredo ocultas para serviços de acessibilidade fora da imagem do sistema em qualquer versão do Android, toques através de sobreposições recusados em todas as telas que mostram ou recebem segredos, assinatura recusada enquanto Frida ou Xposed/LSPosed estiver carregado no app ou houver depurador no build de release (nenhum dado é apagado), aviso quando a cotação de taxa ao vivo está indisponível, preferências de taxa danificadas falham de forma segura e o atualizador aceita só tags canônicas e o caminho de download deste repositório.
- **Taxas de rede sob controle do usuário (5.XIII):** na tela Enviar, níveis **Mínima**, **Padrão** e **Rápida** e um limite opcional em lamports. A Mínima paga só a taxa base do protocolo Solana (**5.000 lamports** por assinatura, prioridade 0); a Padrão usa a mediana e a Rápida o percentil 75 das taxas de priorização recentes das contas envolvidas. Uma transferência de SOL consome **450 CU** na Mainnet (150 CU da transferência e 150 CU de cada instrução do Compute Budget) e agora pede **600 CU** (antes 1.500); as demais transações são simuladas e dimensionadas com o consumo medido + 10 % + 300 CU (antes + 20 % + 1.000 CU). O limite (entre 5.000 e 1.005.000 lamports) reduz o preço por CU para que o total nunca o ultrapasse e é verificado de novo sobre os bytes exatos da mensagem antes da autorização, de modo que nenhuma resposta de RPC eleve o custo real acima dele. Prioridade melhora o agendamento sob congestionamento, mas não garante inclusão.
- **Superfície mínima de manifesto Android:** `MainActivity` é o único componente exportado; `UpdateStatusReceiver` permanece estritamente `android:exported="false"`; `FLAG_SECURE`, `setHideOverlayWindows(true)`, `filterTouchesWhenObscured`, `ACCESSIBILITY_DATA_SENSITIVE_YES` (Android 14+), `allowBackup=false`, regras de extração vazias e apenas 5 permissões, auditadas no APK compilado por [`tools/verify_apk_manifest.py`](tools/verify_apk_manifest.py).

Referências técnicas: [`SECURITY.md`](SECURITY.md), [`CONTRIBUTING.md`](CONTRIBUTING.md), [`CHANGELOG.md`](CHANGELOG.md), [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md), [`docs/architecture.md`](docs/architecture.md), [`docs/threat-model.md`](docs/threat-model.md) e [`docs/adr/`](docs/adr/).

---

## Instalação, verificação e atualizações

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial mais recente](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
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
./gradlew :app:dependencies --configuration releaseRuntimeClasspath -q | python3 tools/sbom.py --version 5.XIV --cargo-lock native/privacy-ring/Cargo.lock -o LockWallet-5.XIV.cdx.json
```

- **Build e proveniência:** `:app:assembleRelease` sem `-Plockwallet.signingProps` gera `app-release-unsigned.apk` no GitHub Actions, em um job isolado (runner limpo, sem testes unitários e sem cache Gradle restaurado), acompanhado do SBOM CycloneDX (`LockWallet-5.XIV.cdx.json`, versão derivada do `versionName`) e dos SHA-256 no resumo da execução. Como o bloco de assinatura APK Signature Scheme v2/v3 é adicionado offline, terceiros podem comparar o conteúdo interno do APK assinado (`classes*.dex`, `lib/*/liblockwallet_privacy.so`, `AndroidManifest.xml` e `resources.arsc`) contra o `app-release-unsigned.apk` produzido pelo CI conforme descrito em [`docs/RELEASE-CHECKLIST.md`](docs/RELEASE-CHECKLIST.md).

---
