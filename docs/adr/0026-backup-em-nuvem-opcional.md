# ADR 0026 — Backup criptografado opcional em nuvem (Secure Cloud Recovery)

- Estado: proposto (5.XV, em implementação; experimental até cumprir os critérios de aprovação abaixo)
- Data: 2026-12-11
- Baseline: `daa9c795dfad87ff2312568aeb694942f10b0015` (5.XIV)
- Relacionados: ADR 0004 (LWRP), 0007 (sem backend/telemetria), 0012 (memória), 0013 (cadeia de fornecimento),
  0014 (plataforma), 0024 (LWLE v2), 0025 (dados selados)

## Contexto
Hoje a única forma de recuperar uma carteira em outro aparelho é a frase de recuperação ou um Recovery Package (LWRP)
salvo manualmente pelo Storage Access Framework. Perder o aparelho e a cópia manual significa perder os fundos.
O objetivo é oferecer uma cópia **opcional** do mesmo pacote cifrado numa conta de nuvem do próprio usuário, sem
criar um sistema paralelo de custódia, sem backend próprio e com custo operacional de R$ 0,00.

Estado real encontrado no código (Fase 0):
- Exportação: `UnlockedWallet.exportLwrp(password)` (só sessão aberta com PIN) monta `LwrpPayload` (entropia BIP-39
  + perfil + índice + pubkey, ou keypair de 64 B) e chama `LwrpCipher.seal`, que verifica a pubkey antes de cifrar,
  grava LWRP v2 (`STRONG_V2`: Argon2id v0x13, 65.536 KiB, t=3, p=1, chave de 256 bits, salt de 128 bits, nonce de
  96 bits, AES-256-GCM com tag de 128 bits, AAD = os 46 bytes do cabeçalho) e apaga o texto claro em `finally`.
- Importação: `LocalSecureProvider.openRecoveryPackage` → `LwrpCipher.open` valida tamanho exato, magic, versão,
  id da KDF e o par versão/perfil **antes** do Argon2id, decifra, faz parse estrito e re-deriva a pubkey. O
  resultado é um `PendingMaterial` em memória; nada é persistido até o fluxo normal de nome + PIN + `seal`, que
  recusa carteira duplicada (`DUPLICATE_WALLET`).
- Verificação pós-exportação: `RecoveryDocumentIo.exportAndVerify` grava, relê limitado a 174 B, compara e reabre.
- Vazamento de metadado por tamanho: o arquivo tem exatamente 126/130/134/138/142 B (frase de 12/15/18/21/24
  palavras) ou 174 B (chave importada). Quem vê o arquivo sabe o tipo de material e o tamanho da frase. Isso já valia
  para a cópia manual e passa a valer também para o provedor.

## Decisão

### 1. Mesmo formato: LWRP v2, nada novo
- A nuvem recebe **somente** bytes LWRP v2 produzidos por `:custody:local` (`exportCloudBackup`). Não há formato novo,
  criptografia artesanal nem KDF diferente. O envelope local LWLE v2 **nunca** é enviado.
- Restaurar da nuvem aceita só LWRP v2 (`openCloudRecovery`): um v1 numa pasta de nuvem indica downgrade ou adulteração
  e é recusado antes de qualquer KDF. Não há rebaixamento silencioso de KDF.
- A senha do pacote é independente do PIN, da senha da conta de nuvem, da credencial do aparelho, da biometria e do
  Keystore. Nunca é armazenada; a chave derivada existe só dentro de `LwrpCipher`.

### 2. Política de senha para cópias em nuvem
Um pacote na nuvem pode ser baixado por quem controlar a conta (ou pelo próprio provedor). A única barreira é a senha
sob Argon2id. Por isso, só para cópias em nuvem:
- Padrão recomendado: o gerador existente de 8 palavras (88 bits), reconhecido como `GENERATED` só no formato exato.
- Senha própria só passa se a estimativa conservadora (`BackupPasswordPolicy`, 100 % local, sobre `CharArray`) chegar a
  80 bits. São recusadas: só dígitos (formato de PIN, qualquer tamanho), menos de 8 caracteres distintos, bloco
  repetido e combinações previsíveis (sequências, teclado, datas, palavras comuns, palavras de dicionário).
