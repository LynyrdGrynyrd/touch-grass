#!/usr/bin/env bash
# Exercise the update policy using synthetic command output, without APKs or credentials.
set -euo pipefail
base=$(cd "$(dirname "$0")" && pwd)
dir=$(mktemp -d)
trap 'rm -rf -- "$dir"' EXIT
export ANDROID_HOME="$dir"
tools="$dir/build-tools/35.0.0"
mkdir -p "$tools"
cp "$base/check-update.sh" "$dir/"
printf '#!/bin/sh\nexit 0\n' > "$dir/check-release.sh"
cat > "$tools/aapt" <<'MOCK'
#!/usr/bin/env bash
version=31
name=org.touchgrass.nfcguard
case "$3" in
    candidate) version=32 ;;
    older) version=29 ;;
    wrong) name=com.example.other ;;
    debug) echo application-debuggable ;;
esac
echo "package: name='$name' versionCode='$version' versionName='Fixture'"
MOCK
cat > "$tools/apksigner" <<'MOCK'
#!/usr/bin/env bash
case "$3" in
    unsigned) exit 1 ;;
    testkey) echo 'Signer #1 certificate DN: CN=Android Debug, O=Android, C=US' ;;
    extra) printf 'Signer #2 certificate SHA-256 digest: %064d\n' 3 ;;
esac
printf 'Signer #1 certificate SHA-256 digest: %064d\n' "$([[ "$3" == different ]] && echo 2 || echo 1)"
MOCK
chmod +x "$dir/check-release.sh" "$tools/"*
"$dir/check-update.sh" previous candidate
for previous in candidate debug wrong unsigned extra testkey different; do
    if "$dir/check-update.sh" "$previous" candidate >/dev/null 2>&1; then
        echo "Unexpected acceptance of $previous" >&2
        exit 1
    fi
done
if "$dir/check-update.sh" previous older >/dev/null 2>&1; then exit 1; fi
echo 'Signed update policy fixtures passed.'
