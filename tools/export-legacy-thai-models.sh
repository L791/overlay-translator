#!/system/bin/sh
# Run on the phone as the authorized Android shell, for example through Shizuku rish.
set -u

destination=/sdcard/Download/ThaiScreenTranslator-Models
temporary=
trap 'if [ -n "$temporary" ]; then rm -f "$temporary"; fi' EXIT
trap 'exit 1' HUP INT TERM

mkdir -p "$destination" || exit 1
total=0
failed=0

for package in com.gameocr.app.thai.memory.debug com.gameocr.app.thai.debug; do
    if ! /system/bin/run-as "$package" /system/bin/true >/dev/null 2>&1; then
        continue
    fi
    paths=$(/system/bin/run-as "$package" /system/bin/find files/asr files/models/llm -type f 2>/dev/null)
    while IFS= read -r source; do
        case "$source" in
            ''|*[!a-zA-Z0-9_./-]*|*/../*|*/./*|*//*) continue ;;
        esac
        case "$source" in
            files/asr/*/*.onnx|files/asr/*/tokens.txt|files/asr/*/tokenizer.model|files/asr/*/spec.json|files/models/llm/*.gguf) ;;
            *) continue ;;
        esac
        size=$(/system/bin/run-as "$package" /system/bin/stat -c '%s' "$source" 2>/dev/null) || continue
        case "$size" in ''|*[!0-9]*|0) continue ;; esac
        target="$destination/$package/${source#files/}"
        if [ -e "$target" ]; then
            old_hash=$(/system/bin/run-as "$package" /system/bin/sha256sum "$source" 2>/dev/null) || old_hash=
            new_hash=$(sha256sum "$target" 2>/dev/null) || new_hash=
            if [ -n "$old_hash" ] && [ "${old_hash%% *}" = "${new_hash%% *}" ]; then
                total=$((total + 1))
                continue
            fi
            printf 'Skipped existing different file: %s\n' "$target" >&2
            failed=$((failed + 1))
            continue
        fi
        if ! mkdir -p "${target%/*}"; then
            failed=$((failed + 1))
            continue
        fi
        temporary=$(mktemp "$target.partial.XXXXXX") || exit 1
        printf 'Copying %s (%s bytes)\n' "${source##*/}" "$size"
        if /system/bin/run-as "$package" /system/bin/cat "$source" > "$temporary" &&
            [ "$(stat -c '%s' "$temporary")" = "$size" ] &&
            mv -n "$temporary" "$target" && [ ! -e "$temporary" ]; then
            total=$((total + 1))
        else
            printf 'Could not export: %s\n' "$source" >&2
            rm -f "$temporary"
            failed=$((failed + 1))
        fi
        temporary=
    done <<EOF
$paths
EOF
done

printf 'Exported or already present: %s file(s), failed or skipped: %s\n' "$total" "$failed"
printf '%s\n' "$destination"
if [ "$total" -eq 0 ]; then
    printf '%s\n' 'No model files found. Check that a prior Thai debug build is still installed and Android permits run-as.' >&2
    exit 1
fi
[ "$failed" -eq 0 ]
