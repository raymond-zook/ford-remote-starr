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
~/workspace/toolchain/gradle-8.9/bin/gradle --no-daemon --offline --max-workers=1 -Dkotlin.compiler.execution.strategy=in-process :app:assembleRelease :wear:assembleRelease
cp app/build/outputs/apk/release/app-release.apk ~/workspace/your_files/v${VER}carremote.apk
cp wear/build/outputs/apk/release/wear-release.apk ~/workspace/your_files/v${VER}carremote-wear.apk
AAPT2=$ANDROID_HOME/build-tools/35.0.0/aapt2
$AAPT2 dump badging ~/workspace/your_files/v${VER}carremote.apk | head -1
$AAPT2 dump badging ~/workspace/your_files/v${VER}carremote-wear.apk | head -1
ls -l ~/workspace/your_files/v${VER}carremote.apk ~/workspace/your_files/v${VER}carremote-wear.apk
echo BUILD_OK
