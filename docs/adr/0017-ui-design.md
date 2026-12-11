# ADR 0017 — UI system (Phase C+)

- **Status:** Accepted (owner requirements, 2026-11-19)
- **Date:** 2026-11-19

## Decision
- A single main screen (inspired by Phantom/Uniswap): a centered counter at the top with a per-digit animated transition (spring), a floating bottom pill (Home, Stake, Private, Settings) with a spring-animated indicator; Send, Receive, Stake and Scan QR actions as round, centered buttons right below the balance. Sensitive flows (creation, restore, PIN, phrase, export) are full screens on top of the main one, with animated transitions.
- Settings: the main screen is just the profile card and a list of categories (Security, Currency, Privacy, Wallets, Appearance, About), each with an icon, title and chevron, in the style of iOS grouped lists. Each category opens its own screen, and each option exists in exactly one place.
- Surfaces: a single glass material (`Modifier.glass`) for cards, sheets, dialogs and the bar; real background blur with RenderEffect, specular highlight, inner border and depth; contrast verified by `ContrastMatrixTest`.
- Exactly two monochrome themes: white-on-black and black-on-white (a non-secret preference in SharedPreferences). Status is conveyed by symbol + text (✓ ! ✕ – i), not by color.
- “Black glass”: translucent surfaces with a thin border over a monochrome ambient glow blurred by `RenderEffect` (`Modifier.blur`, API 31 = minSdk). Blurring the content *behind* each surface is not used (cost/compatibility); the fallback is translucency.
- Until RPC exists (Phase D), the counter shows the real SOL price, labeled; never an invented balance. “Send” and Stake explain the phase in which they arrive (no dead buttons).
- Security preserved: FLAG_SECURE, `filterTouchesWhenObscured`, `setHideOverlayWindows`, vault locked and secrets discarded in `onStop` (except while the system file picker is in front), words drawn directly from a `CharArray` onto the Canvas (no `String`), PIN in its own `CharArray`, heavy work off the main thread (Argon2id, derivation, network).

## Residual risk
The Compose `TextField` requires a `String` for a typed phrase/key/password (wiped right after use; ADR 0012). QR codes are always black-on-white for scanner compatibility.
