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

# adb keeps its identity key in $HOME/.android, and $HOME is on the container's
# ephemeral overlay while $DEVKIT is on the host disk. Without this every new
# container is an unpaired stranger and the phone needs a fresh pairing code.
export ANDROID_STATE="$DEVKIT/android"
mkdir -p "$ANDROID_STATE"
if [[ -d $HOME/.android && ! -L $HOME/.android ]]; then
  cp -a "$HOME/.android/adbkey" "$ANDROID_STATE/" 2>/dev/null || true
  cp -a "$HOME/.android/adbkey.pub" "$ANDROID_STATE/" 2>/dev/null || true
  rm -rf "$HOME/.android"
fi
[[ -e $HOME/.android ]] || ln -s "$ANDROID_STATE" "$HOME/.android"

export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$DEVKIT/gradle/current/bin:$PATH"
