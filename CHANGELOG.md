# Changelog

Todas as mudanças relevantes de cada versão da **Lock Wallet**. Datas no formato AAAA-MM-DD. O aplicativo mantém a regra de interface limpa (sem exibir números de versão nas telas principais), utilizando `versionName` SemVer e `versionCode` monotônico no manifesto Android para atualizações seguras *in-place*.

## [5.XVI] — 2026-12-11 — entrar com Google ou GitHub pela primeira tela (versionCode 37)

> **Release oficial:** APK SHA-256 `aec8bcdd5dbc21b2cfc1b323f8839b03d2e2e5dd1ce6efdc37c8016e38332812` · certificado `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` · 23.967.290 bytes.

- **Senha do backup sem atrito e sem enfraquecer nada:** "Gerar" cria em um toque 8 palavras fáceis de ler (88 bits) e "Gerar outra" troca na hora; quem preferir digita a própria senha com barra de força ao vivo, botão de mostrar/ocultar e confirmação que só aparece quando a senha já é forte. A política contra ataque offline e o Argon2id do LWRP v2 continuam exatamente iguais, então um arquivo copiado do Google Drive ou do Gist não fica mais fácil de quebrar.
- **Animações:** transições suaves entre gerar e digitar a senha, troca animada das palavras geradas e da força da senha; a pílula Google | GitHub usa o mesmo retorno de toque com mola do resto do app e respeita a redução de movimento do sistema.
- **Primeira tela:** abaixo de "Criar uma carteira" e "Adicionar uma carteira existente", uma pílula com as marcas do Google e do GitHub (monocromáticas, com nome acessível em 10 idiomas). Depois do login, a conta decide o caminho: se já existe um backup da Lock Wallet, abre direto a restauração (senha do backup, conferência do endereço, PIN); se não existe, cria uma carteira nova de 12 palavras no aparelho, pede a senha do backup (8 palavras geradas ou senha própria com a mesma política) e o PIN, e só depois de selar o cofre local envia o pacote LWRP v2 criptografado, baixa de volta e confere byte a byte. A frase de recuperação continua disponível em Ajustes → Segurança.
- **Google Drive:** login nativo do Google Play services (`AuthorizationClient`), só o escopo `drive.appdata`, token só em memória. O `RevocationBoundService` exportado pelo `play-services-auth` (API antiga do Google Sign-In, não usada) é removido do manifesto: isso não muda nada no funcionamento do app, não abre nenhuma vulnerabilidade e não deixa o app nem seus usuários menos seguros. Checksums SHA-256 de todos os artefatos fixados em `gradle/verification-metadata.xml`. Novo `-Plockwallet.googleClientId=` com a mesma validação dos outros provedores.
- **Proteções mantidas:** bloquear ou sair do app em qualquer etapa descarta token, pacote pendente e carteira ainda não selada; um login que chega depois do bloqueio é apagado sem ser usado. A tela unificada fica coberta pelo FLAG_SECURE, pelo filtro de toques sob sobreposição e pelo escudo de acessibilidade.

## [5.XV] — 2026-12-11 — recuperação segura em nuvem, design e animações (versionCode 36)

