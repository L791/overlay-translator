#!/usr/bin/env bash
# Reproduce the pinned ONNX weights from Paxa's official browser distribution.
set -euo pipefail
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
out="${1:-paxa-int8-onnx}"
mkdir -p "$out" "$work/model"
base="https://weights.paxalabs.com/paxa-poopeyasr-50m"
commit="26d86bd5278c104311cfb3eba140cbf1915dd7aa"
curl -fLsS "$base/config.json" -o "$work/model/config.json"
curl -fLsS "$base/model.int8.safetensors" -o "$work/model/model.int8.safetensors"
printf '%s  %s\n' \
  78358f5c3641330c906baa889367943c5d7d145d3c88a234f4112a7b24c4ca4b "$work/model/config.json" \
  7eab7579fcf01491119c088eccef7d009095bb6ff877d77f99d11ffaafef001a "$work/model/model.int8.safetensors" \
  | sha256sum -c
curl -fLsS "https://raw.githubusercontent.com/paxalabs/paxa-poopeyasr/$commit/tools/onnx_export.py" -o "$work/onnx_export.py"
python3 "$work/onnx_export.py" "$work/model" "$out" --weights int8
printf '%s  %s\n' \
  588181a6914a7c1aac802a1068f00d8db150c0959edb38fbfe15b0f4019ec35a "$out/stream.int8.onnx" \
  5f7baa8dbaf9a244bd5afb676e9f6ab7a611c6b64c19e959ea6e6751eb94708b "$out/read.int8.onnx" \
  | sha256sum -c
