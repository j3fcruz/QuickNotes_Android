#!/usr/bin/env python3
"""Tests for apk_integrity.py. Needs JDK keytool + jarsigner and openssl (all on a normal dev machine).
Fixtures are tiny stand-in APKs (a zip with AndroidManifest.xml), signed with throw-away keys generated here.
v1 (jarsigner) signing is real; the v2/v3 block is SYNTHETIC (structure per the APK Signing Block spec, signature bytes are dummies),
so those cases test certificate extraction only - real v2/v3 APKs need apksigner, which this environment does not have."""
import hashlib, io, json, os, shutil, struct, subprocess, sys, tempfile, unittest, zipfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import apk_integrity as T

def run(*a, **k): return subprocess.run(a, check=True, capture_output=True, text=True, **k)

class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.d = tempfile.mkdtemp()
        for n in ("a", "b"):
            run("keytool", "-genkeypair", "-keystore", f"{cls.d}/{n}.jks", "-storepass", "testpass1", "-keypass", "testpass1", "-alias", n, "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-dname", f"CN=test {n}")
    @classmethod
    def tearDownClass(cls): shutil.rmtree(cls.d, ignore_errors=True)

    def apk(self, name, payload=b"classes"):
        p = f"{self.d}/{name}.apk"
        with zipfile.ZipFile(p, "w") as z: z.writestr("AndroidManifest.xml", b"<manifest/>"); z.writestr("classes.dex", payload)
        return p
    def sign(self, p, key):
        run("jarsigner", "-keystore", f"{self.d}/{key}.jks", "-storepass", "testpass1", "-keypass", "testpass1", "-sigalg", "SHA256withRSA", "-digestalg", "SHA-256", p, key)
    def cert_sha(self, key):
        pem = run("keytool", "-exportcert", "-rfc", "-keystore", f"{self.d}/{key}.jks", "-storepass", "testpass1", "-alias", key).stdout
        der = run("openssl", "x509", "-outform", "DER", input=pem, text=False) if False else subprocess.run(["openssl", "x509", "-outform", "DER"], input=pem.encode(), capture_output=True, check=True).stdout
        return der, hashlib.sha256(der).hexdigest()
    def manifest(self, apk, **over):
        c = T.signing_certs(apk)[0][0]
        m = {"apkSha256": T.sha256_file(apk), "signingCertSha256": c}; m.update(over)
        p = f"{self.d}/m.json"; json.dump(m, open(p, "w")); return p
    def verify(self, manifest, apk, **kw):
        out = io.StringIO(); old = sys.stdout; sys.stdout = out
        try: rc = T.cmd_verify(type("A", (), dict(manifest=manifest, apk=apk, expected_cert=kw.get("expected_cert")))())
        finally: sys.stdout = old
        return rc, out.getvalue()

class V1Tests(Base):
    def test_cert_matches_keytool(self):
        p = self.apk("s1"); self.sign(p, "a")
        self.assertEqual(T.signing_certs(p), ([self.cert_sha("a")[1]], "v1"))
    def test_unsigned_has_no_certs(self):
        self.assertEqual(T.signing_certs(self.apk("u"))[0], [])
    def test_verified(self):
        p = self.apk("ok"); self.sign(p, "a"); rc, out = self.verify(self.manifest(p), p)
        self.assertEqual(rc, 0); self.assertIn("VERIFIED - HASH AND SIGNATURE MATCH", out)
    def test_modified_apk_rejected(self):
        p = self.apk("mod"); self.sign(p, "a"); m = self.manifest(p)
        with zipfile.ZipFile(p, "a") as z: z.writestr("evil.dex", b"x")          # same signature files, extra content
        rc, out = self.verify(m, p); self.assertEqual(rc, 2); self.assertIn("HASH MISMATCH", out)
    def test_other_certificate_rejected(self):
        good = self.apk("good"); self.sign(good, "a"); m = self.manifest(good)
        evil = self.apk("evil"); self.sign(evil, "b")
        mm = json.load(open(m)); mm["apkSha256"] = T.sha256_file(evil); json.dump(mm, open(m, "w"))   # attacker also swapped the hash
        rc, out = self.verify(m, evil); self.assertEqual(rc, 4); self.assertIn("SIGNATURE MISMATCH", out)
    def test_unsigned_with_matching_hash_rejected(self):
        good = self.apk("g2"); self.sign(good, "a"); m = self.manifest(good)
        un = self.apk("un2"); mm = json.load(open(m)); mm["apkSha256"] = T.sha256_file(un); json.dump(mm, open(m, "w"))
        self.assertEqual(self.verify(m, un)[0], 4)
    def test_expected_cert_override(self):
        p = self.apk("ov"); self.sign(p, "a")
        self.assertEqual(self.verify(self.manifest(p), p, expected_cert=self.cert_sha("b")[1])[0], 4)
    def test_missing_and_garbage_manifest(self):
        p = self.apk("mm"); self.sign(p, "a")
        self.assertEqual(self.verify(f"{self.d}/none.json", p)[0], 3)
        open(f"{self.d}/bad.json", "w").write("{not json"); self.assertEqual(self.verify(f"{self.d}/bad.json", p)[0], 3)
        json.dump({"apkSha256": "zz"}, open(f"{self.d}/bad2.json", "w")); self.assertEqual(self.verify(f"{self.d}/bad2.json", p)[0], 3)
    def test_invalid_apk(self):
        open(f"{self.d}/x.apk", "wb").write(b"hello"); p = self.apk("ok2"); self.sign(p, "a"); m = self.manifest(p)
        self.assertEqual(self.verify(m, f"{self.d}/x.apk")[0], 5)
        with zipfile.ZipFile(f"{self.d}/nz.apk", "w") as z: z.writestr("a.txt", "x")
        self.assertEqual(self.verify(m, f"{self.d}/nz.apk")[0], 5)

