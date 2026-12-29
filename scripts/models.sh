#!/usr/bin/env bash
# Only public, pinned model data. No code downloaded by this script is executed.
set -euo pipefail
if [[ $# -gt 1 || (${1:-} != "" && $1 != --full && $1 != --stream && $1 != --check-stream) ]]; then
  echo "Usage: $0 [--full|--stream|--check-stream]" >&2
  exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root/app/src/main/assets"
mkdir -p giga llm
verify() { echo "$1  $2" | shasum -a 256 -c -; }
asset() {
  local name="$1" expected="$2" url="$3"
  if [[ -f "$name" ]] && verify "$expected" "$name"; then return; fi
  if [[ $mode == --check-stream ]]; then echo "Run scripts/models.sh --stream" >&2; exit 1; fi
  curl --fail --location --proto '=https' --retry 3 --output "$name.part" "$url"
  verify "$expected" "$name.part"
  mv "$name.part" "$name"
}
mode="${1:-}"
giga=https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/b383b237364db47ff2e0682cde51be5396c97b7b/ctc-e2e
asset giga/preprocessor.onnx 16766f24ee0b35f680854a1798e65dfc011fe818094b3e29c9fc3a86871d3a7b "$giga/preprocessor.onnx"
asset giga/tokens.txt c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e "$giga/tokens.txt"
asset giga/silero.onnx 59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b \
  https://raw.githubusercontent.com/snakers4/silero-vad/63d4a2a7bfce8cd9bb39ed8fa0afcb5236d73e01/src/silero_vad/data/silero_vad_16k_op15.onnx
if [[ $mode == --stream || $mode == --check-stream ]]; then
  # A separate source set prevents local tests from changing a public APK.
  folder="$root/build/ladvo/stream/bundled/giga/stream"
  mkdir -p "$folder"
  cd "$folder"
  stream="${giga%/*}/rnnt-streaming-640ms"
  asset tokens.e2e.txt 4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923 "$stream/tokens.e2e.txt"
  asset v4_rnnt_640ms_stream_frontend.onnx ace0f495c4f57cf8c09e1c961e7b811693b26066627bd7e2dddb46548fe2a570 "$stream/v4_rnnt_640ms_stream_frontend.onnx"
  asset v4_rnnt_640ms_stream_step.int8.onnx c0eb2185b884ceaef5f0ab79d01f6032591577f1aabbf04b85e7e157436ed69c "$stream/v4_rnnt_640ms_stream_step.int8.onnx"
  asset v4_rnnt_640ms_e2e_decoder.onnx 9d670e5d65660991c9b4bc634ebbbb1833b7ae2e591bcdf02b64087742fc9012 "$stream/v4_rnnt_640ms_e2e_decoder.onnx"
  asset v4_rnnt_640ms_e2e_joint.onnx 2562c6928dddd340910e8fec75094417d7cbadea7dcea7d4df99892397a19cff "$stream/v4_rnnt_640ms_e2e_joint.onnx"
  if [[ $mode == --stream ]]; then
    # StreamWeights maps these five ranges in place. Verify the pack before publishing.
    pack="$root/build/ladvo/stream/stream-90cf4d5f9a7c.bin"
    cat v4_rnnt_640ms_{stream_frontend,stream_step.int8,e2e_decoder,e2e_joint}.onnx tokens.e2e.txt > "$pack.part"
    verify 90cf4d5f9a7c01eda3dc9e810f7c3dd09e947f7f8252fce1ada66e5764a3ff4b "$pack.part"
    mv "$pack.part" "$pack"
  fi
  exit 0
fi
# The two large files are only needed to seed the server or run offline device tests.
if [[ ${1:-} != --full ]]; then exit 0; fi
asset giga/model.int8.onnx 0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462 "$giga/model.int8.onnx"
asset llm/editor.gguf c3ef5827b322c4be08a3a26ce424460d8b37daf593356c2cc1f4e40a7ab0581b \
  https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q5_K_M.gguf
