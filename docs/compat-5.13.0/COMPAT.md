# Compatibilidade / Migração — LockWallet v5.13.0

> Registro de trabalho da remediação v5.13.0 (não é documentação de usuário). Base v5.12.0; regras R1–R15 e plano de testes CT-01–CT-16 (não executado — sem Java na VM de integração; CI é o gate). A revisão de compatibilidade cobre 13 patches (4ª varredura); h01, h02, h03, h08, m15, m16, m20, m30, m33, t1–t8 aguardam revisão antes do merge (ver COMPAT-REVIEW.md).


**Base:** repo original somente-leitura `~/workspace/lockwallet-shots/repo`, HEAD `8819a79`
(v5.12.0), auditado em `~/workspace/lockwallet-shots/audit-5.12.0/FINDINGS.md`.
**Âmbito deste documento:** formatos persistidos que qualquer correção da remediação
pode afetar, regras de compatibilidade que os agentes de correção devem respeitar e
plano de testes de compatibilidade. Este agente **não** produz `fix.patch` de produção.

**Ambiente de verificação:** esta VM **não tem Java** (`java -version` → `command not
found`, verificado em 2026-12-06). Nenhum teste foi compilado ou executado aqui; os
casos do plano de testes (§4) são especificações para os agentes fixers e para o CI,
com fixtures construíveis pelos testes JVM existentes do repo.

---

## 1. Formatos persistidos — mapa completo

Todos os arquivos vivem em armazenamento app-privado `noBackupFilesDir` (diretório do
cofre) ou no `noBackupFilesDir` raiz (journal/política). Caminhos relativos ao diretório
do cofre salvo indicado em `LocalSecureProvider.kt:338-367`, salvo indicação contrária.

### 1.1 Envelopes LWLE — `envelopes/<walletIdHex>.lwle`

Despacho de versão em `StoredEnvelope.EnvelopeCodec.parse`: byte `[4]` = `0x01` → v1,
`0x02` → v2; qualquer outra versão ⇒ `UNSUPPORTED_VERSION` e o arquivo **não é
reescrito** (sem downgrade rewrite). Magic comum `"LWLE"` (`4C 57 4C 45`), big-endian,
sem campos opcionais, tamanho exato validado.

| Campo | LWLE v1 (`LocalEnvelope.kt`) | LWLE v2 (`LocalEnvelopeV2.kt`) |
|---|---|---|
| Header | 114 bytes, bytes `[0,114)` = AAD | 137 bytes, bytes `[0,137)` = AAD |
| Tamanho total | `material_length + 236` | `material_length + 259` |
| `version` / `suite` / `schema` | `0x01 / 0x01 / 0x01` | `0x02 / 0x01 / 0x02` |
| KDF | byte `[77]`: `0x01` = OWASP_V1 `(19456,2,1)`, `0x02` = STRONG_V2 `(65536,3,1)` | bytes `[77..83]`: id `0x01` (Argon2id v1.3) + `m` u32 + `t` u8 + `p` u8, limitados por `Argon2Params.isAcceptable` (teto anti-DoS) |
| `pinSalt` | 16 B, bytes `[78,94)` | 16 B, bytes `[84,100)` |
| `wrapSalt` | **não existe** | 16 B aleatório por envelope, bytes `[100,116)` |
| `aliasId` (KEK) | 16 B, bytes `[94,110)` | 16 B, bytes `[116,132)` |
| `kek_gen` | **não existe** | byte `[132]`, **`0x01..0x02`** — o parser da 5.13.0 aceita `0x01` e `0x02` durante a transição (merge H-01/H-02; H-02 prevalece no parser); qualquer outro valor ⇒ `BAD_KEK_GENERATION`. Ver H-02 |
| `authMode` | byte `[110]`: `0x01` PIN_ONLY, `0x02` PIN_AND_BIOMETRIC | byte `[133]`, mesmos valores |
| flags | byte `[111]` = 0 | byte `[134]` = 0 |
| `materialLength` | u16 `[112,114)` | u16 `[135,137)` |
| Camadas | `seed_ct` = AES-256-GCM(DEK, material); `dek_pin` = AES-256-GCM(wrap_key, DEK); `dek_pin_blob` = AES-256-GCM(KEK, dek_pin), `hwCt` 64 B | idem, com `wrap_key` diferente (abaixo) |
| AAD domains | `lock-local-seed-v1` / `-pin-v1` / `-hw-v1` | `lock-local-seed-v2` / `-pin-v2` / `-hw-v2` (replay v1↔v2 impossível) |
| `materialKind` / profile / account | `0x01` BIP-39 (profile `0x01`/`0x02`, account < 2³¹, len ∈ {16,20,24,28,32}) · `0x02` keypair (profile 0, account 0, len 64) | idem |

