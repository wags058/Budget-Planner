#!/usr/bin/env bash
set -euo pipefail
# Android platform 35, Android 35 build tools, Eclipse ECJ 3.40.0.
: "${ANDROID_JAR:?}" "${BUILD_TOOLS:?}" "${ECJ_JAR:?}" "${SIGNING_KEY:?}" "${SIGNING_PASSWORD:?}"
cd "$(dirname "$0")"
rm -rf out
mkdir -p out/compiled out/generated out/classes out/dex
"$BUILD_TOOLS/aapt2" compile --dir res -o out/compiled/resources.zip
"$BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml --java out/generated -A assets -o out/compiled/base.apk out/compiled/resources.zip
mapfile -t sources < <(find out/generated src -name '*.java')
java -jar "$ECJ_JAR" -8 -nowarn -proc:none -classpath "$ANDROID_JAR" -d out/classes "${sources[@]}"
mapfile -t classes < <(find out/classes -name '*.class')
"$BUILD_TOOLS/d8" --min-api 24 --lib "$ANDROID_JAR" --output out/dex "${classes[@]}"
python3 - <<'PY'
from zipfile import ZipFile, ZIP_STORED
from pathlib import Path
with ZipFile('out/compiled/base.apk','a',compression=ZIP_STORED) as apk:
    for dex in Path('out/dex').glob('*.dex'):
        apk.write(dex,dex.name)
PY
"$BUILD_TOOLS/zipalign" -f -P 16 4 out/compiled/base.apk out/compiled/aligned.apk
"$BUILD_TOOLS/apksigner" sign --ks "$SIGNING_KEY" --ks-pass env:SIGNING_PASSWORD --key-pass env:SIGNING_PASSWORD --ks-key-alias budget-planner --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out 'out/Budget Planner.apk' out/compiled/aligned.apk
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs 'out/Budget Planner.apk'
"$BUILD_TOOLS/zipalign" -c -P 16 4 'out/Budget Planner.apk'
