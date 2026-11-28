#!/usr/bin/env python3
"""PatronHubDevs APK Integrity tool (stdlib only; Python 3.8+).

  apk_integrity.py manifest --apk app-release.apk [--channel stable] [--out DIR]
  apk_integrity.py verify   --manifest release-manifest.json --apk app-release.apk [--expected-cert SHA256]

`manifest` is run AFTER the release APK has been signed: it hashes the final signed APK bytes and records the signing
certificate fingerprint. It refuses an unsigned APK. Package id / version are read from app/build.gradle.kts (single
source of truth), the application name from core-domain About.kt. No secrets are read or written.

`verify` takes a manifest obtained INDEPENDENTLY of the APK (official release page) and an APK, and reports one of:
  VERIFIED - HASH AND SIGNATURE MATCH | HASH MISMATCH | SIGNATURE MISMATCH | MANIFEST MISSING | INVALID APK
Exit code 0 only for VERIFIED. The signing certificate is read from the APK Signature Scheme v2/v3 block (or v1 META-INF
via openssl). Reading a certificate is NOT cryptographic validation of the signature: when `apksigner` is available it is
run and must succeed; otherwise the report says so explicitly instead of claiming more than was checked.
"""
import argparse, datetime, hashlib, json, os, re, shutil, struct, subprocess, sys, tempfile, zipfile

PUBLISHER = "PatronHubDevs IT Services"
SCHEMA = 1
V2_ID, V3_ID, V31_ID = 0x7109871A, 0xF05368C0, 0x1B93AD61
SIG_BLOCK_MAGIC = b"APK Sig Block 42"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class ApkError(Exception):
    pass


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def norm_hex(s):
    return re.sub(r"[^0-9a-f]", "", (s or "").lower())


# ------------------------------------------------------------------ signing certificate extraction

def _find_eocd(data):
    i = data.rfind(b"PK\x05\x06", max(0, len(data) - 65557))
    if i < 0:
        raise ApkError("not a zip file (no end-of-central-directory record)")
    return i


def _u32(b, o): return struct.unpack_from("<I", b, o)[0]
def _u64(b, o): return struct.unpack_from("<Q", b, o)[0]


def _lp(b, o):
    """Read a uint32-length-prefixed field at o -> (bytes, next_offset)."""
    n = _u32(b, o)
    if o + 4 + n > len(b):
        raise ApkError("truncated signature structure")
    return b[o + 4:o + 4 + n], o + 4 + n


def _lp_seq(b):
    o, out = 0, []
    while o < len(b):
        item, o = _lp(b, o)
        out.append(item)
    return out


def signing_block_pairs(data):
    eocd = _find_eocd(data)
    cd_off = _u32(data, eocd + 16)
    if cd_off < 24 or data[cd_off - 16:cd_off] != SIG_BLOCK_MAGIC:
        return {}
    size = _u64(data, cd_off - 24)                 # size of block excluding this 8-byte field
    start = cd_off - size - 8
    if start < 0 or _u64(data, start) != size:
        raise ApkError("corrupt APK Signing Block")
    pairs, o, end = {}, start + 8, cd_off - 24
    while o < end:
        ln = _u64(data, o)
        if ln < 4 or o + 8 + ln > end:
            raise ApkError("corrupt APK Signing Block pair")
        pairs.setdefault(_u32(data, o + 8), data[o + 12:o + 8 + ln])
        o += 8 + ln
    return pairs


def certs_from_v2_v3(data):
    """First (signer) certificate of every signer of the best available scheme, as DER bytes."""
    pairs = signing_block_pairs(data)
    for scheme in (V3_ID, V31_ID, V2_ID):
        if scheme not in pairs:
            continue
        out = []
        for signer in _lp_seq(_lp(pairs[scheme], 0)[0]):
            signed_data, _ = _lp(signer, 0)
            _digests, o = _lp(signed_data, 0)
            certs, _ = _lp(signed_data, o)
            cl = _lp_seq(certs)
            if not cl:
                raise ApkError("signer without certificate")
            out.append(cl[0])
        if out:
            return out, {V3_ID: "v3", V31_ID: "v3.1", V2_ID: "v2"}[scheme]
    return [], None


