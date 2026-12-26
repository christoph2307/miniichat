#!/usr/bin/env bash
# Take the compiled native engines (whisper.cpp, llama.cpp) from the latest app release instead of
# building them again, but only when everything that goes into them is unchanged since that release.
# Otherwise (or when anything goes wrong) nothing is written and Gradle compiles them as usual.
# Usage: reuse-native.sh <output dir>; prints the Gradle argument to use, or nothing.
set -uo pipefail
out="$1"; repo="${GITHUB_REPOSITORY:?}"
full() { echo "native: full build ($1)" >&2; rm -rf "$out"; exit 0; }

body=$(gh api "repos/$repo/releases/latest" -q .body) || full "no release"
tag=$(gh api "repos/$repo/releases/latest" -q .tag_name) || full "no release"
sha=$(sed -n 's/^Built from \([0-9a-f]\{40\}\).*/\1/p' <<<"$body" | head -1)
[ -n "$sha" ] || full "release names no commit"
git fetch -q --depth 1 origin "$sha" || full "commit $sha not found"

# sources, compiler flags, and the Android plugin / Gradle versions (they choose the NDK)
git diff --quiet "$sha" HEAD -- app/src/main/cpp whisper-opt/src llm-local/src build.gradle.kts settings.gradle.kts gradle \
  || full "native inputs changed since $tag"
for f in app/build.gradle.kts whisper-opt/build.gradle.kts llm-local/build.gradle.kts; do
  norm() { git show "$1:$f" | sed 's/if (!project.hasProperty("prebuiltNative")) //' | grep -vE 'prebuiltNative|versionCode =|versionName ='; }
  [ "$(norm "$sha")" = "$(norm HEAD)" ] || full "$f changed since $tag"
done

tmp=$(mktemp -d); rm -rf "$out"
gh release download "$tag" -R "$repo" -p '*-release.apk' -D "$tmp" || full "no APKs"
for abi in arm64-v8a armeabi-v7a; do
  unzip -q -o "$tmp"/*-"$abi"-release.apk "lib/$abi/libwhisper_jni*.so" -d "$tmp/x" || full "no $abi libraries"
done
unzip -q -o "$tmp"/*-arm64-v8a-release.apk 'lib/arm64-v8a/libllama_jni.so' 'lib/arm64-v8a/libllama_embed.so' -d "$tmp/x" || full "no llama library"
for l in arm64-v8a/libwhisper_jni.so arm64-v8a/libwhisper_jni_v82.so arm64-v8a/libllama_jni.so arm64-v8a/libllama_embed.so armeabi-v7a/libwhisper_jni.so; do
  [ -s "$tmp/x/lib/$l" ] || full "$l missing"
done
# the NPU engine comes from npu/build.sh (npu/build/jniLibs): twice in the build is an error
rm -f "$tmp"/x/lib/*/libwhisper_jni_npu.so
mkdir -p "$(dirname "$out")" && mv "$tmp/x/lib" "$out" || full "could not store libraries"

# crash backtraces are matched to symbols by app commit: same library, so same symbols
mkdir -p symbols
gh release download native-symbols -R "$repo" -p "libwhisper_jni_v82-${sha::7}.so" \
  -O "symbols/libwhisper_jni_v82-$(git rev-parse HEAD | cut -c1-7).so" || echo "native: no symbols for ${sha::7}" >&2

echo "native: reusing the libraries of $tag" >&2
echo "-PprebuiltNative=$(realpath "$out")"