> Nome da versão: **LockWallet 5.XV** (`versionName` `5.XV`; XV = 15). Por várias versões a Lock Wallet anunciou com orgulho "zero backup em nuvem". Continua valendo para quem quiser: sem conectar um provedor, nada sai do aparelho. A novidade é que, para quem preferir não depender só de uma folha de papel, agora existe uma cópia cifrada opcional. Não houve auditoria externa; a revisão adversarial foi interna. O APK assinado foi construído com a chave de release offline e publicado na release `v5.XV`; SHA-256 do `LockWallet.apk`: `40d4cef578eae5f9be5ac4b0060119aebf99a342f28ec56a7e14a65760abe45d`; SHA-256 do certificado de assinatura: `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.

### Backup criptografado em nuvem (opcional, desligado por padrão)
- **Novo módulo `:data:backup`** (JVM puro, sem dependências externas): transporte isolado com `HttpURLConnection`, só HTTPS, allowlist de hosts, sem redirecionamentos automáticos, corpos limitados, limite de 174 B por pacote, retry com backoff e limitador local de taxa, e erros que nunca ecoam o corpo do servidor ou o token.
- **Provedores:** OneDrive na pasta isolada do app (`approot`), com OAuth 2.0 Authorization Code + PKCE S256 e `state` no navegador externo; GitHub Gist secreto com Device Flow (escopo `gist`) e aviso prévio, sendo que o login só começa depois da confirmação explícita; adaptador do Google Drive `appDataFolder` implementado e testado, com o login nativo do Google Play services adiado (manifesto e checksums pendentes). Apple foi excluída (ADR 0026).
- **Sem `client_secret` no APK** e sem servidor próprio. Os IDs de cliente públicos vêm de `-Plockwallet.onedriveClientId` / `-Plockwallet.githubClientId`; sem eles, os provedores aparecem como indisponíveis. Guia gratuito em [`docs/cloud-backup-setup.md`](docs/cloud-backup-setup.md).
- **Só sai do aparelho o pacote LWRP v2** cifrado no cliente (Argon2id 64 MiB + AES-256-GCM). O cofre LWLE v2 nunca é enviado. Cada envio é baixado de novo e aberto com a senha antes de ser dado como verificado.
- **Senha:** 8 palavras geradas por padrão (visualmente distintas de BIP-39) ou senha própria avaliada ao vivo por uma política contra ataque offline (normalização NFC, sequências, teclado, datas, blocos repetidos), com confirmação obrigatória e aviso de perda.
- **Tokens apenas em memória**, apagados ao desconectar, ao bloquear e ao voltar ao início; o retorno do OneDrive só é aceito com login pendente e `state` correto.
- **Restauração pelo onboarding:** Restaurar → Nuvem → provedor → autorizar → escolher a cópia → senha → confirmar o endereço → PIN → biometria → selagem transacional. Uma carteira já existente nunca é substituída.
- **Exclusão remota** com confirmação explícita, separada da exclusão da carteira local. O backup manual em arquivo (SAF) segue igual.
- **Textos honestos nos 10 idiomas:** removidas as afirmações absolutas de "tudo fica neste aparelho" e "zero sincronização em nuvem".
- **Verificação:** 159.808 amostras determinísticas de fuzzing e propriedades (sementes fixas) em `:core:crypto`, `:data:backup`, `:custody:local` e `:app`, além de testes de fumaça da interface.
- **Correções da revisão adversarial interna:** a política de senha passou a avaliar a forma NFC que o KDF realmente usa (antes, uma grafia NFD ganhava pontos indevidos) e a recusar padrões de teclado em zigue-zague; tokens de login e recuperações concluídos depois de a sessão terminar agora são descartados e apagados.

### Design e animações
- Base de movimento com suporte a "reduzir movimento" e tokens unificados de raio, folhas e toque.
- Tipografia em `sp` inteiros e animações mais fluidas em Relâmpago, Início, teclado de PIN, Central de Segurança, tela de bloqueio, revelação de segredos e telas de nuvem.

### Documentação
- ADR 0026, modelo de ameaças (T-96 a T-105), `SECURITY.md`, READMEs e guia de configuração gratuita do OAuth.

### Pendente
- Login nativo do Google Drive, registro dos IDs de cliente do OneDrive e do GitHub, testes ponta a ponta em aparelho físico contra os provedores reais.

## [5.XIV] — 2026-12-11 — endurecimento de segurança (versionCode 35)

> Nome da versão: **LockWallet 5.XIV** (`versionName` `5.XIV`; XIV = 14). Versão dedicada a segurança, a partir de uma revisão interna somente leitura do código da 5.XIII. Não houve auditoria externa independente.

### Custódia e chaves
- **Envio Relâmpago com teto incondicional (LW-04):** `signLightningApproved` recusa qualquer transferência acima de 10 SOL, mesmo quando quem chama passa `null` ou um teto maior; um teto zero ou negativo recusa tudo. A interface avisa antes de preparar a transação.
- **Chaves novas só em hardware (LW-05):** a KEK de um cofre novo e a chave biométrica são apagadas e recusadas se o Android Keystore informar nível `SOFTWARE` ou um nível ilegível. Chaves existentes nunca são bloqueadas (sem risco de perder acesso); a Central de Segurança continua mostrando o nível real.
- **PIN com data de 8 dígitos (LW-26, parcial):** DDMMAAAA, MMDDAAAA e AAAAMMDD (anos 1900–2099) são recusados em PINs novos.
- **Chaves auxiliares (LW-25):** a chave HMAC do contador de tentativas de PIN (cofres novos) e a chave HMAC da política biométrica exigem aparelho desbloqueado quando há bloqueio de tela seguro.

### Sessão e interface
- **Seletor externo e instalador (LW-02):** uma sessão mantida aberta por um seletor de documentos, permissão ou instalador do sistema bloqueia após 2 minutos em segundo plano (watchdog) e também ao voltar depois desse prazo, apagando a senha de exportação pendente.
- **Acessibilidade em Android 12/13 (LW-03, LW-P2):** em qualquer versão do Android, as telas de frase, quiz, restauração, revelação e exportação ficam ocultas para serviços de acessibilidade que não fazem parte da imagem do sistema; a autodeclaração "ferramenta de acessibilidade" não é mais considerada suficiente.
- **Toques através de sobreposições (LW-11):** também recusados em Mostrar frase, Quiz, Restauração, Criar PIN, Enviar, Novo stake e Contatos.
- **Assinatura bloqueada sob depuração ou instrumentação (LW-12):** assinar (envio, Relâmpago, confidencial) é recusado enquanto Frida ou Xposed/LSPosed/EdXposed estiver carregado no processo ou um depurador estiver ligado ao build de release. Indícios fracos (root, Zygisk, Riru) continuam só informativos. Nenhum dado é apagado.
- **Nome neutro do backup (LW-31):** o arquivo sugerido passa a ser `lock-wallet-backup-AAAA-MM-DD.lwrp`, sem o nome da carteira.

### Taxas (achados da 5.XIII)
- **LW2-01:** quando a cotação ao vivo da taxa de priorização falha (offline ou erro de RPC), a tela Enviar mostra um aviso em vez de apresentar o piso como estimativa ao vivo.
- **LW2-04:** um limite de taxa inválido nunca é aplicado, e a tela mostra qual limite está em vigor no momento.
- **LW2-05:** preferência de taxa danificada falha de forma segura: nível ilegível vira Mínima e teto danificado vira o teto mais apertado (5.000 lamports), nunca "sem teto".

### Atualizador
- **LW2-06:** a release só é aceita com tag canônica (`v5.XIV`, `v5.12.0`), sem artefatos oficiais duplicados e com URLs exatamente em `github.com/ChristopherKirstusCamargo/LockWallet/releases/download/<tag>/`. A comparação romana canônica continua (`v5.XIV` > `v5.XIII` > `5.12.0`).

### Build e CI
- **Artefato isolado (LW-P1, LW-P5, LW-P6):** o APK unsigned e o SBOM são gerados em um job próprio, só em push na `main`, depois dos testes, em runner limpo, sem testes unitários (o Robolectric baixa `android-all` em tempo de teste, fora do `verification-metadata.xml`) e sem cache Gradle; SHA-256 no resumo da execução, `if-no-files-found: error` e checkout com `persist-credentials: false`. O wrapper Gradle é validado.
- **Gitleaks no histórico completo (LW-13):** push na `main` varre todo o histórico Git (`fetch-depth: 0`).
- **Governança (LW-14):** `CODEOWNERS` e `cargo audit` no CI.
- **Dependências Rust:** `serde_json` 1.0.154 → 1.0.157 (RUSTSEC-2026-0649, -0650 e -0659). RUSTSEC-2026-0620 (`curve25519-dalek` 4.1.3, backend AVX-512 só disponível em Rust nightly) é o único aviso ignorado no `cargo audit`, em `native/privacy-ring/.cargo/audit.toml`, com justificativa: o projeto usa Rust estável 1.98.1 e o patch (>= 5.1.0) é incompatível com `ed25519-dalek` 2.2.0 e as crates Solana fixadas. Remover quando o upstream suportar a 5.x.
- **SBOM com a versão certa (LW-21):** a versão do SBOM vem do `versionName` (antes fixa em `5.11.0`).
- **Assinatura fora do repositório (LW-23):** o build falha se `lockwallet.signingProps` ou o `storeFile` apontarem para dentro do repositório.

### Adiado (documentado em `docs/RELEASE-CHECKLIST.md` e no relatório da versão)
- LW-01 (migração da KEK de cofres legados `PIN_ONLY`), LW-06, LW-07, LW-08, LW-09, LW-10, LW-15 a LW-20, LW-22, LW-24, LW-25, LW-26 (PIN mínimo de 8 dígitos em cofre novo), LW-27 a LW-30, LW2-03 e LW2-07; LW2-02 foi reavaliado e mantido como está (a margem extra é limitada pelo teto de taxa e evita estrangular transações mais pesadas) continuam abertos nesta versão.

## [5.XIII] — 2026-12-11 — taxas de rede sob controle do usuário (versionCode 34)

> Nome da versão: **LockWallet 5.XIII** (`versionName` `5.XIII`; o número romano XIII corresponde a 13). O atualizador compara componentes romanos canônicos numericamente: `v5.XIII` é mais nova que `5.12.0`.

### Taxas
- **Seletor de taxa na tela Enviar:** Mínima (prioridade 0, só a taxa base de 5.000 lamports por assinatura), Padrão (mediana das taxas de priorização recentes não nulas) e Rápida (percentil 75, piso de 20.000 micro-lamports/CU), com a estimativa exata em lamports e SOL.
- **Limite de taxa opcional:** entre 5.000 e 1.005.000 lamports; o preço por CU é reduzido para caber no limite, e `TxCoordinator.prepare` recusa (`FEE_OVER_CAP`) qualquer mensagem cujo custo calculado a partir dos bytes ultrapasse o limite aceito. O Envio Relâmpago e o envio de SOL ficam presos à taxa exata exibida.
- **Compute Budget enxuto:** transferência de SOL medida em 450 CU na Mainnet; limite de 1.500 → 600 CU. Transações simuladas: consumo medido + 10 % + 300 CU (antes + 20 % + 1.000 CU). Prioridade do envio tradicional continua limitada a 0,001 SOL.

### Segurança e higiene
- Testes sem nomes pessoais (nomes de exemplo neutros nas telas de onboarding e perfil).
- Nenhuma mudança no envelope LWLE v2, na custódia, no PIN ou no Keystore; cofres existentes abrem sem migração.

## [5.12.0] — 2026-12-06 — consolidação de design (versionCode 33)

> **Release oficial:** APK SHA-256 `91642f77c422cf7cf6b78cfe9d021f1341db0413059e40ea6304f42968678e3c` · certificado `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a` · commit `c73ce2d6` · CI run 68 na main (success). Revisão de segurança do diff: **SEGURO**.

### Design
- **Movimento com uma só fonte de verdade:** `Motion` (120/200/280/380 ms), `LwMotion` delega tudo a ele; um só giro de carregamento (`Motion.spin()`, 1200 ms).
- **Heróis numéricos canônicos:** valores grandes (40 sp) em `HeroNumberText`; `AnimatedNumber` só para valores inline (15–16 sp).
- **Um só controle segmentado:** `Segmented` canônico em toda a app, incluindo o seletor 2x/3x/4x/5x do Envio Relâmpago.
- **Ícones mais profissionais, mesma grade:** conjunto vetorial 24u, traço 1,75u, monocromático — HELP, SPARK, SEARCH, FINGER, RINGS, STAKE e WALLET.
- **Onboarding no mesmo movimento:** quiz e criação/confirmação do PIN usam o push/pop compartilhado (`LwMotion.step`).
- **Sem mudança de paleta, fluxos ou segurança:** nada em criptografia, custódia, RPC, políticas, `FLAG_SECURE`, frase/PIN ou Keystore foi tocado.

## [5.11.0] — 2026-12-04 — criptografia do próprio aplicativo: envelope LWLE v2 e dados do app selados (versionCode 32)

> **Release oficial:** APK SHA-256 `35e9adb2895c9441cc776c65aca9fb50b8b46b17595841ea1baac4d2f3654f00` · certificado `1705dd89…fbab6a` (mesmo da v5.10.0) · commit compilado `26e6122` · CI run 47316976015. Esta versão trata a proteção do **próprio aplicativo** (armazenamento local); nenhuma criptografia de moedas/cadeia (BIP-39, SLIP-0010, Ed25519, transações) foi alterada. Revisão interna, sem auditoria externa — veja `docs/adr/0024-envelope-lwle-v2-e-atualizacao.md` e `docs/adr/0025-dados-do-app-selados.md`.

### Segurança
- **Envelope local LWLE v2 (ADR 0024):** o custo do Argon2id (`m`, `t`, `p`) passa a constar no cabeçalho autenticado, com limites nos dois lados; a chave da camada do PIN deriva por HKDF-SHA-256 (RFC 5869) da saída do Argon2id com `wrap_salt` aleatório e o hash do cabeçalho, de modo que cada chave AES-256-GCM do arquivo cifra exatamente uma mensagem; novo campo `kek_gen` reservado para rotação da KEK; domínios de AAD `-v2` impedem reaproveitar ciphertext entre versões. Custo mantido (64 MiB, t = 3, p = 1): o tempo de desbloqueio não muda.
- **Atualização automática e reversível:** carteiras 5.x são reescritas em v2 após um desbloqueio correto por PIN (o fluxo de confirmação já existente). O ciphertext anterior é guardado (`<id>.lwle.prev`) até o primeiro desbloqueio completo do arquivo novo; queda do processo em qualquer passo deixa o cofre legível; reversão automática se o v2 não confirmado falhar; pausa após duas reversões; apagamento seguro da cópia ao confirmar e ao remover a carteira.
- **Dados do app selados (ADR 0025):** proteções de envio (contatos, modo somente contatos, limite diário, confirmação de endereço novo, pendências e gastos) e histórico de destinatários passam a ser gravados com AES-256-GCM sob chave não exportável do Keystore, com o nome do registro como AAD. Migração por uma única gravação; marcador no Keystore; texto claro depois da migração, valor adulterado ou chave perdida leem como dano e as proteções falham fechado.
- **Testes:** vetores independentes do LWLE v2 (Python: libsodium, HKDF por RFC 5869, pycryptodome), instalações reais no formato 5.10.0, morte do processo em cada passo durável, PIN errado, arquivo danificado, inversão de cada byte, apagamento e selagem das preferências.

### Compatibilidade e *downgrade*
- A 5.10.x **não** lê o LWLE v2; o Android impede instalar um `versionCode` menor por cima e a 5.10.x recusa versões de envelope maiores sem reescrever. Frases e arquivos `.lwrp` (exportação) não mudam; quem restaura a frase em qualquer versão recupera os fundos.
- Sem mudança de interface; nenhuma tela nova.

### Não incluído (deliberadamente)
- Troca da chave RSA da biometria por curva elíptica, rotação da KEK e religar a KEK PIN-only legada à biometria; assinatura pós-quântica de releases; AEAD em cascata, XChaCha20/BLAKE3 e misturador de entropia — motivos em `docs/adr/0024-envelope-lwle-v2-e-atualizacao.md`.

## [5.10.0] — 2026-12-03 — redesign visual completo (R4) e correções de segurança R4-S1, R4-S2 e R4-S3 (versionCode 31)

> **Release oficial:** APK SHA-256 `e4e8a085346d3acf72c22321013312b066c18eeb97a47e565846e50e90cde91d` · certificado `1705dd89…fbab6a` (mesmo da v5.9.0) · commit compilado `8716690` · CI run 47242792873.

### Segurança — revisão interna R4 (sem auditoria externa)
- **`R4-S1` (alta, dentro do modelo de ameaça do app) — Envio Relâmpago ignorava o modo somente contatos:** `sendLightningSol` e `signLightningAndSubmit` verificavam apenas o limite diário. Ambos passam a aplicar a mesma política de um envio comum (`policy.check`: somente contatos + limite diário), o segundo sob `spendMutex` imediatamente antes da assinatura. Testes de regressão em `R4SecuritySweepTest`.
- **`R4-S2` (baixa) — corrida *check-then-launch* no `AppUpdater`:** dois toques rápidos (ou a verificação automática somada a um toque) podiam iniciar dois downloads, e a limpeza do segundo podia apagar o APK do primeiro durante a verificação. Falhava fechado, mas interrompia a atualização. Agora há uma guarda *single-flight* (`AtomicBoolean` com `compareAndSet` antes do lançamento, liberada em `finally`).
- **`R4-S3` (baixa) — tag mais antiga oferecida como atualização:** qualquer tag diferente de `v<versionName>` aparecia como “Disponível”, e o download era rejeitado depois pelo anti-downgrade. `AppUpdater.isNewerTag` (comparação numérica pontuada) passa a oferecer apenas tags estritamente mais novas; tags fora do padrão mantêm o comportamento anterior e seguem pela verificação completa.

### Interface — redesign visual completo (R4)
- **Linguagem visual:** preto e branco minimalista, superfícies planas com fio de contorno e vidro apenas em elementos flutuantes (barra inferior e folhas). Ações rápidas idênticas, chaves, avatares, estados vazios e ícones de destaque escuros; preenchimento claro apenas para seleção e para o botão primário único de cada tela.
- **Saldo (`BalanceHero`):** ancorado sob a identidade, linha numérica reservada (nada pula), número que se ajusta sem quebrar nem cortar, alternância BRL/SOL por toque, ocultar por toque duplo e valor exato por toque longo.
- **Perfil:** cabeçalho compacto estilo X que recolhe ao rolar (`CollapsingHeaderScaffold`), sem conteúdo fantasma sob a barra translúcida.
- **Números grandes:** abreviação consistente em `mi`, `bi` e `tri` (acima de 999 tri a mantissa cresce com separador de milhar; a partir de 10^18 usa potência de dez), truncada em duas casas sem superestimar; saldos exatos agrupados nas telas de revisão.
- **Texto e layout:** `WordSafeText` reduz a fonte em vez de quebrar palavras no meio; linhas de detalhe adaptativas; campo de valor com a unidade exibida uma vez e centralizado; transição suave de conteúdo sob barras de ação fixadas.
- **Todas as telas:** boas-vindas, criação/restauração, PIN, recebimento, Central de Segurança (resumo + “Precisa de atenção / Em ordem / Informações”), início, envio, revisão/autorização, Envio Relâmpago, stake, token, privacidade, contatos, rede, ajustes e bloqueio.
- **Movimento:** especificações únicas (`LwMotion`) para conteúdo, abas, modo e elementos de cromo.
- **Qualidade:** suíte de layout em 320/360/411 dp com fontes 1,0×/1,3×/2,0× (saldos normais e na casa dos bilhões), contraste WCAG para superfícies planas e linha de base de problemas de layout em zero.

## [5.9.0] — 2026-12-02 — remediação Red Team v5.8.0 (P1–P5) e redesign do seletor Envio Relâmpago (versionCode 30)

### Segurança — correções P1–P5 (campanha Red Team Z.ai v5.8.0)
- **P1 — Integridade de diário, RPC e parser JSON:**
  - **`RT-N06` (`TxJournal`):** formato `LWTXJ2` com época monotônica autenticada por HMAC e marca d'água persistida (`.epoch`), bloqueando rollback de snapshots antigos do diário.
  - **`RT-N05` (`TxCoordinator`):** teto `MAX_REBROADCASTS = 45` impedindo retransmissão infinita quando um RPC primário hostil mente `isBlockhashValid = true` após expiração confirmada pelo secundário.
  - **`RT-N08` (`TxJournal`):** validação segura de enums em diários legados (`IllegalStateException` controlada em vez de `IllegalArgumentException`).
  - **`RT-N02` (`Json` / `MiniJson`):** validação explícita de dígitos hexadecimais em escapes `\uXXXX` lançando `JsonException`.
- **P2 — Endurecimento de CI e cadeia de fornecimento:**
  - **`CI-TAG` & `CI-NDK`:** todas as GitHub Actions fixadas por SHA-40 de commit imutável; `cargo-ndk` fixado na versão `4.1.2 --locked`.
  - **`STALE-SO`:** `native/privacy-ring/Cargo.lock` adicionado aos `inputs` da task Gradle `buildPrivacyRingNative`.
  - **`CI-LEAK`:** varredura automática Gitleaks (`.gitleaks.toml`) integrada ao `ci.yml` com verificação SHA-256 do binário.
  - **`SBX-NAT`:** `tools/sbom.py --cargo-lock` passa a incluir todas as crates Rust do `Cargo.lock` no SBOM CycloneDX 1.5 da Release.
- **P3 — Sessão, área de transferência e higiene Bidi:**
  - **`PHRS-IDLE`:** telas de exibição/restauração de frase agora possuem teto rígido de 10 minutos em primeiro plano (`PHRASE_MAX_IDLE_MS`).
  - **`IDLE-SYN`:** apenas eventos físicos e não obscurecidos (`deviceId > 0`) em `dispatchTouchEvent`/`onKeyDown` renovam o timer de inatividade.
  - **`BIO-ARPS`:** watchdog em dois níveis do `BiometricPrompt` (`60 s` fora de tela + teto incondicional de `3 min` mesmo se a ROM suprimir `onPause`/`onStop`).
  - **`CLPR`:** limpeza automática de endereço copiado após 2 minutos movida para `Handler` em escopo de aplicação (sobrevive à recriação da Activity).
  - **`CLIP-BIDI`:** remoção de caracteres de controle Bidi (`Cf`) e ISO em nomes de contatos e endereços confiáveis (`SendPolicy.sanitizeLabel`).
- **P4 — Âncoras de rede e atualizador sem TOFU:**
  - **`UPD-SIG` (`AppUpdater`):** fixação em tempo de compilação do certificado oficial `OFFICIAL_SIGNING_CERT_SHA256` (`1705dd89...`), bloqueando envenenamento TOFU por sideload.
  - **`RT-N03` & `RT-N04` (`HttpsRpcTransport`):** deadline total por chamada (`totalDeadlineMs`) contra *slow-drip* e alocação incremental em blocos de 8 KiB em `readFixedBody`.
  - **`RT-N01` (`NetworkManager`):** método `usesBuiltInAnchor()` identifica quando ambos os endpoints são customizados.
- **P5 — Custódia, analisador e lookalike:**
  - **`RAC-SEAL`:** serialização via `vaultLock` em `seal()`, `rename()`, `removeWallet()` e `quarantineAll()`.
  - **`OUT-01`:** soma saturante em `Analysis.explicitOutflowLamports`.
  - **`LKA-01`:** `Lookalike.ONE_END` reduzido de `5` para `4`, bloqueando envenenamento `4+2`.
- **RF-01:** limpeza garantida de segredos de exportação LWRP em falhas do seletor SAF, escrita hostil e retorno em `home()`.

### Interface (Envio Relâmpago)
- Seletor `2x · 3x · 4x · 5x` em [`Lightning.kt`](app/src/main/kotlin/com/lockwallet/app/ui/Lightning.kt) redesenhado no padrão de barra segmentada Liquid Glass (`heightIn(min = 44.dp)`, tipografia limpa de `15.sp` sem sub-rótulos espremidos) e tabela de taxas integrada diretamente no cartão sem caixas de vidro duplicadas.

## [5.8.0] — 2026-12-01 — remediação adversarial completa da campanha red team 5.6.0: V-05, V-02, V-17 e endurecimento (versionCode 29)

### Segurança — conclusão dos vetores aprovados contra a 5.6.0
(Campanha adversarial de 100.000.000 de instâncias; relatório `Ataques_Aprovados_LockWallet_v5.6.0.pdf`, vetores V-01..V-17. A 5.7.0 corrigiu V-06/V-07; esta versão corrige os três aprovados restantes e as lacunas parciais.)

- **V-05 EXTU (P1, nota 7,8) — a flag `externalPicker` não desativa mais o bloqueio para sempre (`AppController`):** os dois botões do fluxo de atualização (“Autorizar atualização” e “Concluir instalação”) erguiam `externalPicker` antes de abrir a tela do sistema e nenhum caminho de retorno a zerava; com a flag ativa, `lockForBackground()` (onPause/onStop) e `checkIdle()` retornavam imediatamente — uma instalação cancelada deixava a carteira para sempre sem bloqueio em segundo plano, com a tela desligada ou por inatividade, com a frase de recuperação ainda exposta ao retornar. Agora em três camadas: (a) `onResume` sempre derruba a flag (qualquer tela externa terminou quando voltamos; os lançadores com callback continuam limpando por conta própria); (b) `checkIdle` deixa de honrar a flag após 3 minutos contínuos em primeiro plano (uma tela real de sistema pausa a atividade; uma flag nesse estado é resíduo de ROM); (c) regressão coberta por teste do ciclo flag→onPause→onStop→retorno→nova saída→travado.
- **V-02 CTSW (P2, nota 7,2) — contatos são proteção de envio: editar exige PIN e contato novo/editado volta a pedir a cauda:** com acesso breve ao aparelho desbloqueado (a sessão de visualização por biometria bastava), era possível remover o contato “Corretora” e recriá-lo com o mesmo nome e o endereço do atacante — o chip mostrava só o nome, a revisão substituía a conferência pelo rótulo “Contato: nome” e o envio seguia sem a checagem dos 4 últimos caracteres. Agora: (a) criar, renomear e excluir contatos passa pela tela de PIN (`AuthPurpose.AddContact`/`RenameContact`/`RemoveContact`; biometria nunca autoriza); (b) `isNewDestination` trata contato criado **ou renomeado** nas últimas 24 h (relógio duplo da rede; sem horário verificado, falha fechada) como destino novo — reconhecimento + cauda de 4 caracteres na revisão, tanto em SOL quanto em tokens; (c) renomear re-arma a janela de 24 h (`Contact.editedAtMs`, persistido e reconciliado como o `addedAtMs`); (d) os chips da tela de envio mostram nome + endereço abreviado (`Corretora · 7xKd…9fQz`), nunca o nome sozinho.
- **V-17 WDLQ (P2, nota 4,8) — a retirada confidencial roda as mesmas defesas de destino de um envio normal:** `withdraw_sol` aplicava apenas `policy.check` (limite diário e “Somente contatos”); a Ajuda prometia a checagem dos 4 últimos caracteres como defesa contra troca de clipboard, mas ela não existia naquele fluxo. Agora a retirada calcula aviso de endereço parecido (`poisoning`), reconhecimento de destino novo e cauda digitada (`withdrawProtections`); a revisão exibe os avisos e a entrada de cauda, e o botão “Autorizar com PIN” só habilita após a conferência. Retirada para o próprio endereço continua sem atrito (a saída normal do pool).
- **V-14 ARPS (lacuna parcial, nota 5,8) — watchdog para prompt biométrico órfão:** se o callback do `BiometricPrompt` nunca chegar (bug de ROM) com o app em segundo plano, nada travava o cofre; um watchdog agora trava a carteira após 60 s fora de tela (um êxito biométrico tardio não restaura a sessão: o `lifecycleEpoch` já avançou no `lockNow`).
- **V-15 CDFB (lacuna parcial, nota 3,8) — piso para a âncora de rede do fallback:** o `networkMs` capturado no momento do pedido do Envio Relâmpago podia retrodatar a âncora do cooldown de 1 h em exatamente o tempo de espera na tela de autorização; o fallback agora tem piso `max(fallback, lastNetworkTimeMs)` (o maior horário de rede verificado na sessão), então a âncora nunca recua.
- **V-16 NTPR (lacuna parcial, nota 3,0) — fim do silêncio quando o secundário é desativado:** um primário personalizado no mesmo domínio registrável do secundário desativava o secundário silenciosamente (sem dupla evidência para expiração e registros UNKNOWN); a tela do servidor da rede agora avisa explicitamente enquanto a condição persistir (`secondarySuppressedByPrimary`).
- **Higiene (auditoria de regressão 5.6.0):** `submitPin` usa `isLightningAdminPurpose()` (fonte única) em vez da lista de propósitos duplicada inline.

### Correções de compilação herdadas do push 5.7.0
- `TxCoordinator`: checagem `tx != null` redundante removida (quebrava `:data:rpc` com `-Werror`).
- `ChainReaderTest`: strings triplo-aspas danificadas pelo commit V-07 restauradas (arquivo sintaticamente inválido desde `a4e6210`).
- `RpcVerificationCampaignTest`: endpoints falsos passam a servir `getBlockHeight` (exigência do E-57).

### Regressões cobertas por testes
- `LifecycleWatchdogRegressionTest` (6 testes) e `ContactSwapRegressionTest` (11 testes) reproduzem os bugs originais (o código antigo falha, o corrigido passa): ciclo EXTU completo, watchdogs ARPS e da flag, PIN em adicionar/renomear/excluir contato, cauda em contato novo/renomeado/recriado-com-o-mesmo-nome, rótulo dos chips e defesas da retirada confidencial (destino novo, próprio endereço, contato envelhecido, endereço parecido e ausência de relógio verificado).

### Documentação e build
- Errata consolidada ganha **E-58..E-63**; `SECURITY.md` resume as novas garantias de desenho; `versionCode 29` / `versionName 5.8.0`; SBOM/CI passam a apontar `LockWallet-5.8.0.cdx.json`.
- Nenhuma mudança visual além do rótulo dos chips de contato, dos avisos na tela do servidor da rede e das defesas descritas acima; nenhuma dependência nova; nenhuma alteração em criptografia, geração/armazenamento/derivação de chaves ou integração Solana além do descrito.

## [5.7.0] — 2026-12-01 — remediação adversarial V-06/V-07 da campanha red team 5.6.0 (versionCode 28)

### Segurança — correção dos vetores aprovados contra a 5.6.0
(Campanha adversarial de 100.000.000 de instâncias; relatório `Ataques_Aprovados_LockWallet_v5.6.0.pdf`, vetores V-01..V-17.)

- **V-06 LVBI (P1, nota 7,5) — janela de validade absurda declarada por RPC não cunha mais registro imortal (`ExpiryEvidence` / `TransactionState` / `TxCoordinator`):** um RPC hostil ou defeituoso respondendo `getLatestBlockhash` com um `lastValidBlockHeight` impossível criava um registro de diário imortal — retransmissão infinita dos mesmos bytes assinados, `EXPIRED` inalcançável pela via de dupla evidência (E-41) e a carteira travada para sempre em `PrepBlocker.BUSY`; a única saída era apagar os dados do app e restaurar pela frase de recuperação. Agora, em três camadas: (a) a janela reportada é limitada no ato da preparação à altura real do bloco + `LVBH_PLAUSIBILITY_WINDOW` (500 blocos; janelas reais da Mainnet são ~150), tanto no envio tradicional quanto na operação confidencial V1 do Default Ring (a revisão passa a exibir o valor limitado); (b) `ExpiryEvidence` ganha a rota `blockhashInvalidEverywhere`: registros legados já gravados com janela implausível passam a decidir a vida pelo próprio blockhash — retransmitem os mesmos bytes enquanto o endpoint primário ainda o aceita e só se aposentam em `EXPIRED` quando os **dois** endpoints independentes com gênese verificada declaram o blockhash morto, com busca de histórico sem inclusão em ambos e sem divergência; (c) o padrão E-41 permanece intacto — nenhuma negativa de fonte única autoriza um pagamento substituto.
- **V-07 STKC (nota 5,5; ~50% dos donos medidos nas campanhas 5.5.0/5.6.0) — seeds de stake em curva Ed25519 não travam mais o stake nativo (`ChainReader.nextStakeSeed`):** `Pda.createWithSeed` nunca conferia se o endereço de stake derivado é um ponto válido da curva Ed25519, então `nextStakeSeed` podia entregar um índice cuja `createAccountWithSeed` é recusada em cadeia — nessas carteiras o stake nativo falhava para sempre com um erro genérico de simulação (a correção F-04 da 5.5.0 persistia). Agora os candidatos a seed passam por `Ed25519Curve.isOnCurve` (o mesmo teste de descompressão que o runtime da Solana aplica), garantindo que a criação de conta de stake e o destino de split sempre caiam em um índice derivável; a descoberta de contas continua varrendo as 16 seeds e o scan de withdrawer, então contas existentes nunca são escondidas.
- **Regressões cobertas por testes:** `CoordinatorTest` reproduz a cunhagem do registro imortal pelo RPC hostil (código antigo falha, corrigido passa), a aposentadoria de registro legado apenas quando o blockhash morre nos dois endpoints e o limite aplicado à janela V1 do Default Ring; `ChainReaderTest` fixa o pagador do fixture, cujas seeds 1 e 2 são on-curve (seed 0 ocupada ⇒ próximo seed viável é 3, não 1).

### Documentação e build
- Errata consolidada ganha **E-56** (V-07 STKC) e **E-57** (V-06 LVBI); `SECURITY.md` resume as duas novas garantias na seção de desenho; SBOM/CI passam a apontar `LockWallet-5.7.0.cdx.json`; `versionCode 28` / `versionName 5.7.0`.
- Nenhuma mudança de interface, design ou fluxo de usuário; nenhuma dependência nova; nenhuma alteração em criptografia, geração/armazenamento/derivação de chaves, assinatura ou integração Solana além do limite de janela de validade e do filtro de seed de stake descritos acima.

## [5.6.0] — 2026-11-30 — Envio Relâmpago funcionando e revisão de layout em todas as telas (versionCode 27)

### Correção funcional — Envio Relâmpago (o “loop de PIN + biometria que nunca salva”)
- **Corrida de navegação no cadastro de endereços confiáveis corrigida (`LightningSettingsScreen` / `AppController.go`):** ao tocar “+ Adicionar endereço”, a tela de configurações ainda composta via `go()` zerava `lightningSettingsAuthorized` e o guarda automático reemitia `openLightningSettings()` no meio da transição, **substituindo silenciosamente o propósito `AddLightningAddress` por `OpenLightningSettings`**. O usuário digitava PIN + biometria, a carteira apenas reabria as configurações e o endereço nunca era salvo — indefinidamente. Agora: (a) o hop de autorização administrativa do Envio Relâmpago preserva a sessão de configurações autorizada; (b) o guarda só reautentica quando `Settings(LIGHTNING)` é realmente o destino ativo; (c) a mesma garantia vale para renomear, remover e alterar multiplicador.
- **Salvar sobrevive a RPC instável:** `applyAddLightningAddress` agora reutiliza o horário de rede duplo-endpoint validado no momento do pedido (carregado no próprio `AuthPurpose.AddLightningAddress`) quando a segunda cotação falha (rate-limit em RPCs públicos), em vez de descartar toda a autenticação do usuário. A âncora monotônica continua sendo capturada no instante do salvamento, então o intervalo de 1 h nunca encurta.
- **Formulário preservado em falha:** endereço e identificação digitados são restaurados na tela quando o salvamento falha após o PIN (antes o formulário voltava vazio); limpos apenas no sucesso.
- **Persistência fora da main thread:** a gravação do `lightning-policy.json` (I/O + MAC Keystore + fsync) roda agora em `Dispatchers.IO`.
- **Feedback em vez de silêncio:** se a sessão expirar no meio da confirmação (app em segundo plano), o usuário vê “Sessão encerrada por segurança. Confirme de novo.” em vez de nada acontecer.
- **Ciclo de vida endurecido no prompt biométrico (`MainActivity` / `AppController`):** `authPromptActive` impede que um pause do ROM durante o prompt do sistema invalide a autorização em andamento; se o usuário sair do app com o prompt aberto, o cofre tranca assim que o prompt encerra (nunca permanece desbloqueado em segundo plano).
- **Regressões cobertas por testes:** `LightningAuthFlowRegressionTest` (4 testes) reproduz o bug original (falha no código antigo, passa no corrigido), protege renomear/remover e valida o fallback de horário de rede e a preservação do formulário.

### Revisão de layout em todas as telas (design language preservado)
- **Linhas de detalhe (`DetailLine`) nunca mais quebram números:** rótulo encolhe (10–15 sp) em vez de truncar; valor permanece em uma única linha alinhada à direita (9–15 sp) em vez de quebrar “0,000” / “05 SOL” no meio do número — afeta taxas do Envio Relâmpago, revisão de envio, stake e status de transação.
- **Endereço completo em duas linhas equilibradas (22+22):** `GroupedAddressLines` substitui o bloco único de 44 caracteres nas telas de revisão e no cartão de destino verificado do Envio Relâmpago — sem grupo órfão na última linha, facilitando a conferência humana.
- **Pílulas de status e botões primários sobrevivem a fontes grandes:** `Chip` encolhe o texto (9,5–13 sp) antes de elipsar (“AUTORIZAÇÃO NECESSÁRIA” inteira em 320 dp + 1,3×); `PillButton` encolhe primeiro e só então usa a segunda linha (“Configurar endereços confiáveis” sem cortes).
- **Saldo do cartão de origem aceita duas linhas** (“2,00 SOL disponíveis” sem “dis…” em telas pequenas).
- **Stake (`Novo stake`):** o mínimo de delegação real da rede (exibido ao lado de “Mínimo”) passa a ser carregado via `getStakeMinimumDelegation`; removido o ícone de ajuda duplicado em “Recomendados”.
- **Código limpo:** removido artefato de merge na chamada `tr()` do grupo “Prioridade Relâmpago” em `Lightning.kt`.
- **Simulação visual completa:** `LayoutSimulationTest` / `LayoutStressTest` renderizam 58 capturas reais (360 dp e 320 dp + fonte 1,3×, tema claro/escuro, telas roladas) para revisão de design contínua; todas as telas passaram por inspeção visual assistida.

## [5.5.0] — 2026-11-30 — remediação adversarial R1–R7, atualizador em segundo plano e maturidade de CI (versionCode 26)

### Segurança e criptografia aplicada
- **R1 & R7 — Isolamento completo dos callbacks do `PackageInstaller` (`AppUpdater` / `UpdateStatusReceiver`):**
  - Removido o tratamento de `ACTION_UPDATE_STATUS` e o repasse de `Intent.EXTRA_INTENT` da `MainActivity` exportada, eliminando qualquer superfície de *confused deputy* / redirecionamento arbitrário de `Intent`.
  - Adicionado `UpdateStatusReceiver` dedicado com `android:exported="false"`, construído sempre sobre `context.applicationContext` e classe explícita (`UpdateStatusReceiver::class.java`, corrigindo fragilidade com `ContextWrapper`), autenticado por token aleatório de 128 bits (`SecureRandom`) vinculado ao `sessionId` ativo com TTL de 30 min.
  - Adicionado `sanitizeConfirmationIntent`: rejeita qualquer `EXTRA_INTENT` com flags `FLAG_GRANT_*_URI_PERMISSION`, `ClipData`, esquemas fora de `package`/`content` ou atividades que não pertençam a pacotes de sistema (`PackageManager.MATCH_SYSTEM_ONLY` + `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP`).
- **R2 — Transporte HTTPS/RPC com pinning direto no socket TLS (`HttpsRpcTransport` / `PinnedIpSslSocketFactory`):**
  - Eliminado o uso de `HttpsURLConnection` (que executava segunda resolução DNS implícita no Android antes de envolver o socket TLS).
  - `validateResolvedHost` retém todos os IPs públicos validados em ordem para *failover* resiliente, bloqueando respostas mistas com IPs privados/reservados e exigindo interseção estrita de IPs em mudanças de DNS no meio da sessão.
  - `PinnedIpSslSocketFactory` valida conjunto de IPs aprovados, estado aberto/conectado do socket, `endpointIdentificationAlgorithm = "HTTPS"`, `SNIHostName` e `HostnameVerifier` em todas as sobrecargas de `SSLSocketFactory`.
- **R3 — Validação semântica canônica de instruções Solana V1 na ponte Rust (`native/privacy-ring`):**
  - Substituídas buscas heurísticas `.windows(8)` pelos deserializadores oficiais do SDK (`DepositIxData::deserialize`, `TransactIxData::deserialize`, `validate_interface_transfers`, `validate_input_tree_contexts`, `settlement_accounts` e `fetch_tag`).
  - Captura de testemunha criptográfica pré-prova (`ExpectedTransactWitness` a partir de `SppProofInputs`) vinculando `private_tx_hash`, `tx_viewing_pk`, `salt`, `nullifiers`, `outputs` e `resolved_owner_tags` ao destinatário e valor exatos aprovados, revalidados em `verify_and_consume` imediatamente antes da assinatura única.
- **R4 — Classificação explícita no analisador (`TransactionAnalyzer`):** `Finding.blocking` passa a ser propriedade booleana explícita de cada constante do enum (23 bloqueadores e 6 alertas), imune à reordenação ou inserção futura de entradas.
- **R5 — Políticas de envio 100% independentes do relógio do dispositivo (`SendPolicy` / `ChainModel`):**
  - Removido todo fallback para `System.currentTimeMillis()`. Gastos confirmados quando o relógio duplo da rede está indisponível são persistidos em `sp.unanchored` (reduzindo o limite disponível na hora e sobrevivendo a reinícios) e ancorados no primeiro `settle(networkNowMs)` validado; contatos adicionados offline recebem sentinela `UNANCHORED_CONTACT_TIME` reconciliada antes de liberar qualquer cooldown de 24 h.
- **R6 — Endurecimento de `UnlockedWallet.words()` (`LocalSecureProvider`):** valida explicitamente `info.isMnemonic`, `AccountProfile`, byte de tipo no cabeçalho autenticado (`header[38] == KIND_BIP39`) e tamanho canônico da entropia antes de converter em palavras BIP-39, retornando `BAD_ACCOUNT` ou `CORRUPTED` sem expor material sensível.

### Experiência de atualização estilo Play Store (`Ajustes → Sobre`)
- Atualização com 1 toque executada em escopo de aplicação em segundo plano (`bgScope`), mantendo o download ativo mesmo ao fechar a folha modal.
- Barra de progresso animada em Liquid Glass, contador de MB em tempo real, sessão `USER_ACTION_NOT_REQUIRED` (Android 12+) e retomada automática em `onResume` após conceder permissão de instalação da fonte oficial.

### SAST, scripts de verificação, testes e documentação
- Adicionados `.gitleaks.toml` (escopo restrito a vetores determinísticos públicos), `tools/requirements-security.txt` (`defusedxml==0.7.1`) e regra explícita de preservação JNI em `custody/local/consumer-rules.pro`.
- Endurecidos `tools/verify_apk_manifest.py` (validação de binário/APK e verificação obrigatória de `UpdateStatusReceiver` não exportado), `tools/sbom.py`, `tools/verification/generate_report.py` (bloqueio de `DOCTYPE`/`ENTITY`, limites de tamanho e contenção de caminhos sem symlinks) e `tools/oracle/generate_fixtures.py` (`TEST_ONLY_*`).
- Documentado `CURVE_KEY = "ed25519 seed"` (constante pública SLIP-0010) em `Slip10Ed25519.kt` e substituído `SecureRandom` com semente fixa de teste por PRNG determinístico dedicado (`DeterministicTestRandom`).
- Novos testes adversariais cobrindo R1–R7 em Kotlin/Robolectric e Rust (`AppUpdaterTest`, `ManifestAndWindowSecurityTest`, `NetworkTest`, `FindingClassificationTest`, `SendPolicyTest`, `SendPolicyPropertyTest`, `LocalSecureProviderTest` e `native/privacy-ring/src/lib.rs`).
- Documentação alinhada com métricas reais, separação clara entre revisões assistidas por IA e auditoria externa independente, proveniência de build + geração automática de SBOM CycloneDX no CI e plano de continuidade operacional.

## [5.4.0] — 2026-11-29 — internacionalização em 10 idiomas, campanha de 100.000 amostras e endurecimento (versionCode 25)

- Suporte completo a 10 idiomas (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`) com detecção automática via `LocaleList`, seletor imediato e layout RTL nativo preservando LTR em dados criptográficos.
- Campanha determinística de 100.000 amostras (fuzzing + propriedades) em 6 domínios com geração automática de `final-report.json` e `verification-curve.svg`.
- Validação cruzada de saldo/contas em dois RPCs independentes (`balanceVerified` / `accountVerified`), vinculação canônica de 97 bytes para `ShieldedAddress` (`SendPolicy.checkShielded`) e contraste WCAG ≥ 7:1 ajustado em superfícies Liquid Glass (`0xB00A0A0C`).
- Assinada offline com a chave persistente RSA-4096 PKCS12 (`1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`).

