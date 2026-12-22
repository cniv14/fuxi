#!/usr/bin/env bash
# Expects a private directory outside the checkout with fuxi.p12 and password.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}" "${FUXI_SIGNING_DIR:?Set FUXI_SIGNING_DIR}"
tools="$ANDROID_HOME/build-tools/36.1.0"
src=${1:?unsigned apk}
out=${2:?output apk}
test ! -e "$out" || { echo 'Output already exists' >&2; exit 1; }
aligned=$(mktemp "${out}.aligned-XXXXXX")
trap 'rm -f -- "$aligned"' EXIT
"$tools/zipalign" -P 16 -f 4 "$src" "$aligned"
"$tools/apksigner" sign --ks "$FUXI_SIGNING_DIR/fuxi.p12" --ks-key-alias fuxi \
    --ks-pass "file:$FUXI_SIGNING_DIR/password" --out "$out" "$aligned"
"$tools/apksigner" verify --verbose --print-certs "$out"
"$tools/zipalign" -c -P 16 4 "$out"
"$tools/aapt" dump badging "$out" | grep -E '^package:|^native-code:|^application-debuggable' | tee "${out}.info"
! grep -q application-debuggable "${out}.info" || exit 1
sha256sum "$out"
