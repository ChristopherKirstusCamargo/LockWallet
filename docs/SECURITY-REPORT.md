# Security report — Lock Wallet (historical record of rounds 2.0–5.0)

> **Update note (`v5.3.0`–`v5.5.0`, 2026-11-30):** this document keeps the plain-language history of rounds 2.0 to 5.0. Since `v5.3.0`+, release signing uses a persistent offline RSA-4096 key (`1705dd89...`), Quick Send allows contextual biometric confirmation exclusively for destinations registered with PIN + biometrics + a 1 h interval, and `v5.5.0` added the `R1`–`R7` fixes documented in [`../SECURITY.md`](../SECURITY.md) and [`../CHANGELOG.md`](../CHANGELOG.md).

> **Review of 2026-11-26:** the technical review F-01 to F-25 (confidential balance, overlays, accessibility, clipboard,
> address poisoning, send protections, supply chain) is in
> [`SECURITY-REVIEW.md`](SECURITY-REVIEW.md). The sections below describe the earlier rounds and remain valid as history.

Audience: users and reviewers · Baseline date: 2026-11-19 · App evaluated: **Lock Wallet (final version)** — includes everything tested in
the earlier rounds. The app does not display a version number.

> **Security correction — 2026-11-21:** the current code restricts biometrics to unlocking the view. Every
> signature (send, stake and confidential balance) requires the PIN, and the custody layer itself rejects biometric
> sessions in the signing methods. Therefore, the older descriptions in this report saying that a
> coerced fingerprint could sign were out of date. Coercion can still expose balances and displayed information;
> this correction does not protect a compromised operating system or a device already controlled by the attacker.

This report explains, in plain language, **which attacks we tried against Lock Wallet**, **how** each one
was attempted, **what happened** (blocked, or found and fixed), **which protection exists today** and **what is still
a limit**. It contains no code; the technical details live in the project's internal documents (threat model and ADRs).

---

## 1. One-minute summary

- **Four attack rounds** were carried out (2.0, 3.0, 4.0 and the final round). In total, **more than 85 attack scenarios**.
- In 2.0 we found **1 high-severity issue, several medium and a few low** — **all fixed**.
- In 3.0 we found **2 medium and 2 low** — **all fixed**.
- In 4.0 we attacked the **new staking flow** and the **transparent look**: **2 small weak points** — fixed.
- In the **final round** we attacked **every module** again, focusing on “device” cases (full storage, missing
  reboot counter, clock going backwards, switching wallets in the middle of a read) and on the new features (stake ordering by
  return, stake added to the balance, configurable fingerprint window and “Lock now”). We found **6 issues (2 medium,
  4 low) and 1 hardening point** — **all fixed**, each with an automated test.
- **No tested attack managed to**: move money without your approval, read your secret phrase, sign something different from
  what you reviewed, or wipe your wallet.
- **Most important honest limit:** Lock Wallet **has not had an external audit** (by an independent security
  firm) and **has not been tested on a physical phone with real money** in this environment. The tests ran on a
  simulated Android. **Start with small amounts.**

How to read the result of each attack:
- ✅ **Blocked** — the protection already existed and held.
- 🔧 **Found and fixed** — the attack worked (fully or partially); the defect was fixed and gained an
  automated test that repeats the attack on every new version.

---

## 2. How the tests were done

- **Automated attack tests:** small programs that play the attacker (a lying network server,
  a malicious website, a tampered file, a spy app, etc.) and check that the wallet refuses. They run
  automatically on every build — if someone breaks a protection in the future, the build fails.
- **Fuzzing:** we threw thousands of random and “almost right” inputs at the data readers (transactions, backup
  files, vault) to see whether anything crashes or accepts garbage.
- **Manual review** of the code and of the final application (the signed APK file): permissions, what is exposed to
  other apps, Android backup, logs.
- **Checks against the real network** (read-only): addresses and validator data verified directly on the Solana network.

---

## 3. Attacks attempted — round 2.0