- A estimativa é heurística (limite inferior aproximado), não prova de entropia. A exportação manual SAF mantém a regra
  atual (20–256 bytes) para não regredir.

### 3. Isolamento: módulo `:data:backup`
- JVM puro, **sem nenhuma dependência de projeto**. Manipula só bytes opacos (`EncryptedBackupBlob`, que recusa tudo
  que não tenha forma de LWRP v2 de tamanho válido, inclusive LWLE e texto), nomes aleatórios (`lwb-<128 bits>.bin`,
  sem nome da carteira, endereço ou data), metadados mínimos, token só em memória (`AccessToken`: `toString`
  redigido, apagado em `close`, sem refresh token), download limitado a 174 B, listagem limitada, limitador local de
  taxa, back-off exponencial limitado com jitter e modelagem de 401/403/404/429/5xx.
- `verifyModuleBoundaries`: `:data:backup` não pode depender de `:custody:local`, `:core:crypto`, `:core:solana`,
  `:data:rpc`, `:data:price` nem `:app` **em nenhuma configuração** (nem em teste); `:app` continua sem `:core:crypto`.
- `verifyForbiddenApis` em `data/backup`: sem log/print, sem Android, sem `Float/Double`, sem import de
  `com.lockwallet.custody`/`com.lockwallet.core`, sem `WebView`, sem literal `"http:`.

### 4. Protocolo de envio (imutável por operação)
1. criar um objeto **novo** (nunca sobrescrever; o último backup bom sobrevive a qualquer falha);
2. baixar de volta (limitado) e comparar byte a byte;
3. `:custody:local` decifra a cópia relida com a senha e compara a pubkey (`verifyCloudBackup`);
4. só com `VERIFIED` o app pode, a pedido do usuário, remover cópias antigas. Falha na verificação remove a cópia nova
   (melhor esforço) e mantém as antigas.

### 5. Provedores (todos R$ 0,00, sem backend)
| Provedor | Escopo | Onde fica | Login | Observações |
|---|---|---|---|---|
| Google Drive (recomendado) | `https://www.googleapis.com/auth/drive.appdata` (não sensível) | `appDataFolder`, oculto do usuário e de outros apps | seletor de conta do sistema + `AuthorizationClient` | access token ≠ ID token; foto pelo perfil da conta |
| Microsoft OneDrive | `Files.ReadWrite.AppFolder`, `User.Read` (sem `offline_access`) | `approot` (pasta do app) | navegador externo / Custom Tabs, código + PKCE S256, cliente público sem segredo | foto via Graph `/me/photo` |
| GitHub (não recomendado) | `gist` | Gist **secreto** | Device Flow no navegador externo (sem segredo de cliente) | aviso obrigatório antes do login |

- **Nunca** há campo de usuário/senha do provedor no app e **nunca** há WebView. O retorno ao app é por redirect
  verificado (Google/Microsoft) ou por consulta periódica do Device Flow (GitHub).
- **GitHub — trade-offs.** O fluxo web do GitHub exige `client_secret` no token endpoint mesmo com PKCE; num app
  distribuído esse segredo não é confidencial, então foi escolhido o Device Flow, que dispensa segredo. O escopo `repo`
  daria leitura/escrita em **todos** os repositórios privados e foi rejeitado. O escopo `gist` dá leitura/escrita em
  todos os gists do usuário (não existe escopo OAuth mais estreito). Um Gist secreto não é listado, mas **não é
  privado**: quem tiver a URL baixa o arquivo cifrado. Um GitHub App com permissão `Contents` num único repositório
  privado seria mais estreito, mas exige criar o repositório e instalar o app; fica como alternativa futura. Por isso o
  GitHub exige um aviso simples antes do login e nunca é recomendado.
