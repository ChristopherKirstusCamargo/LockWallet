# ADR 0024 — Envelope LWLE v2 e atualização automática do formato local

- Estado: aceito (5.11.0)
- Contexto: revisão interna de criptografia do próprio aplicativo (não das moedas). O LWLE v1 (ADR 0001/0002) já usa
  Argon2id 64 MiB + AES-256-GCM + KEK não exportável do Keystore. Os pontos que sobravam eram de **agilidade e
  separação de chaves**, não de primitivas fracas.

## Problemas tratados

1. O custo do Argon2id estava implícito num identificador de perfil (`0x01`/`0x02`): subir o custo exigia novo
   identificador e código de seleção, e um arquivo não declarava o custo que o protegia.
2. A chave da camada do PIN era a própria saída do Argon2id: a mesma chave AES-GCM cifrava mais de uma mensagem ao longo
   da vida do arquivo (reescritas com o mesmo sal do PIN).
3. Não havia campo para uma futura rotação da KEK.
4. A migração KDF existente (OWASP → forte) reescrevia o arquivo ativo sem manter a cópia anterior: uma falha de
   hardware entre a gravação e a primeira abertura deixava só o arquivo novo.

## Decisão

### Formato LWLE v2 (`custody/local/.../envelope/LocalEnvelopeV2.kt`)
Cabeçalho de 137 bytes autenticado (AAD de todas as camadas), tamanho total `material + 259`, parser estrito.
Mudanças em relação ao v1: `kdf_alg` (`0x01` = Argon2id v1.3) com **`m`, `t`, `p` explícitos** e limitados nos dois
lados (m 19 456–131 072 KiB, t 2–10, p 1–4: um arquivo hostil não consegue exigir trabalho ilimitado nem custo trivial);
`wrap_salt` aleatório de 16 bytes; `kek_gen` (= 1, reservado); domínios de AAD `lock-local-{seed,pin,hw}-v2`.

### Separação de chaves
`master = Argon2id(PIN, pin_salt, m, t, p)`; a chave da camada do PIN é
`HKDF-SHA-256(ikm = master, salt = wrap_salt, info = "LockWallet/LWLE/v2/pin-wrap\0" ‖ SHA-256(cabeçalho))`
(RFC 5869). Cada chave AES-256-GCM do arquivo cifra exatamente uma mensagem e está atrelada a este arquivo. O custo
continua 64 MiB / t = 3 / p = 1 (o tempo de desbloqueio não muda). `dek_pin` continua **sem** ser gravado fora do
embrulho do Keystore.

### Atualização v1 → v2 (automática, após um desbloqueio correto por PIN)
Ordem dos passos duráveis (`LocalSecureProvider.completeKdfMigration`):
1. o envelope v2 completo é construído em memória (DEK, nonces e `wrap_salt` novos) e verificado em software
   (camada do PIN, camada da semente, chave pública);
2. o ciphertext anterior é salvo ao lado (`<id>.lwle.prev`), de forma atômica (temp → fsync → leitura de volta → rename);
3. o arquivo v2 substitui o ativo, com a mesma gravação atômica e validação campo a campo;
4. se a KEK não exige autenticação do usuário, a camada de hardware é verificada na hora e a cópia anterior é apagada
   (sobrescrita com zeros + remoção); se exige (PIN + biometria), a cópia fica até o **próximo desbloqueio completo**,
   que prova o caminho inteiro (uma autorização real do Keystore não pode ser usada duas vezes sem novo prompt).

Recuperação: `recoverInterruptedUpgrades()` roda na criação do provedor. Arquivo ativo ilegível + cópia válida ⇒
restaura a cópia; ativo ainda v1 ⇒ cópia obsoleta removida; ativo v2 válido ⇒ confirmação pendente; cópia ilegível ou
sem carteira correspondente ⇒ removida. É idempotente. Um v2 **não confirmado** que falha na camada de hardware
(`BAD_TAG`) ou na camada do PIN com um PIN que a cópia anterior aceita é revertido byte a byte; um PIN errado nunca
reverte. Após duas reversões (`envelopes/upgrade.blocked`) a atualização é pausada, para nunca virar um laço de prompts.
Remover carteira apaga também a cópia anterior.

### Política de versão e *downgrade*
O LWLE v2 não é lido pela 5.10.x. O Android já impede instalar um APK de `versionCode` menor por cima; a 5.10.x
também recusa versão de envelope maior sem reescrever (`UNSUPPORTED_VERSION`). Arquivos `.lwrp` (exportação) **não**
mudam. Versão 5.11.0 (e não 6.0.0): nenhuma interface, backup ou formato exportado muda para o usuário; a quebra de
formato é só do armazenamento local e é automática e reversível até a primeira abertura confirmada.

## Fora do escopo desta decisão (e por quê)
- Rotação da KEK / religar a KEK PIN-only legada à biometria: exige uma autorização por envelope e mexe no alias das
  tentativas de PIN; só o campo `kek_gen` foi reservado.
  - **Atualização 5.13.0 (H-01): implementado.** `LocalSecureProvider.beginKekMigration` /
    `completeKekMigration` re-sela todos os envelopes do cofre sob uma KEK nova `PIN_AND_BIOMETRIC`
    (novo alias; `kek_gen` continua `0x01` — o bump do campo é escopo do H-02), com confirmação
    diferida por carteira (`.lwle.prev`), reversão do cofre inteiro em caso de falha, re-chaveamento do
    limitador de PIN para o novo alias e religação dos registros BioVault; a migração é oferecida na
    Central de Segurança e exige PIN + um prompt biométrico por carteira (consentimento explícito).
    Dispositivos sem biometria forte cadastrada não migram e mantêm o cofre `PIN_ONLY`.
- Criptografia pós-quântica para dados locais: o texto cifrado nunca sai do armazenamento privado e as primitivas
  são simétricas (AES-256, Argon2id); não há ganho a justificar o risco.

## Verificação
`LocalEnvelopeV2Test` (vetores independentes `fixtures/vectors/lwle-v2.json`, gerados por `tools/oracle/generate_lwle_v2.py`
com libsodium + HKDF escrito de RFC 5869 + pycryptodome; reprodução byte a byte; negativos; inversão de cada byte),
`UpgradeMigrationTest` (instalações reais no formato 5.10.0 em `custody/local/src/test/resources/r5/`, morte do processo
em cada passo durável, PIN errado, arquivo danificado, reversão, pausa, apagamento), `HkdfTest` (RFC 5869 A.1–A.3).