**Chave de wrap (`EnvelopeCrypto.wrapKey`):**
- v1: `wrap_key = master` — a saída do Argon2id(PIN, pinSalt) é usada **diretamente**
  como chave AES (L-86: a mesma chave embrulha todos os envelopes v1 do cofre; o
  master também é a chave — M-01).
- v2: `wrap_key = HKDF-SHA-256(ikm=master, salt=wrap_salt, info="LockWallet/LWLE/v2/pin-wrap\0" ‖ SHA-256(header), 32)`.

**Estado de escrita em 5.12.0:** só v2 é escrito em produção (`sealV2`); `seal` v1 só
é chamado por testes/vetores. v1 é **somente leitura + caminho de upgrade**.

**Migração v1→v2 (`LocalSecureProvider.completeKdfMigration`, ADR 0024):**
ordem durável — (1) envelope v2 construído e verificado em memória; (2) cópia antiga
salva em `<id>.lwle.prev` (atomic write); (3) v2 promove a arquivo ativo (temp →
fsync → read-back → validate → rename atômico); (4) se não precisa de auth por uso,
verificação imediata da camada HW e descarte do `.prev`; senão o `.prev` fica até o
próximo unlock por PIN bem-sucedido (`completeUnlock:623` chama `confirmUpgrade`).
`completeBiometricUnlock` **nunca** confirma upgrade. A migração **preserva**
`vaultId`, `materialId`, `pinSalt`, `aliasId`, `authMode` e `expectedPubkey` (checks
explícitos) — **não corrige o modo de autenticação** (H-01) e **não faz re-keying**.

### 1.2 Cópia anterior e bloqueio de upgrade — `envelopes/<id>.lwle.prev`, `envelopes/upgrade.blocked`

- `.lwle.prev`: cópia integral do envelope no formato anterior, retida até confirmação.
  Revert (`revertToPrevious`): restaura atomicamente o `.prev` como ativo, apaga o
  registro biométrico ligado ao header novo (será reescrito no próximo unlock por PIN)
  e chama `noteRevert()`. Revert de v2 **não confirmado** pode ocorrer sem prova de
  PIN em `BAD_TAG` (`revertUnconfirmedUpgrade`) e em `recoverInterruptedUpgrades()` no
  `init`; o caminho da camada PIN exige prova (`pinOpensPreviousCopy`). Um v2
  **confirmado nunca** é tocado.
- `upgrade.blocked`: inteiro em **texto claro, sem MAC**. Cada revert incrementa;
  `MAX_REVERTS = 2` ⇒ `upgradeBlocked()` = true e `completeUnlock` nunca mais emite
  `KdfMigrationTicket`. **Não existe nenhum código que apague, zere ou expire o
  arquivo** (M-01). Leitura com erro ⇒ fail-closed (`true`).
- `recoverInterruptedUpgrades()` (no `init`, engolida por `runCatching`, sem retry
  durante a vida do processo — L-13): para cada `.prev` — ativo ilegível + `.prev`
  válido ⇒ restaura; ativo ainda v1 ⇒ `.prev` obsoleto, shred; ativo v2 válido ⇒
  mantém (aguarda confirmação); `.prev` ilegível ou sem entrada no registry ⇒ shred.
  Idempotente.

### 1.3 Registry — `registry.lwreg` (`WalletRegistry.kt`)

Texto `LWREG 1`, escrita atômica (`AtomicFiles`), trailer SHA-256 **sem chave**:
```
LWREG 1
vault\t<vaultIdHex>\t<aliasIdHex>\t<authModeId>\t<pinLength>\n
wallet\t<walletIdHex>\t<nome Base64>\tV\t<materialKind>\t<derivationProfile>\t<accountIndex>\t<publicKeyHex>\t<seedGroupHex>\t<providerId>\t<createdAtMs>\t<A|Q>\n
sha256\t<hex>\n
```
- `pinLength` 6..12; linhas antigas sem o campo ⇒ default 6 (retrocompatível).
- Quarto campo da linha wallet: sempre escrito `"V"`; registries antigos podem ter
  `"C"` (ambos aceitos).
- Versão desconhecida ⇒ recusada **sem reescrever** (sem downgrade).
- `vault` guarda `aliasIdHex` (a KEK) e `authModeId`; `removeWallet` mantém a linha
  `vault` mesmo removendo a última carteira (M-05).

### 1.4 KEK e chaves MAC — Android Keystore (aliases, não arquivos)

- KEK do cofre: alias `lw.kek.<aliasIdHex>`, AES-256-GCM, não exportável.
  `AuthMode.PIN_ONLY (0x01)` sem `setUserAuthenticationRequired`; `PIN_AND_BIOMETRIC
  (0x02)` exige `BIOMETRIC_STRONG` por uso via `BiometricPrompt.CryptoObject`.
