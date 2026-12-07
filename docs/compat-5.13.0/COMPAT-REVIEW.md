# Revisão de compatibilidade dos patches (fixers) — v5.13.0

> Registro de trabalho da remediação v5.13.0. 4ª varredura (2026-12-06): 13 patches revisados — 12 APROVADOS e 1 APROVADO COM RESSALVAS (m43). Os 17 restantes (h01, h02, h03, h08, m15, m16, m20, m30, m33, t1–t8) NÃO foram revisados aqui; a revisão deles está pendente antes do merge.


Atualizado conforme os patches chegam em
`~/workspace/lockwallet-shots/remediacao-5.13.0/work/*/fix.patch`.
Critério: `COMPAT.md` (regras R1–R15). Veredito por patch: **APROVADO**
(sem impacto de compatibilidade), **APROVADO COM RESSALVAS** (impacto contido,
com condição) ou **BLOQUEADO** (quebra regra de compatibilidade — devolver ao fixer).

Última atualização: 2026-12-06 (quarta varredura — 13 patches).

## Patches revisados

### h07 — Envio Relâmpago com verificação dual-RPC — APROVADO

- Arquivos: `app/.../ChainModel.kt` (`sendLightningSol` passa a usar
  `balanceVerified`/`accountVerified`; sem cross-check do destino ⇒
  `LIGHTNING_DEST_UNVERIFIED` e envio recusado), `AppController.kt`,
  `ui/Onboarding.kt`, `ui/Strings.kt`, `LightningPolicyAndFlowTest.kt`.
- Impacto em formatos persistidos: **nenhum**. Só leituras de rede e gates em
  memória; journal, política `LWLP1` e envelopes não mudam. O novo fail-closed
  (recusar quando o destino não pode ser verificado em 2 RPCs) é estritamente
  mais seguro e não altera nenhum dado persistido. Regras R10/R13 respeitadas.

### h04 — Watchdog do `externalPicker` — APROVADO

- Arquivos: `app/.../AppController.kt` (watchdog `Job` + lock em `onResume` com flag
  stale), `LifecycleWatchdogRegressionTest.kt` (4 testes novos).
- Impacto em formatos persistidos: **nenhum**. Só lógica de sessão em memória
  (`externalPickerFlag`, `lockNow()`). Nenhum arquivo, alias Keystore ou formato
  é criado/alterado/removido. O `lockNow()` já limpava `pendingExport`; o patch
  só faz o lock acontecer também fora do foreground. Regras R1–R15 não afetadas.
- Observação: o watchdog não dispara `lockNow()` quando ainda não há cofre
  (preserva o draft de restore em onboarding) — comportamento correto para
  compatibilidade do fluxo de restore.

### h05 — Idle lock configurado nas telas de frase — APROVADO

- Arquivos: `app/.../AppController.kt` (`checkIdle`: limite efetivo =
  `min(idleLockMinutes, PHRASE_MAX_IDLE_MS)`, sem renovação pelo poll),
  `PhraseIdleLockH05Test.kt` (novo).
- Impacto em formatos persistidos: **nenhum**. Só o temporizador de bloqueio em
  memória; `idleLockMinutes` já era persistido em `Prefs` e não muda de chave,
  tipo ou semântica de leitura. Regras R1–R15 não afetadas.

### h06 — Saque confidencial entra no limite diário — APROVADO

- Arquivos: `app/.../ChainModel.kt` (`privacyCounts`/`privacyReturnAddress`,
  `isNewDestination`), `H06WithdrawalDailyLimitTest.kt` (novo).
- Impacto em formatos persistidos: **nenhum formato muda**. A isenção passa de
  "toda carteira do app" para "só o endereço da carteira ativa"; `SendPolicy`
  (limite/allowlist) e `Prefs.recipients` mantêm formato. Efeito comportamental:
  saques para outras carteiras próprias passam a ser **contabilizados** no
  `sp.spent` — o histórico de gastos já registrado não é reescrito nem
  reinterpretado, só os próximos saques passam a contar. Compatível com R10/R11.
- Nota: o patch não altera `deposit_sol` (continua isento por desenho) nem o
  fluxo de importação (continua exigindo PIN) — coerente com a auditoria.

### h09 — Erro de RPC não ecoado verbatim na UI — APROVADO

- Arquivos: `data/rpc/Rpc.kt` (`RpcException.serverSupplied` + `sanitizeServerText`),
  `app/ui/Strings.kt` (`S.rpc` mapeia código numérico para texto fixo),
  `RpcServerErrorTest.kt`, `RpcStringsTest.kt` (novos).
- Impacto em formatos persistidos: **nenhum formato muda**. `RpcException` é
  em memória; o journal (`TxRecord.detail`, M-48) continua com o mesmo esquema
  JSON — o `detail` persistido passa a conter a mensagem **sanitizada** (sem
  controles/bidi), o que é estritamente melhor e continua legível pelas versões
  antigas do leitor de journal. Regras R10/R13 respeitadas (nenhum MAC removido,
  nenhuma validação afrouxada).