## [5.3.0] — 2026-11-29 — Envio Relâmpago, isolamento de taxas, atualizador interno e chave offline persistente (versionCode 24)

- **Envio Relâmpago (Carga Rápida):** prioridades `2x`–`5x` com tabela comparativa ao vivo, cadastro de endereços confiáveis protegido por PIN + biometria forte + intervalo obrigatório de 1 h em `lightning-policy.json` autenticado por HMAC-SHA256 (`LWLP1`) em relógio duplo, e confirmação biométrica contextual por envio (ou PIN com teto de `0,5 SOL` sem biometria).
- **Isolamento de taxas:** orçamento tradicional mantido em `≤ 0,001 SOL` (`budgetFor`) e orçamento isolado do Envio Relâmpago em `≤ 0,005 SOL` (`lightningBudgetFor`).
- **Atualizador verificado (`AppUpdater`) e chave RSA-4096 offline persistente:** transição do modelo anterior de chave efêmera para a chave offline persistente RSA-4096 PKCS12 (certificado SHA-256 `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`), habilitando atualizações *in-place* verificadas criptograficamente.
- **Fluidez visual Liquid Glass:** *pull-to-refresh* e física elástica de mola na tela inicial, reorganização orgânica do perfil/ajustes e transparência refinada.

## Lock Wallet — 2026-11-28 — endurecimento de segurança e evolução de design (versionCode 23)

