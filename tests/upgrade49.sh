#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build/upgrade49
baseline="$RUNNER_TEMP/mist48-baseline"
git worktree add --detach "$baseline" c7a4627ea9ee5205a43a0c9d3df0f72df97c05d9
cp app/src/androidTest/java/cn/mist/reader/PreservePreview49DeviceTest.kt "$baseline/app/src/androidTest/java/cn/mist/reader/"
(
  cd "$baseline"
  chmod +x gradlew
  ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
)
adb install -r "$baseline/app/build/outputs/apk/debug/app-debug.apk"
adb install -r "$baseline/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
runner=cn.mist.reader.next.preview.test/androidx.test.runner.AndroidJUnitRunner
class=cn.mist.reader.PreservePreview49DeviceTest
adb shell am instrument -w -e class "$class#seed48" -e migration49Seed true "$runner" | tee app/build/upgrade49/seed48.txt
grep -q 'OK (1 test)' app/build/upgrade49/seed48.txt
adb shell am force-stop cn.mist.reader.next.preview
chmod +x gradlew
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
# Same runner's debug signing key; replacing without uninstalling is required.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class "$class#verify49" -e migration49Verify true "$runner" | tee app/build/upgrade49/verify49.txt
grep -q 'OK (1 test)' app/build/upgrade49/verify49.txt
