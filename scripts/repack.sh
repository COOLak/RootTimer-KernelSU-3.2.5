#!/usr/bin/env bash
set -euo pipefail

TAG=${1:?KernelSU release tag is required}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

KEYSTORE_FILE=${KEYSTORE_FILE:?}
KEYSTORE_PASSWORD=${KEYSTORE_PASSWORD:?}
KEY_ALIAS=${KEY_ALIAS:?}
KEY_PASSWORD=${KEY_PASSWORD:?}
ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?}}
APKSIGNER="$ANDROID_SDK_ROOT/build-tools/35.0.0/apksigner"
ZIPALIGN="$ANDROID_SDK_ROOT/build-tools/35.0.0/zipalign"

MANAGER_APKS=(input/*.apk)
if [ "${#MANAGER_APKS[@]}" -ne 1 ]; then
    echo "Expected exactly one KernelSU manager APK" >&2
    exit 1
fi
MANAGER_APK=${MANAGER_APKS[0]}
REFERENCE_APK=base/roottimer.apk
BASE_APK=${BASE_APK:-$REFERENCE_APK}
OUTPUT_APK="output/RootTimer-KernelSU-${TAG}-arm64.apk"

rm -rf work output
mkdir -p work/assets output
unzip -p "$MANAGER_APK" lib/arm64-v8a/libksud.so > work/assets/ksud-s25u-kdp
test -s work/assets/ksud-s25u-kdp
cp base/umh_action.sh work/assets/umh_action.sh
cp "$BASE_APK" work/repack.apk
(
    cd work
    zip -q repack.apk assets/ksud-s25u-kdp assets/umh_action.sh
)
zip -d work/repack.apk \
    'META-INF/MANIFEST.MF' 'META-INF/*.SF' 'META-INF/*.RSA' \
    'META-INF/*.DSA' 'META-INF/*.EC' >/dev/null 2>&1 || true

"$ZIPALIGN" -P 16 -f 4 work/repack.apk work/aligned.apk
"$APKSIGNER" sign \
    --ks "$KEYSTORE_FILE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEYSTORE_PASSWORD" \
    --key-pass "pass:$KEY_PASSWORD" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --v4-signing-enabled false \
    --out "$OUTPUT_APK" \
    work/aligned.apk

entry_hash() {
    unzip -p "$1" "$2" | sha256sum | awk '{print $1}'
}

for ENTRY in \
    lib/arm64-v8a/libtimer.so \
    assets/uhexec; do
    ORIGINAL=$(entry_hash "$REFERENCE_APK" "$ENTRY")
    REPACKED=$(entry_hash "$OUTPUT_APK" "$ENTRY")
    if [ "$ORIGINAL" != "$REPACKED" ]; then
        echo "Payload entry changed unexpectedly: $ENTRY" >&2
        exit 1
    fi
    echo "UNCHANGED $ENTRY $ORIGINAL"
done

EXPECTED_ACTION=$(sha256sum base/umh_action.sh | awk '{print $1}')
ACTUAL_ACTION=$(entry_hash "$OUTPUT_APK" assets/umh_action.sh)
if [ "$EXPECTED_ACTION" != "$ACTUAL_ACTION" ]; then
    echo "The late-load action does not match its source" >&2
    exit 1
fi
echo "MATCH assets/umh_action.sh $ACTUAL_ACTION"

EXPECTED_KSUD=$(entry_hash "$MANAGER_APK" lib/arm64-v8a/libksud.so)
ACTUAL_KSUD=$(entry_hash "$OUTPUT_APK" assets/ksud-s25u-kdp)
if [ "$EXPECTED_KSUD" != "$ACTUAL_KSUD" ]; then
    echo "The repacked ksud does not match the KernelSU manager" >&2
    exit 1
fi

echo "MATCH assets/ksud-s25u-kdp $ACTUAL_KSUD"
"$APKSIGNER" verify --verbose --print-certs "$OUTPUT_APK"
sha256sum "$OUTPUT_APK"
