# Política de segurança

Lock Wallet é uma carteira Solana de autocustódia para a rede principal (Mainnet, dinheiro real). As revisões de segurança
combinam auditorias internas (`docs/RELATORIO-SEGURANCA.md`, `docs/REVISAO-SEGURANCA.md`), análise adversária automatizada
assistida por IA e suítes determinísticas de verificação em CI. **Não houve auditoria externa independente contratada por firma
terceirizada**, e os testes automatizados rodam em JVM, Robolectric e Rust host (sem hardware StrongBox/TEE físico em CI).
Comece sempre com valores pequenos.

## Como relatar
- Relate vulnerabilidades **em privado**, pelo recurso **“Report a vulnerability”** (*GitHub Private Vulnerability Reporting*, aba *Security → Advisories*) do repositório `https://github.com/ChristopherKirstusCamargo/LockWallet/security/advisories/new`. Não abra issue ou discussão pública com detalhes exploráveis.
- Inclua na denúncia: versão (`versionName` / `versionCode`), SHA-256 do APK, modelo do aparelho/versão do Android, configuração de rede (RPC padrão ou personalizado) e passos mínimos para reprodução ou prova de conceito (PoC).
- Escopo coberto: aplicativo Android (`:app`), módulos `:core:*`, `:custody:*`, `:data:*`, ponte nativa Rust (`native/privacy-ring`), workflows de CI e scripts de verificação em `tools/`. Fora de escopo: indisponibilidade de RPCs públicos de terceiros, engenharia social fora do app e aparelhos previamente comprometidos com root/Xposed/Frida ativo.
- Expectativa operacional honesta: o projeto é mantido de forma independente por um único mantenedor voluntário (**Zhar**), sem equipe de plantão 24/7, SLA comercial ou programa pago de *bug bounty*. Relatos críticos de perda ou bloqueio de fundos recebem prioridade máxima de triagem assim que recebidos; a divulgação pública coordenada ocorre preferencialmente após a publicação de uma Release corretiva assinada.

## Versões com suporte, chave de assinatura e continuidade operacional
- Apenas a Release mais recente publicada neste repositório (`releases/latest`) recebe suporte ativo, verificada pelo **SHA-256 do APK** (`LockWallet.apk.sha256`) e pelo **digest SHA-256 fixo do certificado de assinatura**:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- **Chave RSA-4096 PKCS12 offline persistente:** a chave privada permanece **estritamente offline** sob posse exclusiva do mantenedor — nunca entra no repositório Git, em artefatos de CI nem em Secrets do GitHub Actions. Manter a mesma chave offline permite atualizações seguras *in-place* via `AppUpdater`, que exige correspondência em tempo constante desse certificado único (`hasMultipleSigners() == false`) antes de instalar qualquer pacote.
- **Risco de mantenedor único e plano de contingência:** como não há custódia compartilhada da chave de assinatura, eventual perda irreversível do arquivo mestre offline impediria atualizações *in-place* futuras (já que o Android e o `AppUpdater` recusariam uma nova chave). Os fundos do usuário **nunca ficam presos** ao APK assinado: toda carteira usa padrões abertos (frase BIP-39 inglesa de 12/24 palavras com SLIP-0010 `m/44'/501'/n'/0'`, chave Ed25519 ou pacote `.lwrp` v1 documentado). Em caso de rotação emergencial de chave, um aviso assinado no repositório orientará o usuário a validar seu backup BIP-39/`.lwrp` antes de desinstalar a versão antiga e instalar a nova linha de assinatura.

## Garantias do desenho (resumo)
- **Sem backend, sem telemetria, sem analytics.** O app fala apenas via HTTPS com RPCs da Solana Mainnet (conferidos pelo
  *genesis hash*), cotações públicas do SOL (Coinbase/Kraken), Releases oficiais do GitHub (no atualizador opcional) e,
  opcionalmente, um endpoint Helius dedicado configurado pelo usuário para o saldo confidencial.
  Exceção iniciada pelo usuário: os botões "Ver no explorador" abrem `https://explorer.solana.com` no navegador
  do sistema, expondo o endereço ou a assinatura consultados ao explorador (e ao navegador) — nunca de forma
  automática; a URL é restrita a esse host pelo próprio app.