### Segurança (revisão F-18 a F-25)
- **Saldo confidencial (reconciliação V1):** transações V1 expiradas sem confirmação agora reconciliam corretamente para `EXPIRED` com evidência dupla de RPCs (`WireTransaction.splitV1` + `V1MessageFee.blockhash`), impedindo bloqueio permanente (`BUSY`) da carteira.
- **Saldo confidencial (proteções de envio):** `signPrivacyAndSubmit` agora reaplica `enforcePrivacyPolicy` imediatamente antes da assinatura usando o `prepared.publicCounterparty` imutável.
- **Relógio de rede e proteções de envio:** `NetworkManager.networkTimeMs()` falha fechado quando primário e secundário divergem acima de 1 h; `ChainModel` mantém piso monotônico `lastNetworkTimeMs` para impedir gravação retroativa de gastos/contatos por relógio local.
- **Taxa V1 e aritmética sem overflow:** corrigido o overflow signed/unsigned de `priorityFee >= 2^63` em `V1MessageFee` (saturação imediata em `Long.MAX_VALUE`) e reescritas as comparações de taxa/aluguel em `ChainModel` sem soma sujeita a overflow.
- **GIF e URLs do explorador:** `GifSanitizer` restringe `NETSCAPE2.0`/`ANIMEXTS1.0` estritamente ao sub-bloco canônico de loop de 3 bytes; `RpcClient.getSignaturesForAddress` e `Cluster.explorerTx`/`explorerAddress` exigem Base58 estrito.
- **Central de Segurança:** removido rótulo padrão residual `"Devnet"`.

