# Independently signed strategy catalogue (1.4.0 stable)

Public sequence 6 preserves the same 32 recipes and covers 1.3.3–1.4.0. Signed envelope SHA-256: d4acf1f3e7b1eec7836322ce5390e8567f9e7cae49eb5011892c8d002a270586. Prior sequence 5 covered 1.3.3–1.3.9 (eb04d2b6ca2c09f46a046721c3e892c355504de190a49f99030ad01f57502ef5). Prior sequence 4 covered 1.3.3–1.3.8 (8c98161b7b350de56116ce5989fdd2d6b68c5ff2c79d99f6f33fb9db22b287b2). Prior sequence 3 covered 1.3.3–1.3.5 (e67de6186d3e2607adb6135025dd0d0d617e5c2849f997d32f57a07080ecfc2a). The original sequence 1 history follows.

The owner-provisioned independent RSA-4096 public key is pinned in the 1.3.3 application; its SPKI SHA-256 fingerprint is 206c55adcb341440ac2de7272a3b0a5f8fbeb41e4783620bb779e5421f6f4908. The first owner-signed catalogue edition has sequence 1, exact Android app interval 1.3.3–1.3.3, engine 17.3.0 and 32 distinct recipes not in the bundled list. Its envelope SHA-256 is 854b4e6d32c51a4b1899fc2dc9f1c3b47f67236b1e566caa81e8ad5aa71b5b9d; the application unit test verifies the exact signed file and rejects incompatible versions, replay and tampering. The signing key is not the APK signing key and no private key is in source, CI or release assets. The signed file is offered from the first-party fixed HTTPS endpoint only after coordinated release; 404 or verification failure preserves bundled and previously accepted strategies. Public catalog fetch/apply was not exercised in the pre-publication emulator run; a separate post-publication check is necessary.
The envelope contains Base64 exact UTF-8 JSON
payload, lowercase SHA-256 of payload, and Base64 RSA PKCS#1 v1.5 SHA-256 signature.
No downloaded code, BAT, shell text, URLs, paths, URLs for keys or domain names are
accepted. The fixed HTTPS URL is the repository's main/updates/strategy-catalog.json,
no redirects and anonymous requests only. Envelope <=64 KiB, payload <=32 KiB,
1–32 entries. Exact schema keys and types, duplicate keys/recipes rejected, strict
platform and engine match, bounded semantic app version interval, sequence greater
than persisted high-water floor (initial 0); the byte-identical verified edition
may be re-enabled after explicit restoration, but equal sequence with differing
bytes is rejected. An already active identical edition returns up to date. An explicitly enabled signed state is
re-verified on read. Local app-data deletion/reset dispenses with the stored floor;
this is not protection against an administrator who can replace local app data.

## Signed payload

Windows example (first source digest from verified allowlist):
```json
{"schema":1,"sequence":1,"platform":"windows","engine":"2.0.0","minApp":"1.3.3","maxApp":"1.3.9","entries":[{"source":"8f11f6d22acf89ce50976af337f6bd95cc9824f1a759f5f0bb0579112651cfa4","scope":"youtube","transport":"tcp"}]}
```

Android example (both phone and TV):
```json
{"schema":1,"sequence":1,"platform":"android","engine":"17.3.0","minApp":"1.3.3","maxApp":"1.3.9","entries":[{"family":"split","position":2,"anchor":"bytes"}]}
```

Windows: source = lowercase SHA256 of 24 trusted stock profiles (looked up locally,
never a path); scope youtube/discord; transport tcp/dual. The existing verified
Smart Split builder checks the engine and source bytes, then generates legitimate
service-only profiles from the trusted local compiler. This yields 96 possible
recipes in addition to earlier combined-service variants. The existing 200 profile cap
applies; no overwriting user files, changing DNS, launching profiles or modifying
network state on check/apply. Windows restoration excludes catalogue-owned profiles from automatic scans and
removes catalogue priority; new local files remain available manually to avoid
breaking active/selected profiles or deleting user files. Already-existing files
are never marked catalog-owned. Old profiles are never deleted automatically.