def certs_from_v1(apk):
    """v1 (JAR) signature: PKCS#7 file in META-INF. Needs `openssl` to unwrap it."""
    with zipfile.ZipFile(apk) as z:
        names = [n for n in z.namelist() if re.fullmatch(r"META-INF/[^/]+\.(RSA|DSA|EC)", n, re.I)]
        if not names:
            return [], None
        blob = z.read(names[0])
    if not shutil.which("openssl"):
        raise ApkError("v1-signed APK needs `openssl` on PATH to read its certificate")
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, "sig")
        with open(p, "wb") as f: f.write(blob)
        pem = subprocess.run(["openssl", "pkcs7", "-inform", "DER", "-in", p, "-print_certs"], capture_output=True, text=True)
        if pem.returncode != 0:
            raise ApkError("cannot parse v1 signature: " + pem.stderr.strip()[:200])
        m = re.search(r"-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", pem.stdout, re.S)
        if not m:
            raise ApkError("no certificate in v1 signature")
        import base64
        return [base64.b64decode("".join(m.group(1).split()))], "v1"


def signing_certs(apk):
    """-> (list of SHA-256 hex fingerprints, scheme). Raises ApkError for non-APKs; returns ([], None) when unsigned."""
    try:
        with zipfile.ZipFile(apk) as z:
            if "AndroidManifest.xml" not in z.namelist():
                raise ApkError("no AndroidManifest.xml: not an APK")
    except zipfile.BadZipFile:
        raise ApkError("not a valid zip/APK file")
    with open(apk, "rb") as f: data = f.read()
    try:
        certs, scheme = certs_from_v2_v3(data)
    except (struct.error, IndexError):
        raise ApkError("corrupt APK signing data")
    if not certs:
        certs, scheme = certs_from_v1(apk)
    return [hashlib.sha256(c).hexdigest() for c in certs], scheme


def find_apksigner():
    p = shutil.which("apksigner") or shutil.which("apksigner.bat")
    if p:
        return p
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        base = os.environ.get(env)
        if base and os.path.isdir(os.path.join(base, "build-tools")):
            for v in sorted(os.listdir(os.path.join(base, "build-tools")), reverse=True):
                for n in ("apksigner", "apksigner.bat"):
                    c = os.path.join(base, "build-tools", v, n)
                    if os.path.isfile(c):
                        return c
    return None


def apksigner_verify(apk):
    """-> (True|False|None, message). None = apksigner not available (cryptographic signature check NOT performed)."""
    tool = find_apksigner()
    if not tool:
        return None, "apksigner not found: certificate was read from the APK but the signature itself was NOT cryptographically validated"
    r = subprocess.run([tool, "verify", "--print-certs", apk], capture_output=True, text=True)
    if r.returncode != 0:
        return False, "apksigner verify failed: " + (r.stderr or r.stdout).strip().splitlines()[0][:200]
    return True, "apksigner verify succeeded"


# ------------------------------------------------------------------ project metadata

def project_metadata():
    with open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8") as f: g = f.read()
    def pick(rx, what):
        m = re.search(rx, g)
        if not m:
            raise SystemExit(f"cannot read {what} from app/build.gradle.kts")
        return m.group(1)
    with open(os.path.join(ROOT, "core-domain", "src", "main", "kotlin", "dom", "About.kt"), encoding="utf-8") as f: about = f.read()
    m = re.search(r'PRODUCT_NAME\s*=\s*"([^"]+)"', about)
    return {"packageId": pick(r'applicationId\s*=\s*"([^"]+)"', "applicationId"), "versionName": pick(r'versionName\s*=\s*"([^"]+)"', "versionName"),
            "versionCode": int(pick(r"versionCode\s*=\s*(\d+)", "versionCode")), "applicationName": m.group(1) if m else "QuickNotes"}


# ------------------------------------------------------------------ commands

