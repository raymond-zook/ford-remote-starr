#!/bin/bash
# Stable build entry point: identical command line every run so a single
# "allow always" approval covers all future builds.
# APK names derive from versionName in app/build.gradle.kts, so version
# bumps never change this command.
set -e
cd "$(dirname "$0")"
export JAVA_HOME=~/workspace/toolchain/jdk-17.0.21.1+2
export ANDROID_HOME=~/workspace/toolchain/android-sdk
export GRADLE_USER_HOME=~/workspace/toolchain/.gradle
export GRADLE_OPTS="-Xmx1400m"
VER=$(grep -o 'versionName = "[^"]*"' app/build.gradle.kts | head -1 | cut -d'"' -f2)
# Binary art assets are committed base64-encoded (art/base64/) so the repo
# stays text-only; decode any that are missing (fresh checkout).
for b in art/base64/*.b64; do
  [ -e "$b" ] || continue
  rel=$(basename "$b" .b64 | sed 's|__|/|g')
  if [ ! -f "$rel" ]; then mkdir -p "$(dirname "$rel")"; base64 -d "$b" > "$rel"; echo "decoded $rel"; fi
done
# Raymond's shortcut silhouette art: if the source image is present,
# (re)generate the transparent shortcut icons + their base64 copies.
if [ -f ~/workspace/user/files/10308_6_huc2.jpg ]; then
  cp ~/workspace/user/files/10308_6_huc2.jpg art/shortcut-source.jpg
fi
if [ -f ~/workspace/user/files/car-silhouettes_7_ajo3.zip ]; then
  cp ~/workspace/user/files/car-silhouettes_7_ajo3.zip art/car-silhouettes.zip
fi
if [ -f art/shortcut-source.jpg ] || [ -f art/car-silhouettes.zip ]; then
  python3 art/process_shortcuts.py
fi
# --no-daemon + in-process Kotlin (also in gradle.properties): daemons
# listen on random localhost ports -> approval-card spam every build.
# NB: -P (project property), not -D — -D never reached the Kotlin plugin.
~/workspace/toolchain/gradle-8.9/bin/gradle --no-daemon --offline --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.daemon=false :app:assembleRelease :wear:assembleRelease
cp app/build/outputs/apk/release/app-release.apk ~/workspace/your_files/v${VER}carremote.apk
cp wear/build/outputs/apk/release/wear-release.apk ~/workspace/your_files/v${VER}carremote-wear.apk
AAPT2=$ANDROID_HOME/build-tools/35.0.0/aapt2
$AAPT2 dump badging ~/workspace/your_files/v${VER}carremote.apk | head -1
$AAPT2 dump badging ~/workspace/your_files/v${VER}carremote-wear.apk | head -1
ls -l ~/workspace/your_files/v${VER}carremote.apk ~/workspace/your_files/v${VER}carremote-wear.apk
echo BUILD_OK