- **Proteção contra DNS rebinding e SSRF em RPC personalizado (`R2`):** `HttpsRpcTransport` resolve todos os registros A/AAAA, rejeita o endpoint se qualquer IP resolvido cair em faixas privadas, loopback, link-local, CGNAT, ULA, multicast, documentação, IPv4-mapped ou NAT64, e abre a conexão HTTP/1.1 + TLS diretamente via `PinnedIpSslSocketFactory` sobre a lista ordenada de IPs públicos aprovados (com *failover* sem nova resolução DNS implícita), exigindo `HTTPS` endpoint identification, `SNIHostName` e `HostnameVerifier` em todas as sobrecargas de `SSLSocketFactory`. Leituras críticas de saldo e contas cruzam dois RPCs independentes (`balanceVerified` / `accountVerified`) quando o secundário está disponível; se ele estiver indisponível ou suprimido (primário customizado no mesmo domínio do secundário), a leitura degrada para um único RPC e a tela de revisão mostra um aviso — o envio prossegue. Demais leituras (validadores, histórico, taxas) usam o primário com reserva, sem comparação.
- **Sem assinatura às cegas (`R4`).** Envio tradicional, Envio Relâmpago e stake passam pelo analisador com allowlist fechada e classificação booleana explícita (`Finding.blocking`); programas fora dela são recusados. Em todos os fluxos, o hash SHA-256 revisado é exatamente o hash assinado na camada de custódia e a simulação prévia é obrigatória.
- **Diário à prova de janela de validade hostil (`V-06` LVBI, red team 5.6.0):** a janela reportada por
  `getLatestBlockhash` é limitada à altura real do bloco + 500 blocos no ato da preparação (envio tradicional e operação
  confidencial V1), impedindo que um endpoint hostil ou defeituoso cunhe um registro de diário imortal; registros legados
  com janela implausível decidem a vida pelo próprio blockhash — retransmitem os mesmos bytes assinados enquanto o
  primário o aceita e só se aposentam em `EXPIRED` quando **dois endpoints independentes** com gênese verificada o
  declaram morto, com busca de histórico sem inclusão em ambos (dupla evidência E-41; `blockhashInvalidEverywhere`).
- **Bloqueio indeclinável (`V-05` EXTU e `V-14` ARPS, red team 5.6.0):** nenhum fluxo de tela de sistema
  (seletor de documentos, diálogo de permissão, instalador do SO) pode desligar o bloqueio da carteira: a flag
  `externalPicker` é sempre derrubada em `onResume` e o travamento por inatividade deixa de honrá-la após minutos
  contínuos em primeiro plano; um prompt biométrico órfão (callback nunca entregue por bug de ROM) trava o cofre
  após 60 s fora de tela, e um êxito biométrico tardio não restaura a sessão.
- **Agenda de contatos como proteção de envio (`V-02` CTSW, red team 5.6.0):** criar, renomear ou excluir contatos
  exige o PIN (a sessão de visualização por biometria nunca autoriza); um contato criado ou renomeado nas últimas 24 h
  do relógio duplo da rede é tratado como destino novo (reconhecimento + cauda de 4 caracteres na revisão, com falha
  fechada quando não há horário verificado); os chips de contato mostram sempre nome + endereço abreviado.
- **Retirada confidencial com as mesmas defesas de destino (`V-17` WDLQ, red team 5.6.0):** o `withdraw_sol` do
  Default Ring aplica aviso de endereço parecido, reconhecimento de destino novo e cauda digitada exatamente como o
  envio normal, e o botão de autorização só habilita após a conferência.
- **Stake à prova de seed on-curve (`V-07` STKC, red team 5.6.0):** `nextStakeSeed` filtra candidatos por
  `Ed25519Curve.isOnCurve` (o mesmo teste de descompressão que o runtime da Solana aplica), garantindo que a criação de
  conta de stake e o destino de split sempre caiam em um índice derivável; a descoberta de contas continua varrendo as
  16 seeds e o scan de withdrawer, então contas existentes nunca são escondidas.
