# Avernus Compatibility

Source of truth: the supplied `avernus_notes_desktop.zip` (Python/PySide6 app + Rust `avernus_native`).
Everything below is cited from that source; nothing was guessed.

## 0. What Avernus actually stores (critical finding)

| Mode | Where | Encrypted? |
|---|---|---|
| **Current build** (`core/storage.py`, `core/note_manager.py`, `config/settings.py`) | `.data/notes.json` | **No – plaintext JSON.** The master password is only an *app lock*: PBKDF2-HMAC-SHA256, 310 000 iters, hash in `auth.json` (`core/auth.py`). `settings.py`: "No cryptographic imports." |
| **Retired encrypted pipeline** (`core/note_manager_min.py`, `core/backup_recovery.py`, `security/*`) | notes data file = base64 text of a **CVBFv4** container; separate salt file | Yes |

QuickNotes imports both (user decision): CVBFv4 via `AvernusReader.decrypt`, plaintext via `AvernusReader.parsePlaintext` (with a loud "NOT encrypted" warning).

## 1. CVBFv4 container (exact)

Files: `config/crypto_constants.py`, `security/crypto_ops.py`, `security/crypto_engine.py`, `rust_core/src/{container,keymix,crypto_core}.rs`.

| # | Item | Value |
|---|---|---|
| 1 | Cipher | AES-256-GCM (id 1, default) or ChaCha20-Poly1305 (id 2); AAD = none; 96-bit nonce; 128-bit tag |
| 2 | KDF | **Argon2id** v1.3 (OpenSSL via `cryptography`) |
| 3 | KDF params | t = 5, m = 262 144 KiB (256 MiB), p = 4, output 32 B |
| 4 | Salt | 32 random bytes (`secrets.token_bytes`), stored **outside** the container; decrypt requires ≥ 8 B |
| 5 | Nonce | 12 random bytes, in container header offset 12 |
| 6 | Auth | **Extra** HMAC-SHA384 (48 B, full length) over `nonce ‖ AEADciphertext+tag`, appended after the ciphertext; verified *before* AEAD decryption. Key: `auth_key = HKDF-SHA384(ikm = enc_key, salt = salt, info = "CryptVault-Pro-v4-Maximum-Security", L = 80)[32:80]` (first 32 B discarded) |
| 7 | Serialization | `base64( MAGIC(8) ‖ VERSION u16-BE ‖ PROFILE u8 ‖ CIPHER u8 ‖ NONCE(12) ‖ CT+TAG ‖ HMAC(48) )`; MAGIC = `"CVBFv4\0\0"`, VERSION = 4, PROFILE = 0x02 |
| 8 | Plaintext | UTF-8 of `json.dumps(list_of_note_dicts, separators=(",",":"))` (ASCII-escaped, so emoji appear as `💙` pairs); note dict = `{text,title,geo,color,icon_file,pinned,font_size}` (`ui/sticky_note.py::to_dict`) |
| 9 | Password material | `password.encode("utf-8")` — **no normalization, no trimming**; if a keyfile is used: `‖ SHA-256(keyfile)` (keyfile ≤ 4 MiB) |
| 10 | Versioning | only v4 is accepted by `parse_container`; legacy HMAC fallback removed (AVN-002) |
| 11 | Extra mechanisms | `backup_recovery.py` outer encrypted bundle with inner HMAC-SHA384 (see A2) |

Parse order mirrored exactly: length ≥ 25 → magic → version == 4 → cipher ∈ {1,2} → payload ≥ 64 B → HMAC → AEAD.
Integrity-wise, MAGIC/VERSION/PROFILE/CIPHER bytes are **not authenticated** (HMAC covers nonce‖ciphertext only). The PROFILE byte is ignored by Avernus; QuickNotes ignores it too (test `modifiedProfileByteIgnoredLikeAvernus`). A wrong password and a modified file are indistinguishable (both fail the HMAC) — QuickNotes reports them as one error, as Avernus does.

## 2. Assumptions and open items — read before claiming desktop interoperability

* **A1 – salt file.** `note_manager_min.py` calls `ensure_salt_file()` (from `core/storage.py`) but **the supplied `storage.py` no longer contains it** (it is the plaintext version; the `.pyc` copies are the same). `SALT_FILE`, `VERIFY_FILE`, `MASTER_BACKUP_FILE` are imported by `backup_recovery.py` but **not defined** in `config/settings.py`. The salt *content* is known (32 raw bytes: `backup_recovery._read_binary(SALT_FILE)`), but its **file name/location and any framing are unconfirmed**. QuickNotes asks the user to pick the salt file and treats its bytes as the raw salt. **Needed from you:** the old `core/storage.py` (with `ensure_salt_file`, `ensure_verify_file`, `verify_master_key`) and the old `settings.py` constants.
* **A2 – master backup.** `restore_from_master_backup` can only be called with an already-derived key, and the salt it needs is *inside* the backup, so it cannot bootstrap a restore on a fresh machine. Not supported for import.
* **A3 – fixtures are not from the Windows build.** They were generated here by running the **original Python** `crypto_ops.encrypt_data` / `crypto_engine` (Argon2id/HKDF/AEAD from the `cryptography` package) with only `config.settings` stubbed (the real one imports PySide6 and lacks `DEFAULT_CIPHER`/`SECURITY_PROFILE`; set to AES-GCM / 0x02). The Rust `.pyd` (Windows-only) was **not executed**; its source computes the same HMAC and password material. **Final proof still required:** decrypt a *real* encrypted file produced by your Windows install.
* **A4 – timestamps.** Avernus notes have none; QuickNotes sets created/modified to the import time and says so in the import report.
* **A5 – unrecognised fields** are preserved in `Note.sourceMeta`.

## 3. Fixtures (`fixtures/avernus/`, generator `tools/gen_avernus_fixtures.py`)

Password for good fixtures: see each `meta.json`. Each directory: `notes.enc`, `salt.bin`, `meta.json`, `expected.json` (+ `keyfile.bin`).

`empty`, `single`, `multiple`, `unicode` (Filipino, emoji, ZWJ sequences, flags, CJK, Arabic, Greek, multiline), `long` (~190 KB), `special` (quotes, backslashes, NUL, CRLF, U+2028), `chacha20`, `keyfile`, `wrong_password`, `corrupt_ciphertext`, `corrupt_hmac`, `modified_nonce`, `modified_cipher`, `modified_profile`, `unsupported_version`, `unsupported_cipher`, `bad_magic`, `truncated`, `plaintext_json`, plus `kdf_kat.json` (Argon2id+HKDF known answer).

## 4. Verification results

* Spec-level Python reference decryptor (`tools/verify_spec.py`) vs. all 18 fixture sets: **18/18 PASS** (`fixtures/SPEC_VERIFY_RESULT.txt`).
* Kotlin `AvernusFixtureTest` (25 tests, real fixtures, BouncyCastle Argon2id): **25/25 PASS**, including the Argon2id/HKDF KAT, correct/incorrect password, empty/single/multi, Unicode, long, special, ChaCha20, keyfile, corrupted ciphertext/HMAC, modified nonce/cipher id, unsupported version/cipher, truncation, detection, plaintext import, and "source file never modified" (`fixtures/JVM_TEST_RESULTS.txt`).