- Chave MAC de tentativas de PIN: alias `lw.pinmac.<aliasIdHex>`, HMAC-SHA256, criada
  com o cofre, sem auth por uso, sem StrongBox, sem invalidação por troca de biometria
  (H-03). **Escopo do cofre** — deve morrer com o cofre (M-05).
- Chaves MAC de escopo do app (independentes do cofre — **não apagar** ao remover
  cofre/carteira, por comentário explícito em `LocalSecureProvider.kt:404-412`):
  - journal: key id bytes `"lw.tx.journal.v1"`, domínio `"LockWallet/TxJournal/v1\0"`;
  - Lightning: key id bytes `"lw.lightning.v1!"` (atenção ao `!` final, 16 bytes),
    domínio `"LockWallet/LightningPolicy/v1\0"`.
  Criadas sob demanda (`createAttemptMacKey`) só quando `NOT_FOUND`; outro erro ⇒
  fail-closed.
- BioVault: chave RSA 2048 (`BioKeyStore`), alias aleatório de 16 B por habilitação;
  nunca reutilizada nem sobrescrita (`enable()` sempre cria nova).

### 1.5 BioVault — `bio/state.lwbs`, `bio/<walletIdHex>.lwbio` (`BioVault.kt`, ADR 0021)

- `state.lwbs`: corpo + HMAC-SHA256 de 32 B (chave Keystore do alias dentro do
  próprio estado; domínio `"LWBIO-v1/state"`). Corpo v1 = 33 B (magic `"LWBS"`,
  versão 1, alias 16 B, boot int, elapsed long — sem janela/lockdown ⇒ default 24 h);
  corpo v2 = 36 B (+ `windowHours` u16, `lockdown` byte). `decodeState` aceita v1 e
  v2; qualquer corrupção/edição/MAC inválido ⇒ estado "off", nunca "ready".
  Janelas permitidas: 1, 4, 24, 72 h; default 24 h.
- `<id>.lwbio`: magic `"LWBI"`, versão 1, `walletId` 16 B, `aliasId` 16 B,
  `headerHash` = SHA-256(header do envelope), `rsaCt` (128..512 B, RSA-OAEP da chave
  AES-256 fresca), nonce 12 B, `ct` (17..256 B). AAD `"LWBIO-v1/material"` ligada a
  carteira + alias + hash do header. Parser estrito, tamanho ≤ 2048 B; registro
  adulterado/trocado ⇒ apagado e PIN passa a ser exigido. **O registro é ligado ao
  header**: qualquer reescrita de envelope (migração v1→v2, rotação futura) precisa
  reescrever ou invalidar o registro — `completeKdfMigration` já o faz.
- `BioVault.write` usa só a chave pública (sem prompt); `open` exige operação
  biométrica. `disable()` apaga chave + todos os arquivos de `bio/`.

### 1.6 Backups `.lwrp` — `Lwrp.kt` / `LwrpCipher.kt` (spec §10, v2.1)

```
arquivo = header(46) ‖ AES-GCM(ct do payload) ‖ tag(16)
header  = "LWRP" ‖ version ‖ kdfId(0x01) ‖ salt(16) ‖ m u32 ‖ t u32 ‖ p u32 ‖ nonce(12)
payload = "LWPL" ‖ version(0x01) ‖ kind ‖ language ‖ profile ‖ account u32 ‖ len u16 ‖ flags(0) ‖ pubkey(32) ‖ material
```
- Versão `0x01` ⇔ perfil `COMPAT_V1 (19456,2,1)`; versão `0x02` ⇔ `STRONG_V2
  (65536,3,1)` — vínculo exato, sem parâmetros controlados pelo chamador.
  `seal()` sempre escreve v2; `open()` aceita **ambas** (L-47: v1 aceito para sempre,
  sem migração/re-exportação).
- Tamanho total exato: `110 + material_length` ⇒ 126, 130, 134, 138, 142 (entropia
  BIP-39 16..32 B) ou 174 (keypair 64 B). Validado **antes** de qualquer KDF.
- AAD = os 46 bytes do header. Chave = saída do Argon2id(senha) **direta** como
  chave AES-256-GCM (sem HKDF/KEK — M-32). Senha: NFC + UTF-8 estrito, 16..256 B
  para abrir, mínimo 20 B para exportar; senha gerada = 8 palavras BIP-39 (~88 bits).
- **Sem passphrase BIP-39 (25ª palavra)**: `mnemonicToSeed` usa sempre passphrase
  vazia; restore deriva silenciosamente a carteira sem passphrase (M-30). O payload
  não tem campo de passphrase.
- Erros: `LwrpFormatException` (pré-KDF) vs `LwrpOpenException` genérico (pós-KDF) —
  a distinção é um oráculo de classe de erro (L-50), mas o comentário §10.6 exige
  mensagem genérica única na UI.
