#!/usr/bin/env bash
set -euo pipefail
reports=app/build/upgrade50
mkdir -p "$reports"
baseline="$RUNNER_TEMP/mist49-stable-baseline"
git worktree add --detach "$baseline" ae411d6b1f2d109f9bb81ead2d50f81f075c93a9
cp app/src/androidTest/java/cn/mist/reader/PreserveStable50DeviceTest.kt "$baseline/app/src/androidTest/java/cn/mist/reader/"
current_gradle_backup="$RUNNER_TEMP/mist50-app.build.gradle"
cp app/build.gradle "$current_gradle_backup"
finish() {
  status=$?
  if [ "$status" -ne 0 ]; then
    adb logcat -b crash -d -v threadtime > "$reports/failure-crash.txt" 2>&1 || true
    adb logcat -d -v threadtime -t 3500 > "$reports/failure-logcat.txt" 2>&1 || true
    cat "$reports/failure-crash.txt" || true
  fi
  cp "$current_gradle_backup" app/build.gradle
  exit "$status"
}
trap finish EXIT
# Use the stable package (not the separate .preview debug ID), old and new actual
# app sources, same runner signing certificate, and true package replacement.
# For instrumentation only, disable R8/resource shrink and enable debuggable.
# A minified instrumentation APK crashed before the old seed test began.
# Restore production configuration and explicitly replace/launch the minified
# 5.0 app after passing the instrumented migration.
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
pkg=cn.mist.reader.next.preview.stable
adb install -r "$baseline/app/build/outputs/apk/preview/app-preview.apk"
adb install -r "$baseline/app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk"
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
class=cn.mist.reader.PreserveStable50DeviceTest
adb shell pm list instrumentation | tee "$reports/instrumentation.txt"
adb logcat -c || true
adb shell am instrument -w -e class "$class#seed49" -e migration50Seed true "$runner" | tee "$reports/seed49.txt"
grep -q 'OK (1 test)' "$reports/seed49.txt"
adb shell am force-stop "$pkg"
chmod +x gradlew
./gradlew --no-daemon :app:assemblePreview :app:assemblePreviewAndroidTest
# Both artifacts have the runner's signing key, NOT the maintainer's private key.
# A signature-checked in-place package replacement is mandatory.
adb install -r app/build/outputs/apk/preview/app-preview.apk
adb install -r app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk
adb logcat -c || true
adb shell am instrument -w -e class "$class#verify50" -e migration50Verify true "$runner" | tee "$reports/verify50.txt"
grep -q 'OK (1 test)' "$reports/verify50.txt"
adb shell am instrument -w -e class cn.mist.reader.ReleaseUpdate50DeviceTest "$runner" | tee "$reports/updater50.txt"
grep -q 'OK (2 tests)' "$reports/updater50.txt"
# Actual production-configured minified stable APK must still replace the
# instrumented APK without uninstall, then launch selected legacy icon.
cp "$current_gradle_backup" app/build.gradle
./gradlew --no-daemon :app:assemblePreview
adb shell am force-stop "$pkg"
adb install -r app/build/outputs/apk/preview/app-preview.apk | tee "$reports/minified-install.txt"
adb logcat -c || true
adb shell am start -W -n "$pkg/cn.mist.reader.IconDawn" | tee "$reports/minified-launch.txt"
grep -q 'Status: ok' "$reports/minified-launch.txt"
sleep 5
adb shell pidof "$pkg" | tee "$reports/minified-pid.txt"
test -s "$reports/minified-pid.txt"
adb shell dumpsys package "$pkg" | grep -E 'versionCode=|versionName=' | tee "$reports/minified-version.txt"
grep -q 'versionCode=23' "$reports/minified-version.txt"
grep -q 'versionName=5.0.0' "$reports/minified-version.txt"
