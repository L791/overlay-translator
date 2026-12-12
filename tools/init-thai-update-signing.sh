#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ $# -ne 1 ]]; then
    printf 'Usage: %s NEW_PRIVATE_DIRECTORY_OUTSIDE_REPOSITORY\n' "$0" >&2
    exit 2
fi

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
parent=$(cd -- "$(dirname -- "$1")" && pwd -P)
name=$(basename -- "$1")
if [[ "$name" == . || "$name" == .. || "$parent/" == "$repo/"* ]]; then
    printf '%s\n' 'Choose a directory outside the repository for the private signing files.' >&2
    exit 2
fi

pin="$repo/tools/thai-update-cert.sha256"
if [[ -e "$pin" ]]; then
    printf '%s\n' 'The update certificate is already pinned. Restore the original private signing files.' >&2
    exit 1
fi

directory="$parent/$name"
mkdir -- "$directory"
openssl rand -hex 32 > "$directory/password"
keytool -genkeypair -keyalg RSA -keysize 3072 -validity 14610 \
    -storetype PKCS12 -keystore "$directory/thai-updates.p12" -storepass:file "$directory/password" \
    -alias thai-updates -dname 'CN=Screen Translator Thai Updates' >/dev/null 2>&1
fingerprint=$(keytool -exportcert -storetype PKCS12 -keystore "$directory/thai-updates.p12" \
    -storepass:file "$directory/password" -alias thai-updates | sha256sum)
# noclobber also protects the first pinned certificate if two provisioning runs overlap.
(set -o noclobber; printf '%s\n' "${fingerprint%% *}" > "$pin")
chmod 644 -- "$pin"
printf '%s\n' 'Thai update certificate pinned. Keep the private signing directory in an access-controlled backup.'
