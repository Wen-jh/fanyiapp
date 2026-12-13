#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
assets=app/src/main/assets
verify() { printf '%s  %s\n' "$1" "$2" | sha256sum --check --status; }

while read -r sha size path; do
  dir=${path%%/*}
  case "$dir" in
    indic-en) revision=a7ecdc0ba73148c6e1d051ca372332471d8aff4f ;;
    en-indic) revision=1eaa43a3fb76f382f1b22c76e56f6ab4926ad68b ;;
    *) echo "Unknown model direction: $dir" >&2; exit 1 ;;
  esac
  dest="$assets/indic-trans2/$path"
  if [[ -f "$dest" ]] && verify "$sha" "$dest"; then continue; fi
  mkdir -p "$(dirname "$dest")"
  part=$(mktemp "$dest.part.XXXXXX")
  trap 'rm -f "$part"' EXIT
  url="https://huggingface.co/hari31416/indictrans2-$dir-dist-200M-ONNX-int8/resolve/$revision/${path#*/}?download=true"
  if ! curl --fail --location --retry 2 --connect-timeout 25 --max-time 600 --silent --show-error \
       "$url" -o "$part" || [[ "$(wc -c < "$part")" -ne "$size" ]] || ! verify "$sha" "$part"; then
    echo "Unable to obtain the pinned IndicTrans2 file: $path" >&2
    exit 1
  fi
  mv "$part" "$dest"
  trap - EXIT
done < "$assets/indic-trans2.manifest"
