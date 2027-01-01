#!/usr/bin/env bash
# sign.sh <in.apk> <out.apk> <keystore> <password file>
# Signs with the private key, and carries a proof that it follows the public preview key. Previews can
# then be updated without uninstalling them, while nothing signed with the preview key alone can
# replace a release.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
tool=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
old=(--ks "$here/app/preview.keystore" --ks-pass pass:tsuzuru --ks-key-alias preview)
alias=$(keytool -list -keystore "$3" -storepass:file "$4" | grep -m1 PrivateKeyEntry | cut -d, -f1)
new=(--ks "$3" --ks-pass "file:$4" --ks-key-alias "$alias")
"$tool" rotate --out "$tmp/lineage" --old-signer "${old[@]}" --set-installed-data true --set-shared-uid false --set-permission false --set-rollback false --set-auth false --new-signer "${new[@]}"
"$tool" sign --lineage "$tmp/lineage" --rotation-min-sdk-version 28 --v4-signing-enabled false "${old[@]}" --next-signer "${new[@]}" --out "$2" "$1"
"$tool" verify --min-sdk-version 30 --print-certs "$2"