Mobile: family split/disorder/tls-record, position integer 1..8, anchor bytes/sni.
Each combination renders solely through fixed local arguments. This yields 48
combinations (40 not in the existing shipped list), not an arbitrary command
interpreter. Apply adds choices to the picker and prioritized tests without
switching current connection. Full tests preserve all bundled strategies; quick
tests reserve at most 8 slots for new recipes. Restore disables new recipes in
picker/automatic scans without changing the selected profile or deleting user history.

## Owner-controlled release procedure
1. Complete Windows native/full UI CI and Android/TV full CI, including signed
   verifier unit tests, native recipe-domain validation and real update lifecycle.
2. With explicit owner approval, create dedicated RSA 3072/4096 catalogue key
   in offline protected storage (NOT app-signing key). Export only DER SPKI
   public key as Base64, pin it in app source; verify fingerprint independently.
   Private key must remain outside source/storage synced to GitHub.
3. Build and verify compatible apps; do not claim remote catalogue is active before
   a production public key and first signed data envelope are present.
4. Choose monotonically increasing sequence, author typed JSON and validate via
   `node qa/sign-strategy-catalog.mjs --self-test`. Sign offline:
   `node qa/sign-strategy-catalog.mjs INPUT_JSON /path/to/owner-catalogue-private.pem OUTPUT_JSON`.
   The tool validates bounded typed recipes, normalizes exact JSON fields and
   produces deterministic RSA PKCS#1 v1.5 SHA256 envelope; no private key output.
5. Verify signature/recipe creation on both platforms and manually approve
   publication of the signed data file ONLY at the fixed endpoint.
6. For rollback publish a NEW higher sequence using known-safe old recipe choices,
   or select local bundled fallback. Never rewind version/floor, and do not accept
   test keys as production. Monitor actual responsiveness separately: signed
   compatibility is not proof of working YouTube playback or Discord voice.

Unpublished/invalid/missing/offline/cancelled checks preserve installed strategies and
prior accepted state. Network checks use bounded HTTPS and anonymous requests;
on mobile a user can cancel the dialog even if a blocked I/O call takes up to its
read/connect timeout to finish. No state persists before explicit apply.

## Repeatable native fixtures
Windows: download the public 1.2.1 ZIP, confirm SHA-256
`8b6d3abd9dbbe00ecc4791d8943823677abeef791eb8aff1bc58b3ea07097cb0`, extract into an
isolated directory, then use
`dotnet run --project qa/strategy-catalog-domain-fixture/StrategyCatalogFixture.csproj -- PATH_TO_FIXTURE`.
This harness copies the fixture to a unique temporary directory and never starts network filters.
Android: build the bundled ciadpi host engine in an isolated checkout with `make`, then
`python qa/android/strategy-catalog-native.py app/src/main/cpp/byedpi/ciadpi app/src/main/assets/proxytest_strategies.list`.
This opens localhost-only SOCKS5 listeners, verifies handshake, and terminates each process.
These checks establish command construction and parser/startup validity, not live service success.

Published sequence 4 (verified 29 Dec 2026): same 32 recipes, engines and pinned RSA key; compatibility 1.3.3–1.3.8. Signed envelope SHA-256: 8c98161b7b350de56116ce5989fdd2d6b68c5ff2c79d99f6f33fb9db22b287b2. Previous exact sequence 3 retained as a separate test fixture. Both platform QA and public signed envelope SHA-256 were verified; no universal network success is implied.

Published sequence 5 (verified 2026-12-30): same 32 recipes, engines and pinned RSA key; compatibility 1.3.3–1.3.9. Signed envelope SHA-256: eb04d2b6ca2c09f46a046721c3e892c355504de190a49f99030ad01f57502ef5. Sequence 4 retained as an exact separate test fixture. No universal network success is implied.

Published sequence 6 (verified 2026-12-31 UTC+05:00): same 32 recipes, engine 17.3.0 and pinned RSA-4096 SPKI; compatibility 1.3.3–1.4.0. Signed envelope SHA-256: d4acf1f3e7b1eec7836322ce5390e8567f9e7cae49eb5011892c8d002a270586. Native production parser tests passed in CI 52735947589 using the identical fixture; independent signature verification and actual public HTTPS byte-for-byte retrieval passed. Stable release metadata and this catalogue were activated atomically via [PR #6](https://github.com/HellReiser-GIF/KINQ-NOIR-Mobile/pull/6). Actual physical-device catalog application and universal network success are not asserted.
