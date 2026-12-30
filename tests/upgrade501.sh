#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in
  49) revision=ae411d6b1f2d109f9bb81ead2d50f81f075c93a9; old_code=22; old_name=4.9.0-preview ;;
  50) revision=667ddc3cacf0332832a920bf65d1ddfe57445379; old_code=23; old_name=5.0.0 ;;
  501) revision=43d243c208a74114e5784797a66fc6fe6248718b; old_code=24; old_name=5.0.1 ;;
  *) echo 'usage: upgrade501.sh 49|50|501' >&2; exit 2 ;;
esac
from="$1"
reports="app/build/upgrade501-$from"
mkdir -p "$reports"
baseline="$RUNNER_TEMP/mist${from}-stable-baseline"
git worktree add --detach "$baseline" "$revision"
cp app/src/androidTest/java/cn/mist/reader/PreserveStable501DeviceTest.kt "$baseline/app/src/androidTest/java/cn/mist/reader/"
old_gradle_backup="$RUNNER_TEMP/mist${from}-old-build.gradle"
current_gradle_backup="$RUNNER_TEMP/mist501-app.build.gradle"
cp "$baseline/app/build.gradle" "$old_gradle_backup"
cp app/build.gradle "$current_gradle_backup"
finish() {
  status=$?
  if [ "$status" -ne 0 ]; then
    adb logcat -b crash -d -v threadtime > "$reports/failure-crash.txt" 2>&1 || true
    adb logcat -d -v threadtime -t 3500 > "$reports/failure-logcat.txt" 2>&1 || true
    cat "$reports/failure-crash.txt" || true
  fi
  cp "$current_gradle_backup" app/build.gradle
  cp "$old_gradle_backup" "$baseline/app/build.gradle"
  exit "$status"
}
trap finish EXIT
pkg=cn.mist.reader.next.preview.stable
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
class=cn.mist.reader.PreserveStable501DeviceTest
# A dedicated Google APIs CI emulator provides root for read-only private
# fixture verification after installing the actual production-minified build.
# Never run this on a person's phone. No maintainer key is placed in CI.
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
adb root
adb wait-for-device
test "$(adb shell id -u | tr -d '\r')" = 0
test -z "$(adb shell pm list packages "$pkg" | tr -d '\r')"
configure_test() {
  sed -i '/^android {$/a\    testBuildType "preview"' "$1"
  sed -i '/^[[:space:]]*initWith release[[:space:]]*$/a\            minifyEnabled false\n            shrinkResources false\n            debuggable true' "$1"
}
configure_test "$baseline/app/build.gradle"
configure_test app/build.gradle
(
  cd "$baseline"
  chmod +x gradlew
  ./gradlew --no-daemon :app:assemblePreview :app:assemblePreviewAndroidTest
)
adb install -r "$baseline/app/build/outputs/apk/preview/app-preview.apk"
adb install -r "$baseline/app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk"
adb shell pm list instrumentation | tee "$reports/instrumentation.txt"
adb logcat -c || true
adb shell am instrument -w -e class "$class#seedBaseline" -e migration501Seed "$from" "$runner" | tee "$reports/seed.txt"
grep -q 'OK (1 test)' "$reports/seed.txt"
adb shell am force-stop "$pkg"

launch_minified() {
  local stage="$1" code="$2" name="$3"
  adb logcat -c || true
  adb shell am start -W -n "$pkg/cn.mist.reader.IconDawn" | tee "$reports/$stage-launch.txt"
  grep -q 'Status: ok' "$reports/$stage-launch.txt"
  sleep 8
  adb shell pidof "$pkg" | tee "$reports/$stage-pid.txt"
  grep -Eq '[0-9]+' "$reports/$stage-pid.txt"
  adb shell dumpsys package "$pkg" | grep -E 'versionCode=|versionName=' | tee "$reports/$stage-version.txt"
  grep -q "versionCode=$code " "$reports/$stage-version.txt"
  grep -Fq "versionName=$name" "$reports/$stage-version.txt"
}
# The previous baseline itself is production-minified before replacement.
# Both APKs use the runner signing certificate; exact real signer verified
# locally before publication, and actual maintainer APK upgrade tested on phone.
cp "$old_gradle_backup" "$baseline/app/build.gradle"
(cd "$baseline"; ./gradlew --no-daemon :app:assemblePreview)
adb install -r "$baseline/app/build/outputs/apk/preview/app-preview.apk" | tee "$reports/baseline-minified-install.txt"
launch_minified baseline-minified "$old_code" "$old_name"
adb shell am force-stop "$pkg"
python tests/verify_upgrade501_data.py "$reports/minified-fixture.json" --export-fixture "$reports/signed-fixture" | tee "$reports/baseline-data.txt"

# Build the instrumentable target once; retain it separately for post-minified
# model-level verification. Never replace the publication artifact with it.
chmod +x gradlew
./gradlew --no-daemon :app:assemblePreview :app:assemblePreviewAndroidTest
cp app/build/outputs/apk/preview/app-preview.apk "$RUNNER_TEMP/target-instrumentable.apk"
cp app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk "$RUNNER_TEMP/target-instrumentation.apk"
cp "$current_gradle_backup" app/build.gradle
./gradlew --no-daemon :app:assemblePreview

# This is a direct upgrade from the old minified package to the real minified
# 5.0.2 build, NOT a launch after first migrating the testable variant.
adb install -r app/build/outputs/apk/preview/app-preview.apk | tee "$reports/minified-install.txt"
launch_minified minified 25 5.0.2
adb shell am force-stop "$pkg"
python tests/verify_upgrade501_data.py "$reports/minified-fixture.json" --compare | tee "$reports/minified-data.txt"

# Reopen the resulting data through app APIs with runner-signed non-minified
# instrumentation. There has been no uninstall, reseed or data reset.
adb install -r "$RUNNER_TEMP/target-instrumentable.apk"
adb install -r "$RUNNER_TEMP/target-instrumentation.apk"
adb logcat -c || true
adb shell am instrument -w -e class "$class#verify501" -e migration501Verify true "$runner" | tee "$reports/verify.txt"
grep -q 'OK (1 test)' "$reports/verify.txt"
if [ "$from" = 50 ]; then
  adb shell am instrument -w -e class cn.mist.reader.ReleaseUpdate50DeviceTest "$runner" | tee "$reports/updater.txt"
  grep -q 'OK (2 tests)' "$reports/updater.txt"
fi
# Leave the actual minified application installed; verify final launcher.
adb shell am force-stop "$pkg"
adb install -r app/build/outputs/apk/preview/app-preview.apk | tee "$reports/final-minified-install.txt"
launch_minified final-minified 25 5.0.2
if [ "$from" = 501 ]; then
    mkdir -p "$reports/showcase"
    adb exec-out screencap -p > "$reports/showcase/01-home.png"
fi