| # | Attack | How we tried it | Result | Protection that exists today |
|---|---|---|---|---|
| 1 | **Huge fee** (draining the wallet through the “priority fee”) | a normal-looking transaction with an enormous priority fee | 🔧 **Found (high) and fixed** | A fee above 0.005 SOL is **blocked**; so is a fee that cannot be calculated; the review screen shows the maximum fee |
| 2 | **A lying server says “your transaction expired”** so you pay twice | a fake network server declared a false expiry | 🔧 **Found and fixed** | “Expired” is only accepted with proof from **two servers**; otherwise it stays “unknown” and the app does not suggest resending |
| 3 | A server sends extra data in the simulation to **crash the app** | a response with extra accounts | 🔧 **Fixed** | Strict parsing; an odd response becomes a friendly error, without crashing |
| 4 | A transaction **without a priority fee** does not land on a congested network (you try again and get confused) | sending on a busy network | 🔧 **Fixed** | A reasonable automatic fee (capped at 0.001 SOL) |
| 5 | Sending to only one server (if it “swallows” the transaction) | silent primary server | 🔧 **Fixed** | The same bytes go to every server |
| 6 | Server down / usage limit (error 429) | we simulated an outage and a rate limit | 🔧 **Fixed** | Automatic switch to the backup server, with a wait |
| 7 | An unexpected error **brings down the app** in the middle of an operation | we forced internal failures | 🔧 **Fixed** | Friendly message; nothing is ever half-signed |
| 8 | **Viewing wallet screens while the app is locked** (skipping the lock screen) | we tried to navigate directly to internal screens | 🔧 **Fixed** | Strict “gate”: locked ⇒ only the unlock screen |
| 9 | **A pasted secret phrase stays on the clipboard** (other apps read it) | we pasted the phrase and read the clipboard afterwards | 🔧 **Fixed** | Pasting clears the clipboard; password keyboard |
| 10 | A response to **another request** (server/proxy shuffles responses) | swapped responses | 🔧 **Fixed** | Every response is matched against its request |
| 11 | The server **says the fee is lower** than it is | fake fee | 🔧 **Fixed** | The wallet calculates it on its own and shows the higher of the two |
| 12 | A malicious link opened by the app | we tried to open arbitrary sites | 🔧 **Fixed** | Only the official Solana explorer opens |
| 13 | **Separate windows** (pop-ups) escaping the screenshot and overlay protection | review of every screen | 🔧 **Fixed** | All sheets and notices are drawn inside the protected window |
| 14 | **Going back to a test network** (fake balance) | a server from another network | ✅ Blocked | Main network only; the server is checked by the network's “fingerprint” |
| 16 | Fake sign-in (different domain) | a site with a swapped domain | ✅ Blocked/warned | Strong warning when the domain does not match |
| 17 | **Unknown program** in a transaction | a transaction with a strange program | ✅ Blocked | Programs outside the closed list ⇒ refused; nothing is signed without being decoded |
| 18 | **Malicious Token-2022** (hidden fee, “hook”, permanent delegate) | tokens with dangerous extensions | ✅ Blocked | Forbidden by default; only harmless extensions pass |
| 19 | **Address poisoning** (an address that looks like yours) | an almost identical fake address | ✅ Warned | Full address in blocks, similarity warning, confirmation on the first send |
| 20 | **Changing who controls your stake** | a transaction trying to change the authority | ✅ Blocked | That instruction does not exist in the allowed list |
| 21 | **Malicious QR code** (hidden payment request) | a QR with a transaction request | ✅ Blocked | Only the address is read |

---

## 4. Attacks attempted — round 3.0

