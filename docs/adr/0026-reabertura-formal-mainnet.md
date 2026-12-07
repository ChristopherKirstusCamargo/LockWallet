# ADR 0026 — Reabertura formal do portão Mainnet (decisão do proprietário)

- **Status:** Aceito
- **Data:** 2026-12-06
- **Versão:** 5.13.0 (remediação do achado H-10 da auditoria da v5.12.0)
- **Spec:** v2.0 §17 (gates), §17.4 (auditoria antes de dinheiro real), §20 (rede); ADRs 0005, 0020; `docs/scope-debate.md`; `docs/threat-model.md` (T-58).
- **Decisão do proprietário:** operar em Mainnet com dinheiro real, reabrindo formalmente o portão "Mainnet desligada até auditoria externa".

## Contexto

1. O ADR 0005 e o `docs/scope-debate.md` estabeleceram o portão como requisito inegociável: "A **mainnet fica desligada** em todos os builds até uma auditoria externa. **Essa é a única regra da especificação que não muda.**" A condição para reabrir, registrada no ADR 0005, era: "Decisão formal do proprietário **após auditoria**."
2. O ADR 0020 (2026-11-19) liberou a Mainnet para dinheiro real admitindo, em "Riscos residuais (honestos)", que não havia auditoria externa nem teste em aparelho físico com fundos reais — mas nenhum documento no repositório registrou a decisão formal do proprietário exigida para reabrir o portão. A liberação, portanto, violou o portão sem a reabertura formal que o próprio ADR 0005 exigia.
3. A guarda de CI citada como enforcement do portão estava invertida: a regra `TEST_CLUSTER` em `build.gradle.kts:54` bloqueia Devnet/Testnet e *impõe* Mainnet-only. Não restava nenhum controle automatizado que impedisse a condição proibida pelo portão original.
4. A auditoria de segurança da v5.12.0 (achado H-10, severidade Alta — governança, não exploit técnico) documentou essa violação.

## Base da decisão (o que foi feito, sem exagero)

- **Auditoria interna agressiva multi-agente da v5.12.0** (2026-12-05, somente leitura; base `dd4231b`, `versionName 5.12.0`, `versionCode 33`): 30 agentes localizadores + 10 agentes validadores céticos, cobrindo criptografia, custódia, rede, UI e governança. Resultado: **159 achados confirmados — 0 críticos, 10 altos, 54 médios, 95 baixos** — 12 candidatas refutadas pelos validadores e 17 itens não verificáveis apenas por leitura de código. Relatório: `LockWallet-5.12.0-Auditoria-Seguranca.pdf` (resumo em `FINDINGS.md`).
- **Remediação v5.13.0 em curso:** correção dos achados altos (incluindo este, H-10) antes do próximo release, sem enfraquecer criptografia nem compatibilidade de cofres/backups.
- **Honestidade pré-existente:** a ausência de auditoria externa já era declarada em `SECURITY.md`, `README.md` e no threat model (T-58). A falha era a violação do portão, não a omissão da informação.

## O que este ADR NÃO afirma

- **Não houve auditoria externa independente contratada.** Nenhuma firma especializada auditou o código, e este ADR não afirma o contrário. A auditoria invocada como base é **interna** (agressiva e multi-agente, mas interna), e a remediação v5.13.0 é trabalho interno.
- Este ADR **não fecha** o risco T-58 do threat model. O risco residual permanece **alto**: dinheiro real sem auditoria externa independente e sem teste com fundos reais em aparelho físico.
- Este ADR **não dispensa** a auditoria externa recomendada pela spec §17.4. Ela segue pendente e recomendada antes de qualquer ampliação de exposição (novos fluxos de dinheiro real, distribuição ampla).

## Decisão

1. **O portão está formalmente reaberto.** A Mainnet permanece ligada, somente Mainnet no app (ADR 0020), por decisão formal do proprietário registrada neste ADR, com base na auditoria interna agressiva da v5.12.0 e na remediação v5.13.0 em curso — **não** com base em auditoria externa, que não existe.
2. **Desvio registrado, não escondido:** a condição literal do ADR 0005 ("após auditoria") foi interpretada aqui como "após auditoria interna agressiva + remediação dos achados altos", e não como "após auditoria externa independente". Esse desvio em relação à exigência original é deliberado, está registrado neste ADR, e é a razão pela qual o risco residual continua alto (T-58).
3. **Documentos atualizados nesta remediação:** `docs/scope-debate.md` (emenda ao portão), `docs/threat-model.md` (T-58 passa a citar este ADR) e o comentário da regra `TEST_CLUSTER` em `build.gradle.kts` (ver item 4). Os ADRs 0005 e 0020 **não** são reescritos: são registro histórico. A linha "Teste" do ADR 0005 ("Guarda `verifyForbiddenApis` impede endpoint mainnet no código") está obsoleta desde o ADR 0020 e é superseded por este ADR.
4. **Guarda de CI (`TEST_CLUSTER`, `build.gradle.kts:54`):** a regra em si é mantida — ela impõe a decisão vigente (Mainnet-only, ADR 0020 + este ADR) e impede o retorno acidental de endpoints de teste/faucet. O que se corrige é a sua documentação: o comentário passa a registrar o histórico da inversão e a deixar explícito que esta regra **não** é o portão original. O portão original (bloquear endpoints Mainnet) não existe mais; se o proprietário decidir reinstaurá-lo, esta regra deve ser invertida e este ADR superseded por ADR explícito.
5. **Comunicação ao usuário:** manter, em `README.md` e `SECURITY.md`, a declaração honesta de que não houve auditoria externa independente, e manter a recomendação de começar com valores pequenos.

## Alternativa considerada e rejeitada

**Reinstaurar o portão** — desligar a Mainnet em todos os builds até a contratação e conclusão de uma auditoria externa independente, revertendo o ADR 0020 com ADR explícito. É a alternativa fiel à exigência literal do ADR 0005 e a única que eliminaria o risco T-58 na origem. Foi rejeitada pelo proprietário nesta decisão porque a v5.12.0 já opera em Mainnet com dinheiro real, a auditoria interna agressiva não confirmou nenhuma falha crítica, e a remediação v5.13.0 está tratando os achados altos. A alternativa permanece válida e pode ser adotada a qualquer momento por novo ADR — em especial se a remediação v5.13.0 revelar um achado crítico ou se a auditoria externa vier a ser contratada e exigir mudanças antes de liberar.

## Consequências

- A garantia de processo mais forte do projeto ("a única regra que não muda") passa a ser, explicitamente, uma regra **mudada por decisão formal registrada** — e não mais uma garantia absoluta. Qualquer documento futuro que cite o portão deve citar este ADR.
- O risco T-58 permanece alto e registrado como tal; não há "residual aceito" silencioso.
- A guarda de CI continua a impor Mainnet-only; nenhum controle automatizado reimpõe o portão original.

## Ratificação

Decisão registrada por remediação do achado H-10 (v5.13.0) a partir da decisão do proprietário de operar em Mainnet. Ratificação explícita do proprietário (confirmação de que este ADR reflete a sua decisão e de que aceita o risco residual alto de T-58 sem auditoria externa): **pendente de confirmação** — até lá, este ADR vale como registro formal da decisão, e a confirmação deve ser anotada aqui com data.
