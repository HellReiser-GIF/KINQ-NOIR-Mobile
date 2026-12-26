# Android / Android TV 1.3.3 release candidate

This source candidate is based on tested 1.3.2 source and has versionName 1.3.3, versionCode 133. It does not publish an APK or advance the stable update catalog.

- Separate service diagnostics: inspect YouTube and Discord HTTPS/WebSocket reachability without treating it as playback or voice success. Direct baseline requires explicit opt-in; unknown routes fail closed. No profile or connection is changed.
- Signed strategy catalog: both phone and TV dashboard have a dedicated focusable button, plus an overflow action. Anonymous bounded HTTPS retrieves data only, verifies pinned RSA SHA-256 signature, schema, app/engine versions and monotonic sequence. User confirms application; existing connection and selected strategy are not changed. Bundled strategies are preserved. No remote scripts/executables are accepted.
- The owner-approved dedicated catalog public key is RSA-4096 SPKI SHA-256 fingerprint `206c55adcb341440ac2de7272a3b0a5f8fbeb41e4783620bb779e5421f6f4908`; no private key or APK signing material is present. First signed edition is restricted to 1.3.3. Until published, a 404 reports that the signed catalog has not been published; other invalid/unavailable responses preserve current state.
- QA workflow candidate branch is release-prep/mobile-1.3.3. Host JUnit/loopback tests are distinct from emulator runtime and real device/ISP checks. Production release requires the minified APK/unit/lint build, full four-device emulator suite, and verified production APK signing/upgrade using the existing signer, including actual signed 1.3.2 baseline when available. Run real service checks separately when authorized.
- See [service diagnostics](SERVICE-DIAGNOSTICS.md) and [strategy catalog](STRATEGY-CATALOG.md).
