#!/usr/bin/env bash
# Only public, pinned model data. No code downloaded by this script is executed.
set -euo pipefail
if [[ $# -gt 1 || (${1:-} != "" && $1 != --full) ]]; then
  echo "Usage: $0 [--full]" >&2
  exit 2
fi
cd "$(dirname "$0")/../app/src/main/assets"
mkdir -p giga llm
verify() { echo "$1  $2" | shasum -a 256 -c -; }
asset() {
  local name="$1" expected="$2" url="$3"
  if [[ -f "$name" ]] && verify "$expected" "$name"; then return; fi
  curl --fail --location --proto '=https' --retry 3 --output "$name.part" "$url"
  verify "$expected" "$name.part"
  mv "$name.part" "$name"
}
giga=https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/b383b237364db47ff2e0682cde51be5396c97b7b/ctc-e2e
asset giga/preprocessor.onnx 16766f24ee0b35f680854a1798e65dfc011fe818094b3e29c9fc3a86871d3a7b "$giga/preprocessor.onnx"
asset giga/tokens.txt c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e "$giga/tokens.txt"
asset giga/silero.onnx 59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b \
  https://raw.githubusercontent.com/snakers4/silero-vad/63d4a2a7bfce8cd9bb39ed8fa0afcb5236d73e01/src/silero_vad/data/silero_vad_16k_op15.onnx
# The two large files are only needed to seed the server or run offline device tests.
if [[ ${1:-} != --full ]]; then exit 0; fi
asset giga/model.int8.onnx 0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462 "$giga/model.int8.onnx"
asset llm/editor.gguf c3ef5827b322c4be08a3a26ce424460d8b37daf593356c2cc1f4e40a7ab0581b \
  https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q5_K_M.gguf