### Interface e animações
- **Movimento mais fluido:** curvas `Motion` recalibradas (`smooth`, `digit`, `soft`, `bouncy`, `slide`, `sheet`) para transições mais orgânicas entre telas, abas e cartões, respeitando integralmente a opção “Animações”.
- **Odômetro numérico evoluído (`AnimatedNumber`):** rolagem de dígitos com direção global coerente (valor cresceu vs. diminuiu), algarismos tabulares (`tnum`) contra trepidação horizontal e profundidade sutil (deslocamento + fade + micro-escala), além de transição suave ao alternar unidade ou ocultar saldo.
- **Tela de envio consolidada (`SendSol` e `SendToken`):** cartões Liquid Glass integrados para origem, valor (com dimensionamento fluido, equivalência fiduciária animada em tempo real, atalhos rápidos `25%`, `50%`, `75%`, `Máx` e aviso imediato de valor ambíguo ou saldo insuficiente) e destinatário (chips de contatos, validação instantânea, limpeza rápida e conferência agrupada 4-em-4 com expansão suave).

### Assinatura e documentação
- **Chave única descartável (*burn-after-signing*):** documentação (`README.md`, `SECURITY.md`, `docs/REVISAO-SEGURANCA.md`, `docs/RELEASE-CHECKLIST.md`) alinhada ao modelo real de assinatura efêmera e irrepetível; README reestruturado em pt-BR e EN.

## Lock Wallet — 2026-11-26 — versão final

### Saldo confidencial
- Ganha aba própria, **Privado**, na barra inferior. A tela inicial não mostra mais o cartão do recurso.
- Revisão de segurança da integração (ADR 0023):
  - a simulação passa a conferir a variação do saldo público da carteira. Uma operação que retiraria mais SOL do que
    o valor revisado mais a taxa é recusada;
  - o resultado preparado pela ponte nativa precisa corresponder ao pedido: mesma operação, mesmo valor e mesmo
    destino público;
  - a chave da API do endpoint fica mascarada; a interface mostra só o host;
  - a retirada de volta para esta mesma carteira passa a ser permitida (atalho “Esta carteira”).

### Proteções de envio (opcionais, em Ajustes › Segurança)
- **Contatos:** até 200 endereços com nome. O envio mostra o nome do contato e oferece atalhos para eles.
- **Somente contatos:** envios de SOL e tokens só para contatos ou carteiras suas. Um contato novo só pode receber
  24 h depois de adicionado.
- **Limite diário de SOL:** janela móvel de 24 h que soma envios de SOL, transferências confidenciais e retiradas
  para terceiros. Stake não conta. O horário vem da rede (o menor entre dois servidores), não do relógio do aparelho;
  sem horário confirmado, o envio é recusado.
- **Confirmar endereço novo:** para um destino nunca usado, digite os 4 últimos caracteres antes de assinar.
  Ligado por padrão.
- Endurecer uma proteção vale na hora. Afrouxar exige o PIN e só vale 24 h depois; a mudança pendente pode ser
  cancelada.
- O PIN continua obrigatório em toda assinatura.

### Segurança
- Toques recebidos com outra janela sobreposta são descartados nas telas de PIN, revisão, saldo confidencial e frase.
- No Android 14 ou mais novo, a janela é marcada como dado sensível para serviços de acessibilidade que não são
  ferramentas de acessibilidade. A Central de Segurança lista os serviços de acessibilidade ativos que não se
  declaram ferramentas de acessibilidade.
- O endereço copiado sai da área de transferência após 2 min, se ainda for o mesmo.
- A detecção de root considera também Magisk, KernelSU, APatch, builds `userdebug`/`eng` e montagens do Magisk.
  Continua sendo um sinal informativo.
- Dependências que não são mais usadas foram removidas da verificação de hashes do Gradle.
- Correções encontradas pelos novos testes de segurança (detalhes em `docs/REVISAO-SEGURANCA.md`, F-11 a F-17):
  - validade do blockhash calculada com a altura de bloco correta mesmo quando um servidor devolve o slot;
  - o limite diário não pode mais ser contornado com muitos envios pequenos;
  - proteções de envio adulteradas no armazenamento passam a falhar fechadas;
  - o aviso de endereço parecido detecta também 3+3 caracteres iguais e diferenças de maiúsculas;
  - resposta adulterada do servidor ao pedir blockhash vira erro de rede tratado;
  - restaurar uma cópia antiga do contador de tentativas de PIN ao lado de outra apagada bloqueia por 24 h;
  - leituras de várias contas vão em lotes de 10, aceitos pelo servidor secundário, e um servidor principal com
    limite de requisições recebe até três novas tentativas com espera crescente.
- Revisão completa em `docs/REVISAO-SEGURANCA.md`.

### Interface
- Saldo maior e centralizado. Toque para alternar entre moeda e SOL; toque duas vezes para ocultar ou mostrar. A
  opção “Ocultar saldo” dos Ajustes foi substituída por esse gesto.
- Tela inicial mais limpa: ações Enviar, Receber, Stake e Ler QR em botões redondos centralizados logo abaixo do
  saldo; atalho da Central de Segurança.
- Barra inferior maior, com quatro abas (Início, Stake, Privado, Ajustes).
- Ajustes: a tela principal é só o cartão do perfil e uma lista curta de categorias (ícone, título e seta):
  Segurança, Moeda, Privacidade, Carteiras, Aparência e Sobre. Cada categoria abre a própria tela, e cada opção
  aparece em um só lugar:
  - **Segurança:** Central de Segurança, PIN, biometria, bloqueio automático, bloquear agora, proteções de envio
    (contatos, somente contatos, limite diário, confirmar endereço novo) e frase de recuperação / backup;
  - **Moeda:** moeda de exibição, formato de valores grandes (Compacto ou Completo) e cotação ao vivo;
  - **Privacidade:** saldo confidencial e servidor da rede;
  - **Carteiras:** carteiras do aparelho, criar e importar;
  - **Aparência:** tema, animações e vibração;
  - **Sobre:** ajuda e informações do app.
  O perfil mostra só identidade, endereço e contas.
- Valores muito grandes: o saldo reduz a fonte para caber sem cortar nem quebrar linha e, a partir de 1 milhão,
  usa notação compacta (por exemplo, R$ 1,25 bi ou 1,25 mi SOL); o valor exato fica no rótulo de acessibilidade e
  aparece com um toque longo no saldo. Na revisão de envio, o valor exato aparece sempre abaixo do valor compacto.
  O mesmo vale para tokens, envio e aba Privado. Em Ajustes › Moeda, “Completo” desliga a notação compacta.
