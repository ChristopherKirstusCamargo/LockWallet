# Checklist de Release, Proveniência e Continuidade Operacional

Roteiro oficial para compilação verificável em CI, geração de SBOM, assinatura offline, inspeção de reprodutibilidade e publicação de uma nova versão da **Lock Wallet**, mantendo a continuidade criptográfica exigida pelo atualizador interno (`AppUpdater`).

## Ambiente fixado de compilação (Toolchain)

- **Sistema de CI:** GitHub Actions `ubuntu-24.04`
- **JDK:** Temurin `21` no host CI (target Kotlin/Java `JVM 17`)
- **Gradle:** `8.14.3` (com verificação de hashes em `gradle/verification-metadata.xml`)
- **Android SDK:** `platforms;android-36`, `build-tools;36.0.0`, `ndk;27.2.12479018`
- **Rust:** `1.98.1` (`rust-toolchain.toml`, targets `aarch64-linux-android` e `x86_64-linux-android`, `cargo-ndk`, `--locked`)
- **Python 3:** com `tools/requirements-security.txt` (`defusedxml==0.7.1`)

Nos comandos abaixo, `$BT` representa `$ANDROID_HOME/build-tools/36.0.0`.

---

## 1. Código e verificação em CI

- [ ] Atualizar `versionCode` e `versionName` em `app/build.gradle.kts` e o teste `ManifestAndWindowSecurityTest` (a interface principal nunca exibe número de versão, regra verificada por `FinalReleaseUiTest`). A partir da **5.XIII**, o componente menor pode ser um número romano canônico (`5.XIII` = 5.13; tag `v5.XIII`); `AppUpdater.isNewerTag` o compara numericamente e recusa formas não canônicas.
- [ ] Garantir `cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib` e `./gradlew --no-daemon ciCheck` verdes no GitHub Actions (`ci.yml`).
- [ ] Gerar o SBOM CycloneDX 1.5 (`LockWallet-<versão>.cdx.json`) via `tools/sbom.py` durante o `ci.yml`.
- [ ] Conferir no resumo da execução do job `release-artifact` o SHA-256 do `app-release-unsigned.apk` e do SBOM antes de assinar offline; assinar somente o artefato desse run (job isolado, sem testes e sem cache).
- [ ] Executar a campanha determinística de 100.000 amostras (`verification-campaign.yml` com `require_full=true`) e consolidar `docs/verification/final-report.json` e `docs/verification/verification-curve.svg`.
- [ ] Confirmar alinhamento entre `README.md`, `README.pt-BR.md`, `CHANGELOG.md`, `SECURITY.md`, `CONTRIBUTING.md` e a descrição do repositório no GitHub.

## 2. Chave de assinatura offline persistente

- As Releases oficiais são assinadas **exclusivamente offline** com a chave **RSA-4096 PKCS12** do mantenedor, cujo certificado único possui o digest SHA-256 fixo:
  `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- Nenhuma chave privada, `.p12`, `.jks`, `signing.properties` ou senha entra no Git, no workspace do projeto, em artefatos ou em Secrets do GitHub Actions.
- Procedimento de assinatura offline sobre `app-release-unsigned.apk` baixado do artefato oficial do CI:
  1. Copiar o pacote de chave offline para diretório temporário isolado em RAM/tmp (`/tmp/lw-sign-*`), sem jamais mover nem apagar o arquivo mestre original do mantenedor.
  2. Executar `$BT/zipalign -p -f 4 app-release-unsigned.apk LockWallet-aligned.apk`.
  3. Executar `$BT/apksigner sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --ks <keystore.p12> --out LockWallet.apk LockWallet-aligned.apk`.
  4. Remover imediatamente `/tmp/lw-sign-*` após verificar o APK assinado.

## 3. Verificação do APK assinado e proveniência (comparação com o CI)

- [ ] `$BT/apksigner verify --verbose --print-certs --min-sdk-version 31 LockWallet.apk`:
      esquemas v2 e v3 `true` (v1 `false`), exatamente um signatário, e digest SHA-256 do certificado igual a
      `1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a`.
- [ ] `python3 tools/verify_apk_manifest.py --aapt2 "$BT/aapt2" --apk LockWallet.apk --release`:
      confirma `allowBackup=false`, `usesCleartextTraffic=false`, `MainActivity` como único componente exportado e `UpdateStatusReceiver` com `exported=false`.
- [ ] `sha256sum LockWallet.apk > LockWallet.apk.sha256`.
- **Verificação independente de proveniência contra o CI:**
  - Como `LockWallet.apk` é assinado diretamente a partir do `app-release-unsigned.apk` emitido pelo workflow público `ci.yml` (apenas aplicando `zipalign` + bloco APK Signature Scheme v2/v3, sem recompilar código fora do CI), qualquer auditor pode extrair ambos os APKs (`unzip`) e confirmar que todos os arquivos internos (`classes*.dex`, `lib/arm64-v8a/liblockwallet_privacy.so`, `lib/x86_64/liblockwallet_privacy.so`, `AndroidManifest.xml` e `resources.arsc`) possuem **hashes SHA-256 idênticos byte a byte** ao artefato `lockwallet-unsigned-release-apk` do GitHub Actions.
  - Fontes conhecidas de variação ao recompilar do zero em outra máquina fora do mesmo runner CI: caminhos absolutos de build do Rust/NDK caso `CARGO_HOME`/diretório base divirjam; por isso a verificação primária recomendada compara entradas ZIP contra o artefato público do runner `ubuntu-24.04`.

## 4. Varredura de segredos antes de cada push

- [ ] `git status` limpo de `local.properties`, `.p12`, `.jks`, `signing.properties` ou `.apk`.
- [ ] Varredura compatível com `.gitleaks.toml` sem chaves privadas, tokens `ghp_`/`github_pat_` ou senhas no código ou em `.git/config`.

## 5. Continuidade operacional (Risco de mantenedor único)

- **Backup da chave de assinatura:** manter ao menos duas cópias cifradas offline em mídias físicas distintas e independentes do computador de uso diário.
- **Independência dos fundos dos usuários:** as carteiras da Lock Wallet usam padrões determinísticos abertos (BIP-39 2.048 palavras em inglês + SLIP-0010 `m/44'/501'/n'/0'` + LWRP v1). Mesmo na hipótese extrema de descontinuação do repositório ou perda da chave de assinatura APK, nenhum fundo depende de servidores do projeto ou de futuras atualizações para ser recuperado ou movimentado.
- **Rotação emergencial de chave:** caso a chave offline seja perdida ou comprometida, nunca desative a verificação de certificado no `AppUpdater`; publique um aviso claro instruindo os usuários a conferirem sua frase BIP-39 / backup `.lwrp` antes de realizar reinstalação limpa sob o novo certificado.
