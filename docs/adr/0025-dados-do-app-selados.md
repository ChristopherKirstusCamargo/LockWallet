# ADR 0025 — Dados do aplicativo selados (proteções de envio e histórico de destinatários)

- Estado: aceito (5.11.0)
- Contexto: as proteções de envio (`sp.book`, `sp.allow`, `sp.limit`, `sp.confirmNew`, `sp.pending`, `sp.spent`,
  `sp.unanchored`) e o histórico de destinatários ficavam em `SharedPreferences` em texto claro e sem autenticação
  (o diário e a política do Envio Relâmpago já são autenticados por HMAC do Keystore).

## Decisão
- Chave AES-256-GCM **não exportável** no Android Keystore (`lw.appdata.v1`), sem exigir autenticação do usuário (os
  registros são lidos em segundo plano numa sessão aberta; um prompt por leitura inviabilizaria o app).
- Formato do valor: `lwkv2:` + base64url(`01` ‖ iv(12) ‖ ciphertext ‖ tag). AAD = `LockWallet/AppData/v1\0` + nome do
  registro, então um valor selado não pode ser movido para outra chave. Codificação canônica única; qualquer desvio é
  erro.
- Migração: **uma única** gravação (`commit`) das preferências sela todos os valores em texto claro e move o histórico de
  destinatários (`recipients` → `recipients.s`). Só depois é criada uma chave-marcador no Keystore. Morte entre os dois
  passos converge no próximo início.
- Marcador no Keystore, não no arquivo: depois da migração, qualquer valor em texto claro é tratado como **dano**
  (fecha o caminho de “apagar o sinalizador e reinserir texto claro”). Valores adulterados, movidos, com chave perdida
  ou ilegíveis leem como dano e as proteções **falham fechado** (limite de 1 lamport, modo somente contatos ligado,
  confirmação de endereço novo ligada, histórico vazio ⇒ todo destino é novo).
- Se selar for impossível depois da migração, grava-se um valor ilegível (`lwkv2:!`) em vez de texto claro. Antes da
  migração mantém-se o comportamento da 5.10.0 e a migração é repetida no início seguinte.

## Limites (declarados)
- Quem tem root e escreve nas preferências ainda pode **remover** uma chave (que volta ao padrão, por exemplo modo somente
  contatos desligado) ou restaurar um arquivo selado antigo; o ganho é confidencialidade e
  detecção de forja/edição parcial, não um contador monotônico de hardware.
- Depois da migração, blocos antigos em texto claro podem permanecer na memória flash até serem sobrescritos pelo
  sistema de arquivos (a regravação do XML não garante apagamento físico); o mesmo vale para a cópia `.lwle.prev`, que
  é sobrescrita com zeros antes de ser removida, mas está sujeita ao nivelamento de desgaste da flash. Ela contém apenas
  texto cifrado.
- Preferências de interface (tema, idioma, carteira selecionada, itens ocultos) continuam em texto claro: não são
  segredo e não alteram o que é assinado.

## Verificação
`SealedRecordsTest` (ida e volta, IV novo, vínculo ao nome, qualquer caractere alterado, entrada malformada) e
`SealedPrefsTest` (migração a partir de texto claro da 5.10.0, reinício, texto claro após a migração, byte invertido, chave
perdida, falha do Keystore antes/depois da migração, morte entre commit e marcador).
