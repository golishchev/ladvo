#!/usr/bin/env bash
# Generate the debug-only speech fixture locally with the Russian macOS voice.
set -euo pipefail
out="${1:-$(dirname "$0")/../app/src/debug/assets/test.wav}"
if [[ -e "$out" ]]; then
  echo "Keeping existing $out"
  exit 0
fi
mkdir -p "$(dirname "$out")"
tmp="$(mktemp -d "$(dirname "$out")/.speech.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
say -v Milena -o "$tmp/voice.aiff" 'Встреча завтра в пять? Нет, в шесть часов.'
afconvert -f WAVE -d LEI16@16000 -c 1 "$tmp/voice.aiff" "$tmp/test.wav"
mv -n "$tmp/test.wav" "$out"