- Nome do arquivo exportado embute o nome da carteira (L-53) — metadado, não formato.

### 1.7 Limitador de PIN — `attempts.bin` + `attempts.mirror` (`PinAttemptLimiter.kt`)

Corpo 29 B + MAC 32 B: magic `"LWPN"`, versão `2`, `failures` int, `lockStartElapsed`
long, `lockDurationMs` long, `boot` int; HMAC-SHA256 com a chave `lw.pinmac.*` do
cofre, domínio `"LockWallet/PIN-attempt-state/v2\0"`. Escrita dupla (primário +
espelho) via `AtomicFiles` com validação por read-back. Decode inválido/MAC
inválido ⇒ `null` (fail-closed no desbloqueio — L-05). Escala de lockout: 5 livres;
6ª ⇒ 1 h, dobrando até 24 h; `MAX_FAILURES = 10`.

### 1.8 Journal de transações — `tx-journal.json` (+ `tx-journal.json.epoch`)

- Três leituras aceitas, nesta ordem: `LWTXJ2\n` (atual) → `LWTXJ1\n` → JSON cru
  legado. JSON cru sem MAC é lido com `trusted=false`: registros terminais voltam
  a `UNKNOWN` e `statusVerified=false` (reconciliação on-chain forçada).
- `LWTXJ1\n` = Base64(payload JSON) + `\n` + Base64(MAC 32 B), MAC sobre o payload.
- `LWTXJ2\n` = `epoch\n` + Base64(payload) + `\n` + Base64(MAC), MAC sobre
  `"epoch\n" + payload`; epoch anti-rollback em `tx-journal.json.epoch`
  (`"<epoch>\n<Base64(MAC de "LWTXE1\n<epoch>")>"`). Epoch menor que o watermark ⇒
  rejeição ("journal rollback detected"). Escrita: epoch = watermark + 1.
- Registros: JSON com `sig, cluster, wallet, kind, summary, cp, amount, dec, mint,
  tx (signedTxB64), lvbh, fee, state, created, updated, lastb, nb, detail, proof
  (statusVerified)`. `TxKind`: SEND_SOL, SEND_TOKEN, CLOSE_TOKEN, STAKE_CREATE,
  STAKE_DEACTIVATE, STAKE_WITHDRAW, STAKE_SPLIT, STAKE_MERGE, PRIVACY_RING — kind
  desconhecido ⇒ registro **descartado**, nunca mal interpretado. Máx. 300
  registros, 3 MB. Escrita atômica com read-back validado; falha de read-back ⇒
  exceção **sem apagar** o `.tmp` (M-10).

### 1.9 Política Lightning — `lightning-policy.json` (`LightningPolicy.kt`)

`"LWLP1\n" + payload JSON + MAC-SHA256(32 B)` (chave de escopo do app §1.4).
JSON: `{"multiplier": "X2"|"X3"|"X4"|"X5", "addresses": [{"a": <Base58 32 B>,
"l": <label ≤ 32>, "t": <addedAtNetworkMs>}], "anchor": {"net","boot","el"}}`.
Máx. 50 endereços; endereço duplicado/não-canônico ⇒ arquivo inválido; lista não
vazia sem `anchor` ⇒ inválido. Sem MAC / MAC ruim / JSON malformado ⇒ **fail-closed**
(`tampered=true`, lista vazia, envios e edições admin bloqueados até reset explícito
após PIN+biometria). Sem provedor de MAC (só testes JVM) aceita payload `LWLP1` sem
verificar o MAC (L-42, latente) — caminho exclusivo de teste. Cooldown de 1 h entre
adições, ancorado em relógio de rede + relógio monotônico + boot.

### 1.10 Outros persistidos tocados indiretamente

- **AppData selado (ADR 0025):** `ui.xml` e prefs de proteções de envio selados com
  chave AES de escopo do app (sem autenticação — L-03); apagar a chave desliga
  proteções (fail-open declarado, L-78). Qualquer correção em H-06/M-15/M-16 que
  toque `SendPolicy`/`Prefs` deve preservar a capacidade de ler os valores selados
  antigos.
- **Prefs em claro** (`Prefs.kt`): `backedUp`, `selectedWallet`, `recipients` (≤ 500),
  `hiddenTokens`, `idleLockMinutes` etc. — forjáveis (M-49), getters sem `runCatching`
  travam o arranque se o tipo for adulterado (M-50). Não mudar chaves/tipos sem
  migração defensiva.
- **Arquivos `.tmp`**: cópias integrais do alvo antes do rename; `cleanup()` só
  cobre cofre/`envelopes/`/`bio/`, nunca o `noBackupFilesDir` raiz (M-10).
- **SBOM/CI**: fora do formato de dados do app; não tocado aqui.

