#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build/upgrade48
baseline="$RUNNER_TEMP/mist47-baseline"
git worktree add --detach "$baseline" ac9eb8c89cceb0c75c8a048f660f34361dbcfd8a
cp app/src/androidTest/java/cn/mist/reader/OwnershipUpgrade48DeviceTest.kt "$baseline/app/src/androidTest/java/cn/mist/reader/"
(
  cd "$baseline"
  chmod +x gradlew
  ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
)
adb install -r "$baseline/app/build/outputs/apk/debug/app-debug.apk"
adb install -r "$baseline/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
runner=cn.mist.reader.next.preview.test/androidx.test.runner.AndroidJUnitRunner
class=cn.mist.reader.OwnershipUpgrade48DeviceTest
adb shell am instrument -w -e class "$class#seed47" -e ownershipMigrationSeed true "$runner" | tee app/build/upgrade48/seed47.txt
grep -q 'OK (1 test)' app/build/upgrade48/seed47.txt
adb shell am force-stop cn.mist.reader.next.preview
chmod +x gradlew
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
# Same runner's debug signing key; replacing without uninstalling is required.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class "$class#verify48" -e ownershipMigrationVerify true "$runner" | tee app/build/upgrade48/verify48.txt
grep -q 'OK (1 test)' app/build/upgrade48/verify48.txt
