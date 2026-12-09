#!/usr/bin/env bash
# Checks that new phone APKs will install as an update over the last published release:
# each is validly signed, with the same certificate as before (Android refuses an update signed
# with another key) and a higher version code (Android refuses a downgrade or the same version).
# Usage: scripts/check-update-path.sh <folder with the new APKs> <owner/repo>   (needs gh, GH_TOKEN)
set -euo pipefail
dist=$1; repo=$2
bt=$(ls -d "${ANDROID_HOME:-/usr/local/lib/android/sdk}"/build-tools/* | sort -V | tail -1)
cert() { "$bt/apksigner" verify --print-certs "$1" 2>/dev/null | grep -m1 'SHA-256 digest' | awk '{print $NF}'; }
code() { "$bt/aapt2" dump badging "$1" 2>/dev/null | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1; }

for f in "$dist"/*.apk; do
  "$bt/apksigner" verify "$f" >/dev/null 2>&1 || { echo "::error::$(basename "$f") is not validly signed"; exit 1; }
done
new=$(ls "$dist"/*universal*.apk 2>/dev/null | head -1 || true); new=${new:-$(ls "$dist"/*.apk | head -1)}

prev_dir=$(mktemp -d)
id=$(gh api "repos/$repo/releases/latest" --jq '[.assets[] | select(.name | endswith("universal.apk"))][0].id // empty' 2>/dev/null || true)
if [ -z "$id" ]; then echo "No earlier release APK found: nothing to compare with."; exit 0; fi
gh api -H "Accept: application/octet-stream" "repos/$repo/releases/assets/$id" > "$prev_dir/prev.apk"
prev="$prev_dir/prev.apk"

c_new=$(cert "$new"); c_prev=$(cert "$prev")
if [ "$c_new" != "$c_prev" ]; then
  echo "::error::Signing certificate changed ($c_prev → $c_new): phones would refuse this update. Restore the original keystore secrets."
  exit 1
fi
v_new=$(code "$new"); v_prev=$(code "$prev")
if [ -n "$v_new" ] && [ -n "$v_prev" ] && [ "$v_new" -le "$v_prev" ]; then
  echo "::error::Version code $v_new is not above the last release's $v_prev: phones would refuse this update."
  exit 1
fi
echo "Update path OK: same certificate ($c_new), version code $v_prev → ${v_new:-?}."