---

## 2. Regras de compatibilidade (obrigatórias para os fixers)

### R1 — Cofre v1 existente continua abrindo
O caminho de leitura v1 (`LocalEnvelope.parse`, `deriveMasterFor` com o perfil do
header, `wrapKey` = master direto) **não pode ser removido nem alterado** enquanto
existir um único cofre v1 em campo. Qualquer correção em H-01/H-02/M-01/M-06/M-11
que mexa em `EnvelopeCrypto`, `LocalEnvelope` ou `completeUnlock` deve manter
abertura de v1 bit-a-bit idêntica (mesmo PIN ⇒ mesmo material ⇒ mesma pubkey).

### R2 — Nenhum formato é quebrado sem caminho de migração testado
Proibido: mudar magic/versão/header de LWLE, LWRP, LWREG, LWBS/LWBIO, LWTXJ,
LWLP, LWPN sem (a) leitor do formato antigo mantido, (b) migração automática ou
assistida implementada, (c) testes de ida-e-volta (§4). Em particular, **não criar
LWLE v3 nesta remediação** sem decisão explícita registrada (ver D4): um v3
tornaria o cofre ilegível para a 5.12.0 e quebraria o rollback do app.

### R3 — Migração v1→v2 mantém as garantias atuais
(a) `.prev` só é descartado após prova do caminho completo (unlock por PIN do v2
ou verificação HW imediata quando não há auth por uso); (b) crash em qualquer
passo deixa um cofre legível (ordem: construir+verificar em memória → salvar
`.prev` → promover → confirmar); (c) `recoverInterruptedUpgrades` continua
idempotente e continua sendo chamado no `init`; (d) migração continua preservando
`vaultId`, `materialId`, `pinSalt`, `aliasId`, `authMode`, `expectedPubkey`;
(e) um v2 confirmado nunca é revertido; (f) falha de migração é não-destrutiva e
retentada no próximo unlock.

### R4 — `upgrade.blocked` (M-01): sem reset silencioso
Qualquer correção de M-01 deve prover um reset **explícito, autenticado e
registrado** (ex.: após unlock por PIN bem-sucedido + ação deliberada do usuário
na Central de Segurança, com o contador zerado por escrita atômica). Proibido:
apagar/zerar o arquivo em caminho de erro, em `recoverInterruptedUpgrades`, em
`removeWallet`, ou por expiração silenciosa — o bloqueio existe para impedir loop
de prompt por defeito hipotético. O reset, se implementado, deve ser testado pelo
caso CT-09.

### R5 — Revert continua autenticado onde hoje é
`revertToPrevious` a partir de `BAD_TAG` sem prova de PIN só é aceitável para v2
**não confirmado** com `.prev` presente (comportamento atual). Proibido: reverter
v2 confirmado; reverter sem `.prev`; reverter com base apenas em erro transitório
de Keystore (M-11: distinguir `UNAVAILABLE`/`AUTH_REQUIRED` transitório de
`BAD_TAG` — o transitório **não** pode consumir strike nem reverter). O retorno de
`revertToPrevious()` não pode ser ignorado quando a sessão vai alegar header
antigo: se a reversão falhar, a sessão não pode passar a alegar header v1.

### R6 — KEK / `kek_gen` / `authMode` (H-01, H-02)
(a) A migração v1→v2 continua preservando `authMode` e `aliasId` — mudar o modo de
autenticação de um cofre existente é **outra migração**, não um efeito colateral
desta; (b) `kek_gen` continua `0x01` e o parser continua rejeitando outros valores
até que exista um desenho de rotação aprovado (ver D1): rotação real exige novo
alias + re-embalagem de todos os `dek_pin_blob` + parser que aceite `0x01` e
`0x02` durante a transição + rollback seguro; (c) nunca recriar alias de KEK
silenciosamente (`NOT_FOUND` nunca é recriado — spec §7.4); (d) nunca escrever
`authMode` diferente do alias Keystore real.

### R7 — Backups `.lwrp` antigos continuam restaurando
`open()` continua aceitando `COMPAT_V1` e `STRONG_V2`; `seal()` continua escrevendo
só `STRONG_V2`. Qualquer endurecimento de senha (M-32) aplica-se **só a novas
exportações**; nunca bloquear a abertura de pacote antigo por senha "fraca" —
o usuário pode não ter outra cópia. Não mudar a derivação (Argon2id direto como
chave AES, sem HKDF) no caminho de abertura: mudá-la quebraria **todos** os
backups existentes. Se um dia se quiser HKDF no LWRP, isso exige nova versão de
arquivo + leitor duplo, fora desta remediação.

