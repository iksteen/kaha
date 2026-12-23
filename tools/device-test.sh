#!/bin/bash
# Runs the device tests, and starts the release build to see that it survives being minified.
#   tools/device-test.sh [APKS]
# APKS is where to find the three APKs, by default where Gradle leaves them. Needs exactly one device, or
# ANDROID_SERIAL. Both apps are uninstalled from it, with everything in them: use an emulator.
set -euo pipefail
cd "$(dirname "$0")/.."
apks=${1:-app/build/outputs/apk}
app=org.thegraveyard.kaha
sdk=${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' local.properties)}
apksigner=$(find "$sdk/build-tools" -name apksigner | sort -V | tail -1)
adb=$(command -v adb || echo "$sdk/platform-tools/adb")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

[[ $("$adb" get-serialno) == emulator-* ]] || { echo "Not an emulator. Nothing changed." >&2; exit 1; }
"$adb" shell 'pm path '$app.debug' && pm uninstall '$app.debug'; pm path '$app' && pm uninstall '$app'; true' > /dev/null
"$adb" install -r "$apks/debug/app-debug.apk" > /dev/null
"$adb" install -r -t "$apks/androidTest/debug/app-debug-androidTest.apk" > /dev/null
# `am instrument` reports failures in its output only.
"$adb" shell am instrument -w "$app.debug.test/androidx.test.runner.AndroidJUnitRunner" | tee "$work/tests"
grep -qE '^OK \([1-9][0-9]* tests?\)' "$work/tests"
"$adb" uninstall $app.debug > /dev/null

# Signed with a key for the occasion, as a device takes nothing unsigned.
openssl req -x509 -newkey rsa:2048 -nodes -subj /CN=test -days 1 -keyout "$work/key.pem" -out "$work/cert.pem" 2> /dev/null
openssl pkcs8 -topk8 -nocrypt -in "$work/key.pem" -outform DER -out "$work/key"
"$apksigner" sign --key "$work/key" --cert "$work/cert.pem" --v4-signing-enabled false \
    --out "$work/release.apk" "$apks/release/app-release-unsigned.apk"
"$adb" install -r "$work/release.apk" > /dev/null
"$adb" logcat -c
"$adb" shell am start -W -n $app/org.thegraveyard.kaha.MainActivity | tee "$work/start"
grep -q 'Status: ok' "$work/start"
sleep 5
if ! "$adb" shell pidof $app > /dev/null || "$adb" logcat -d -b crash | grep -F "$app"; then
    "$adb" logcat -d -b crash
    echo "The release build does not stay up." >&2
    exit 1
fi
"$adb" uninstall $app > /dev/null
echo "The release build starts."
