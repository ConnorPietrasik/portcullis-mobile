#!/usr/bin/env bash
# The installed toolchain must match dev/toolchain.env, and the two files Gradle
# reads directly must agree with it. Exits non-zero on any failure.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=dev/env.sh
. "$HERE/env.sh"
# shellcheck source=dev/toolchain.env
. "$HERE/toolchain.env"

fails=0
ok() { printf 'ok   %s\n' "$*"; }
bad() { printf 'FAIL %s\n' "$*"; fails=$((fails + 1)); }
chk() { # chk <label> <actual> <expected>
  if [[ $2 == "$3" ]]; then ok "$1"; else bad "$1: got '$2', want '$3'"; fi
}

java_major() {
  [[ -x $JAVA_HOME/bin/java ]] || return 0
  "$JAVA_HOME/bin/java" -version 2>&1 | head -1 | grep -oE '[0-9]+' | head -1
}

catalog="$HERE/../gradle/libs.versions.toml"
catalog_get() { sed -n "s/^$1 = \"\([^\"]*\)\"/\1/p" "$catalog"; }

platform="${SDK_PLATFORM#*;}" # android-37.1
platform_major="${platform#android-}"
platform_major="${platform_major%%.*}"

chk "java feature version" "$(java_major)" "$JDK_MAJOR"
chk "gradle" "$("$DEVKIT/gradle/current/bin/gradle" --version 2>/dev/null | awk '/^Gradle /{print $2}')" "$GRADLE_VERSION"
chk "gradle-wrapper.properties" \
  "$(sed -n 's/^distributionUrl=.*gradle-\([0-9.]*\)-bin\.zip/\1/p' "$HERE/../gradle/wrapper/gradle-wrapper.properties")" \
  "$GRADLE_VERSION"

# sdkmanager prints '/' where the install id has ';'.
installed="$("$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --list_installed 2>/dev/null)"
for pkg in "${SDK_PACKAGES[@]}"; do
  if grep -qE "^[[:space:]]*${pkg/;//}[[:space:]]" <<<"$installed"; then
    ok "sdk ${pkg/;//}"
  else
    bad "sdk ${pkg/;//} missing — run dev/bootstrap.sh"
  fi
done

chk "catalog sdkMajor vs SDK_PLATFORM" "$(catalog_get sdkMajor)" "$platform_major"
chk "catalog buildTools vs SDK_BUILD_TOOLS" "$(catalog_get buildTools)" "${SDK_BUILD_TOOLS#build-tools;}"

og_link="$DEVKIT/openapi-generator/current.jar"
if [[ -e $og_link ]]; then
  chk "openapi-generator" "$(readlink "$og_link" | grep -oE '[0-9]+\.[0-9]+\.[0-9]+')" "$OPENAPI_GENERATOR_VERSION"
else
  bad "openapi-generator missing — run dev/bootstrap.sh"
fi
if [[ -d $ANDROID_HOME/platforms/$platform ]]; then
  ok "platform $platform present"
else
  bad "catalog asks for $platform but it is not installed"
fi

if command -v adb >/dev/null; then
  if connected="$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device"{print $1}' | tr '\n' ' ')" && [[ -n $connected ]]; then
    ok "adb sees $connected"
  else
    printf -- '--   no device connected; dev/device.sh connect\n'
  fi
fi

(( fails == 0 )) || { echo "$fails check(s) failed"; exit 1; }