- Valores exibidos (início, tokens, Privado, stake e atividade) com no máximo duas casas decimais, sem arredondar
  para cima (por exemplo, 10,41); um valor diferente de zero menor que 0,01 aparece como “< 0,01”. O valor digitado no
  envio, a revisão e o valor exato do toque longo continuam com todas as casas. Saldo da tela inicial um pouco menor.
- Material de vidro único (“Liquid Glass”) monocromático para cartões, folhas, diálogos e barra inferior: desfoque
  real do conteúdo de trás (RenderEffect), reflexo especular na borda, borda interna e leve profundidade. O contraste
  dos textos sobre o vidro é verificado por testes (WCAG: texto principal ≥ 7:1; secundário ≥ 4,5:1). Para isso, o
  cinza secundário e o verde de alta do tema claro ficaram um pouco mais escuros.
- Ícones vetoriais monocromáticos no lugar de símbolos de texto.
- Tela de envio mais enxuta, com as mesmas verificações.

### Assinatura
- Assinada com a chave de produção (certificado
  `3ce562ce3ac3bce9a87ab8745fb549ef8adfad692b280d13a22fdb7bd35d0b6b`). Atualiza no lugar as instalações assinadas
  com esse certificado.

### Testes
- `ciCheck`: 5.590 testes JVM/Robolectric, 0 falhas, 0 erros, 0 ignorados; mais 4 testes Rust da ponte nativa.
  Por módulo: app 2.767, custody/local 465, core/solana 833, core/crypto 215, data/rpc 1.302, data/price 8.
- Novos grupos de segurança e design (testes de propriedade e matrizes): limite diário, espera de 24 h, adulteração
  das proteções, endereços parecidos, força bruta e adulteração do PIN, divergência na decodificação de transações,
  Base58, valores e QR, backup adulterado, respostas hostis de RPC, lotes no servidor secundário, valores enormes,
  layout em 4 larguras × 4 escalas de fonte × 2 temas e contraste do vidro. Contagens em `docs/REVISAO-SEGURANCA.md`.
- O teste real na Mainnet (simulação sem assinatura nem envio) fica fora da suíte hermética e roda com
  `./gradlew :data:rpc:mainnetTest`.

## [5.0.13] — 2026-11-26 — (versionCode 21)

### Interface
- Visual monocromático em vidro aplicado de forma uniforme: reflexo especular suave nas superfícies de vidro,
  espaçamentos e alturas revisados e transições com mola.
- Tela inicial: a variação do preço tem o rótulo
  “SOL 24 h”; a linha secundária não repete a quantidade quando não há cotação (“Cotação indisponível” ou
  “Cotação desligada”); um ícone de troca indica a alternância moeda/SOL.
- Ajustes reorganizados em **Preferências, Carteiras, Segurança, Privacidade, Experiência e Suporte**, só com opções
  que funcionam. Novas opções: “Bloquear após inatividade” e “Animações”.
- Textos de desenvolvimento e jargão técnico removidos da interface (avisos internos, contagem de dígitos do PIN,
  nomes internos de componentes). A versão não aparece na interface.
- Stake: iniciais dos validadores vêm do nome; comissão e desempenho em linhas que não cortam; modo avançado com
  comissão e quantidade em stake no título.
- Moedas com símbolo próprio (R$, $, €, ¥, £, 元, C$, A$, Fr, ₹); rótulos longos quebram em duas linhas em vez de cortar.
- Folha do saldo confidencial simplificada.
- O botão Voltar do sistema segue a navegação das telas.

### Fotografia de perfil
- GIF animado aceito: até 4 MB, 1024 px e 300 quadros. Metadados e dados extras são removidos antes de salvar.
- A animação pausa fora do primeiro plano e quando “Animações” está desligado. GIF de um quadro vira imagem estática.
- Nenhuma permissão nova.

### Segurança
- Bloqueio por inatividade (1, 2, 5 ou 10 min; padrão 5). Nunca interrompe uma operação em andamento.
- Variante de inspeção com captura de tela liberada só em build debug com pacote próprio e opções explícitas; o
  release sempre usa `FLAG_SECURE`, garantido por teste.
- Excluir a carteira também remove a fotografia.
- Workflows que geravam chaves e publicavam Releases removidos; fica um CI sem assinatura nem publicação.
- Detalhes em `docs/REVISAO-SEGURANCA-5.0.13.md`.

### Assinatura
- Assinada com a chave de produção (certificado
  `3ce562ce3ac3bce9a87ab8745fb549ef8adfad692b280d13a22fdb7bd35d0b6b`), a mesma da 5.0.0.
- Instalações 5.0.1 a 5.0.12 foram assinadas com outras chaves e não atualizam no lugar: faça e confira o backup,
  desinstale e instale a 5.0.13.

### Testes
- Novos: `GifProfilePhotoTest` (6), `ReleaseScreenPolicyTest` (4), `FinalPassUiTest` (5).
- `ciCheck`: 377 testes JVM/Robolectric (1 ignorado), mais 4 testes Rust da ponte nativa.

## [5.0.12] — 2026-11-24 — sugestões da frase acima do teclado (versionCode 20)

- Sugestões da lista oficial BIP-39 em inglês aparecem numa faixa horizontal acima do teclado.
- A sugestão pode ser escolhida sem fechar o teclado.
- Geração e validação continuam restritas à lista oficial BIP-39.
- Assinada com uma chave temporária do CI (certificado `460c1341…1cadf`); não atualiza instalações de outras chaves.

## [5.0.11] — 2026-11-23 — correção da restauração BIP-39 (versionCode 19)

- Confirmada e testada a geração exclusivamente com a lista oficial BIP-39 em inglês, fixada por SHA-256 (2.048 palavras).
- Normalizada a entrada digitada da frase: maiúsculas passam para minúsculas e espaços Unicode são tratados como separadores, sem alterar letras inválidas.
- Adicionadas sugestões locais da lista BIP-39 a partir de três letras; a seleção completa apenas a palavra atual. O teclado continua em modo de senha, sem sugestões externas.
- Incluídos testes da lista inglesa, dos prefixos, da normalização, da restauração e da interface de sugestões.

## [5.0.10] — 2026-11-23 — refinamento visual e endurecimento de segurança (versionCode 18)

- Removido o painel redundante de “Sessão e autenticação” dos Ajustes; as explicações detalhadas permanecem disponíveis no contexto de ajuda.
- Simplificada a folha de saldo confidencial: conexão, estado do endpoint e visibilidade aparecem em blocos curtos, sem longas notas técnicas na tela principal.
- Reorganizado o saldo confidencial com valor responsivo, respeito à opção de ocultar saldo e estado de sincronização sem expor a contagem interna de notas.
- Endereços da operação passaram a ocupar blocos próprios para quebrar linhas corretamente, inclusive na revisão antes da autorização.
- Perfil da carteira ajustado para nomes longos, indicação de armazenamento local e prévia de fotografia com ações alinhadas lado a lado.
- **Token-2022:** leituras de dados de mint usadas na política de extensões exigem respostas idênticas de dois RPCs independentes; indisponibilidade ou divergência bloqueia a decisão de assinatura (fail-closed).
- **Default Ring:** a sessão candidata é registrada antes das chamadas assíncronas; bloqueio ou saída da tela invalida a abertura em andamento e impede que uma sessão confidencial permaneça ativa.
- **Imagens de perfil:** a entrada valida os formatos de imagem suportados antes da decodificação e rejeita dados malformados ou excessivos.
- Mantida a identidade visual Glass monocromática e os fluxos existentes de carteira, privacidade e autenticação.
- **Verificação:** testes da ponte nativa Rust, testes dos módulos Android e testes unitários do app passaram; a build release, a assinatura e o manifesto também foram verificados no GitHub Actions.
- **Migração:** esta versão usa uma nova chave de assinatura Android e não atualiza diretamente uma instalação assinada pela chave anterior (5.0.9). Exporte e verifique a recuperação da carteira antes de desinstalar a versão anterior.

## [5.0.9] — 2026-11-23 — revisão de UX, sessão e perfil local (versionCode 17)

- Alternância do saldo principal entre a moeda fiduciária configurada e a equivalência matemática em SOL, sem alterar a quantidade real de SOL ou tokens.
- Preferência da unidade do saldo persistida; conversão não exibida quando a cotação não é utilizável.
- Ocultação de saldo aplicada ao total, tokens, staking e quantidades exibidas em telas de detalhes e origem de envio.
- Sessão encerrada imediatamente ao sair do primeiro plano; no retorno, a carteira exige nova autenticação por biometria quando a política estiver válida ou por PIN quando a política exigir.
- “Bloquear agora” permanece como bloqueio de emergência distinto: grava a política PIN-only até o próximo PIN correto, sem confundir essa ação com a saída normal do aplicativo.
- Fotografia por carteira via seletor de imagens do Android, com prévia, substituição, remoção e armazenamento local privado sem backup.
- Configurações reorganizadas, tela de bloqueio refinada e orientação visual para alternância do saldo entre moeda fiduciária e SOL.
- Testes novos para conversão, ciclo de vida e processamento de imagens; validação automatizada a ser confirmada pelo workflow desta PR.


Formato: [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/). Versionamento: SemVer.

## [5.0.8] — 2026-11-23 — refinamento visual e entrada do Default Ring na tela inicial (versionCode 16)

- `versionName` permanece `Final`. `versionCode` 16.
- **Testes:** 1 teste novo (`privacyEntryOnHomeOpensTheConfigSheet`) — o cartão da tela inicial abre a folha de configuração quando falta o endpoint e os blocos antigos saíram; teste de versionCode atualizado para 16; suíte completa do módulo app verde (110 testes).
- Nenhuma mudança em segurança, criptografia, geração/armazenamento/derivação de chaves, transações, assinatura ou integração Solana; nenhuma dependência nova; nenhum fluxo removido.
- Certificado de assinatura novo. Não instala por cima da v5.0.7 nem das versões anteriores. Faça backup verificado antes de desinstalar.
- A chave privada e a senha não entram no repositório nem na Release.

## [5.0.7] — 2026-11-23 — endpoint dedicado do Default Ring e endurecimento (versionCode 15)

- `versionName` permanece `Final`. `versionCode` 15.
- **Default Ring (endpoint Helius dedicado — correção):** as operações de saldo confidencial passam a usar um endpoint Helius próprio, configurado em Ajustes → Saldo confidencial — campo novo, validado antes de salvar (HTTPS, host Helius com api-key e Genesis Hash da Mainnet conferidos no próprio endpoint) e separado do servidor da rede comum. Antes, o fluxo usava o RPC principal do app: sem campo dedicado, o usuário era orientado a transformar o RPC comum em endpoint Helius (misturando o tráfego comum e o privado sob a mesma API key) ou recebia erro genérico sem saber onde configurar. Agora o comportamento é fail-closed: sem endpoint configurado, a entrada do Default Ring bloqueia com instrução clara; o tráfego `/v1/spr` (indexador e provador) nunca cai no RPC público comum; salvar ou remover o endpoint encerra qualquer sessão confidencial ativa.
- **Default Ring (migração):** quem já usava um RPC Helius como servidor principal tem a URL migrada automaticamente (uma única vez) para o campo dedicado na primeira leitura; nada muda para o restante do app.
- **Default Ring (mensagens da ponte nativa):** os erros da ponte Rust passam a apontar o lugar da configuração (“Ajustes → Saldo confidencial”) em vez de mencionar o “RPC principal”.
- **UI:** a folha “Saldo confidencial” em Ajustes, antes inacessível (nunca era aberta pelo app), volta a ser o centro do recurso: situação do endpoint, campo de configuração com teste e salvamento, remoção, explicação do fluxo e entrada direta para o Default Ring.
- **Testes:** 9 testes novos (`SprEndpointTest`) cobrem a validação do endpoint, o bloqueio fail-closed sem endpoint, a remoção, a migração legada e o formato da URL; a suíte completa do módulo app fica verde (teste de versionCode atualizado para 15).
- Certificado de assinatura novo. Não instala por cima da v5.0.6 nem das versões anteriores. Faça backup verificado antes de desinstalar.
- A chave privada e a senha não entram no repositório nem na Release.

