# Contribuindo e Governança | Contributing & Governance

## Créditos | Credits

| Português | English |
|:---|:---|
| **Idealização e manutenção humana:** Zhar (`@ChristopherKirstusCamargo`) | **Conception & Human Maintenance:** Zhar (`@ChristopherKirstusCamargo`) |
| **Arquitetura inicial (assistida por IA):** Grok Bot | **Initial Architecture (AI-assisted):** Grok Bot |
| **Engenharia de segurança e revisão adversarial (modelos de IA):** GLM-5.3, GLM-5.4 (Max), DeepSeek V4-Pro, ChatGPT, Gemini 4, Grok Bot, Claude Sonnet 5.5 (Medium), Claude Sonnet 5 (Medium) e Claude Sonnet 4.6 (Max). | **Security Engineering & Adversarial Review (AI models):** GLM-5.3, GLM-5.4 (Max), DeepSeek V4-Pro, ChatGPT, Gemini 4, Grok Bot, Claude Sonnet 5.5 (Medium), Claude Sonnet 5 (Medium) and Claude Sonnet 4.6 (Max). |
| **Análise estática automatizada (SAST):** Snyk | **Automated Static Security Analysis (SAST):** Snyk |
| **Design de interface e experiência do usuário (UI/UX, assistido por IA):** Grok Bot e Gemini 4 | **UI/UX Design (AI-assisted):** Grok Bot and Gemini 4 |

> [!NOTE]
> **Transparência sobre autoria e auditoria:** A Lock Wallet é mantida por um único mantenedor humano (**Zhar**). Os sistemas listados acima (Grok, GLM, DeepSeek, ChatGPT, Gemini, Claude) são **modelos de inteligência artificial** utilizados como ferramentas de apoio à implementação e revisão adversarial de código, e o Snyk é um scanner automatizado de análise estática. **Nenhum deles constitui uma firma externa ou auditor humano independente contratado.**

---

## Como contribuir | How to Contribute

1. **Vulnerabilidades de segurança:** nunca abra *issues* ou *pull requests* públicos para relatar falhas exploráveis. Use o canal privado descrito em [`SECURITY.md`](SECURITY.md).
2. **Invariantes obrigatórios em Pull Requests:**
   - Zero dependências novas sem justificativa arquitetural e hashes SHA-256 em `gradle/verification-metadata.xml` / `--locked` em `Cargo.lock`.
   - Nenhuma violação de `verifyModuleBoundaries` (`:app` nunca importa `:core:crypto`) ou `verifyForbiddenApis` (proibido `Log`, `println`, `Float`/`Double` em módulos financeiros/RPC e qualquer endpoint Devnet/Testnet).
   - Toda correção de segurança deve vir acompanhada de testes unitários/adversariais determinísticos que reproduzam o cenário rejeitado.
   - A validação pesada (`cargo test --locked`, `./gradlew ciCheck` e campanha determinística) roda obrigatoriamente nos workflows do GitHub Actions (`.github/workflows/ci.yml`).

<p align="center">
  <a href="https://giphy.com/gifs/sNUWF7fAUP2q4">
    <img
      src="https://media.giphy.com/media/sNUWF7fAUP2q4/giphy.gif"
      width="600"
      alt="Lock Wallet"
    />
  </a>
</p>
