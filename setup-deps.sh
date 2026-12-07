#!/bin/bash
# Fetch the prebuilt FreeRDP/native dependencies and apply the local fixes needed
# to build with AGP 9.x and the current Java sources. Safe to re-run.
# Run from Git Bash:  ./setup-deps.sh
set -euo pipefail
cd "$(dirname "$0")"

./download-prebuilt-dependencies.sh

FREERDP=remoteClientLib/jni/libs/deps/FreeRDP
CORE_GRADLE=$FREERDP/client/Android/Studio/freeRDPCore/build.gradle
PATCH19=../../19_freerdp_add_glyph_cache_to_bookmark.patch   # relative to $FREERDP

# 1. AGP 9 rejects proguard-android.txt (it contains -dontoptimize)
sed -i "s|getDefaultProguardFile('proguard-android.txt')|getDefaultProguardFile('proguard-android-optimize.txt')|" "$CORE_GRADLE"
echo "[ok] freeRDPCore proguard default file -> proguard-android-optimize.txt"

# 2. The prebuilt FreeRDP Java sources predate patch 19 (PerformanceFlags.setGlyphCache),
#    which RdpCommunicator.java calls.
if (cd "$FREERDP" && patch -p1 -R --dry-run -s -f < "$PATCH19" >/dev/null 2>&1); then
  echo "[ok] patch 19 already applied"
else
  (cd "$FREERDP" && patch -p1 -s --no-backup-if-mismatch < "$PATCH19")
  echo "[ok] applied patch 19 (glyph cache in BookmarkBase)"
fi

echo "Done. Now Sync Project with Gradle Files in Android Studio."
