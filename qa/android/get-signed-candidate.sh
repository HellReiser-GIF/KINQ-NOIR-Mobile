#!/usr/bin/env bash
set -euo pipefail
[[ ${CANDIDATE_TAG:?Required draft tag} =~ ^v1\.4\.0(-rc\.[1-9][0-9]*)?$ ]]
[[ ${CANDIDATE_SHA:?Required SHA256} =~ ^[a-f0-9]{64}$ ]]
[[ $GITHUB_REPOSITORY == HellReiser-GIF/KINQ-NOIR-Mobile ]]
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK missing}}"
BT="$sdk/build-tools/35.0.0"
# Same-repo built-in token with contents:read; no production signing key or credentials are present.
if ! gh release view "$CANDIDATE_TAG" -R "$GITHUB_REPOSITORY" --json isDraft --jq '.isDraft' | grep -Fx true; then
  echo "QA BLOCKED: runner cannot read the intended private draft with contents:read, or tag is not draft. Will not fall back silently." >&2
  exit 2
fi
tmp=$(mktemp -d); trap 'rm -rf -- "$tmp"' EXIT
gh release download "$CANDIDATE_TAG" -R "$GITHUB_REPOSITORY" --pattern 'KINQ-NOIR-Mobile-1.4.0.apk' --dir "$tmp"
printf '%s  %s\n' "$CANDIDATE_SHA" "$tmp/KINQ-NOIR-Mobile-1.4.0.apk" | sha256sum -c -
curl --proto '=https' --tlsv1.2 --fail --location --retry 3 'https://github.com/HellReiser-GIF/KINQ-NOIR-Mobile/releases/download/v1.3.9/KINQ-NOIR-Mobile-1.3.9.apk' -o "$tmp/prior.apk"
printf '%s  %s\n' 7093029a8d0f6053428a4c5bbccc9167e2d567650249ccb299e031f6aad6fcf8 "$tmp/prior.apk" | sha256sum -c -
# Verify v1.3.9 preservation and identical production signing identity. No credentials in this job.
CERT='1fd2d60e12fb8a012483320d1e74e73dd096ed5e5ad6d0685ca68f68d0a39e17'
for apk in "$tmp/KINQ-NOIR-Mobile-1.4.0.apk" "$tmp/prior.apk"; do
  "$BT/apksigner" verify --verbose --print-certs "$apk" > "$apk-cert.txt"
  grep -Fx "Signer #1 certificate SHA-256 digest: $CERT" "$apk-cert.txt"
done
"$BT/aapt" dump badging "$tmp/prior.apk" | grep -E "package: name='com\.kinq\.noir\.mobile' versionCode='139' versionName='1\.3\.9'"
"$BT/aapt" dump badging "$tmp/KINQ-NOIR-Mobile-1.4.0.apk" > qa-apks/noir-badging.txt
grep -E "package: name='com\.kinq\.noir\.mobile' versionCode='140' versionName='1\.4\.0'" qa-apks/noir-badging.txt
mv "$tmp/KINQ-NOIR-Mobile-1.4.0.apk" qa-apks/noir-qa.apk
mv "$tmp/prior.apk" qa-apks/noir-prior.apk
printf '%s\n' 'exact-production-signed-draft-upgrade' > qa-apks/signing-mode.txt
(cd qa-apks && sha256sum noir-qa.apk noir-prior.apk probe-qa.apk > SHA256SUMS.txt)