| # | Attack | How we tried it | Result | Protection that exists today |
|---|---|---|---|---|
| 22 | **Using a biometric session to access a secret or sign** (only the screen prevented it) | direct calls to the custody API with a biometric session | 🔧 **Hardened in the custody layer** | The vault refuses the phrase, backup, new accounts and every signing method without the **PIN** |
| 23 | **Editing the fingerprint file** so it works forever (without asking for the PIN every 72 h or after a reboot) | we edited the file and recomputed the “checksum” | 🔧 **Found (medium) and fixed** | The file now has a seal made with a key stored in the security chip; edited ⇒ fingerprint disabled, the PIN works |
| 24 | **Broken random number generator** (predictable phrase) | we simulated a generator that always returns the same value | 🔧 **Found (low) and fixed** | The wallet refuses to create the phrase |
| 25 | **Backup password cut off on screen** (you write it down incompletely and lose the backup) | small phone + large font | 🔧 **Found and fixed** | Password in an adaptive numbered grid; a test proves that the words shown are exactly the password used |
| 26 | Fingerprint record **swapped between wallets** or **after changing the PIN** | we copied/tampered with records | ✅ Blocked | The record is bound to the wallet and the PIN; tampered ⇒ deleted, the PIN works |
| 27 | **A new fingerprint enrolled on the phone** (by someone else) | we simulated a new enrollment | ✅ Blocked | The wallet's fingerprint unlock is turned off; the PIN is required again |
| 28 | **PIN brute force** | thousands of attempts, including killing the app midway | ✅ Blocked | Growing wait (up to 24 h); the attempt is counted before checking; the wallet is **never wiped** |
| 29 | **Copying the vault files** + trying to guess the PIN off the phone | we copied the files | ✅ Blocked | Without the key in the phone's security chip, the files do not open |
| 30 | **Vault files swapped/mixed/old** | we swapped and rolled back versions | ✅ Blocked | Each part is bound to the others; mismatch ⇒ does not open (nothing deleted) |
| 31 | **Tampered backup (LWRP file)** or wrong password | corrupted/forged files, fuzzing | ✅ Blocked | Exact size and format checked first; encryption that detects any change |
| 32 | **Another app opening the wallet** through links/“intents” | forged intents | ✅ Blocked | Only 1 open door (launching the app), which reads no incoming data; nothing is signed without unlock + review + PIN |
| 33 | **Screenshot / screen recording / spy app on top** (tapjacking) | capture and overlay | ✅ Blocked | Screenshot protection, touches from overlays filtered, overlay windows hidden |
| 34 | **Android backup / transfer to another phone** carrying the vault | APK review | ✅ Blocked | Backup and transfer disabled |
| 35 | **Logs** leaking data | automated search of the code | ✅ Blocked | Logging is forbidden; no telemetry; no server of our own |
| 36 | **Fake quote** in one of the 10 currencies | a lying price source | ✅ Blocked | Plausible range per currency; the quote never feeds into signing |
| 37 | **Debugger / “hook” tools** | known signals | ✅ Detected (warning) | Warning in the Security Center (not a guarantee) |
| 38 | Phrase and key generation (full check) | compared with 3 independent implementations and official vectors | ✅ Correct | The same addresses as the references |

---

## 5. Attacks attempted — round 4.0

The focus of this version was the **more transparent look** and the **new staking flow with recommended validators**. We attacked both.

| # | Attack | How we tried it | Result | Protection that exists today |
|---|---|---|---|---|
| 39 | **A lying server sends the same validator twice** (one “offline” and one “healthy”) to fool the recommended block | forged response with a duplicate | 🔧 **Found (low) and fixed** | Contradictory response ⇒ validator **hidden** (fails closed) |
| 40 | **Absurd stake numbers** to confuse the concentration calculation | huge and negative stakes and impossible commissions | 🔧 **Found (low) and fixed** | A calculation that does not overflow; impossible value ⇒ validator treated as unknown |
| 41 | **A recommended validator goes offline** | we marked it as delinquent | ✅ Blocked | It disappears from the block with a notice; if you had already chosen it, the choice is undone; the review also refuses |
| 42 | **A recommended validator raises its commission** (e.g. from 0% to 40%) | altered commission | ✅ Blocked | Shows “commission increased” and cannot be chosen; the review refuses with a clear message |
| 43 | **Swapping the machine** behind a recommended validator (different identity) | swapped identity | ✅ Blocked | Treated as unknown and hidden |
| 44 | **A stale list on screen** (choosing something that changed minutes ago) | we changed the network between the choice and the review | ✅ Blocked | The list is re-read every 60 s and **again at review time** |
| 45 | **Hidden liquid staking** (swapping native staking for a “pool” or receipt token) | we checked the generated instructions | ✅ Blocked | Only 3 native steps: create account, initialize, delegate — the authority is always you |
| 46 | **A dangerous “advanced” choice** (pasting an unknown validator address) | we pasted arbitrary addresses | ✅ Warned | Strong warning in advanced mode and again in the review; the address must exist on the network |
| 47 | **Transparent glass making text unreadable** (you misread an amount/address) | we measured contrast in both themes, including with the opposite color behind | ✅ Passed | Main text has ≥ 7:1 contrast even in the worst case; an automated test fails if it gets worse |
| 48 | **Transparency revealing the phrase/amounts behind** a sheet | screen review | ✅ Blocked | What is behind is blurred; screenshot protection remains; nothing new is displayed |

