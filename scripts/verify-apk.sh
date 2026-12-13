#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
apk=${1:-app/build/outputs/apk/debug/app-debug.apk}
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/34.0.0"
"$tools/apksigner" verify --verbose "$apk"
"$tools/zipalign" -c 4 "$apk"
permissions=$("$tools/aapt" dump permissions "$apk")
printf '%s\n' "$permissions"
if grep -Eq 'android.permission.(INTERNET|ACCESS_NETWORK_STATE)' <<<"$permissions"; then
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
    for name in ('model-ja-small', 'indic-trans2'):
        manifest = (assets / f'{name}.manifest').read_bytes()
        if apk.read(f'assets/{name}.manifest') != manifest:
            sys.exit(f'Incorrect {name} manifest')
        for line in manifest.decode().splitlines():
            expected, size, path = line.split(' ', 2)
            info = apk.getinfo(f'assets/{name}/{path}')
            with apk.open(info) as stream:
                digest = hashlib.sha256()
                for chunk in iter(lambda: stream.read(1024 * 1024), b''):
                    digest.update(chunk)
            if info.file_size != int(size) or digest.hexdigest() != expected:
                sys.exit(f'Invalid {name} asset {path}')
    for name in ('vosk', 'jnidispatch', 'ai-chat', 'ggml-base', 'ggml', 'omp',
                 'ggml-cpu-android_armv8.0_1', 'llama', 'mlkit_google_ocr_pipeline',
                 'onnxruntime', 'onnxruntime4j_jni', 'language_id_l2c_jni'):
        apk.getinfo(f'lib/arm64-v8a/lib{name}.so')
    apk.getinfo('assets/tflite_langid.tflite.jpg')
    if b'dequantize_row_stq_0' not in apk.read('lib/arm64-v8a/libggml-base.so'):
        sys.exit('Missing STQ support')
    for script in ('Hani', 'Jpan', 'Kore', 'Deva', 'Latn'):
        if not any(f'/{script}_ctc/' in p for p in apk.namelist()):
            sys.exit(f'Missing OCR assets for {script}')
    print('Verified Hy-MT, IndicTrans2, STQ, Vosk, and bundled OCR assets')
PY