- **Apple — excluída.** Sign in with Apple no Android exige o Apple Developer Program (US$ 99/ano) e o iCloud Drive não
  tem API pública de armazenamento para Android. Viola o custo zero.

### 6. Custo zero e cotas
- Google: projeto no Standard Tier, que **nunca** gera cobrança. Desde 2026-11-24 não é possível pedir mais cota sem o
  Scaled Tier; a partir de 2027-04-01 as cotas padrão passam a valer para todos os projetos e o Scaled Tier passa a
  cobrar. Decisão: **nunca** vincular conta de faturamento nem entrar no Scaled Tier. Se a cota compartilhada do
  projeto acabar, as chamadas voltam 429/403 de limite e o app mostra “tente mais tarde”; a exportação manual continua
  funcionando. Cada backup custa poucas requisições (criar, baixar, listar).
- Microsoft: registro de app e Graph sem custo para esse uso. **Pendente de verificação:** os requisitos atuais para
  registrar um app a partir de conta pessoal (tenant/assinatura) sem cartão.
- GitHub: OAuth App e API de Gists gratuitos, sujeitos a limite de requisições por usuário.
- Nada de Firebase, Cloud Functions/Run, banco remoto, analytics ou serviço intermediário.

### 7. Foto de perfil
Mostrada só na área de backup para o usuário reconhecer a conta. URL e imagem ficam em memória enquanto a tela está
aberta; não são gravadas em disco, logs nem metadados do pacote.

## Alternativas rejeitadas
Backup automático/agendado; envio do LWLE; formato novo; senha do pacote derivada do PIN ou da conta; WebView para
login; escopos `drive` ou `drive.file`; `repo` no GitHub; backend de troca de token; Firebase; Apple.

## Consequências
- O pacote passa a existir fora do aparelho, sob controle de terceiros, e a segurança dos fundos depende da força da
  senha. A documentação deixa de dizer que nenhum material sai do aparelho e passa a dizer que seeds e chaves nunca saem
  em texto aberto e que o usuário pode exportar voluntariamente um pacote cifrado.
- Nova superfície de rede (Fase 3) e possível dependência do Google Play services só para o Google Drive (avaliar sob o
  ADR 0013; o app continua funcional sem ela).

## Riscos residuais (declarados)
- Senha fraca escolhida apesar da política: ataque offline continua possível.
- O tamanho do arquivo revela o tipo de material (12/15/18/21/24 palavras ou chave importada).
- Rollback: quem controla a conta pode apagar o backup mais novo ou recolocar um antigo válido; o app não consegue
  provar qual é o mais recente (datas do provedor não são confiáveis). Um pacote antigo ainda abre com a senha antiga.
- Disponibilidade: conta excluída, app desautorizado (no Google, remover o app apaga o `appDataFolder`), cota esgotada
  ou provedor fora do ar tornam a cópia inacessível. A frase e a exportação manual continuam sendo o caminho primário.
- Gist secreto acessível por URL; escopo `gist` amplo.
- Metadados no provedor: horário, IP e existência de um arquivo do app ficam visíveis ao provedor.

## Critérios para sair de experimental
Adaptadores e OAuth reais configurados; testes em aparelhos físicos (restaurar em outro aparelho); revisão adversarial;
nenhuma vulnerabilidade crítica/alta aberta; manifesto final com as mesmas proteções; aprovação do mantenedor.

## Verificação (Fases 0–2)
`BackupPasswordPolicyTest` (core:crypto), `CloudBackupTransportTest` (data:backup), `CloudRecoveryTest`
(custody:local, inclusive a conferência das constantes de tamanho entre `:data:backup` e `:core:crypto`) e as guardas
`verifyModuleBoundaries`/`verifyForbiddenApis`, testadas também com violação proposital.
