#!/usr/bin/env bash
# Build the app. Extra arguments are passed to Gradle as-is.
#
#   dev/build.sh                 assembleDebug (default)
#   dev/build.sh test            JVM unit tests
#   dev/build.sh lint            lintDebug
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=dev/env.sh
. "$HERE/env.sh"

# The debug session is stored ungated unless asked otherwise, so nothing asks for a fingerprint:
# an agent driving dev/device.sh cannot answer the prompt, and a build that does is a build nobody
# can finish hands-off. Only a debug build reads it, so a release APK cannot ship it.
export DEV_UNLOCK="${DEV_UNLOCK:-1}"

for required in "$JAVA_HOME/bin/java" "$ANDROID_HOME/platform-tools/adb"; do
  [[ -x $required ]] || { echo "missing $required — run dev/bootstrap.sh first" >&2; exit 1; }
done

case "${1:-}" in
  "" | assemble | apk) set -- :app:assembleDebug "${@:2}" ;;
  test | tests)
    if [[ " $* " == *" --tests "* || " $* " == *" --tests="* ]]; then
      echo "--tests needs a module-scoped task, e.g. :core-network:testDebugUnitTest" >&2
      exit 2
    fi
    set -- test "${@:2}" ;;
  lint) set -- lintDebug "${@:2}" ;;
esac

exec ./gradlew "$@"
