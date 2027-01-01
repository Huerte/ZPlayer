#!/bin/bash
# Builds, installs and runs the on-phone tests. Usage: scripts/phone-test.sh <ip:port> [Class#method,...]
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/.." || exit 1
D="adb -s $1"; WHAT=${2:-app.myplayer.PlaybackTest}
./gradlew -q -PnoShrink :app:assembleRelease :app:assembleReleaseAndroidTest 2>&1 | grep -E '^e: |error:|FAILED|went wrong' && exit 1
$D install -r app/build/outputs/apk/release/app-release.apk | tail -1
$D install -r app/build/outputs/apk/androidTest/release/app-release-androidTest.apk | tail -1
$D logcat -c
$D shell am instrument -w -r -e class "$WHAT" app.myplayer.test/androidx.test.runner.AndroidJUnitRunner > build/phone-test.txt 2>&1
awk '/STATUS: test=/{sub(/.*test=/,"");t=$0} /STATUS_CODE: 0/{print "PASS " t} /STATUS: stack=/{sub(/.*stack=/,"");print "FAIL " t ": " $0} /^OK|Tests run|crashed/{print}' build/phone-test.txt
$D logcat -d -v raw -s PlaybackTest:I | grep -v '^---'
$D logcat -d -b crash | grep -m1 -A12 'FATAL\|Fatal signal' | cut -c1-200