def cmd_manifest(a):
    apk = a.apk
    if not os.path.isfile(apk):
        sys.exit(f"APK not found: {apk}")
    try:
        certs, scheme = signing_certs(apk)
    except ApkError as e:
        sys.exit(f"INVALID APK: {e}")
    if not certs:
        sys.exit("REFUSED: the APK is not signed. Sign it first - the published checksum must be of the final signed bytes.")
    if len(certs) > 1:
        sys.exit("REFUSED: APK has multiple signers; record the intended publisher certificate explicitly.")
    ok, msg = apksigner_verify(apk)
    if ok is False:
        sys.exit("REFUSED: " + msg)
    meta = project_metadata()
    name = os.path.basename(apk)
    m = {"schemaVersion": SCHEMA, "publisher": PUBLISHER, "applicationName": meta["applicationName"], "packageId": meta["packageId"],
         "versionName": meta["versionName"], "versionCode": meta["versionCode"], "apkFileName": name, "apkSizeBytes": os.path.getsize(apk),
         "apkSha256": sha256_file(apk), "signingCertSha256": certs[0], "signatureScheme": scheme,
         "buildTimestampUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "releaseChannel": a.channel}
    out = a.out or os.path.dirname(os.path.abspath(apk))
    os.makedirs(out, exist_ok=True)
    mp = os.path.join(out, re.sub(r"\.apk$", "", name, flags=re.I) + ".manifest.json")
    body = json.dumps(m, indent=2, sort_keys=True) + "\n"
    with open(mp, "w", encoding="utf-8") as f: f.write(body)
    with open(mp + ".sha256", "w") as f: f.write(hashlib.sha256(body.encode()).hexdigest() + "  " + os.path.basename(mp) + "\n")
    print(f"manifest : {mp}\napk sha256: {m['apkSha256']}\ncert sha256: {m['signingCertSha256']} ({scheme})\n{msg}")
    print("Publish the manifest (and its .sha256, ideally with a detached GPG/minisign signature) on the official release page, NOT only inside the APK download.")


def cmd_verify(a):
    if not a.manifest or not os.path.isfile(a.manifest):
        print("MANIFEST MISSING"); return 3
    try:
        with open(a.manifest, encoding="utf-8") as f: man = json.load(f)
        want_hash, want_cert = norm_hex(man["apkSha256"]), norm_hex(a.expected_cert or man["signingCertSha256"])
        if len(want_hash) != 64 or len(want_cert) != 64:
            raise ValueError("fingerprint is not 64 hex characters")
    except (ValueError, KeyError, TypeError) as e:
        print(f"MANIFEST MISSING (unreadable or incomplete manifest: {e})"); return 3
    if not os.path.isfile(a.apk):
        print("INVALID APK (file not found)"); return 5
    try:
        certs, scheme = signing_certs(a.apk)
    except ApkError as e:
        print(f"INVALID APK ({e})"); return 5
    got_hash = sha256_file(a.apk)
    print(f"APK            : {a.apk}\nSHA-256 (file) : {got_hash}\nSHA-256 (want) : {want_hash}")
    print(f"Signer cert    : {', '.join(certs) or 'NONE (unsigned)'}{f' ({scheme})' if scheme else ''}\nCert (expected): {want_cert}")
    if got_hash != want_hash:
        print("HASH MISMATCH"); return 2
    if certs != [want_cert]:
        print("SIGNATURE MISMATCH"); return 4
    ok, msg = apksigner_verify(a.apk)
    print(msg)
    if ok is False:
        print("SIGNATURE MISMATCH (apksigner rejected the APK)"); return 4
    print("VERIFIED - HASH AND SIGNATURE MATCH" + ("" if ok else "  [cert fingerprint only; install apksigner for full signature validation]"))
    return 0


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("manifest"); m.add_argument("--apk", required=True); m.add_argument("--channel", default="stable"); m.add_argument("--out")
    v = sub.add_parser("verify"); v.add_argument("--manifest"); v.add_argument("--apk", required=True)
    v.add_argument("--expected-cert", help="override the certificate fingerprint (e.g. one you pinned from a previous release)")
    a = p.parse_args(argv)
    if a.cmd == "manifest":
        return cmd_manifest(a) or 0
    return cmd_verify(a)


if __name__ == "__main__":
    sys.exit(main())
