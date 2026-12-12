#!/usr/bin/env bash
# Install the Android toolchain into $DEVKIT. Idempotent: fetches only what is
# missing or mismatched against dev/toolchain.env.
#
#   dev/bootstrap.sh              install what is missing
#   dev/bootstrap.sh --force      re-download everything
#
# dev/doctor.sh reports what is installed.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=dev/env.sh
. "$HERE/env.sh"
# shellcheck source=dev/toolchain.env
. "$HERE/toolchain.env"

MODE=install
for arg in "$@"; do
  case "$arg" in
    --force) MODE=force ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

say() { printf '\n=== %s\n' "$*"; }
run() { printf '+ %s\n' "$*"; "$@"; }

mkdir -p "$DEVKIT"
CACHE="$DEVKIT/.cache"
mkdir -p "$CACHE"

fetch() { # fetch <url> <outfile>
  local url=$1 out=$2
  [[ -s $out ]] && { echo "cached $(basename "$out")"; return; }
  run curl -fL --retry 3 --retry-delay 2 -o "$out.part" "$url"
  mv "$out.part" "$out"
}

# bsdtar rather than unzip, which this container lacks. It restores the exec bits
# recorded in the zip, which Gradle and adb need.
unpack() { # unpack <archive> <destdir>
  local archive=$1 dest=$2
  rm -rf "$dest"
  mkdir -p "$dest"
  run bsdtar -xf "$archive" -C "$dest"
}


# --- JDK --------------------------------------------------------------------
# Compare feature versions, not merely "is java there".
installed_major() {
  [[ -x $JAVA_HOME/bin/java ]] || return 0
  "$JAVA_HOME/bin/java" -version 2>&1 | head -1 |
    grep -oE '"[0-9]+|version [0-9]+' | grep -oE '[0-9]+' | head -1
}

say "JDK $JDK_MAJOR"
if [[ $MODE == force || ! -x $JAVA_HOME/bin/java || $(installed_major) != "$JDK_MAJOR" ]]; then
  tmp="$CACHE/jdk-$JDK_MAJOR"
  rm -rf "$tmp"; mkdir -p "$tmp"
  fetch "https://api.adoptium.net/v3/binary/latest/$JDK_MAJOR/ga/linux/x64/jdk/hotspot/normal/eclipse" \
        "$CACHE/adoptium-jdk-$JDK_MAJOR.tar.gz"
  run bsdtar -xf "$CACHE/adoptium-jdk-$JDK_MAJOR.tar.gz" -C "$tmp"
  extracted="$(find "$tmp" -mindepth 1 -maxdepth 1 -type d)"
  rm -rf "$JAVA_HOME"
  run mv "$extracted" "$JAVA_HOME"
  rm -rf "$tmp"
fi
run "$JAVA_HOME/bin/java" -version

# --- Gradle -----------------------------------------------------------------
# current/ is a symlink, so its target is the installed version.
say "Gradle $GRADLE_VERSION"
if [[ $MODE == force || ! -x "$DEVKIT/gradle/current/bin/gradle" ||
      $(readlink "$DEVKIT/gradle/current" 2>/dev/null) != "versions/gradle-$GRADLE_VERSION" ]]; then
  fetch "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" \
        "$CACHE/gradle-$GRADLE_VERSION-bin.zip"
  unpack "$CACHE/gradle-$GRADLE_VERSION-bin.zip" "$DEVKIT/gradle/versions"
  # -sfn replaces an existing link; plain -s fails with "File exists".
  run ln -sfn "versions/gradle-$GRADLE_VERSION" "$DEVKIT/gradle/current"
  find "$DEVKIT/gradle/versions" -mindepth 1 -maxdepth 1 -type d \
    ! -name "gradle-$GRADLE_VERSION" -exec rm -rf {} +
fi
run "$DEVKIT/gradle/current/bin/gradle" --version

# --- Android SDK ------------------------------------------------------------
say "Android SDK"
mkdir -p "$ANDROID_HOME/cmdline-tools"
if [[ $MODE == force || ! -x $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager ]]; then
  fetch "https://dl.google.com/android/repository/$CMDLINE_TOOLS_ZIP" "$CACHE/$CMDLINE_TOOLS_ZIP"
  unpack "$CACHE/$CMDLINE_TOOLS_ZIP" "$CACHE/cmdline-tools"
  # The zip's directory is named "cmdline-tools"; the SDK wants latest/.
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  run mv "$CACHE/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
export JAVA_HOME
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

if ! ls "$ANDROID_HOME/licenses" >/dev/null 2>&1; then
  say "accepting SDK licenses"
  yes | "$SDKMANAGER" --licenses >/dev/null || true
fi

missing=()
for pkg in "${SDK_PACKAGES[@]}"; do
  # sdkmanager prints '/' where the install id has ';'.
  "$SDKMANAGER" --list_installed 2>/dev/null | grep -qxF "  ${pkg/;//}" || missing+=("$pkg")
done
if [[ ${#missing[@]} -gt 0 ]]; then
  say "installing ${missing[*]}"
  run "$SDKMANAGER" --install "${missing[@]}"
fi

say "installed"
"$SDKMANAGER" --list_installed 2>/dev/null

# --- OpenAPI Generator -------------------------------------------------------
# dev/openapi.sh runs this to regenerate the models in :feature-*.
say "OpenAPI Generator $OPENAPI_GENERATOR_VERSION"
OG="$DEVKIT/openapi-generator"
mkdir -p "$OG/versions"
og_jar="openapi-generator-cli-$OPENAPI_GENERATOR_VERSION.jar"
if [[ $MODE == force ]]; then rm -f "$OG/versions/$og_jar"; fi
if [[ ! -e "$OG/versions/$og_jar" ]]; then
  fetch "https://repo1.maven.org/maven2/org/openapitools/openapi-generator-cli/$OPENAPI_GENERATOR_VERSION/$og_jar" \
        "$OG/versions/$og_jar"
fi
# current.jar is a symlink, so its target is the installed version.
run ln -sfn "versions/$og_jar" "$OG/current.jar"
find "$OG/versions" -mindepth 1 -name '*.jar' ! -name "$og_jar" -delete