- Ressalva (não bloqueio): o `detail` antigo já persistido com texto hostil
  continua no journal até expirar (300 registros) — M-48 em si não foi o alvo
  deste patch; se um fixer futuro sanitizar o `detail` na leitura, deve manter o
  esquema.

### h10 — ADR 0026 / reabertura formal do portão Mainnet — APROVADO

- Arquivos: `build.gradle.kts` (só comentário da regra `TEST_CLUSTER`, regex
  inalterada), `docs/adr/0026-reabertura-formal-mainnet.md` (novo),
  `docs/adr/README.md`, `docs/scope-debate.md`, `docs/threat-model.md` (T-58).
- Impacto em formatos persistidos: **nenhum**. Nenhum byte de LWLE, LWRP, LWREG,
  BioVault, journal, política, limitador ou KEK é tocado; nenhuma regra R1–R15 é
  afetada. A regra de CI continua impondo Mainnet-only; só a documentação muda.
- Observações (não são bloqueios de compatibilidade):
  - O ADR 0026 registra que a ratificação explícita do proprietário está
    **pendente de confirmação** — item de governança, não de formato. Até a
    confirmação, o ADR vale como registro formal da decisão (conforme o próprio
    texto). Recomenda-se anotar a confirmação com data quando ocorrer.
  - O ADR interpreta "após auditoria" (ADR 0005) como "após auditoria interna
    agressiva + remediação dos achados altos", desvio deliberado e registrado.
    Nenhum efeito sobre dados de usuário.

### m14 — Teto de 0,5 SOL por transferência Lightning em ambos os modos — APROVADO

- Arquivos: `app/.../ChainModel.kt` (teto aplicado no prepare e re-checado sob
  `spendMutex`, sem `pinOnlyMode`), `app/.../policy/LightningPolicy.kt`
  (constante renomeada `PIN_ONLY_MAX_LAMPORTS` → `MAX_LAMPORTS_PER_TRANSFER`,
  **mesmo valor** 500_000_000L), `custody/.../LocalSecureProvider.kt`
  (`UnlockedWallet.BIOMETRIC_LIGHTNING_MAX_LAMPORTS = 500_000_000L`, teto
  imposto dentro da custódia para sessões biométricas mesmo com
  `maxLamports = null`), `LightningCustodyTest.kt`, `LightningPolicyAndFlowTest.kt`.
- Impacto em formatos persistidos: **nenhum**. A renomeação é só de símbolo
  (verificado: todas as ocorrências de `PIN_ONLY_MAX_LAMPORTS` nos patches são
  linhas removidas; nenhum outro patch referencia o nome antigo). O arquivo
  `lightning-policy.json` (`LWLP1`) não muda de formato; o teto é valor
  constante, não campo persistido. Regras R10/R13 respeitadas — nenhum MAC,
  KDF ou validação foi afrouxado; o backstop na custódia só restringe.

### m22 — Review exibe o intento, não os bytes (reconciliação intento↔ops) — APROVADO

- Arquivos: `data/rpc/IntentReconciliation.kt` (novo: `reconcileIntentWithOps`),
  `data/rpc/TxCoordinator.kt` (mismatch ⇒ não-assinável no `prepare`),
  `app/.../ChainModel.kt` (re-checagem antes do prompt de PIN e antes de
  assinar), `ui/Send.kt`, `ui/TxText.kt`, testes.
- Impacto em formatos persistidos: **nenhum**. Reconciliação em memória entre
  `TxIntent` e ops decodificados; nenhum campo novo no journal, nenhuma
  mudança de esquema de `TxRecord`, nenhum formato de envelope/política tocado.
  Regras R10/R14 respeitadas.

### m12 — Envio Relâmpago aborta se o cofre travar no meio do prepare — APROVADO

- Arquivos: `app/.../AppController.kt` (exposição somente-leitura de
  `lifecycleEpochSnapshot` + guarda `locked` em `authorizeLightningSendInOp`),
  `app/.../ChainModel.kt` (checagem de época antes/depois das suspensões em
  `sendLightningSol`, com cancelamento do prepare), `LightningPolicyAndFlowTest.kt`
  (2 testes novos).
- Impacto em formatos persistidos: **nenhum**. Só controle de fluxo em memória;
  `lightning-policy.json` (`LWLP1`), journal e envelopes não são tocados. O
  comportamento novo (abortar em vez de autorizar) só **reduz** escritas de
  estado preparado — não cria formato novo. Regras R10/R14 respeitadas.

### m24 — Envio Relâmpago ganha tela de Review — APROVADO
- Arquivos: `app/.../ChainModel.kt` (fluxo de Review Lightning, re-revisão em
  blockhash expirado/mudança de política), `ui/Lightning.kt`, `ui/App.kt`,
  `ui/Send.kt`, `MainActivity.kt`, testes.
