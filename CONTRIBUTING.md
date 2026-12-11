# Contributing to Lock Wallet

Thank you for helping make Lock Wallet safer and better. This is wallet software that handles real funds, so contributions are held to a deliberately high bar.

## Before you start

- **Security issues:** never open a public issue or pull request for an exploitable flaw. Use the private channel described in [`SECURITY.md`](SECURITY.md).
- **Bugs and ideas:** search existing issues first, then open one using the templates.
- **Larger changes:** open an issue before writing code so the approach can be agreed. Changes that alter security boundaries need a new or updated [ADR](docs/adr/README.md).

## Development setup

Pinned requirements: JDK 21, the Gradle wrapper (8.14.3), Android SDK (`platforms;android-36`, `build-tools;36.0.0`, NDK `27.2.12479018`), Rust `1.98.1` with `cargo-ndk`, and Python 3.

```bash
git clone https://github.com/ChristopherKirstusCamargo/LockWallet.git
cd LockWallet
python3 -m pip install --user -r tools/requirements-security.txt
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

cargo test --locked --manifest-path native/privacy-ring/Cargo.toml --lib
./gradlew ciCheck
```

`ciCheck` is the gate every pull request must pass. It runs the module-boundary and forbidden-API guards, the JVM and Robolectric test suites, `assembleDebug`, the release manifest inspection and release lint. The same checks run in [`ci.yml`](.github/workflows/ci.yml).

Never commit `local.properties`, keystores, `signing.properties` or any signing material. The project has no signing secrets in CI by design.

## Project rules enforced by the build

- `:app` must not depend on `:core:crypto` (`verifyModuleBoundaries`).
- No `Log`, `println` or `printStackTrace` in production code, no `Float`/`Double` for money in financial or RPC modules, and no test-network endpoints (`verifyForbiddenApis`).
- No new dependency without an architectural justification. New dependencies need SHA-256 entries in `gradle/verification-metadata.xml` and `--locked` Cargo builds.
- No telemetry, analytics or new network destinations.
- Every security fix ships with a deterministic test that reproduces the rejected scenario.

Read [`docs/architecture.md`](docs/architecture.md) and the relevant ADRs before touching custody, crypto, parsing or networking code.

## Coding conventions

- Kotlin, following the style of the surrounding code. Keep functions small and side-effect boundaries explicit.
- UI motion goes through the shared motion tokens; do not scatter ad-hoc durations.
- User-visible strings go through the localization layer (`ui/I18n.kt`) so every supported language stays complete.
- Do not leave developer annotations or explanatory scratch text in the shipped UI.

## Commits and pull requests

- Use short, imperative [Conventional Commit](https://www.conventionalcommits.org/) style subjects, for example `fix: reject unknown program in stake path` or `docs: clarify release verification`.
- Keep pull requests focused: one concern per PR, with a description of the motivation, the approach and how it was tested.
- Fill in the pull request template, including the security checklist.
- CI must be green. Maintainers may ask for additional tests or an ADR.

## AI-assisted development

Lock Wallet is built with AI assistance under human direction, and says so openly. AI models were used for implementation, adversarial code review and UI design; Snyk was used as an automated static-analysis scanner. None of them is an independent human auditor or a third-party audit firm. Contributions made with AI tools are welcome under the same rules as any other: you are responsible for understanding, testing and being able to explain every line you submit.

## Licensing

By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).

Please follow the [Code of Conduct](CODE_OF_CONDUCT.md).
