#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
apk=${1:-app/build/outputs/apk/debug/app-debug.apk}
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/34.0.0"
"$tools/apksigner" verify --verbose "$apk"
permissions=$("$tools/aapt" dump permissions "$apk")
printf '%s\n' "$permissions"
if grep -q 'android.permission.INTERNET' <<<"$permissions"; then
  echo 'Unexpected network permission' >&2
  exit 1
fi
python3 - "$apk" <<'PY'
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED
import hashlib, sys

assets = Path('app/src/main/assets')
with ZipFile(sys.argv[1]) as apk:
    model = 'assets/hy_mt/Hy-MT1.5-1.8B-1.25bit.gguf'
    if apk.getinfo(model).compress_type != ZIP_STORED:
        sys.exit('Hy-MT must be accessible with Android AssetManager.openFd')
    sha = hashlib.sha256()
    with apk.open(model) as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            sha.update(chunk)
    if sha.hexdigest() != (assets / 'hy_mt.sha256').read_text().strip():
        sys.exit('Hy-MT hash mismatch')
    for path in (assets / 'model-ja-small').rglob('*'):
        if path.is_file() and apk.getinfo('assets/' + str(path.relative_to(assets))).file_size != path.stat().st_size:
            sys.exit(f'Incomplete ASR file {path.name}')
    for name in ('vosk', 'jnidispatch', 'ai-chat', 'ggml-base', 'llama', 'mlkit_google_ocr_pipeline'):
        apk.getinfo(f'lib/arm64-v8a/lib{name}.so')
    if b'dequantize_row_stq_0' not in apk.read('lib/arm64-v8a/libggml-base.so'):
        sys.exit('Missing STQ support')
    for script in ('Hani', 'Jpan', 'Kore', 'Deva', 'Latn'):
        if not any(f'/{script}_ctc/' in p for p in apk.namelist()):
            sys.exit(f'Missing OCR assets for {script}')
    print('Verified Hy-MT, STQ, Vosk, and bundled OCR assets')
PY
