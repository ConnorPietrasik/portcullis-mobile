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

for required in "$JAVA_HOME/bin/java" "$ANDROID_HOME/platform-tools/adb"; do
  [[ -x $required ]] || { echo "missing $required — run dev/bootstrap.sh first" >&2; exit 1; }
done

case "${1:-}" in
  "" | assemble | apk) set -- :app:assembleDebug ;;
  test | tests) set -- test ;;
  lint) set -- lintDebug ;;
esac

exec ./gradlew "$@"
