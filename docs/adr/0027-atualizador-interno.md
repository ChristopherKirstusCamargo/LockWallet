# ADR 0027 — Atualizador interno verificado (revoga a cláusula "sem updater" do ADR 0007)

- Estado: aceito (5.13.0)
- Revoga (em parte): ADR 0007 ("Sem Firebase/analytics/crash reporting/backend/updater")

## Contexto

O ADR 0007 (2026-11-19) decidiu "Sem Firebase/analytics/crash reporting/backend/updater".
Na prática, desde a 5.5.0 (endurecido até a 5.9.0) o app inclui um atualizador interno
completo (`app/update/AppUpdater.kt` + `UpdateStatusReceiver` privado): download do APK
da Release oficial no GitHub, verificação SHA-256 em streaming direto para a
`PackageInstaller.Session`, anti-downgrade estrito, rejeição de múltiplos signatários
e pinning em tempo constante do certificado oficial (`OFFICIAL_SIGNING_CERT_SHA256`).
O README e o SECURITY.md documentam o atualizador como funcionalidade central desde a
5.9.0, mas nenhum ADR registrava a revogação do 0007 (L-93): quem confiasse apenas nos
ADRs concluiria que o atualizador não existe — e deixaria de revisá-lo.

## Decisão

- A cláusula "sem updater" do ADR 0007 está **revogada**. O restante do 0007 (sem
  Firebase/analytics/crash reporting/backend; licença Apache-2.0) permanece válido.
- O atualizador interno é uma funcionalidade aceita e permanente, regida por:
  - `docs/threat-model.md` (T-47/T-78) e `SECURITY.md` (seção do atualizador);
  - `docs/RELEASE-CHECKLIST.md` §1–§3 (proveniência do APK e continuidade do certificado).
- Regras de segurança do atualizador (não negociáveis sem novo ADR):
  - O APK só é instalado após SHA-256 conferido contra o `.sha256` oficial da Release,
    pacote idêntico, `versionCode` estritamente maior e certificado igual ao instalado
    **e** ao oficial compilado (`OFFICIAL_SIGNING_CERT_SHA256` — pin obrigatório, sem
    fallback TOFU; L-62).
  - A instalação sempre passa pela confirmação do próprio Android (L-58: o app não
    solicita dispensa com `USER_ACTION_NOT_REQUIRED`).
  - Callbacks do instalador só para o `UpdateStatusReceiver` não exportado, com token
    aleatório de 128 bits por sessão; `STATUS_SUCCESS` é re-verificado contra o pacote
    instalado (L-60).
  - Sem credencial embutida: a API do GitHub é consultada sem autenticação (L-63);
    rate-limit (403/429) é informado como tal, não como falha genérica.
- Mudança de modelo de distribuição (loja, outro canal, rotação de chave) reabre este ADR.

## Consequências

- O threat model e o SECURITY.md passam a ser a referência viva do atualizador; revisões
  futuras não podem assumir a inexistência dele com base no ADR 0007.
- A rotação emergencial de chave continua proibida de desativar a verificação de
  certificado (ver `docs/RELEASE-CHECKLIST.md` §5).

## Teste

- `AppUpdaterTest` (pinning de URL/host, SHA-256, certificado, anti-downgrade, pin
  oficial obrigatório, re-verificação pós-instalação, cancelamento).
- `verifyReleaseApk` + SBOM CycloneDX por release em `ci.yml`.
