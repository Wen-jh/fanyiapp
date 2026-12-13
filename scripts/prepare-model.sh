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
part=$(mktemp "$dest.part.XXXXXX")
trap 'rm -f "$part"' EXIT
# HF main now contains different weights under the same filename.
repo=AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF
urls=(
  "https://modelscope.cn/models/$repo/resolve/master/$name"
  "https://huggingface.co/$repo/resolve/a84e7762ade2059b9fe3136a7f6466263475707b/$name"
)
for url in "${urls[@]}"; do
  if curl --fail --location --retry 2 --connect-timeout 25 --max-time 900 --silent --show-error \
      "$url" -o "$part" && verify "$part"; then
    mv "$part" "$dest"
    exit 0
  fi
done
echo 'Unable to obtain the pinned offline model.' >&2
exit 1
