#!/usr/bin/env bash
# Sign locally with a persistent release key. Never copy the keystore to the web host.
set -euo pipefail
keys="${1:?Pass the absolute path to the signing directory}"
if [[ "$keys" != /* || ! -r "$keys/ladvo.p12" || ! -r "$keys/password" ]]; then
  echo "Expected an absolute directory with ladvo.p12 and password" >&2
  exit 1
fi
cd "$(dirname "$0")/.."
bt="${ANDROID_HOME:?}/build-tools/37.0.0"
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
version=$("$bt/aapt" dump badging "$unsigned" | sed -n "s/^package: name='app.fold.voice'.*versionName='\([0-9.]*\)'.*/\1/p")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 1
file="ladvo-$version-arm64.apk"
mkdir -p dist
tmp=$(mktemp -d "$PWD/dist/.sign.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
"$bt/apksigner" sign --ks "$keys/ladvo.p12" --ks-key-alias ladvo --ks-pass "file:$keys/password" \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --out "$tmp/$file" "$unsigned"
"$bt/apksigner" verify --min-sdk-version 24 --verbose --print-certs "$tmp/$file"
"$bt/zipalign" -c -P 16 4 "$tmp/$file"
if [[ -e "dist/$file" ]] && ! cmp -s "dist/$file" "$tmp/$file"; then
  echo "A different build already exists. Increase the version before signing again." >&2
  exit 1
fi
mv "$tmp/$file" "dist/$file"
(cd dist && shasum -a 256 "$file" >"$file.sha256" && shasum -a 256 -c "$file.sha256")
