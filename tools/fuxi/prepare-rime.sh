#!/usr/bin/env bash
# Fetch just the libraries required by the Rime frontend.
set -euo pipefail
cd "$(dirname "$0")/../.."
target=third_party/rime-prebuilt
revision=86ce2c95d42f1132746fbf60c278193aa1f4b758
if [[ ! -e "$target" ]]; then
    mkdir -p third_party
    stage=$(mktemp -d third_party/.rime-XXXXXX)
    git init -q "$stage"
    git -C "$stage" remote add origin https://github.com/fcitx5-android/prebuilt.git
    git -C "$stage" sparse-checkout init --cone
    git -C "$stage" sparse-checkout set boost/include glog leveldb librime lua marisa opencc yaml-cpp
    git -C "$stage" fetch --filter=blob:none --depth 1 origin "$revision"
    git -C "$stage" checkout --detach "$revision"
    mv "$stage" "$target"
fi
[[ "$(git -C "$target" rev-parse HEAD)" == "$revision" ]] || { echo "Unexpected Rime revision in $target" >&2; exit 1; }
for lib in glog leveldb librime lua marisa opencc yaml-cpp; do
    test -d "$target/$lib/arm64-v8a/lib" || { echo "Missing $lib" >&2; exit 1; }
done
test -d "$target/boost/include"
