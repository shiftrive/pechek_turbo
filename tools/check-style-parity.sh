#!/usr/bin/env bash
# Run on a disposable Android emulator using the same SDK and signing key for both builds.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select a clean test emulator using ANDROID_SERIAL}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo 'Expected a test emulator' >&2; exit 1; }
id=pechek.turbo.preview
if adb shell pm path "$id" | grep -q package:; then
    echo "Use a fresh emulator without $id. Existing installs are left alone." >&2
    exit 1
fi
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
baseline=a80d163968487b832983d11a1f6473a1315cccff
git archive "$baseline" | tar -x -C "$scratch"
testfile=app/src/androidTest/java/pechek/turbo/printer/StyleParityTest.kt
# Only the package names change between engines. The input matrix is identical.
sed -e '/^import pechek.core.renderPrintPhoto$/d' -e '/^import pechek.core.settings.StyleSettings$/d' \
    -e 's/^import pechek\.core\./import pechek.turbo./' "$testfile" > "$scratch/$testfile"

measure() (
    cd "$1"
    ./gradlew -PsideBySide :app:assembleDebug :app:assembleDebugAndroidTest
    adb install -r -t app/build/outputs/apk/debug/app-debug.apk
    adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb shell run-as "$id" rm -f cache/style-parity.txt
    adb shell am instrument -w -e class pechek.turbo.printer.StyleParityTest \
        "$id.test/androidx.test.runner.AndroidJUnitRunner" | tee "$scratch/$2.log"
    grep -q 'OK (1 test)' "$scratch/$2.log"
    adb exec-out run-as "$id" cat cache/style-parity.txt > "$scratch/$2"
    [[ $(wc -l < "$scratch/$2") -eq 108 ]]
)
measure "$scratch" old
measure "$PWD" new
diff -u "$scratch/old" "$scratch/new"
echo 'Matched 108 preview, sample and ticket rasters.'
