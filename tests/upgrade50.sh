#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build/upgrade50
baseline="$RUNNER_TEMP/mist49-stable-baseline"
git worktree add --detach "$baseline" ae411d6b1f2d109f9bb81ead2d50f81f075c93a9
cp app/src/androidTest/java/cn/mist/reader/PreserveStable50DeviceTest.kt "$baseline/app/src/androidTest/java/cn/mist/reader/"
# CI-only override selects instrumentation for the exact stable APK flavor,
# not a different package. Keep checked-in Gradle files restored on exit.
current_gradle_backup="$RUNNER_TEMP/mist50-app.build.gradle"
cp app/build.gradle "$current_gradle_backup"
trap 'cp "$current_gradle_backup" app/build.gradle' EXIT
sed -i '/^android {$/a\    testBuildType "preview"' "$baseline/app/build.gradle"
sed -i '/^android {$/a\    testBuildType "preview"' app/build.gradle
(
  cd "$baseline"
  chmod +x gradlew
  ./gradlew --no-daemon :app:assemblePreview :app:assemblePreviewAndroidTest
)
adb install -r "$baseline/app/build/outputs/apk/preview/app-preview.apk"
adb install -r "$baseline/app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk"
runner=cn.mist.reader.next.preview.stable.test/androidx.test.runner.AndroidJUnitRunner
class=cn.mist.reader.PreserveStable50DeviceTest
adb shell am instrument -w -e class "$class#seed49" -e migration50Seed true "$runner" | tee app/build/upgrade50/seed49.txt
grep -q 'OK (1 test)' app/build/upgrade50/seed49.txt
adb shell am force-stop cn.mist.reader.next.preview.stable
chmod +x gradlew
./gradlew --no-daemon :app:assemblePreview :app:assemblePreviewAndroidTest
# Both artifacts have the runner's signing key, NOT the maintainer's private key.
# A signature-checked in-place package replacement is mandatory.
adb install -r app/build/outputs/apk/preview/app-preview.apk
adb install -r app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk
adb shell am instrument -w -e class "$class#verify50" -e migration50Verify true "$runner" | tee app/build/upgrade50/verify50.txt
grep -q 'OK (1 test)' app/build/upgrade50/verify50.txt
adb shell am instrument -w -e class cn.mist.reader.ReleaseUpdate50DeviceTest "$runner" | tee app/build/upgrade50/updater50.txt
grep -q 'OK (2 tests)' app/build/upgrade50/updater50.txt