- **Atualizador interno sem TOFU (`AppUpdater` + `UpdateStatusReceiver`, `R1`/`R7`/`UPD-SIG`):** além de comparar em tempo constante com o certificado da instalação atual, `verifyDownloadedApk` exige o digest oficial compilado `OFFICIAL_SIGNING_CERT_SHA256` (`1705dd89...`), usa *streaming* direto para `PackageInstaller.Session` e roteia callbacks apenas para o `UpdateStatusReceiver` não exportado. A instalação sempre passa pela confirmação do próprio Android (L-58: `USER_ACTION_NOT_REQUIRED` não é solicitado).
- **Diário e parser à prova de rollback e *slow-drip* (`RT-N02..N08`, red team 5.8.0):** `TxJournal` grava o formato `LWTXJ2` com época monotônica autenticada por HMAC e marca d'água `.epoch` anti-rollback; `TxCoordinator` limita retransmissões em `MAX_REBROADCASTS = 45`; `HttpsRpcTransport` impõe deadline total por chamada e alocação incremental em `readFixedBody`.
- **Higiene de sessão, custódia e Bidi (`PHRS-IDLE`, `IDLE-SYN`, `CLPR`, `CLIP-BIDI`, `RAC-SEAL`, `LKA-01`):** telas de frase possuem teto de 10 minutos em primeiro plano; apenas toques físicos (`deviceId > 0`) não obscurecidos renovam a inatividade; nomes de contatos/endereços removem controles Bidi (`Cf`); e `LocalSecureProvider` serializa operações do cofre sob `vaultLock`.
- **Segredos nunca saem do aparelho** nem aparecem em logs ou estado persistente de UI. Nenhum `Log`, `println` ou
  `printStackTrace` no código de produção (`verifyForbiddenApis`; R8 remove `android.util.Log` de dependências no release).
- **Janela protegida:** `FLAG_SECURE`, `filterTouchesWhenObscured`, `HIDE_OVERLAY_WINDOWS`; toques sob sobreposição parcial
  descartados nas telas sensíveis; janela marcada como dado sensível para acessibilidade (Android 14+); `allowBackup=false`,
  regras de extração vazias e zero tráfego em texto claro.
- **Custódia local:** semente cifrada (`Argon2id` 64 MiB + `AES-256-GCM`) encapsulada por KEK não exportável do Android
  Keystore (TEE / StrongBox); o envelope é o LWLE v2, com custo do KDF autenticado
  e chave de PIN por arquivo via HKDF (ADR 0024), e as proteções de envio ficam seladas por chave do Keystore (ADR 0025); PIN com atraso progressivo autenticado por HMAC que **nunca apaga** a carteira; alias do Keystore
  jamais recriado silenciosamente.
- **Papéis estritos da biometria (`BIOMETRIC_STRONG` + `CryptoObject`):**
  1. **Desbloqueio de visualização (`BioVault`, opcional):** libera apenas leitura por `1/4/24/72 h` (padrão `24 h`); exige PIN
     após reboot, erro ou “Bloquear agora” (que desativa imediatamente o desbloqueio biométrico em modo *fail-closed*). Nunca
     autoriza envio tradicional, stake, saldo confidencial nem exportação.
  2. **2FA administrativo do Envio Relâmpago:** abrir `Ajustes → Envio Relâmpago` ou cadastrar endereços confiáveis exige
     **PIN + biometria forte**.
  3. **Confirmação contextual por transferência no Envio Relâmpago:** autoriza envios rápidos **exclusivamente** para endereços
     já aprovados em `lightning-policy.json` (protegido por HMAC `LWLP1` no Keystore e intervalo mínimo de 1 h em relógio
     duplo), exibindo valor exato, apelido e endereço completo de 44 caracteres no `BiometricPrompt` e revalidando destino na
     camada de custódia (`signLightningApproved`). Sem biometria utilizável, o Envio Relâmpago exige PIN por envio e impõe
     teto rígido de `0,5 SOL`.
  4. **Demais assinaturas são exclusivamente por PIN:** envio tradicional, tokens SPL/Token-2022, stake nativo, operações do
     Saldo Confidencial, afrouxamento de políticas e exportação de frase/backup exigem sempre o PIN do cofre.