### R8 — Passphrase BIP-39 (M-30): default inalterado
Se o suporte a passphrase for adicionado, a derivação **sem passphrase** (vazia)
deve produzir exatamente os mesmos endereços de hoje. A passphrase é opt-in
explícito, nunca inferida, nunca aplicada retroativamente a restores existentes.
O aviso atual (`BIP39_PASSPHRASE_UNSUPPORTED`) só pode ser removido quando o campo
existir e for testado; até lá, ele fica.

### R9 — BioVault acompanha o envelope
Toda reescrita de envelope (migração, futura rotação) deve reescrever o registro
`.lwbio` para o novo header (como `completeKdfMigration` já faz) ou invalidá-lo
explicitamente — nunca deixar registro ligado a header antigo que falhe
silenciosamente e force PIN sem explicação. `state.lwbs` v1 (33 B) continua sendo
lido (default 24 h); nunca escrever estado v1 novo. Nunca reutilizar alias
biométrico entre habilitações.

### R10 — Journal e política Lightning: fail-closed preservado
(a) Leitores continuam aceitando `LWTXJ1`, `LWTXJ2` e JSON cru legado (com
downgrade de confiança do cru); (b) epoch do journal é monotônico — nunca escrever
epoch menor, nunca aceitar epoch menor que o watermark, nunca escrever journal sem
MAC quando o provedor existe; (c) `LightningPolicy.load()` com provedor de MAC
continua exigindo MAC válido; o caminho sem verificação (L-42) continua restrito
a testes (proibido injetar provedor nulo em produção); (d) campos do JSON da
política (`multiplier`, `addresses`, `anchor`) mantêm nomes/tipos; kind de
transação desconhecido continua sendo descartado, nunca reinterpretado.

### R11 — Registry e limitador: leitura antiga garantida
(a) `LWREG 1` inalterado; `pinLength` ausente ⇒ 6; trailer SHA-256 recalculado a
cada save; (b) `attempts.bin`/`attempts.mirror` formato v2 inalterado; decode
inválido continua fail-closed; (c) chaves MAC de escopo do app (`lw.tx.journal.v1`,
`lw.lightning.v1!`) **não** são apagadas ao remover carteira/cofre (M-05 só cobre
KEK + MAC de tentativas + linha `vault`); (d) remover a última carteira, quando
implementado o fix de M-05, deve apagar KEK + MAC de tentativas + linha `vault` —
e **nunca** apagar as chaves de escopo do app nem o journal/política (que são
independentes do cofre por desenho).

### R12 — Rollback do app (downgrade 5.13.0 → 5.12.0)
A 5.13.0 **não deve escrever nenhum formato que a 5.12.0 não consiga ler**, salvo
decisão explícita documentada (D4). Concretamente: envelopes continuam v1/v2 com
`kek_gen=0x01`; registry continua `LWREG 1`; journal continua `LWTXJ2`/`LWTXJ1`;
política continua `LWLP1`; BioVault continua v1/v2; LWRP continua v1/v2. Se algum
fix exigir formato novo, o fix deve incluir leitor duplo na 5.13.0 **e** nota de
release declarando migração one-way.

### R13 — Sem enfraquecimento para teste passar
Nunca reduzir custo Argon2, remover HKDF/`wrap_salt`, remover MAC/HMAC, aceitar
KDF arbitrário do header, afrouxar validação estrita de tamanho, ou usar provedor
nulo de MAC em produção. Testes que só passam com o formato enfraquecido indicam
fix errado, não teste errado.

### R14 — Crash-safety de toda escrita nova
Toda escrita durável nova usa `AtomicFiles` (temp → fsync → read-back → validação
→ rename atômico) e tem história de recuperação em crash documentada (o que fica
no disco se o processo morrer em cada passo; quem reconcilia no `init`; a
reconciliação é idempotente). Nenhum formato novo sem teste de crash no `init`.

### R15 — Compatibilidade de teste: vetores e fixtures
Os vetores de regressão existentes (envelopes v1/v2, LWRP v1/v2, BioVault v1/v2,
journal LWTXJ1/LWTXJ2, registry) continuam passando sem modificação. Se um fix
mudar qualquer byte de qualquer formato, os vetores afetados devem ser
regenerados **e** os antigos mantidos como vetores de leitura legada.

---

## 3. O que cada achado do escopo implica em compatibilidade

