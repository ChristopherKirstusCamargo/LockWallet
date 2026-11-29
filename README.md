# Lock Wallet

**Carteira Solana de autocustódia para Android, projetada com foco radical em segurança, transparência e design monocromático.**

[Português](#português) · [English](#english)

| Propriedade | Detalhe |
|---|---|
| **Release** | [Lock Wallet (versão final)](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest) · 29/11/2026 |
| **Pacote Android** | `com.lockwallet.app` · Android 12+ (API 31+, alvo API 36) |
| **Modelo de assinatura** | **Chave única descartável (RSA-4096)** — destruída imediatamente após assinar; nunca armazenada |
| **APK SHA-256** | `3efe60243d3ef8a4b08afbf63a36327edf5bab0c2f59365ebd710de8804fd906` |
| **Certificado (SHA-256)** | `cc8291e777d906af1181515735f7c7c5e4f2ce77b44e5e05810c118ac95f1009` |
| **Licença** | [Apache-2.0](LICENSE) · [NOTICE](NOTICE) |

> [!IMPORTANT]
> **Assinatura única e projeto final:** cada APK oficial da Lock Wallet é assinado com uma **chave criptográfica única e descartável**, destruída imediatamente após a assinatura — ela não fica com o mantenedor, nem em ferramentas, nem no repositório, nem em Secrets. Assim, **ninguém pode gerar uma segunda cópia com o mesmo certificado** para sobrescrever uma instalação existente.
>
> **Aviso honesto:** **não houve auditoria externa independente.** O software é fornecido “como está”, sem garantias (veja [LICENSE](LICENSE)). Transações em blockchain são irreversíveis — comece sempre com valores pequenos.

---

## Português

### Visão geral e princípios

A **Lock Wallet** é uma carteira Android de autocustódia exclusiva para **Solana Mainnet**. As chaves permanecem no aparelho, toda transação é decodificada e simulada antes da aprovação, o stake é exclusivamente nativo e não existe servidor próprio, conta, telemetria nem anúncios.

Princípios inegociáveis:

- **Exclusivamente Solana Mainnet.** Sem pontes, sem redes de teste, sem faucets e sem swaps embutidos.
- **Zero assinatura às cegas.** O analisador aplica uma allowlist fechada de instruções; o hash SHA-256 exibido e revisado é exatamente o hash assinado na camada de custódia.
- **Zero backend, zero telemetria, zero logs.** O app comunica-se apenas via HTTPS com RPCs Solana (validados pelo *genesis hash*), cotações públicas do SOL (Coinbase/Kraken) e, opcionalmente, um endpoint Helius dedicado configurado pelo próprio usuário para o saldo confidencial.
- **Assinatura irrepetível (*burn-after-signing*).** Nenhum APK pode ser clonado ou atualizado silenciosamente por cima de uma instalação existente usando a mesma chave.
- **Design Liquid Glass monocromático.** Dois temas de alto contraste verificado (preto e branco), animações fluidas com odômetro numérico coerente e ajuda contextual “?” em linguagem clara.

---

### Funcionalidades

- **Carteiras e custódia local:** criação ou restauração com frase de 12 ou 24 palavras (BIP-39 inglês fixado por SHA-256, derivação SLIP-0010 `m/44'/501'/n'/0'`, sugestões locais acima do teclado), importação de chave privada ou keypair JSON, múltiplas carteiras e contas, renomeação e exclusão protegida por PIN.
- **Cofre cifrado em camadas (LWLE v1):** entropia cifrada com AES-256-GCM + `DEK` cifrada com Argon2id (`STRONG_V2`: 64 MiB, 3 passagens) + encapsulamento final pela KEK não exportável do Android Keystore (TEE / StrongBox).
- **Envio e recebimento consolidados:** envio de SOL e tokens SPL / Token-2022 com leitura de QR local (CameraX + ZXing), atalhos rápidos (`25%`, `50%`, `75%`, `Máx`), equivalência fiduciária animada em tempo real, validação instantânea de saldo/formato, taxa máxima calculada localmente, simulação obrigatória e confirmação por PIN.
- **Saldo total inteligente:** soma SOL livre + contas de stake nativo em 10 moedas (BRL, USD, EUR, JPY, GBP, CNY, CAD, AUD, CHF, INR). Toque no saldo para alternar entre moeda e SOL; toque duas vezes para ocultar; toque longo para ver o valor exato completo.
- **Stake nativo:** 6 validadores recomendados conferidos ao vivo on-chain (segurança primeiro, depois retorno estimado pós-Alpenglow) + modo Avançado com a lista completa. Delegar, desativar, sacar, dividir e unir — autoridade sempre do usuário.
- **Saldo confidencial (Default Ring — Solana Privacy Rings):** aba dedicada **Privado** para depósitos, transferências confidenciais de SOL (valor oculto; endereços continuam públicos) e retiradas públicas via endpoint Helius dedicado.
- **Proteções opcionais de envio:** lista de contatos (até 200), modo **Somente contatos** (novo contato aguarda 24 h), **limite diário de SOL** em janela móvel de 24 h e **confirmação dos 4 últimos caracteres** de endereços novos. Endurecer vale na hora; afrouxar exige PIN e cooldown de 24 h usando o horário da rede.
- **Backup cifrado (`.lwrp`):** Recovery Package binário com senha independente sugerida de 8 palavras (~88 bits) e releitura verificada após exportação.
- **Biometria opcional somente-visualização:** desbloqueia a visualização dentro de uma janela configurável (1/4/24/72 h, padrão 24 h), com bloqueio por inatividade (1/2/5/10 min) e ação imediata **Bloquear agora**. Toda assinatura e operação sensível continua estritamente **PIN-only**.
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

1. Baixe `LockWallet.apk` e `LockWallet.apk.sha256` na [Release oficial](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest).
2. Confira a integridade do arquivo:
   ```bash
   sha256sum -c LockWallet.apk.sha256
   ```
3. Confira o certificado de assinatura (Android SDK `build-tools`):
   ```bash
   apksigner verify --print-certs LockWallet.apk
   ```
   O digest SHA-256 do certificado deve corresponder exatamente ao publicado na tabela no topo deste documento e nas notas da Release.
4. **Instalação limpa (sem atualização no lugar):** como cada build usa uma chave única que é destruída logo após assinar, o Android não substitui uma instalação assinada com outro certificado. Se você já possui uma instalação anterior, **confira seu backup (frase ou `.lwrp`) e teste a restauração**, desinstale o app antigo, instale o novo APK verificado e restaure sua carteira.

---

### Limitações conhecidas

- **Sem auditoria externa independente:** todas as revisões foram internas, acompanhadas de mais de 5.590 testes automatizados (JVM/Robolectric + Rust + simulação real na Mainnet).
- **Aparelho com root ou SO comprometido:** sinais de root/hook/acessibilidade são informativos; um sistema comprometido pode ler a tela ou alterar preferências locais (`SharedPreferences`).
- **Coação biométrica:** com a biometria ligada, forçar a digital dentro da janela escolhida abre apenas a visualização de saldos — nunca permite assinar nem ver/exportar a frase.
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
- Variante de inspeção (captura de tela liberada apenas em debug, pacote isolado `com.lockwallet.app.test`):
  `./gradlew -Plockwallet.testBuild=true -Plockwallet.inspectionBuild=true :app:assembleDebug`.
- O workflow [`.github/workflows/ci.yml`](.github/workflows/ci.yml) executa testes, lint, guardas de arquitetura e verificação do manifesto — sem armazenar chaves nem Secrets.

---

## English

**Lock Wallet** is a self-custody Solana-only wallet for Android (API 31+), engineered around fail-closed security, transparent transaction verification, and a monochrome Liquid Glass interface.

- **Key principles:** Solana Mainnet only; zero blind signing (closed instruction allowlist + mandatory simulation + SHA-256 hash binding inside custody); zero backend, telemetry, or logs; native staking only; monochrome Liquid Glass UI with WCAG-tested contrast and coherent odometer digit animations.
- **Burn-after-signing release model:** Every official release APK is signed with a **single-use ephemeral RSA-4096 key** that is immediately destroyed after signing — never retained by the maintainer, tools, Git history, or CI Secrets. No second copy with the same signing certificate can ever be produced, preventing silent in-place hijacks. Moving to a new build always requires verifying your backup (recovery phrase or `.lwrp`), uninstalling the old APK, verifying the new SHA-256 and certificate digest from the [latest Release](https://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest), clean-installing, and restoring.
- **Core features:** BIP-39 (12/24 words) and private-key/JSON import, layered local vault (Argon2id 64 MiB + AES-256-GCM + Android Keystore/StrongBox KEK), consolidated SOL & SPL/Token-2022 send screen with quick fractions (`25%`/`50%`/`75%`/`Max`), native staking with live-verified curated validators, confidential SOL balance (Default Ring via user-configured Helius endpoint), optional send protections (contacts, contacts-only, 24 h rolling SOL limit, new-address confirmation; loosening requires PIN + 24 h network-clock cooldown), encrypted `.lwrp` Recovery Package, sanitized animated GIF profile photos, optional view-only biometrics, and Security Center.
- **Honest disclaimer:** **No independent external security audit has been performed.** Automated tests run on JVM/Robolectric and Rust (`./gradlew ciCheck`, `cargo test --locked`). Start with small amounts.
- **Security & License:** Report vulnerabilities privately per [`SECURITY.md`](SECURITY.md). Licensed under [Apache-2.0](LICENSE) · [NOTICE](NOTICE).
