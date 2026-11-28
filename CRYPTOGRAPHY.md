# Cryptography

Two **separate** formats. Do not confuse them.

## A. Avernus CVBFv4 (read-only, import only)
See `AVERNUS_COMPATIBILITY.md`. Argon2id(5, 256 MiB, 4) → HKDF-SHA384 → HMAC-SHA384 + AES-256-GCM/ChaCha20-Poly1305. QuickNotes never writes this format.

## B. QuickNotes native vault "QNV1"

| Element | Choice |
|---|---|
| Password → bytes | Unicode **NFC**, UTF-8 (so equivalent compositions unlock the same vault) |
| KDF | Argon2id v1.3, **t=3, m=64 MiB, p=2**, 32-byte salt (random per wrap); params stored in the header and bounded on read (t ≤ 20, m ≤ 1 GiB) to stop hostile-backup DoS |
| Key hierarchy | random 256-bit **DEK**; KEK = Argon2id(password). DEK wrapped with AES-256-GCM(KEK) |
| Records | `0x01 ‖ nonce(12, random) ‖ AES-256-GCM(DEK, aad = "QNREC1" ‖ vaultId ‖ kind ‖ recordId)` |
| Nonces | 96-bit CSPRNG per encryption. Random-nonce birthday bound ≈ 2^32 messages per key; rotation re-keys, far below the bound for notes |
| Header integrity | header prefix (magic, version, KDF id/params, vaultId, salt) is the GCM AAD of the DEK wrap → any header edit fails unlock |
| Record binding | AAD binds each blob to its vault, kind and id → cannot be swapped/moved between ids |
| Canary | `__canary__` record lets a DEK from another source (biometric) be verified |
| Password rotation | verify old password → new salt/KEK → (default) new DEK and re-encrypt *all* records; header+records committed in **one transaction**; failure rolls back (tested with fault injection) |
| Backup "QNBK1" | `magic ‖ header ‖ count ‖ {id,kind,blob}* ‖ HMAC-SHA256(HKDF(DEK,"QNBK1-mac"))`. Opens with the master password in force at backup time; independent of Android Keystore (portable). Whole-file MAC detects truncation/omitted records; every record also self-authenticates |
| Library | JCA AES-GCM; BouncyCastle lightweight API for Argon2id (and ChaCha20-Poly1305 for Avernus). HKDF/HMAC via JCA (RFC 5869 vector tested) |
| Biometric | Android Keystore AES-GCM key (per-use biometric, invalidated on enrolment change) wraps a *copy* of the DEK, stored device-locally, excluded from backups, cleared on DEK rotation/restore. Never replaces the password |
| Zeroization | passwords are `CharArray` wiped after use; DEK/KEK `ByteArray` wiped on lock. JVM cannot guarantee no residual copies (String conversions, GC moves) — best effort |

### Recovery codes (v1.0.7, forgot-password path)

| Element | Choice |
|---|---|
| Codes | 10 per set, 20 chars of Crockford base32 from `SecureRandom` = 100 bits each; shown `XXXX-XXXX-XXXX-XXXX-XXXX`; input accepts any case, spaces, dashes and I/L/O look-alikes |
| Slot | `salt(16) ‖ nonce(12) ‖ AES-256-GCM(KEK_i, DEK, aad = "QNRC1" ‖ vaultId ‖ salt)`, `KEK_i = HKDF-SHA256(code, salt, "QNRC1-kek")`. No Argon2: the input is already high-entropy random |
| Storage | `meta` key `recovery_slots` (file magic `QNRC1`, count u8, slots). Device-local like the biometric blob; NOT in records, NOT in QNBK1, removed by `clearAll` (restore). Header (QNV1) unchanged |
| Recovery | open slot -> DEK; new Argon2id wrap of the SAME DEK under the new password; fresh slot set; header + slots committed in one transaction (rolled back together on failure). Old set, including the used code, is dead afterwards |
| Rotation | `changePassword(rotateDataKey = true)` deletes the slots in the same transaction (they wrap the old DEK); the app issues a new set. `rotateDataKey = false` keeps them valid |
| Throttle | recovery attempts use the same `UnlockThrottle`; only an unopenable code counts as a failure |
| Memory | codes exist as `String`s (UI display) until the user confirms; JVM cannot wipe them. Shown with FLAG_SECURE |

**Not reviewed:** this design has not had independent cryptographic review. Parameters follow RFC 9106 / OWASP guidance; get a review before commercial release.

**Wrong-password vs tamper:** indistinguishable by design (AEAD failure).