| Achado | Formatos tocados | Constraint dominante |
|---|---|---|
| H-01 (cofre `PIN_ONLY`) | LWLE v1/v2, KEK alias, `authMode` | R1, R6 — migrar authMode é migração nova, não efeito colateral |
| H-02 (sem rotação KEK) | `kek_gen`, KEK alias, todos os `.lwle` | R6, R2 — rotação exige desenho + parser dual-gen |
| M-01 (v1 persiste; `upgrade.blocked`) | `.lwle`, `.lwle.prev`, `upgrade.blocked` | R3, R4 |
| M-05 (remoção não apaga KEK) | registry, KEK, MAC tentativas, BioVault | R11 — não apagar chaves de escopo do app |
| M-06 (`.lwle.prev` + revert) | `.lwle.prev`, migração | R3, R5 |
| M-11 (falha transitória reverte) | migração, `.lwle.prev`, sessão/header | R5 — distinguir transitório de `BAD_TAG` |
| M-30 (passphrase BIP-39) | LWRP payload, restore | R8 — default sem passphrase idêntico |
| M-32 (senha fraca LWRP) | LWRP | R7 — só novas exportações |
| L-47 (COMPAT_V1 sem migração) | LWRP v1 | R7 — leitura mantida; re-exportação é oferta, não obrigação |
| L-86 (wrap v1 reutilizada) | LWLE v1 | R1 — só se resolve migrando para v2 (R3), nunca reescrevendo v1 |

---

## 4. Plano de testes de compatibilidade

Fixtures: construir com as APIs de teste existentes (`EnvelopeCrypto.seal` v1,
`sealV2`, `LwrpCipher.sealWith` para v1, `LwrpCipher.seal` para v2, `BioVault`
v1/v2 via `writeState` legado, `TxJournal` com provedor MAC falso, `LightningPolicy`
idem). **Não reutilizar material real de usuário.** Cada caso: estado inicial →
ação → asserção. Onde o teste exige Keystore real, rodar em instrumentado; o resto
é JVM puro.

### CT-01 — Abrir cofre v1 após o update (H-01/M-01)
Fixture: cofre v1 (`PIN_ONLY`, OWASP_V1, `wrap_key`=master) com 2 carteiras, PIN
conhecido. Ação: abrir com a build 5.13.0. Assert: unlock OK, material e pubkeys
idênticos aos da 5.12.0; nenhum arquivo reescrito (hashes dos `.lwle` inalterados);
`legacyKdfWalletCount()==2`; ticket de migração emitido.

### CT-02 — Abrir cofre v1 STRONG (perfil `0x02` no header v1)
Como CT-01, mas envelope v1 com `kdfProfile=0x02` (STRONG_V2). Assert: abre; o
master derivado usa `(65536,3,1)`; migração oferecida normalmente.

### CT-03 — Migração v1→v2 completa (PIN_ONLY, sem auth por uso)
Fixture CT-01. Ação: unlock por PIN + `completeKdfMigration`. Assert: arquivo ativo
é v2 válido (parser + abertura completa PIN+HW); `.prev` descartado; `authMode`,
`aliasId`, `pinSalt`, `vaultId`, pubkey preservados; `wrap_salt` novo e aleatório;
próximo unlock por PIN abre o v2; `legacyKdfWalletCount()==0`.

### CT-04 — Migração v1→v2 com auth por uso (PIN_AND_BIOMETRIC)
Como CT-03, mas cofre biométrico. Assert: após `completeKdfMigration`, o `.prev`
**permanece** (não confirmado); unlock por PIN seguinte confirma e descarta o
`.prev`; unlock **só biométrico** não confirma (`.prev` continua lá); registro
`.lwbio` reescrito para o header v2 (biometria continua funcionando).

### CT-05 — Falha no meio da migração, por passo (crash injection)
Usar o `upgradeHook` (`UpgradeStep.PREVIOUS_SAVED`, `PROMOTED`,
`HARDWARE_VERIFIED`) para simular crash após cada passo durável. Assert em cada
ponto: após `init` + `recoverInterruptedUpgrades()`, o cofre abre com o PIN
(legível em v1 ou v2, nunca perdido); `.prev` íntegro quando o ativo é v2 não
confirmado; nenhum `.tmp` órfão legível como envelope; retry da migração no
próximo unlock funciona.

### CT-06 — Revert após `BAD_TAG` no v2 não confirmado
Fixture: v2 não confirmado + `.prev` válido. Ação: corromper 1 byte do `hwCt` do
v2 e tentar unlock por PIN. Assert: revert para v1 acontece, unlock seguinte com
o mesmo PIN abre; `upgrade.blocked` incrementado em 1; `.prev` descartado após o
revert; o v2 corrompido não volta.

### CT-07 — Revert **não** acontece em v2 confirmado
Fixture: v2 confirmado (sem `.prev`). Ação: corromper `hwCt` e tentar unlock.
Assert: falha de unlock, arquivo **não** é reescrito, nenhum revert, nenhum strike;
o cofre continua exigindo PIN e falhando da mesma forma (fail-closed, sem
downgrade).

### CT-08 — Falha transitória de Keystore não reverte nem consome strike (M-11)
Fixture CT-04 (migração com auth por uso). Ação: simular `UNAVAILABLE` (e depois
`AUTH_REQUIRED`) na verificação HW da migração. Assert: migração retorna `false`
**sem** chamar `revertToPrevious`, sem strike em `upgrade.blocked`, sessão mantém
o header v2; retry posterior com Keystore OK completa a migração.

