# Release integrity (PatronHubDevs standard)

Goal: anyone can check that an APK is the exact file PatronHubDevs signed and published.

## Producing a release (maintainer)
1. Build and **sign** the release APK with the existing release key (the key and its passwords never go into the repo or the APK).
   Optional date stamp shown in About: `gradlew assembleRelease -Pqn.releaseDate=YYYY-MM-DD`.
2. `python3 tools/apk_integrity.py manifest --apk app-release.apk [--channel stable]`
   - hashes the **final signed bytes**, reads the signing certificate, refuses an unsigned APK, and (if `apksigner` is installed) refuses an APK that fails `apksigner verify`;
   - writes `<apk>.manifest.json` and `<apk>.manifest.json.sha256` (fields: publisher, applicationName, packageId, versionName, versionCode, apkFileName, apkSizeBytes, apkSha256, signingCertSha256, signatureScheme, buildTimestampUtc, releaseChannel; no secrets).
3. Publish the manifest on the **official release page / authenticated channel**, separately from the APK download. Protect it: sign it (GPG/minisign detached signature) and publish the `.sha256` of the manifest in a second place. Re-signing the APK changes its hash, so always generate the manifest last.

## Verifying (user)
`python3 tools/apk_integrity.py verify --manifest <manifest.json> --apk <file.apk>` -> exit 0 only for `VERIFIED - HASH AND SIGNATURE MATCH`.
Other results: `HASH MISMATCH`, `SIGNATURE MISMATCH`, `MANIFEST MISSING`, `INVALID APK`.
Pin the publisher certificate from a release you trust with `--expected-cert <sha256>` so a manifest swapped together with an APK is still caught.
Without `apksigner` the tool says so: it then proves "same bytes as published + signer certificate fingerprint", not a cryptographic re-validation of the signature. (If the bytes equal the published, signed APK, the signature is the publisher's.)
On the phone: About > PatronHubDevs Release Integrity shows the installed APK SHA-256 and signing-certificate SHA-256; compare with the manifest, or paste a published value into the check field.

## What this does NOT prove
- The app displaying its own SHA-256 proves nothing: a repackaged APK can display anything. The app therefore never shows a "verified" status; only the independently obtained manifest can.
- Play-store/split installs hash the base APK only; compare the signing certificate instead.
- Changing the signing key breaks updates for existing installs: keep the current key.

## Tests
`python3 -I tools/test_apk_integrity.py` (needs JDK keytool/jarsigner, openssl). v1 signing is real; v2/v3 blocks in the tests are synthetic (certificate extraction only).