- **Separação de domínios de política e relógio duplo anti-coerção:**
  - A lista `Contatos` (`SendPolicy`, espera de 24 h no modo “Somente contatos”) e a lista confiável do `Envio Relâmpago`
    (`LightningPolicy`, espera de 1 h com PIN + biometria) são domínios independentes; porém, o **limite diário móvel de 24 h
    (`dailyLimitLamports`)** é compartilhado por todos os fluxos de saída e revalidado imediatamente antes da assinatura sob
    exclusão mútua (`spendMutex`).
  - O horário da rede (`networkTimeMs`) exige resposta concordante (divergência máxima de `600 s`) de **dois endpoints RPC em
    domínios independentes**, retornando `min(primário, secundário)` e falhando fechado se qualquer um falhar. Nenhum caminho de
    política consulta `System.currentTimeMillis()` (`R5`): gastos confirmados sem relógio de rede disponível são gravados em
    `sp.unanchored` e ancorados no primeiro `settle` com horário validado.
- **Saldo confidencial (Default Ring — V1, `R3`):**
  - Identidades confidenciais (`ShieldedAddress`) são validadas e fixadas pelos **97 bytes canônicos completos** em Base58
    (`curve_tag || signing_pk || nullifier_pk || viewing_pk`), impedindo falsificação por chave pública Solana de 32 bytes
    embutida (`SendPolicy.checkShielded`).
  - `TxCoordinator.preparePrivacyV1` exige simulação e verificação de variação máxima de saldo público em **dois RPCs
    independentes**; a ponte nativa Rust valida localmente a prova Groth16, decodifica canonicamente a instrução V1 com os
    deserializadores oficiais do SDK (`DepositIxData::deserialize` / `TransactIxData::deserialize`), confere a testemunha
    criptográfica pré-prova (`SppProofInputs`: `private_tx_hash`, `tx_viewing_pk`, `salt`, `nullifiers`, `outputs`, `owner_tag`) e
    valida posições exatas de contas e `settlement_accounts` antes do consumo único em `verify_and_consume`.
  - Retiradas públicas para endereços de terceiros exibem alerta explícito de correlação on-chain de valor e tempo.
- **Atualizador interno (`AppUpdater` + `UpdateStatusReceiver`, `R1`/`R7`):** consulta apenas hosts HTTPS fixados do GitHub,
  rejeita APKs com múltiplos signatários, valida SHA-256 em *streaming* diretamente na escrita de `PackageInstaller.Session`
  (zero janela TOCTOU em disco), fixa o certificado oficial em tempo constante e entrega callbacks
  exclusivamente ao `UpdateStatusReceiver` privado (`android:exported="false"`, construído com `applicationContext`), exigindo
  token aleatório de 128 bits da sessão ativa e sanitização `MATCH_SYSTEM_ONLY` de qualquer `EXTRA_INTENT` de confirmação.
- **Internacionalização segura:** 10 idiomas (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`)
  com detecção automática via `LocaleList` do Android (sem GPS, IP ou operadora), suporte RTL completo com proteção LTR em
  endereços/hashes/PIN/frase e frase BIP-39 mantida invariavelmente na wordlist canônica inglesa de 2.048 palavras.

## Cadeia de fornecimento e release
- Versões exatas em `gradle/libs.versions.toml`; hashes SHA-256 verificados (`gradle/verification-metadata.xml`).
- Os workflows `.github/workflows/ci.yml` e `.github/workflows/verification-campaign.yml` compilam, testam e inspecionam o APK
  *unsigned* sem armazenar chaves privadas ou Secrets. A assinatura final é executada offline pelo mantenedor.

## Limites conhecidos
- Reversão de arquivos locais por quem tem root e restaura um snapshot completo do armazenamento do app continua possível
  sem um contador monotônico de hardware; a memória do Argon2id da biblioteca criptográfica não é zerável pelo aplicativo.
- Sem auditoria externa contratada e sem execução automatizada em hardware StrongBox físico no CI.
- Aparelho com root ou sistema operacional comprometido pode observar a tela ou interagir com a UI; sinais da Central de
  Segurança são heurísticos e informativos.
- Servidores RPC em conluio podem omitir transações ou simular estados incorretos, embora nunca possam assinar mensagens; no
  Saldo Confidencial, o provedor Helius enxerga metadados de rede (IP, horário e contas públicas de entrada/saída).

## Verificação do release
- Confira sempre o **SHA-256 do APK** (`LockWallet.apk.sha256`) e o **SHA-256 do certificado**
  (`1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`) publicados na Release oficial e no `README.md`.
