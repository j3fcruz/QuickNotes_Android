#!/usr/bin/env python3
"""
Generate Avernus CVBFv4 fixtures using the ORIGINAL Avernus implementation
(security/crypto_ops.py + security/crypto_engine.py, Argon2id/HKDF/HMAC/AEAD).

Usage:  python3 -I gen_avernus_fixtures.py <avernus_source_dir> <out_dir>

Only config.settings is stubbed (the real one imports PySide6 and lacks
DEFAULT_CIPHER / SECURITY_PROFILE, which crypto_ops imports). Values used:
DEFAULT_CIPHER=AES_256_GCM(1), SECURITY_PROFILE=PROFILE_MAXIMUM_SECURITY(0x02).
No crypto code is reimplemented here.
"""
import base64, json, os, sys, types, hashlib

src, out = sys.argv[1], sys.argv[2]
sys.path.insert(0, src)
stub = types.ModuleType("config.settings")
stub.DEFAULT_CIPHER = 1
stub.SECURITY_PROFILE = 0x02
stub.APP_VERSION = "1.1.0"
for n in ("DATA_FILE", "MASTER_BACKUP_FILE", "SALT_FILE", "VERIFY_FILE"):
    setattr(stub, n, "/nonexistent/" + n)
import config  # real package __init__ (no Qt)
sys.modules["config.settings"] = stub
config.settings = stub
from security import crypto_ops as ops          # ORIGINAL code
from security.crypto_engine import CryptoEnginePro

PW = "Mabuhay!Pass-2026"
KEYFILE = bytes(range(256)) * 4

def note(text, title="", **kw):
    d = {"text": text, "title": title, "geo": [100, 100, 350, 450],
         "color": "#fef9c3", "icon_file": None, "pinned": False, "font_size": 12}
    d.update(kw); return d

CASES = {
 "empty": [],
 "single": [note("Buy milk", "Groceries")],
 "multiple": [note("one", "A", pinned=True, color="#dbeafe"),
              note("two", "B", color="#dcfce7"), note("three\nlines\nhere", "C", font_size=16)],
 "unicode": [note("Magandang umaga! Ñandú, niño, ¿kumusta? Mahal kita 💙\n日本語 ελληνικά العربية 👨‍👩‍👧‍👦🇵🇭",
                  "Pagbati 🇵🇭 Ang Ñ")],
 "long": [note(("Lorem ipsum dolor sit amet — ñ 💙\n" * 6000), "Long")],
 "special": [note('"quotes" \\back\\slash \t tab {json:"x"} <b>&amp;</b> \u0000nul? \r\nCRLF  LS', "!@#$%^&*()")],
}

def write(name, notes_b64, salt, meta, expected=None, extra=None):
    d = os.path.join(out, name); os.makedirs(d, exist_ok=True)
    open(os.path.join(d, "notes.enc"), "w", encoding="utf-8").write(notes_b64)
    open(os.path.join(d, "salt.bin"), "wb").write(salt)
    json.dump(meta, open(os.path.join(d, "meta.json"), "w"), indent=2)
    if expected is not None:
        json.dump(expected, open(os.path.join(d, "expected.json"), "w"), ensure_ascii=False, indent=1)
    for fn, data in (extra or {}).items():
        open(os.path.join(d, fn), "wb").write(data)

def build(name, notes, cipher=1, keyfile=None, pw=PW):
    salt = CryptoEnginePro.generate_salt()
    key = ops.derive_key(pw, salt, keyfile)
    pt = json.dumps(notes, separators=(",", ":"))      # exact call from note_manager_min.save_notes
    enc = ops.encrypt_data(key, pt, cipher)
    meta = {"password": pw, "cipher": cipher, "keyfile": keyfile is not None,
            "container_version": 4, "generator": "original Avernus crypto_ops.encrypt_data"}
    # self-check using original decrypt
    assert json.loads(ops.decrypt_data(ops.derive_key(pw, salt, keyfile), enc)) == notes
    write(name, enc, salt, meta, notes, {"keyfile.bin": keyfile} if keyfile else None)
    return enc, salt, meta

base = {}
for n, notes in CASES.items():
    base[n] = build(n, notes); print("ok", n)
build("chacha20", CASES["multiple"], cipher=2); print("ok chacha20")
build("keyfile", CASES["single"], keyfile=KEYFILE); print("ok keyfile")

# ---- negative fixtures derived from a good container ----
enc, salt, meta = base["multiple"]
blob = bytearray(base64.b64decode(enc))
def mut(name, fn, why):
    b = bytearray(blob); fn(b)
    m = dict(meta); m["expect_error"] = why
    write(name, base64.b64encode(bytes(b)).decode(), salt, m, CASES["multiple"] if why.startswith("SUCCESS") else None)
mut("corrupt_ciphertext", lambda b: b.__setitem__(30, b[30] ^ 1), "INTEGRITY")
mut("corrupt_hmac",       lambda b: b.__setitem__(len(b) - 1, b[-1] ^ 1), "INTEGRITY")
mut("modified_nonce",     lambda b: b.__setitem__(13, b[13] ^ 1), "INTEGRITY")
mut("modified_profile",   lambda b: b.__setitem__(10, 0x01), "SUCCESS_PROFILE_BYTE_IGNORED")  # see docs
mut("modified_cipher",    lambda b: b.__setitem__(11, 2), "INTEGRITY")   # HMAC ok, AEAD tag fails
mut("unsupported_version",lambda b: b.__setitem__(slice(8, 10), (5).to_bytes(2, "big")), "UNSUPPORTED_VERSION")
mut("unsupported_cipher", lambda b: b.__setitem__(11, 9), "UNSUPPORTED_CIPHER")
mut("bad_magic",          lambda b: b.__setitem__(0, 0x58), "BAD_MAGIC")
mut("truncated",          lambda b: b.__delitem__(slice(20, None)), "TOO_SHORT")
# wrong password uses the good files; expectation recorded in meta
m = dict(meta); m["expect_error"] = "WRONG_PASSWORD"; m["password"] = "wrong-password-xyz"
write("wrong_password", enc, salt, m)

# ---- plaintext notes.json (current desktop build) ----
d = os.path.join(out, "plaintext_json"); os.makedirs(d, exist_ok=True)
pj = CASES["unicode"] + CASES["multiple"]
json.dump(pj, open(os.path.join(d, "notes.json"), "w", encoding="utf-8"), indent=2, ensure_ascii=False)
json.dump(pj, open(os.path.join(d, "expected.json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)

# independent KAT for the Kotlin KDF tests (derived by original code)
kat_salt = bytes(range(32))
k = ops.derive_key("katpassword", kat_salt)
from security.crypto_engine import _VAULT
json.dump({"password": "katpassword", "salt_hex": kat_salt.hex(), "enc_key_hex": bytes(k).hex(),
           "auth_key_hex": _VAULT.get_auth_key().hex(),
           "argon2id": {"t": 5, "m_kib": 262144, "p": 4}, "hkdf_info": "CryptVault-Pro-v4-Maximum-Security"},
          open(os.path.join(out, "kdf_kat.json"), "w"), indent=2)
print("done")