## [5.0.6] — 2026-11-23 — correções de segurança da auditoria dupla (versionCode 14)

- `versionName` permanece `Final`. `versionCode` 14, para o Android aceitar a atualização quando o certificado for o mesmo.
- **Restauração (IME):** a tela de digitação da frase de recuperação, da chave privada e da senha do Recovery Package agora avisa quando o teclado ativo não é do fabricante do aparelho — um teclado de terceiros recebe cada tecla digitada, inclusive segredos. O aviso orienta trocar para o teclado original ou usar o botão Colar; não bloqueia o fluxo.
- **Default Ring (taxa local):** a taxa exibida e limitada na operação confidencial passa a considerar o teto calculado a partir dos bytes da própria mensagem V1 (custo base + prioridade declarada no cabeçalho), nunca apenas a resposta do RPC. Orçamento ilegível ou acima do limite bloqueia a preparação (`V1MessageFee`, fail-closed). Um RPC desonesto não consegue subnotificar o custo.
- **Default Ring (revisão):** a revisão da transferência confidencial exibe o endereço Shielded do destinatário exatamente como foi digitado, além do endereço público derivado — a única forma de o usuário conferir o destino contra o que colou.
- **Cadeia de suprimentos Rust:** builds nativos (Gradle e CI) passam a exigir `--locked`, complementando o `Cargo.lock` versionado e os pins exatos do Cargo.toml; o build nunca re-resolve dependências.
- **CI:** corrigido o gatilho de push do workflow de integração Privacy Rings (`branches: [main]` estava corrompido como `ain]`, o que impedia o teste da integração nativa em commits diretos na main).
- **Avaliados e deliberadamente não alterados nesta versão:** pinning TLS de RPC (protege contra o cenário raríssimo de CA de sistema comprometida, mas uma rotação de certificado mal pinada deixaria o app sem rede para todos — o gate atual permanece: genesis verificada, análise local dos bytes e dupla simulação) e a migração automática de cofres legados `PIN_ONLY` (o risco de uma re-selagem com bug perdendo acesso a fundos reais supera o ganho contra um atacante já com root; o aviso persistente no início e na Central de Segurança permanece).
- Certificado de assinatura novo. Não instala por cima da v5.0.5 nem das versões anteriores. Faça backup verificado antes de desinstalar.
- A chave privada e a senha não entram no repositório nem na Release.

## [5.0.5] — 2026-11-22 — publicação (versionCode 13)

- `versionName` permanece `Final`. `versionCode` 13, para o Android aceitar a atualização quando o certificado for o mesmo.
- **Saldo confidencial (Default Ring, Solana Privacy Rings):** depósito do saldo público, transferência confidencial de SOL e retirada de volta ao saldo público. O ativo e a quantidade da transferência privada ficam ocultos. Os endereços de origem e destino continuam públicos — confidencialidade de valor, não anonimato de endereços. Depósitos e retiradas também são públicos. Somente SOL, Mainnet e um endpoint Helius HTTPS com API key. SPL e Token-2022 não entram.
- **Segurança:** a derivação das chaves de visualização e de nullifier fica na custódia local e exige PIN; a seed e a chave privada não cruzam a ponte nativa. A assinatura final continua na custódia, com um segundo PIN, e o envio passa pelo coordenador (simulação, taxa e blockhash). O journal não grava valor, casas decimais nem mint dessa operação. Falha de RPC, indexador, prova com TEE ou simulação bloqueia a assinatura; não há fallback para um envio público.
- **Compilação:** a ponte nativa passa a ser construída a partir do diretório do crate; as crates Solana ficam fixadas nas versões do SDK `42de575` (o resolvedor mais novo quebrava o grafo) e a revisão preparada aceita o contexto mutável exigido pela sessão.
- Certificado de assinatura novo. Não instala por cima da v5.0.4 nem das versões anteriores. Faça backup verificado antes de desinstalar.
- A chave privada e a senha não entram no repositório nem na Release.

## [5.0.4] — 2026-11-21 — publicação (versionCode 12)

- `versionName` permanece `Final`. `versionCode` 12, para o Android aceitar a atualização quando o certificado for o mesmo.
- Correção de compilação: o setter privado de `UnlockedWallet.header` saiu da lista de parâmetros do construtor (Kotlin não aceita `private set` ali) e foi para o corpo da classe. O setter continua privado.
- Certificado de assinatura novo. Não instala por cima da v5.0.3 nem das versões 5.0.1/5.0.2. Faça backup verificado antes de desinstalar.
- A chave privada e a senha não entram no repositório nem na Release.

## [5.0.3] — 2026-11-21 — endurecimento de segurança (versionCode 11)

- Inclui as correções de segurança feitas no `main` depois da 5.0.2.
- Certificado temporário novo (`dcc94672…1507`); não instala por cima da 5.0.1/5.0.2.

## [5.0.2] — 2026-11-20 — publicação versionada (versionCode 10)

- Preparação da publicação versionada; mesmo certificado da 5.0.1 (`ed4c0025…8c13`).

## [5.0.1] — 2026-11-20 — correções de segurança

- **Android Keystore:** trata `UnrecoverableKeyException` como indisponibilidade, não como prova de alias ausente; evita colocar carteiras em quarentena por uma falha ambígua.
- **Persistência:** solicita sincronização best-effort do diretório após renomeação atômica.
- Inclui teste de regressão para o limite de contas observadas.

- **Assinatura:** certificado novo (`ed4c0025…8c13`). Não atualiza por cima da 5.0.0; exige backup verificado e reinstalação.

## [5.0.0] — 2026-11-19 — versão final “Lock Wallet” (Mainnet — dinheiro real; sem auditoria externa)

Versão final. O app se chama apenas **Lock Wallet** e **não mostra número de versão** em nenhuma tela (internamente
versionName 5.0.0, versionCode 5). Atualiza a 4.0.0 no lugar (mesmo pacote, mesma chave de assinatura). Invariantes
mantidos: sem assinatura às cegas, analisador + simulação, FLAG_SECURE, sem logs/telemetria/backend, Token-2022
negado por padrão, só stake nativo, PIN errado nunca apaga, só Mainnet.

### Stake: ordem por segurança e retorno (ADR 0022, adendo)
- Bloco recomendado ordenado: **mais seguro primeiro**, depois **maior retorno estimado** — comissão efetiva on-chain
  (maior entre % e bps) e desempenho das 3 últimas épocas = recompensa por SOL em stake (o `epochCredits` registra
  lamports desde o Alpenglow) contra a mediana da rede pesada por stake. MEV não entra (não há dado on-chain).
- Cada linha mostra comissão, desempenho (%), stake ativo e o índice de retorno; nova folha “?” explica a ordem.
- Inseguros (fora do ar, superminoria, comissão subiu) continuam escondidos/bloqueados — segurança sempre vence.

### Saldo com o SOL em stake
- O saldo central soma **SOL livre + todas as suas contas de stake** (ativando, ativo, desativando, sacável).
- Detalhe “Disponível / Em stake” e, quando a rede responde de forma consistente, a **recompensa da última época**
  (`getInflationReward`). Recompensa acumulada não é mostrada (não dá para calcular com confiança).
- Variação da carteira usa o total; **“Enviar máximo” usa só o Disponível**.

### Biometria contra coação (ADR 0021, adendo)
- Prazo sem PIN configurável **1/4/24/72 h, padrão 24 h** (antes 72 h fixas); aumentar exige o PIN.
- **“Bloquear agora”** nos Ajustes: bloqueia e exige o PIN no próximo desbloqueio.

### Segurança (rodada final) — ver `docs/RELATORIO-SEGURANCA.md`
- **Médio — contador de boot ausente** (alguns fabricantes): a biometria podia voltar após reiniciar sem o PIN. Agora
  contador desconhecido ⇒ PIN.
- **Médio — linha sentinela u64::MAX** em `epochCredits` (existe na resposta real da Mainnet, num validador
  inadimplente) fazia a leitura estrita recusar a lista inteira de validadores. Linha sentinela agora é ignorada.
- **Baixo — unidade do Alpenglow**: `epochCredits` passou a registrar lamports (cresce com o stake); o desempenho
  agora é por SOL em stake e épocas ≤ 1064 são ignoradas.
- **Baixo — corrida ao trocar carteira/rede**: resposta atrasada da carteira anterior era gravada na atual. Contador de
  geração descarta respostas antigas.
- **Baixo — estouro com valor gigante** na checagem saldo + taxa (a rede recusaria; nada era perdido). Checagem por
  subtração e teto de 10⁹ SOL.
- **Baixo — “1.000” lido como 1 SOL**: valor com ponto de milhar agora é recusado como ambíguo.
- Testes novos de casos de aparelho: disco que não grava ao contar tentativa de PIN, relógio voltando, tela de 320 dp
  com fonte 200 %, nenhuma versão na interface; leitura estrita de `epochCredits`/bps.
- Relatório renomeado para `docs/RELATORIO-SEGURANCA.md`.

### Publicação
- README em pt-BR e inglês, `SECURITY.md` atualizado, histórico do git varrido (sem segredos/keystore).

### Revisões publicadas como 5.0.0 (versionCode 6 e 7)
- **Excluir carteira** (Ajustes → carteira): confirmação digitando EXCLUIR, ajuda “?”, e PIN obrigatório (nunca só a digital). Remove só a chave cifrada e os dados daquela carteira; a entrada do registro sai primeiro (gravação atômica) e o envelope é sobrescrito e apagado. Se era a ativa, outra é selecionada; se era a última, o app volta ao início. Contadores de PIN intactos.
- Modelo de ameaças T-09 alinhado ao comportamento real.

## [4.0.0] — 2026-11-19 (Mainnet — dinheiro real; sem auditoria externa)

Atualiza a 3.0.0 no lugar (mesmo pacote `com.lockwallet.app`, mesma chave de assinatura, versionCode 4). Nada muda no
cofre, PIN, biometria ou preferências. Invariantes de segurança mantidos sem alteração.

### Stake: validadores recomendados (ADR 0022)
- “Novo stake” abre com um **bloco de 6 validadores recomendados** (Shinobi Systems, Solana Compass, Chainflow,
  Overclock, Stakeconomy, Nansen), escolhidos por critérios objetivos (histórico ≥ 2 anos, sem inadimplência, comissão
  ≤ 5 %, fora da superminoria, operador conhecido, datacenters diferentes) e conferidos on-chain via `getVoteAccounts`.
- Comissão, stake ativo e estado **ao vivo** (relidos a cada 60 s e de novo na revisão, fora da thread principal):
  fora do ar/ausente ⇒ some do bloco com aviso; comissão subiu ⇒ marcado e bloqueado; na superminoria ⇒ “concentrado”.
- **Avançado**: lista completa, busca e colar endereço de voto, com aviso forte; escolha fora do bloco ganha aviso na
  revisão. Só stake nativo. Explicações em três folhas “?” novas.

### Segurança (rodada 4.0)
- **Baixo — resposta de RPC contraditória no bloco curado:** a mesma conta de voto repetida (uma inadimplente, outra
  saudável) podia ser lida como saudável. Agora duplicata/identidade trocada/comissão impossível ⇒ escondido.