### CT-09 — `upgrade.blocked` em 2: comportamento e reset (M-01)
Fixture: `upgrade.blocked` = `2`. Ação: unlock por PIN. Assert: abre normalmente,
nenhum ticket de migração é emitido, envelope continua v1 legível. Se o fix de
M-01 implementar reset: após o fluxo de reset autenticado (a definir pelo fixer),
o arquivo volta a `0`/ausente e o próximo unlock emite ticket; sem o fluxo, o
bloqueio permanece. Assert negativo: nenhum caminho de erro/remoção zera o arquivo.

### CT-10 — Restaurar `.lwrp` v1 (COMPAT_V1) e v2 (STRONG_V2)
Fixtures: pacotes v1 e v2 gerados por `sealWith`/`seal` com a mesma entropia e
senha. Ação: `open()` com a senha correta e com senha errada. Assert: ambos abrem
com a senha certa e produzem o mesmo material/pubkey; senha errada ⇒
`LwrpOpenException` genérico nos dois; `seal()` de re-exportação sai sempre v2.

### CT-11 — Restore sem passphrase continua idêntico (M-30)
Fixture: frase conhecida. Ação: restore sem passphrase na 5.13.0. Assert: endereço
derivado idêntico ao da 5.12.0. Se o fix adicionar campo de passphrase: restore com
passphrase preenchida deriva endereço **diferente**; restore com campo vazio deriva
o endereço antigo (CT-11 é o teste de regressão do default).

### CT-12 — Cofre com `kek_gen` antigo / KEK ausente
(a) Envelope v2 com `kek_gen=0x01` abre normalmente (é o único valor válido hoje).
(b) Envelope com `kek_gen=0x02` (futuro) é recusado com `BAD_KEK_GENERATION` sem
reescrever o arquivo — documenta o comportamento até D1 ser decidida.
(c) KEK `NOT_FOUND` ⇒ quarentena, sem recriação silenciosa de alias.

### CT-13 — Journal e política antigos após o update
Fixtures: `tx-journal.json` em `LWTXJ1`, em `LWTXJ2` e em JSON cru legado; e
`lightning-policy.json` `LWLP1` válido. Ação: abrir com a 5.13.0, ler, registrar
nova transação / adicionar endereço (com cooldown respeitado). Assert: registros
antigos lidos integralmente; JSON cru tem `statusVerified=false` e estados
terminais rebaixados a `UNKNOWN`; nova escrita sai em `LWTXJ2` com epoch =
watermark+1; política antiga lida e re-salva com o mesmo MAC/domínio; arquivo
com MAC inválido continua fail-closed (lista vazia, `tampered=true`).

### CT-14 — Remover a última carteira e recriar (M-05)
Fixture: cofre com 1 carteira. Ação: `removeWallet` + criar cofre novo (mesmo PIN).
Assert (pós-fix M-05): KEK antiga e MAC de tentativas apagados do Keystore; linha
`vault` removida do registry; envelopes e `.prev` destruídos; journal e política
Lightning **intactos** e legíveis (chaves de escopo do app preservadas); o cofre
novo tem `aliasId` diferente; snapshot antigo de `registry.lwreg` + `.lwle`
**não** ressuscita a carteira (KEK apagada ⇒ unwrap falha).

### CT-15 — BioVault v1 legado (state 33 B)
Fixture: `state.lwbs` v1 (sem janela/lockdown). Ação: unlock biométrico.
Assert: estado lido com default 24 h; `gate()` aplica 24 h; após `notePin()`, o
estado reescrito sai em v2 (36 B) com o mesmo alias; registros `.lwbio` antigos
continuam válidos (header inalterado).

### CT-16 — Downgrade do app 5.13.0 → 5.12.0 (R12)
Ação: com cofre migrado/operado pela 5.13.0 (unlock, migração v1→v2, journal,
política), voltar a build 5.12.0 (mesmo diretório de dados). Assert: tudo abre —
envelopes v2, registry, journal, política, BioVault. Qualquer falha aqui é
bloqueadora de release salvo decisão D4 documentada.

---

## 5. Notas de escopo

- Este documento não decide os fixes; apenas o envelope de compatibilidade dentro
  do qual eles devem caber. Decisões pendentes estão em `REPORT.md`.
- A verificação aqui foi estática (leitura de código na cópia do repo). Nenhum
  comportamento de runtime foi afirmado sem evidência de código; itens de runtime
  (ex.: sobrevivência real de processo parado) estão marcados como não verificados
  na auditoria e continuam não verificados.
- Revisão dos patches dos fixers: `COMPAT-REVIEW.md` (atualizado conforme chegam).
