# ADR 0025 — Sealed application data (send protections and recipient history)

- Status: accepted (5.11.0)
- Context: the send protections (`sp.book`, `sp.allow`, `sp.limit`, `sp.confirmNew`, `sp.pending`, `sp.spent`,
  `sp.unanchored`) and the recipient history lived in `SharedPreferences` in plaintext and without authentication
  (the journal and the Quick Send policy are already authenticated with a Keystore HMAC).

## Decision
- A **non-exportable** AES-256-GCM key in the Android Keystore (`lw.appdata.v1`), without requiring user authentication (the
  records are read in the background during an open session; a prompt per read would make the app unusable).
- Value format: `lwkv2:` + base64url(`01` ‖ iv(12) ‖ ciphertext ‖ tag). AAD = `LockWallet/AppData/v1\0` + the record
  name, so a sealed value cannot be moved to another key. A single canonical encoding; any deviation is an
  error.
- Migration: **a single** preferences write (`commit`) seals every plaintext value and moves the recipient
  history (`recipients` → `recipients.s`). Only then is a marker key created in the Keystore. Process death between the two
  steps converges on the next start.
- The marker lives in the Keystore, not in the file: after migration, any plaintext value is treated as **damage**
  (closing the “delete the flag and re-insert plaintext” path). Tampered, moved, key-lost
  or unreadable values read as damage, and the protections **fail closed** (1-lamport limit, contacts-only mode on,
  new-address confirmation on, empty history ⇒ every destination is new).
- If sealing is impossible after migration, an unreadable value (`lwkv2:!`) is written instead of plaintext. Before
  migration, the 5.10.0 behavior is kept and the migration is retried on the next start.

## Limits (stated)
- Someone with root who writes to the preferences can still **remove** a key (which falls back to its default, e.g. contacts-only
  mode off) or restore an old sealed file; the gain is confidentiality and
  detection of forgery/partial edits, not a hardware monotonic counter.
- After migration, old plaintext blocks may remain in flash memory until the file system overwrites them
  (rewriting the XML does not guarantee physical erasure); the same applies to the `.lwle.prev` copy, which
  is overwritten with zeros before removal but is subject to flash wear leveling. It contains only
  ciphertext.
- Interface preferences (theme, language, selected wallet, hidden items) remain in plaintext: they are not
  secret and do not change what is signed.

## Verification
`SealedRecordsTest` (round trip, fresh IV, binding to the name, any altered character, malformed input) and
`SealedPrefsTest` (migration from 5.10.0 plaintext, restart, plaintext after migration, flipped byte, lost
key, Keystore failure before/after migration, death between commit and marker).
