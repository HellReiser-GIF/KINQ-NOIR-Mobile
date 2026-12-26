# Mobile stable update catalog

The app's Check updates button first requests the small first-party HTTPS file
[updates/stable-releases.json](https://raw.githubusercontent.com/HellReiser-GIF/KINQ-NOIR-Mobile/main/updates/stable-releases.json).
It is a JSON array with either zero entries (no stable release has been published) or exactly one published
stable release, with its version, publication date, two exact canonical GitHub release asset URLs,
byte sizes and SHA-256 digests. Normal runtime checks use no API token or GitHub REST API quota.
Before first deployment only, HTTP 404 uses the legacy GitHub releases listing once; other network
errors, rate limits and invalid catalogs are explicit errors, not "up to date".

The application still verifies the actual downloaded SHA256SUMS file, APK checksum, APK package name,
strictly increasing version code/name and matching installed APK signing certificate. Android still
requires installer consent. It never trusts a prerelease, draft, foreign download URL, malformed
catalog, or downgrade, and refuses an APK that does not match its catalog. Bootstrap [] is legitimate
only while no publicly released stable version exists.

## Release-maintainer checklist (must follow each stable publication)

1. Complete Windows-independent mobile QA and verify the production-signed universal APK against
   the permanent release cert introduced at 1.3.1 (SHA256 1fd2d60e12fb8a012483320d1e74e73dd096ed5e5ad6d0685ca68f68d0a39e17). Legacy 1.0–1.3.0 artifacts used a different, no-longer-available key; never suggest an in-place install over a legacy signature.
   Production secrets are never read by QA, included in a repository or copied to CI artifacts.
2. Publish the exact stable tag only after approved physical tests. Attach
   KINQ-NOIR-Mobile-<version>.apk and exactly one SHA256SUMS.txt/SHA256SUMS. Verify the release is
   public, not a draft/RC, and marked latest stable.
3. In an authorized maintainer shell with GitHub CLI and Node, fetch the official published metadata
   and exact APK + checksums. Set the expected tag explicitly (example v1.3.1):

   ```bash
   tag=v1.3.1
   gh api repos/HellReiser-GIF/KINQ-NOIR-Mobile/releases/latest > release.json
   mkdir -p release-assets
   gh release download "$tag" --repo HellReiser-GIF/KINQ-NOIR-Mobile --dir release-assets --pattern "KINQ-NOIR-Mobile-${tag#v}.apk" --pattern 'SHA256SUMS*'
   node qa/android/generate-stable-release-catalog.mjs release.json "$tag" release-assets > updates/stable-releases.json.tmp &&
     mv updates/stable-releases.json.tmp updates/stable-releases.json
   ```

   Use a separate working directory for temporary downloaded metadata/assets; never commit them.
   The generator verifies the published tag/repo/status, exact canonical links, size, GitHub asset
   digests against downloaded bytes, and exact APK line in SHA256SUMS before output. It does NOT
   perform production signing. If verification fails, keep the old catalog and do not claim new
   update availability. Use the actual stable tag each time.
4. Commit ONLY the generated catalog via the normal reviewed main-branch process, verify the above
   raw URL returns exact content (CDN propagation may take a few minutes), then test Check updates
   from a compatible older app version (same permanent signer) and latest app version on phone and TV. For first new-signer release 1.3.1, legacy apps require one-time migration and the older-compatible upgrade fixture is the separate QA package; record these limitations, do not claim a production upgrade from a legacy signature. Update announcements only
   after this check. Remove stale catalog metadata if a stable release is withdrawn, using the
   last verified published stable or [] only when none exists. Do not list RCs, mutable candidate
   builds, invalid assets or fabricated versions.
5. The QA workflow remains contents:read; this procedure does not expand CI token permissions.

Older already-installed 1.3.0 binaries still use the legacy API until upgraded once to the
catalog-capable version 1.3.1 or later. Do not claim that a new static catalog retroactively fixes an
old APK's network path. The stable catalog fixes runtime metadata lookups for the new version.
