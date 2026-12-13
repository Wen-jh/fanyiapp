#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
assets=app/src/main/assets
name=Hy-MT1.5-1.8B-1.25bit.gguf
dest="$assets/hy_mt/$name"
expected=$(cat "$assets/hy_mt.sha256")
mkdir -p "$assets/hy_mt"
verify() { printf '%s  %s\n' "$expected" "$1" | sha256sum --check -; }
if [[ -f "$dest" ]] && verify "$dest"; then exit 0; fi
trap 'rm -f "$dest.part"' EXIT
for base in https://modelscope.cn/models https://huggingface.co; do
  revision=master
  if [[ "$base" == https://huggingface.co ]]; then revision=main; fi
  if curl --fail --location --retry 2 --connect-timeout 25 --max-time 900 --silent --show-error \
      "$base/AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF/resolve/$revision/$name" -o "$dest.part" \
      && verify "$dest.part"; then
    mv "$dest.part" "$dest"
    exit 0
  fi
done
echo 'Unable to obtain the pinned offline model.' >&2
exit 1
