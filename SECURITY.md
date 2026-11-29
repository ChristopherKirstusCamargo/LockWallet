# Política de segurança

Lock Wallet é uma carteira Solana de autocustódia para a rede principal (Mainnet, dinheiro real). As revisões de segurança
combinam auditorias internas (`docs/RELATORIO-SEGURANCA.md`, `docs/REVISAO-SEGURANCA.md`), análise adversária automatizada
assistida por IA e suítes determinísticas de verificação em CI. **Não houve auditoria externa independente contratada por firma
terceirizada**, e os testes automatizados rodam em JVM, Robolectric e Rust host (sem hardware StrongBox/TEE físico em CI).
Comece sempre com valores pequenos.

## Como relatar
- Relate vulnerabilidades **em privado**, pelo recurso “Report a vulnerability” (aba *Security*) do repositório no
  GitHub. Não abra issue pública com detalhes exploráveis.
- Inclua o SHA-256 do APK, aparelho/Android e passos para reproduzir.
- Escopo: app Android, `:core:*`, `:custody:*`, `:data:*`, `native/privacy-ring`, ferramentas de build e scripts em `tools/`.
- Não há prazo de resposta garantido.

## Versões com suporte e chave de assinatura
- Apenas a Release mais recente publicada neste repositório (`releases/latest`) recebe suporte, verificada pelo **SHA-256 do APK**
  (`LockWallet.apk.sha256`) e pelo **digest SHA-256 fixo do certificado de assinatura**:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- **Chave RSA-4096 PKCS12 offline persistente:** a chave privada de assinatura permanece **estritamente offline** sob posse
  exclusiva do mantenedor — nunca entra no repositório Git, em artefatos de CI nem em Secrets do GitHub Actions. Manter a
  mesma chave offline permite atualizações seguras no lugar (*in-place*) via `AppUpdater`, que exige correspondência em tempo
  constante desse certificado único (`hasMultipleSigners() == false`) antes de instalar qualquer pacote.

## Garantias do desenho (resumo)
- **Sem backend, sem telemetria, sem analytics.** O app fala apenas via HTTPS com RPCs da Solana Mainnet (conferidos pelo
  *genesis hash*), cotações públicas do SOL (Coinbase/Kraken), Releases oficiais do GitHub (no atualizador opcional) e,
  opcionalmente, um endpoint Helius dedicado configurado pelo usuário para o saldo confidencial.
- **Proteção contra DNS rebinding e SSRF em RPC personalizado:** `HttpsRpcTransport` resolve e valida todos os endereços IP
  contra faixas privadas, loopback, link-local, CGNAT, ULA, IPv4-mapped e NAT64, fixando o IP público validado diretamente no
  socket TCP (`PinnedIpSslSocketFactory`) enquanto preserva SNI e verificação X.509 estrita do hostname TLS. Leituras críticas
  de saldo e contas cruzam dois RPCs independentes (`balanceVerified` / `accountVerified`), alertando caso apenas uma fonte
  esteja disponível e bloqueando divergências ativas.
- **Sem assinatura às cegas.** Envio tradicional, Envio Relâmpago e stake passam pelo analisador com allowlist fechada;
  programas fora dela são recusados. Em todos os fluxos, o hash SHA-256 revisado é exatamente o hash assinado na camada de
  custódia e a simulação prévia é obrigatória.
- **Segredos nunca saem do aparelho** nem aparecem em logs ou estado persistente de UI. Nenhum `Log`, `println` ou
  `printStackTrace` no código de produção (`verifyForbiddenApis`; R8 remove `android.util.Log` de dependências no release).
- **Janela protegida:** `FLAG_SECURE`, `filterTouchesWhenObscured`, `HIDE_OVERLAY_WINDOWS`; toques sob sobreposição parcial
  descartados nas telas sensíveis; janela marcada como dado sensível para acessibilidade (Android 14+); `allowBackup=false`,
  regras de extração vazias e zero tráfego em texto claro.
- **Custódia local:** semente cifrada (`Argon2id` 64 MiB + `AES-256-GCM`) encapsulada por KEK não exportável do Android
  Keystore (TEE / StrongBox); PIN com atraso progressivo autenticado por HMAC que **nunca apaga** a carteira; alias do Keystore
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
    domínios independentes**, retornando `min(primário, secundário)` e falhando fechado se qualquer um falhar.
- **Saldo confidencial (Default Ring — V1):**
  - Identidades confidenciais (`ShieldedAddress`) são validadas e fixadas pelos **97 bytes canônicos completos** em Base58
    (`curve_tag || signing_pk || nullifier_pk || viewing_pk`), impedindo falsificação por chave pública Solana de 32 bytes
    embutida (`SendPolicy.checkShielded`).
  - `TxCoordinator.preparePrivacyV1` exige simulação e verificação de variação máxima de saldo público em **dois RPCs
    independentes**; a ponte nativa Rust valida localmente a prova Groth16 e a semântica da mensagem V1 (programa autorizado,
    único signatário igual à carteira, teto de taxa de prioridade, árvore Merkle e conta de destino).
  - Retiradas públicas para endereços de terceiros exibem alerta explícito de correlação on-chain de valor e tempo.
- **Atualizador interno (`AppUpdater`):** consulta apenas hosts HTTPS fixados do GitHub, rejeita APKs com múltiplos
  signatários, faz hash SHA-256 em *streaming* diretamente na escrita de `PackageInstaller.Session` (zero janela TOCTOU em
  disco), fixa o certificado oficial em tempo constante e usa `PendingIntent` explícito restrito ao próprio pacote.
- **Internacionalização segura:** 10 idiomas (`en`, `zh-Hans`, `hi-IN`, `es`, `ar`, `fr`, `bn-BD`, `pt-BR`, `id-ID`, `ur-PK`)
  com detecção automática via `LocaleList` do Android (sem GPS, IP ou operadora), suporte RTL completo com proteção LTR em
  endereços/hashes/PIN/frase e frase BIP-39 mantida invariavelmente na wordlist canônica inglesa de 2.048 palavras.

## Cadeia de fornecimento e release
- Versões exatas em `gradle/libs.versions.toml`; hashes SHA-256 verificados (`gradle/verification-metadata.xml`).
- Os workflows `.github/workflows/ci.yml` e `.github/workflows/verification-campaign.yml` compilam, testam e inspecionam o APK
  *unsigned* sem armazenar chaves privadas ou Secrets. A assinatura final é executada offline pelo mantenedor.

## Limites conhecidos
- Sem auditoria externa contratada e sem execução automatizada em hardware StrongBox físico no CI.
- Aparelho com root ou sistema operacional comprometido pode observar a tela ou interagir com a UI; sinais da Central de
  Segurança são heurísticos e informativos.
- Servidores RPC em conluio podem omitir transações ou simular estados incorretos, embora nunca possam assinar mensagens; no
  Saldo Confidencial, o provedor Helius enxerga metadados de rede (IP, horário e contas públicas de entrada/saída).

## Verificação do release
- Confira sempre o **SHA-256 do APK** (`LockWallet.apk.sha256`) e o **SHA-256 do certificado**
  (`1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`) publicados na Release oficial e no `README.md`.
