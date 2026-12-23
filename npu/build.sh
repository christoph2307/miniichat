#!/usr/bin/env bash
# Builds the NPU (Qualcomm Hexagon) variants of both native engines with Qualcomm's toolchain image
# and puts them where the app packages them: libwhisper_jni_npu.so, libllama_jni_npu.so and the
# matching DSP libraries. Needs Docker. Usage: npu/build.sh [extra docker run arguments]
set -euo pipefail
cd "$(dirname "$0")/.."
image="ghcr.io/snapdragon-toolchain/arm64-android:v0.8@sha256:e39e5e9c0957550a92c0de756b7556d81196c7c7f7328ed80de252bfb4878adf"
out=npu/build
rm -rf "$out/jniLibs"; mkdir -p "$out/jniLibs/arm64-v8a"
docker run --rm --platform linux/amd64 -v "$PWD:/src" -w /src "$@" "$image" bash -euc '
  git config --global --add safe.directory "*"
  build() { # name, source dir, extra arguments
    local n=$1 s=$2; shift 2
    cmake -S "$s" -B "npu/build/$n" -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 \
      -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
      -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
      -DPREBUILT_LIB_DIR=android_aarch64 "$@"
    cmake --build "npu/build/$n"
  }
  strip="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
  build llama llm-local/src/main/cpp -DLLAMA_JNI_HEXAGON=ON -DLLAMA_JNI_LIB_NAME=llama_jni_npu
  # whisper.cpp with the ggml of llama.cpp, see patch-whisper-npu.cmake
  build whisper app/src/main/cpp -DWHISPER_JNI_HEXAGON=ON -DWHISPER_JNI_LIB_NAME=whisper_jni_npu \
    -DWHISPER_JNI_GGML=/src/npu/build/llama/_deps/llama-src/ggml
  "$strip" -o npu/build/jniLibs/arm64-v8a/libwhisper_jni_npu.so npu/build/whisper/libwhisper_jni_npu.so
  "$strip" -o npu/build/jniLibs/arm64-v8a/libllama_jni_npu.so npu/build/llama/libllama_jni_npu.so
  for v in 73 75 79 81 85; do
    cp "$(find npu/build/llama -name "libggml-htp-v$v.so" | head -1)" "npu/build/jniLibs/arm64-v8a/"
  done
'
ls -la "$out/jniLibs/arm64-v8a"