- **Baixo — estouro no cálculo de concentração** com stakes absurdos de RPC hostil: cálculo em ponto flutuante.
- Relatório de segurança em linguagem simples: `docs/RELATORIO-SEGURANCA-v3.md` (hoje `docs/RELATORIO-SEGURANCA.md`).

### Design 4.0 (“vidro de verdade”)
- Vidro mais fino e transparente: painéis 6 % (antes 8 %), folhas/menus ~78 % (antes 92–94 %) sobre o conteúdo
  **desfocado** (desfoque de fundo 28 dp, antes 22 dp); bordas de luz mais nítidas para manter o contorno; véus mais leves;
  brilho ambiente um pouco mais forte para o vidro ter o que mostrar. Sem RenderEffect, folhas voltam a ~94 %.
- Legibilidade travada por teste (`GlassContrastTest`): texto ≥ 15:1 em painéis, ≥ 7:1 em folhas mesmo com a cor oposta
  atrás; texto secundário ≥ 4,5:1; tudo em cinza puro (identidade monocromática). Cinza secundário do tema claro mais
  escuro (#636368).
- Movimento: linhas do bloco recomendado entram em cascata (só na fase de desenho), seleção com anel/fundo animados e
  check com mola, ponto “no ar” respirando, “Avançado” abre/fecha com mola de tamanho + fade; nenhuma rede ou cálculo na
  thread principal.
- Stake ativo dos validadores com separador de milhar (antes vazava casas decimais).

## [3.0.0] — 2026-11-19 (Mainnet — dinheiro real; sem auditoria externa)

Atualiza a 2.0.0 no lugar (mesmo pacote `com.lockwallet.app`, mesma chave de assinatura, versionCode 3). Cofre,
carteiras, PIN e preferências são mantidos sem migração de formato; a biometria chega desligada.

### Segurança (revisão agressiva)
- **Médio — sessão biométrica podia ler a frase/exportar (só a UI impedia):** a custódia agora recusa
  `words()`, `exportLwrp()`, `toPending()` e `pinVerification()` de sessão aberta por biometria (`AUTH_REQUIRED`).
- **Médio — estado da política biométrica editável:** o arquivo de estado (janela de 72 h, boot) era conferido só
  por um hash sem chave; editar e recalcular o hash estenderia a janela. Agora HMAC-SHA256 com chave Keystore
  (não exportável); arquivo forjado ⇒ biometria desligada, PIN segue funcionando.
- **Baixo — RNG quebrado:** geração de entropia BIP-39 recusa saída constante (falha fechada).
- **Baixo (UX com risco de perda) — senha gerada do LWRP cortada na tela:** a senha de 8 palavras era desenhada numa
  linha só e saía da tela em celulares comuns; o usuário podia anotar uma senha incompleta e perder o backup. Agora
  grade numerada que se adapta (1 coluna em 320 dp / fonte grande), texto que encolhe para caber; testes de layout
  em 320 dp × fonte 1,3 e 2,0 e prova de que as palavras mostradas são exatamente a senha usada.
- Revisados sem achados novos: geração de semente (SecureRandom, checksum, 12/24 palavras, SLIP-0010), força bruta do
  PIN, bypass de bloqueio, componentes exportados/intents, RPC/cotação hostis, transações malformadas, área de
  transferência, captura de tela/sobreposição, backup/extração, depuração/hook, adulteração de arquivos, rollback.

### Novo
- **Desbloquear com a digital** (ADR 0021): chave RSA no Keystore só com biometria forte por uso + CryptoObject;
  PIN após reiniciar, a cada 72 h, após PIN errado e se a biometria do aparelho mudar; frase/exportação/novas
  contas sempre com PIN. Também confirma assinaturas.
- **10 moedas**: USD, EUR, JPY, GBP, CNY, BRL, CAD, AUD, CHF, INR (Coinbase `exchange-rates` numa chamada; Kraken
  como reserva para USD/EUR/GBP/CAD/AUD), validação de plausibilidade por moeda, estados “desatualizado/indisponível”.

### Correções
- **Variação do saldo**: agora é a do que você tem (ponderada pelo valor); saldo zero ⇒ sem variação (antes mostrava a
  variação do preço do SOL mesmo sem SOL).
- Teclado do PIN menor e mais fácil (teclas 54 dp, largura máx. 280 dp), tecla de digital opcional.
- Textos explicativos fora das telas: tudo passou para as folhas “?”.

### Marca e abertura
- Nome do app é só **Lock Wallet** (o rótulo antigo ainda dizia “(Devnet)”); teste garante rótulo exato e nenhum
  texto visível com “devnet/testnet”.
- Ícone novo: cadeado monocromático com corpo de vidro fosco (brilho vertical, borda de luz, sombra suave, fechadura
  vazada), ícone adaptativo (fundo + frente + camada monocromática para ícones temáticos do Android 13+), versão
  redonda; testado em várias máscaras e tamanhos.
- Abertura: splash do Android 12+ com o fundo do sistema (claro/escuro) e o cadeado, mantido no mínimo 450 ms (sem
  “piscar”) e saída suave (cadeado sobe levemente e some, tela dissolve no app).

### Design (passe “gourmet”)
- **Vidro em camadas**: preenchimento translúcido + brilho suave no topo + grão fosco “lã” (textura 96×96 gerada uma
  vez) + borda de luz (clara em cima, sumindo embaixo); usado em cartões, linhas, botões, chips, gaveta, barra e folhas.
- **Desfoque real** (RenderEffect) do fundo sob folhas e gaveta; sem RenderEffect, véu mais denso.
- **Temas preto e branco igualmente cuidados**, com troca em fade de 420 ms (todas as cores interpoladas).
- **Movimento**: tokens de mola/easing (Emphasized), transições de tela com paralaxe e leve escala, bloqueio com
  zoom suave, folhas que sobem com escala e se arrastam para fechar (com rolagem aninhada, alça que estica, toque
  háptico ao passar do ponto), barra em pílula com indicador “elástico”, ícones que saltam, rótulos de vidro do tema, shimmer com faixa suave e pausa, botões com brilho e realce ao toque, chave com “squish”.
- **Adaptativo**: barra e menu cabem em 320 dp; margens 16 dp em telas estreitas; títulos compactos com fonte grande;
  rótulos de abas/atalhos/segmentos encolhem em vez de cortar; saldo grande se ajusta à largura.
- **Hápticos**: suave ao abrir folha, tique ao armar o fechamento, confirmação ao ligar uma chave.
- Números animados (odômetro com mola) no saldo, variação, listas e stake.

## [2.0.0] — 2026-11-19 (Mainnet — dinheiro real; sem auditoria externa)

Instala como **app novo** (`com.lockwallet.app`, versionCode 2). A 1.0.0 (só rede de teste) não é migrada.

### Segurança (revisão agressiva; todos corrigidos)
- **Médio/alto — expiração falsa ⇒ pagamento duplo:** um RPC primário hostil podia declarar a transação expirada e o
  usuário reenviaria. EXPIRED agora exige `isBlockhashValid=false` do primário **e** confirmação do secundário
  (assinatura desconhecida, altura > lastValidBlockHeight, blockhash inválido); senão fica “desconhecido”.
- **Médio:** crash quando a simulação devolvia contas extras; sem taxa de prioridade (transações não pousavam);
  envio só para o primário (agora para todos); fallback ignorava `RPC_ERROR`; sem espera em rate-limit (429);
  exceção inesperada em operação derrubava o app (agora mensagem amigável); estado de navegação podia desenhar telas
  de carteira com o app bloqueado (portão rígido de bloqueio).
- **Médio/baixo:** frase colada ficava na área de transferência (agora é apagada ao colar).
- **Baixo:** `id` JSON-RPC não conferido; RPC podia subestimar a taxa (agora max(local, RPC)); URL do faucet aceita
  em “abrir link” (só explorer.solana.com agora).
- **Design-segurança:** folhas/avisos desenhados na própria janela (diálogos/popups são janelas separadas que não
  herdam FLAG_SECURE nem o filtro de sobreposição).

### Mainnet
- Só rede principal; Devnet/Testnet/faucet/airdrop removidos (regra de CI `TEST_CLUSTER`).
- RPC padrão `api.mainnet-beta.solana.com` + secundário `solana-rpc.publicnode.com`; RPC personalizado HTTPS com
  genesis conferido e “Restaurar padrão”.
- Compute budget automático (limite pela simulação; p75 de `getRecentPrioritizationFees`, 20 000–2 000 000 µlamports/CU,
  teto 0,001 SOL) em envio de SOL, tokens (com criação de ATA) e stake.
- Variação de 24 h do SOL (Coinbase stats), atualização da cotação a cada 6 s.

### Design 2.0
- Início estilo Phantom: saldo central animado, variação verde/vermelha, Enviar/Depositar, lista de ativos, shimmer.
- Barra em pílula; menu lateral; transições compartilhadas e molas.
- Onboarding estilo Uniswap (órbita, cartões de escolha, colar frase, biometria com “Saltar” e confirmação).
- Definições agrupadas; dois temas monocromáticos (preto vidro / claro); vibração tátil opcional; ocultar saldo.
- Ícone “?” em ~60 pontos de dúvida com “O que é / Para que serve / Exemplo” e índice de ajuda; textos sem jargão;
  valores em formato brasileiro (vírgula decimal).
- Logos de tokens não são baixados (rastreamento/phishing); iniciais monocromáticas.

### Limites conhecidos
- **Sem auditoria externa; não testado em aparelho físico com fundos reais neste ambiente.** Comece com valores pequenos.
- O RPC pode mentir sobre saldo, aluguel e simulação; com RPC personalizado sem secundário a expiração depende só dele.
- Aluguel de ATA Token-2022 estimado; o teclado pode aprender texto (usamos teclado de senha); frase em `TextField`.
- Sem notificações (exigiriam backend). Sem swap/compra.
- Demais limites da 1.0.0 (QR só endereço, sinais de root heurísticos) continuam.

## [1.0.0] — 2026-11-19 (primeiro release; somente Devnet/Testnet, sem auditoria)

### Adicionado
- **Fases A–C:** estrutura modular (`:core`, `:custody`, `:data`, `:app`), verificação de dependências sha256,
  criação/restauração de carteira (BIP-39), cofre local Argon2id + AES-GCM + Android Keystore, PIN + biometria,
  bloqueio e limitador de tentativas (nunca apaga), exportação LWRP verificada, Central de Segurança,
  interface monocromática, preço público do SOL (Coinbase/Kraken), QR de recebimento.
- **Fase D:** cliente RPC estrito, gerenciador de rede (Devnet/Testnet; mainnet travada), analisador com allowlist,
  coordenador de transações (simulação, taxa, expiração, journal), envio de SOL, airdrop, atividade.
- **Fase E:** SPL Token e Token-2022 (extensões negadas por padrão), lista de tokens on-chain com metadados
  marcados como não verificados, envio com criação de ATA, fechamento de contas vazias.
- **Fase F:** staking nativo (criar+delegar, desativar, sacar, dividir, mesclar, épocas e recompensas).
- Sinais de depurador e hooking na Central de Segurança.
- Leitura de QR para endereço de envio (CameraX + ZXing local, permissão de câmera pedida só no uso).
- **Fase I:** testes de fuzz/propriedade nos parsers (mensagem/transação, contas token/stake, LWRP, envelope,
  registro, limitador); revisão das regras R8; re-verificação de dependências; SBOM CycloneDX; SECURITY.md,
  threat model, checklist de release.

### Limites conhecidos
- QR lê só o endereço (valor, memo e transaction requests do Solana Pay são ignorados/recusados).
- O airdrop RPC do Devnet frequentemente falha (limite/410); use https://faucet.solana.com.
- Sinais de root/depurador/hooking são heurísticos e apenas informativos.
