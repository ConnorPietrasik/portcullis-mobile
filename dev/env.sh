#!/usr/bin/env bash
# Toolchain locations. Sourced by the other dev/ scripts:
#
#   . dev/env.sh

# Third-party binaries live beside the repo, not in it.
export DEVKIT="${DEVKIT:-/dockerx/devkit}"

export JAVA_HOME="$DEVKIT/jdk"
export ANDROID_HOME="$DEVKIT/android-sdk"
export GRADLE_USER_HOME="$DEVKIT/gradle-home"
export ANDROID_SDK_ROOT="$ANDROID_HOME" # deprecated alias

export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$DEVKIT/gradle/current/bin:$PATH"
