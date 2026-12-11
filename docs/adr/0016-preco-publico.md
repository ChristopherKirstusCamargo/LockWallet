# ADR 0016 — SOL market price (public source, no key, no telemetry)

- **Status:** Accepted (owner requirement, 2026-11-19)
- **Date:** 2026-11-19

## Context
The owner requires a real price, updated in < 10 s, never an invented value, with a clear “stale/unavailable” state; Devnet balances have no value, but the real SOL price is shown with a label.

## Decision
- New module `:data:price` (pure JVM, no dependencies; only `HttpsURLConnection`). Interface `PriceSource`; `PriceService` tries **Coinbase** first (`/v2/prices/SOL-{USD,BRL}/spot`) and, on failure, **Kraken** (`/0/public/Ticker?pair=SOLUSD`, USD only). Both are public and keyless (checked in G-PRICE-1).
- Request: HTTPS only (NSC without cleartext), GET, no cookies (no `CookieHandler`), no redirects, `User-Agent: LockWallet` (Android's default would reveal the device model), 4 s timeouts, body ≤ 16 KiB, strict JSON (duplicate key, trailing garbage, depth > 16 ⇒ reject), numbers parsed as `BigDecimal` from the text, plausible range (0.0001–10⁷), pair checked (`base=SOL`, `currency`).
- Polling every **6 s** only while the main screen is composed, the app is in the foreground and the option is enabled; it stops in the background and while the vault is locked (the lock screen replaces the main screen). A quote older than 20 s ⇒ **STALE** with its age; no quote at all ⇒ **unavailable** (“—”). There is never a fallback value.
- A Settings option turns the lookup off. The price **never** feeds into signing decisions, transaction analysis or fee calculation.

## Rejected alternatives
Keyless CoinGecko (rate limit too low for 6 s); Binance (regional blocks); an in-house aggregator/server (forbidden: no backend); price via RPC/on-chain oracle (Devnet does not reflect the market).

## Consequences
New `INTERNET` permission (reused by the Devnet RPC in Phase D). The sources see the user's IP address and the time of each lookup.

## Residual risk
A compromised source or a MITM with a valid CA can show a false price (visual impact only; no certificate pinning in this phase). Privacy: the IP address is exposed to Coinbase/Kraken while enabled.

## Test
`PriceTest` (real response formats, fallback, stale, rejection of malformed/implausible/duplicate JSON, HTTPS only, interval < 10 s); `HomeUiTest` with an injected offline source (tests never touch the network).

## Condition for reopening
A source shutting down or rate-limiting the endpoint, a need for more fiat currencies, certificate pinning.
