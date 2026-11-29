# Checklist de release

Roteiro oficial para verificação em CI, assinatura offline e publicação de uma nova versão da **Lock Wallet** mantendo a
continuidade criptográfica do certificado exigida pelo atualizador interno (`AppUpdater`).

Pré-requisitos: JDK 17+, Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust conforme
`rust-toolchain.toml` com `cargo-ndk` e Python 3. Nos comandos abaixo, `$BT` representa `$ANDROID_HOME/build-tools/36.0.0`.

## 1. Código e verificação em CI

- [ ] Incrementar `versionCode` e `versionName` em `app/build.gradle.kts` (a interface do app nunca exibe número de versão,
      regra verificada por `FinalReleaseUiTest`).
- [ ] Garantir `./gradlew ciCheck` e `cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib` 100% verdes no
      GitHub Actions (`ci.yml`).
- [ ] Executar a campanha completa de 100.000 amostras determinísticas (`verification-campaign.yml` com `require_full=true`) e
      atualizar `docs/verification/final-report.json` e `docs/verification/verification-curve.svg`.
- [ ] Caso dependências mudem: atualizar e revisar `gradle/verification-metadata.xml`.
- [ ] Confirmar alinhamento entre `README.md`, `SECURITY.md` e este checklist.

## 2. Chave de assinatura offline persistente

- As Releases oficiais são assinadas **exclusivamente offline** com a chave **RSA-4096 PKCS12** do mantenedor, cujo certificado
  possui o digest SHA-256 fixo:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- Nenhuma chave privada, `.p12`, `.jks`, `signing.properties` ou senha entra no Git, no workspace do projeto, em artefatos ou
  em Secrets do GitHub Actions.
- Durante a assinatura offline a partir do artefato `app-release-unsigned.apk` gerado pelo CI:
  1. Copiar o pacote de chave offline para um diretório temporário isolado fora do repositório (`/tmp/lw-sign-*`).
  2. Executar `zipalign -p -f 4` e `$BT/apksigner sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true`.
  3. Remover imediatamente o diretório temporário (`rm -rf /tmp/lw-sign-*`), preservando intacto o arquivo mestre offline do
     mantenedor.

## 3. Verificação do APK assinado

- [ ] `$BT/apksigner verify --verbose --print-certs --min-sdk-version 31 LockWallet.apk`:
      esquemas v2 e v3 `true`, exatamente um signatário, e digest SHA-256 do certificado igual a
      `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- [ ] `python3 tools/verify_apk_manifest.py --aapt2 "$BT/aapt2" --apk LockWallet.apk --release`: OK.
- [ ] `$BT/aapt2 dump badging LockWallet.apk`: pacote `com.lockwallet.app`, `versionCode` e `versionName` esperados.
- [ ] `$BT/aapt2 dump permissions LockWallet.apk`: apenas as 5 permissões autorizadas (`INTERNET`, `USE_BIOMETRIC`,
      `HIDE_OVERLAY_WINDOWS`, `CAMERA`, `REQUEST_INSTALL_PACKAGES`).
- [ ] Gerar `sha256sum LockWallet.apk > LockWallet.apk.sha256`.

## 4. Varredura de segredos antes do commit/push

- [ ] `git status` limpo de `local.properties`, `.p12`, `.jks`, `signing.properties` ou `.apk`.
- [ ] `git grep -nIE "BEGIN (RSA |EC )?PRIVATE KEY|ghp_|github_pat_|storePassword *= *\"|keyPassword *= *\""` vazio.
- [ ] `git remote -v` apontando apenas para `https://github.com/...` sem credenciais embutidas.

## 5. Teste manual recomendado (aparelho real, valores pequenos)

- [ ] Instalação limpa ou atualização *in-place* sobre a versão anterior via `Ajustes → Sobre` (`AppUpdater`) mantendo cofre,
      PIN, idioma, moeda e tema.
- [ ] Puxar para atualizar (*pull-to-refresh*) e efeito elástico na tela inicial; testar alternância de idioma em
      `Ajustes → Aparência → Idioma` (incluindo Automático e layout RTL em Árabe/Urdu).
- [ ] Envio tradicional (PIN obrigatório, taxa isolada ≤ `0,001 SOL`) e Envio Relâmpago (multiplicador persistente `2x`–`5x`,
      prompt biométrico contextual com valor e endereço completo).
- [ ] Captura de tela bloqueada (`FLAG_SECURE`) e ocultação na visão de apps recentes.

## 6. Publicação

- [ ] Publicar Release `v<versão>` no GitHub contendo `LockWallet.apk` e `LockWallet.apk.sha256`, registrando nas notas e no
      `README.md` o SHA-256 exato do APK, o SHA-256 do certificado e os links das execuções de CI e Campanha de Verificação.
