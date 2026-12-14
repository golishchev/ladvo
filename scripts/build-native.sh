#!/usr/bin/env bash
# Optional host runner for testing the same decoder and prompts on synthetic text.
set -euo pipefail
cd "$(dirname "$0")/.."
work="$PWD/build/voice-check"
mkdir -p "$work"
src="$work/llama.cpp-b9999"
hash=c14e4088fed616ebdc83bacd5f1834621a8e95d02dc6a18f482ff5580aa466b0
if [[ ! -f "$work/llama.tgz" ]]; then
  curl -fsSL --proto '=https' --retry 3 https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/b9999 -o "$work/llama.tgz"
fi
echo "$hash  $work/llama.tgz" | shasum -a 256 -c -
if [[ ! -f "$src/include/llama.h" ]]; then tar -xzf "$work/llama.tgz" -C "$work"; fi
# llama.cpp embeds __FILE__ in diagnostics even after stripping debug symbols.
map="-ffile-prefix-map=\"$PWD\"=."
args=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DLLAMA_SRC="$src"
      -DCMAKE_C_FLAGS="$map" -DCMAKE_CXX_FLAGS="$map")
if [[ ${1:-} == --host ]]; then
  out="$work/host"
else
  out="$work/android"
  ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/28.2.13676358}"
  args+=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake"
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-34 -DANDROID_STL=c++_static
      -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16)
fi
cmake -S app/src/main/cpp -B "$out" "${args[@]}"
cmake --build "$out" --target rech --parallel "${JOBS:-5}"
if [[ ${1:-} != --host ]]; then
  dest=app/src/main/jniLibs/arm64-v8a
  mkdir -p "$dest"
  "${ndk}"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-unneeded -o "$dest/librech.so" "$out/librech.so"
fi