---

## 6. Attacks attempted — final round

Focus: everything again, from an attacker's point of view, plus the weak points flagged in the previous assessment (score 6.5/10) that could be attacked in the code.

| # | Attack | How we tried it | Result | Protection that exists today |
|---|---|---|---|---|
| 49 | **Switching wallets (or networks) while the balance is still loading** — the late response for the old wallet appeared in the new one | we simulated the switch in the middle of a read | 🔧 **Found (low) and fixed** | Every read has a “generation token”; a response from before the switch is discarded |
| 50 | **A huge typed amount** (near the number limit) to overflow balance + fee and slip past the check | amounts of 9 billion SOL and more | 🔧 **Found (low) and fixed** | Arithmetic that cannot overflow + a ceiling of 1 billion SOL; nothing reaches the review. (The network would refuse anyway; nobody would lose money) |
| 51 | **“1.000” read as 1 SOL** (in Brazil, “1.000” means one thousand) | we typed amounts with a thousands separator | 🔧 **Found (low) and fixed** | “1.000”, “12.500”, etc. are refused as **ambiguous**, with the hint “use a comma for decimals” |
| 52 | **Fingerprint after a reboot** on a phone that **does not report the reboot counter** (some manufacturers) | missing counter + waiting for the phone to stay on longer than before | 🔧 **Found (medium) and fixed** | No counter ⇒ the wallet **always asks for the PIN** whenever in doubt; the PIN always works |
| 53 | **Fingerprint coercion** (forcing your finger) within a long 72 h window | review of the flow and the custody layer | 🔧 **Hardened** | Biometrics only open the view; they do not sign. Default window **24 h** (1/4/24/72 h), lengthening requires the PIN and **“Lock now”** blocks biometrics until the next PIN |
| 54 | **Editing the fingerprint file** to lengthen the window or erase “Lock now” | we edited the file and recomputed checksums | ✅ Blocked | The file is sealed with a key from the security chip; edited ⇒ fingerprint disabled, the PIN works |
| 55 | **An old fingerprint file** (from earlier versions, without a window) | we loaded the old format | ✅ Blocked | It gets the strictest default (24 h) |
| 56 | **The phone clock going backwards** (or a clock failure) to stretch the fingerprint window | we rolled back the internal clock | ✅ Blocked | Clock went back ⇒ asks for the PIN; the wall clock is never used |
| 57 | **Full storage / a disk that does not write** when counting a PIN attempt (to try PINs “for free”) | we blocked the counter write | ✅ Blocked | If the attempt cannot be counted, **the PIN is not even checked**; nothing is deleted; when writes work again, everything works |
| 58 | **A server invents a validator's performance** to put it at the top of the stake list | absurd, negative, repeated rewards | ✅ Blocked | Performance is compared with the network median (stake-weighted) and **capped at 100%**; odd data ⇒ “no data”, never an advantage; safety always comes before return |
| 59 | **A server hides the real commission** (low percentage, high fine-grained commission) | two different commission fields | ✅ Blocked | **The larger** of the two always applies; commission increased ⇒ blocked |
| 60 | **Someone else's stake account “appearing” in your balance** (inflating the total) | a stake account with you as “operator” but another person as owner | ✅ Blocked | Only stake that **you** can withdraw counts toward the total |
| 61 | **Fake stake reward** | a reward larger than the account, from another epoch, negative | ✅ Blocked | Inconsistent data ⇒ the reward line **disappears** (never shows an invented number) |
| 62 | **“Send all” using the stake** (trying to spend what is locked) | sending the maximum with stake in the balance | ✅ Blocked | “Max” uses only the **Available** amount; anything above is refused |
| 63 | **The stake read fails** and the total balance is wrong | a server with no stake response | ✅ Blocked | Shows only the available amount and warns that the total is incomplete |
| 64 | **Malformed validator responses** (wrong-length fields, commission outside 0–100%, huge lists) | targeted fuzzing | ✅ Blocked | Strict parsing; bounded list; odd response ⇒ friendly error, nothing signed |
| 67 | **A real main-network response with a “sentinel row”** (maximum 64-bit number) for an offline validator | we checked against the real network response, downloaded the same day | 🔧 **Found (medium) and fixed** | Before the fix, the strict parser refused the whole list and staking would not load. Now the sentinel row is ignored and the rest is read normally; tested with the real format |
| 68 | **A network unit change (Alpenglow)**: since 2026-10-21 the vote account counter stores **rewards in lamports**, not votes — a bigger validator looked “better” | we compared with real data from 685 validators | 🔧 **Found (low) and fixed** | Performance measured **per staked SOL** against the network median; old epochs (different unit) ignored |
| 65 | **Version number revealed on screen** (helps an attacker target a version's defects) | we scanned every screen and help text | ✅ Passed | No version appears in the app |
| 66 | **Small screen + huge font** hiding part of the balance/address | 320 dp width, 200% font | ✅ Passed | Values shrink to fit; nothing is cut off |

The following were also re-checked, with the same result as in earlier rounds: doors open to other apps (only 1),
links and QR, LWRP backup, build rules (R8 strips logging), APK permissions and the
entire repository history (no keys, passwords or keystore).

---

## 7. What protects you today (in one list)

1. **Nothing is signed without you seeing and approving it** — and what is signed is exactly what was shown (checked twice).
2. A **closed list** of what the wallet accepts to sign; everything else is refused or shown “raw” with a warning.
3. **Mandatory simulation** before signing.
4. **Phrase and keys only on your phone**, encrypted with a key from the security chip + PIN (Argon2id).
5. **A wrong PIN never wipes** the wallet; it only makes you wait.
6. **Optional fingerprint for viewing only**, with the PIN required after a reboot, after a PIN failure, every **24 h**
   (default; 1/4/24/72 h), to view/export the phrase and for **every signature**; **“Lock now”** forces the PIN immediately.
7. **No server of our own, no telemetry, no logs.**
8. **Main network only**, verified.
9. **Dangerous Token-2022 blocked by default.**
10. **Native staking only**, the authority is always yours, recommended validators checked live.
11. **Protection against screenshots and apps on top.**

---

## 8. Remaining limits (honestly)

- **No external audit.** All reviews were internal. For large amounts, an independent audit is the
  recommended next step.
- **Not tested on a physical phone with real funds** in this environment; the tests run on a simulated Android. Run the
  manual release checklist with **small amounts** before real use.
- **A rooted phone or compromised system** can see everything the app shows and tamper with the app. No mobile
  wallet fully solves this.
- **Fingerprint coercion:** if the fingerprint is enabled, within the chosen window (default 24 h) someone can force your
  finger and open the **view** of balances and displayed data, but cannot sign or view/export the phrase. Shorten the
  window, use **“Lock now”** before risky situations or keep the fingerprint turned off.
- **A 6-digit PIN is short** off the phone; the real protection comes from the device's security chip.
- **Network servers can lie about the displayed balance** (they cannot steal, but they can show a wrong number). If the
  two default servers agree on a lie, the wallet does not notice. The simulation is an estimate from external servers, not a guarantee.
- **A recommended validator is an informed opinion, not a guarantee.** A validator can raise its commission **after** you
  have delegated: the app starts showing the new commission, but it does not move your stake on its own (you decide whether to deactivate and delegate
  again).
- **You can ignore warnings** (look-alike address, unknown program, advanced mode). The wallet warns, but the final
  decision is yours.
- **A weak backup password** leaves the backup file vulnerable; use the generated 8-word password.
- **The debugger/hook detector** is only a warning; a skilled attacker can hide it.

---

## 9. Practical recommendations

1. Start with **small amounts**; then increase gradually.
2. **Write the phrase down on paper** (never a photo) and also keep the backup with the generated password.
3. Keep the **fingerprint turned off** if you fear being forced to unlock — or use a 1 h window and “Lock now”.
4. For staking, prefer the **recommended block**; use **Advanced** only if you know exactly whom you are delegating to.
5. Always check the **full address** before sending.
6. Before holding large amounts, consider an **external audit**.
