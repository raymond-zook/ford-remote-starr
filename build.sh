#!/bin/bash
# Stable build entry point: identical command line every run so a single
# "allow always" approval covers all future builds.
set -e
cd "$(dirname "$0")"
export JAVA_HOME=~/workspace/toolchain/jdk-17.0.21.1+2
export ANDROID_HOME=~/workspace/toolchain/android-sdk
export GRADLE_USER_HOME=~/workspace/toolchain/.gradle
export GRADLE_OPTS="-Xmx1400m"
~/workspace/toolchain/gradle-8.9/bin/gradle --no-daemon --offline --max-workers=1 -Dkotlin.compiler.execution.strategy=in-process :app:assembleRelease :wear:assembleRelease
cp app/build/outputs/apk/release/app-release.apk ~/workspace/your_files/v2.0carremote.apk
cp wear/build/outputs/apk/release/wear-release.apk ~/workspace/your_files/v2.0carremote-wear.apk
echo BUILD_OK
