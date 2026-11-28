#!/usr/bin/env python3
"""Spec-level reference decryptor (independent of Avernus code) used to prove the documented
CVBFv4 format decrypts every fixture exactly as the Kotlin implementation is specified to."""
import base64, glob, hashlib, hmac, json, os, sys
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives.ciphers.aead import AESGCM, ChaCha20Poly1305
from cryptography.exceptions import InvalidTag
MAGIC=b"CVBFv4\x00\x00"
def dec(b64,pw,salt,kf=None):
    blob=base64.b64decode(b64)
    if len(blob)<25: return "TOO_SHORT"
    if blob[:8]!=MAGIC: return "BAD_MAGIC"
    if int.from_bytes(blob[8:10],"big")!=4: return "UNSUPPORTED_VERSION"
    c=blob[11]
    if c not in(1,2): return "UNSUPPORTED_CIPHER"
    nonce=blob[12:24]; payload=blob[24:]
    if len(payload)<64: return "TOO_SHORT"
    ct,mac=payload[:-48],payload[-48:]
    m=pw.encode()+(hashlib.sha256(kf).digest() if kf else b"")
    ek=Argon2id(salt=salt,length=32,iterations=5,memory_cost=262144,lanes=4).derive(m)
    ak=HKDF(hashes.SHA384(),80,salt,b"CryptVault-Pro-v4-Maximum-Security").derive(ek)[32:]
    if not hmac.compare_digest(mac,hmac.new(ak,nonce+ct,hashlib.sha384).digest()): return "INTEGRITY"
    try: return (AESGCM if c==1 else ChaCha20Poly1305)(ek).decrypt(nonce,ct,None).decode()
    except InvalidTag: return "INTEGRITY"
bad=0
for d in sorted(glob.glob(sys.argv[1]+"/*/")):
    n=os.path.basename(d.rstrip("/"))
    if not os.path.exists(d+"meta.json"): continue
    meta=json.load(open(d+"meta.json")); kf=open(d+"keyfile.bin","rb").read() if os.path.exists(d+"keyfile.bin") else None
    r=dec(open(d+"notes.enc").read(),meta["password"],open(d+"salt.bin","rb").read(),kf)
    exp=meta.get("expect_error")
    if exp in(None,"SUCCESS_PROFILE_BYTE_IGNORED"):
        ok=not r in("TOO_SHORT","BAD_MAGIC","UNSUPPORTED_VERSION","UNSUPPORTED_CIPHER","INTEGRITY") and json.loads(r)==json.load(open(d+"expected.json"))
    elif exp=="WRONG_PASSWORD": ok=r=="INTEGRITY"
    else: ok=r==exp
    print(("PASS" if ok else "FAIL"),n,"->",exp or "decrypts & matches"); bad+=not ok
sys.exit(bad)
