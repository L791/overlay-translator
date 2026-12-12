#!/usr/bin/env bash
# Run from the repository root. Exit before publishing if any channel invariant changes.
set -euo pipefail
apk=${1:?APK path required}
tag=${2:?Expected tag required}
tools="${ANDROID_HOME:?Android SDK required}/build-tools/35.0.0"
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+-thai\.[0-9]+$ ]] || exit 1
version=${tag#v}
badging=$("$tools/aapt" dump badging "$apk")
package=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")
code=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")
name=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<<"$badging")
[[ "$package" == com.gameocr.app.thai.stable && "$name" == "$version" && "$code" =~ ^[0-9]+$ ]] || {
    echo "Unexpected package or version" >&2; exit 1;
}
if grep -q '^application-debuggable' <<<"$badging"; then echo "Debuggable APK" >&2; exit 1; fi
grep -qx "native-code: 'arm64-v8a'" <<<"$badging"
signature=$("$tools/apksigner" verify --verbose --print-certs "$apk")
cert=$(sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p' <<<"$signature")
[[ "$cert" == "$(cat tools/thai-update-cert.sha256)" ]] || { echo "Incorrect certificate" >&2; exit 1; }
"$tools/zipalign" -c 4 "$apk"
# .7 was delivered directly before tags were introduced. CI checks out all prior tags.
floor=28
while IFS= read -r previous; do
    [[ "$previous" == "$tag" ]] && continue
    prev=$(git show "$previous:app/build.gradle.kts" | sed -n 's/^[[:space:]]*versionCode = \([0-9]*\)$/\1/p')
    [[ "$prev" =~ ^[0-9]+$ ]] || exit 1
    if (( prev > floor )); then floor=$prev; fi
done < <(git tag --list 'v*-thai.*')
(( code > floor )) || { echo "versionCode must exceed $floor" >&2; exit 1; }
printf '%s %s (%s)\n%s\n' "$package" "$name" "$code" "$cert"
sha256sum "$apk"