class V2SyntheticTests(Base):
    @staticmethod
    def lp(b): return struct.pack("<I", len(b)) + b
    def with_block(self, p, scheme_id, certs):
        data = open(p, "rb").read(); eocd = data.rfind(b"PK\x05\x06"); cd = struct.unpack_from("<I", data, eocd + 16)[0]
        lp = self.lp
        signed = lp(lp(b"")) + lp(b"".join(lp(c) for c in certs)) + lp(b"")
        if scheme_id != T.V2_ID: signed = lp(lp(b"")) + lp(b"".join(lp(c) for c in certs)) + struct.pack("<II", 1, 0xFFFFFFFF) + lp(b"")
        signer = lp(signed) + lp(b"") + lp(b"pubkey")
        value = lp(lp(signer))
        pairs = struct.pack("<QI", 4 + len(value), scheme_id) + value
        size = len(pairs) + 8 + 16
        block = struct.pack("<Q", size) + pairs + struct.pack("<Q", size) + T.SIG_BLOCK_MAGIC
        out = data[:cd] + block + data[cd:]
        eocd2 = eocd + len(block); out = out[:eocd2 + 16] + struct.pack("<I", cd + len(block)) + out[eocd2 + 20:]
        open(p, "wb").write(out)
    def test_v2_certificate_extracted(self):
        p = self.apk("v2"); der, sha = self.cert_sha("a"); self.with_block(p, T.V2_ID, [der])
        self.assertEqual(T.signing_certs(p), ([sha], "v2")); zipfile.ZipFile(p).testzip()
    def test_v3_preferred_over_v2(self):
        p = self.apk("v3"); da, sa = self.cert_sha("a"); self.with_block(p, T.V3_ID, [da])
        self.assertEqual(T.signing_certs(p), ([sa], "v3"))
    def test_truncated_block_is_invalid_not_crash(self):
        p = self.apk("tr"); der, _ = self.cert_sha("a"); self.with_block(p, T.V2_ID, [der])
        b = bytearray(open(p, "rb").read()); i = b.find(struct.pack("<I", 0x7109871A)); b[i + 4:i + 8] = b"\xff\xff\xff\x7f"; open(p, "wb").write(b)
        with self.assertRaises(T.ApkError): T.signing_certs(p)

class ManifestCommandTests(Base):
    def test_refuses_unsigned_and_writes_manifest_for_signed(self):
        un = self.apk("mu")
        with self.assertRaises(SystemExit) as e: T.main(["manifest", "--apk", un, "--out", self.d + "/o"])
        self.assertIn("not signed", str(e.exception))
        p = self.apk("ms"); self.sign(p, "a"); T.main(["manifest", "--apk", p, "--channel", "beta", "--out", self.d + "/o"])
        m = json.load(open(self.d + "/o/ms.manifest.json"))
        self.assertEqual(m["apkSha256"], hashlib.sha256(open(p, "rb").read()).hexdigest()); self.assertEqual(m["signingCertSha256"], self.cert_sha("a")[1])
        self.assertEqual(m["releaseChannel"], "beta"); self.assertEqual(m["packageId"], "com.patronhubdevs.quicknotes"); self.assertEqual(m["publisher"], T.PUBLISHER)
        for k in ("versionName", "versionCode", "apkFileName", "buildTimestampUtc"): self.assertIn(k, m)
        self.assertNotIn("password", json.dumps(m).lower())
        self.assertEqual(T.main(["verify", "--manifest", self.d + "/o/ms.manifest.json", "--apk", p]), 0)

if __name__ == "__main__": unittest.main(verbosity=1)