- Impacto em formatos persistidos: **nenhum**. Só UI e fluxo em memória; nenhum
  campo novo persistido, nenhum formato de journal/política/envelope tocado.
  Regras R10/R14 respeitadas.

### m34 — Vínculo tag↔asset↔versionCode no AppUpdater — APROVADO

- Arquivos: `app/.../update/AppUpdater.kt` (`parseDottedVersion`,
  `validateKnownRelease`, `expectedAssetUrl`, checagem de `draft`/`prerelease`,
  `expectedVersionName` na verificação do APK), `AppUpdaterM34Test.kt` (novo).
- Impacto em formatos persistidos: **nenhum**. O campo novo `versionName` em
  `ApkArchiveInfo` é em memória (não persistido); nenhum arquivo de usuário,
  preferência ou estado de update muda de formato. A única mudança de
  comportamento é recusar ofertas de update não comprovadamente mais novas —
  o que **protege** o rollback (um APK antigo não é mais oferecido como novo).
  Regras R1–R15 não afetadas.

### m47 — "Colar" em Enviar só exibe endereço Solana válido — APROVADO

- Arquivos: `app/ui/Send.kt` (`validPastedAddress` + rota via `pasteSecret`),
  `PasteAddressTest.kt` (novo).
- Impacto em formatos persistidos: **nenhum**. Só validação do conteúdo colado
  antes de exibir no campo; nenhum dado é persistido de forma diferente. O
  clipboard passa a ser limpo via `pasteSecret` em todos os casos (melhoria,
  sem mudança de formato).

### m43 — API key Helius selada (endpoints RPC no SealedRecords) — APROVADO COM RESSALVAS

- Arquivos: `app/.../Prefs.kt` (`rpc.primary` e `rpc.spr` passam a
  `sealedPut`/`sealedGet`, ADR 0025), `data/rpc/Network.kt` (`toString()` com
  query redactada), `ui/Settings.kt` (aviso de selagem), `docs/adr/0025-*`
  (atualizado), `SealedPrefsTest.kt`, `EndpointDisplayTest.kt`, `NetworkTest.kt`.
- Impacto em formatos persistidos: **migração com compatibilidade preservada**.
  Valores legados em claro (`rpc.primary`/`rpc.spr` em `ui.xml`) continuam
  sendo lidos e são selados na primeira inicialização (teste
  `legacyPlaintextRpcEndpointsWithApiKeyAreSealedOnFirstStartAndStillWork`);
  novos valores já nascem selados. Nenhuma chave/tipo de pref é removido sem
  leitor legado; o fallback para o endpoint default em valor danificado/forjado
  (sentinela `\u0000`) é fail-closed. Regras R11 (prefs) e R14 respeitadas.
- Ressalva (não bloqueio): o selamento herda o trade-off já documentado do
  ADR 0025 (L-03/L-08) — se a chave AppData for perdida, os endpoints selados
  ficam ilegíveis e o app volta ao endpoint default; o usuário precisa
  reconfigurar o endpoint customizado em Settings. Isso é fail-closed e o app
  continua funcionando; não há perda de fundos nem de cofre. Registrar como
  risco residual conhecido, não como quebra de compatibilidade.

## Patches ainda não entregues (verificado em 2026-12-06, quarta varredura)

Nenhum `fix.patch` presente nos diretórios abaixo. Serão revisados quando chegarem:

- h01, h02, h03, h08
- m15, m16, m20, m30, m33
- t1–t8, tst1–tst3

## Pontos de atenção por patch esperado (para a próxima revisão)

- **h01 / h02** (cofre `PIN_ONLY`, rotação KEK): maior risco de compatibilidade
  da remediação. Verificar R1, R6 e R2 — qualquer mudança de `authMode` ou
  `kek_gen` precisa de migração desenhada com rollback; parser que aceite dois
  `kek_gen` durante a transição; nunca reescrever header in place.
- **h03** (chaves HMAC sem auth): se o fix tocar a criação das chaves MAC
  (limitador/BioVault/journal/política), verificar que as chaves antigas
  continuam válidas ou que há migração — apagar/recriar chave MAC invalida
  todo o estado autenticado por ela (R10/R11).
- **h08** (defesas de destino novo no Relâmpago): verificar R10 — sem mudança
  no formato da política `LWLP1` nem no journal.
- **m15 / m16** (limites, journal): verificar R10 e R14 — ordem
  journal→broadcast→registro, epoch monotônico, política `LWLP1` intacta.
- **m20** (TOCTOU na custódia): verificar se há novo estado persistido de
  prepare; se sim, exigir R14.
- **m30** (passphrase BIP-39): verificar R8 — restore sem passphrase deve dar o
  endereço idêntico ao da 5.12.0 (CT-11).
- **m33** (AppUpdater, canal confiado): sem formato persistido de usuário;
  verificar apenas que nenhum novo campo de versão quebre a leitura de release
  antiga; atenção a qualquer pinning novo que possa recusar o APK 5.12.0.
- **t1–t8 / tst1–tst3**: aguardar conteúdo.
