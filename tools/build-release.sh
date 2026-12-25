#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
android_tools="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/37.0.0"

umask 077
mkdir -p .signing dist
if [[ ! -e .signing/release.keystore && ! -e .signing/password ]]; then
    pending="$(mktemp -d .signing/new.XXXXXXXX)"
    trap 'rm -f "$pending/password" "$pending/release.keystore"; rmdir "$pending"' EXIT
    openssl rand -hex 32 > "$pending/password"
    keytool -genkeypair -keystore "$pending/release.keystore" -storetype PKCS12 \
        -alias vector-broadcast-guard -keyalg RSA -keysize 3072 -validity 10000 \
        -dname "CN=Vector Broadcast Guard" -storepass:file "$pending/password"
    mv "$pending/password" "$pending/release.keystore" .signing/
    rmdir "$pending"
    trap - EXIT
fi
test -s .signing/release.keystore
test -s .signing/password

./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
release_dir=app/build/outputs/apk/release
version="$(jq -er '.elements[0].versionName' "$release_dir/output-metadata.json")"
apk="dist/VectorBroadcastGuard-$version-release.apk"
aligned="$(mktemp)"
trap 'rm -f "$aligned"' EXIT
"$android_tools/zipalign" -P 16 -f 4 "$release_dir/app-release-unsigned.apk" "$aligned"
"$android_tools/apksigner" sign --ks .signing/release.keystore --ks-key-alias vector-broadcast-guard \
    --ks-pass file:.signing/password --v1-signing-enabled false \
    --debuggable-apk-permitted false --out "$apk" "$aligned"
"$android_tools/zipalign" -c -P 16 4 "$apk"
"$android_tools/apksigner" verify --verbose --print-certs "$apk"
printf '%s\n' "$apk"
