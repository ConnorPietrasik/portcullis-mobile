#!/usr/bin/env bash
# Wireless adb to the target phone.
#
#   dev/device.sh status                      what adb can see right now
#   dev/device.sh pair <ip:port> <code>       once ever; env.sh keeps the key
#   dev/device.sh connect [ip:port]           connect; no arg = mDNS, then last known
#   dev/device.sh info                        model and SDK properties of the phone
#   dev/device.sh install [apk]               build (unless NO_BUILD=1), then install -r
#   dev/device.sh run                         install then launch
#   dev/device.sh launch
#   dev/device.sh logcat [grep-pattern]
#   dev/device.sh shell <cmd...>
#   dev/device.sh tap <x> <y>
#   dev/device.sh screencap [out.png]         writes dev/.out/, prints the path
#   dev/device.sh test [class]                instrumented tests, keeping the permission grant
#
# The connect port changes whenever the wireless debugging dialog is reopened.
# `device.sh` remembers the last one that worked and falls back to it when mDNS
# sees nothing.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=dev/env.sh
. "$HERE/env.sh"

PKG="${PKG:-top.pietrasik.portcullis.dev}"
OUT="$HERE/.out"
LAST="$ANDROID_STATE/last-device"

# `adb connect` exits 0 even when it fails, so success means the serial shows up.
connect_to() {
  adb connect "$1" >/dev/null 2>&1 || true
  adb devices | awk 'NR>1 && $2=="device"{print $1}' | grep -qx "$1" || {
    echo "could not connect to $1" >&2; return 1; }
  printf '%s\n' "$1" >"$LAST"
}

command -v adb >/dev/null || { echo "adb not on PATH — run dev/bootstrap.sh first" >&2; exit 1; }

# Prefer the mDNS transport: it follows the phone when its port changes, and two
# transports for one phone make adb refuse to guess.
resolve_serial() {
  local serials serial
  mapfile -t serials < <(adb devices | awk 'NR>1 && $2=="device"{print $1}')
  (( ${#serials[@]} > 0 )) || return 1
  (( ${#serials[@]} == 1 )) && { printf '%s' "${serials[0]}"; return 0; }
  for serial in "${serials[@]}"; do
    [[ $serial == *._adb-tls-connect._tcp ]] && { printf '%s' "$serial"; return 0; }
  done
  echo "ambiguous, more than one device: ${serials[*]}" >&2
  return 2
}

SERIAL="$(resolve_serial)" || SERIAL=""
ADB=(adb)
[[ -n $SERIAL ]] && ADB+=(-s "$SERIAL")

need_device() {
  local state
  state="$("${ADB[@]}" get-state 2>/dev/null || true)"
  if [[ $state != device ]]; then
    echo "no device connected (adb state: ${state:-none})" >&2
    echo "  dev/device.sh status              then pair <ip:port> <code>" >&2
    exit 1
  fi
}

cmd="${1:-status}"
shift || true

case "$cmd" in
  status)
    adb devices -l
    echo
    echo "mDNS. The connect port is the host:port here; the pairing port is only on"
    echo "the phone, under Developer options > Wireless debugging > Pair device."
    adb mdns services 2>/dev/null | sed -n '3,20p' || true
    [[ -s $LAST ]] && echo && echo "remembered: $(<"$LAST")"
    ;;

  pair)
    [[ $# -ge 2 ]] || { echo "usage: device.sh pair <ip:port> <code>" >&2; exit 2; }
    printf '%s\n' "$2" | adb pair "$1"
    echo
    echo "Paired. Connect uses the *connect* port, a different number on the same screen."
    ;;

  connect)
    if [[ $# -ge 1 ]]; then
      host="${1%%:*}"
      if adb mdns services 2>/dev/null | grep -q "$host" && [[ ${FORCE:-0} != 1 ]]; then
        echo "mDNS already sees $host — connecting too would duplicate the transport." >&2
        echo "  FORCE=1 dev/device.sh connect $1    (if you really want the TCP one)" >&2
        exit 1
      fi
      connect_to "$1"
    else
      mapfile -t found < <(adb mdns services 2>/dev/null |
        grep -oE '[0-9]+(\.[0-9]+){3}:[0-9]+' | sort -u)
      target=""
      if (( ${#found[@]} == 1 )); then
        target="${found[0]}"
      elif [[ -s $LAST ]]; then
        target="$(<"$LAST")"
      else
        echo "no advertising device and nothing remembered; is wireless debugging on?" >&2
        exit 1
      fi
      connect_to "$target"
    fi
    adb devices -l
    ;;

  info)
    need_device
    "${ADB[@]}" shell getprop |
      grep -iE "ro\.build\.version\.(release|sdk|oneui|security_patch|display)|ro\.product\.(model|manufacturer|device)|ro\.build\.fingerprint" |
      sed 's/^/  /'
    "${ADB[@]}" shell "dumpsys package $PKG 2>/dev/null | grep -E 'versionName|versionCode' | head -4" | sed 's/^/  /' || true
    ;;

  install)
    need_device
    if [[ $# -ge 1 ]]; then
      apk="$1" # explicit path: install it as-is
      [[ -f $apk ]] || { echo "no such file: $apk" >&2; exit 1; }
    else
      apk="$HERE/../app/build/outputs/apk/debug/app-debug.apk"
      # Always build: a no-op Gradle build is sub-second.
      [[ ${NO_BUILD:-0} == 1 ]] || "$HERE/build.sh" :app:assembleDebug >&2
    fi
    "${ADB[@]}" install -r "$apk"
    ;;

  launch)
    need_device
    "${ADB[@]}" shell am start -n "$PKG/top.pietrasik.portcullis.MainActivity"
    ;;

  run)
    # An empty "$1" would count as an explicit path.
    if [[ $# -ge 1 ]]; then "$0" install "$1"; else "$0" install; fi
    "$0" launch
    ;;

  logcat)
    need_device
    "${ADB[@]}" logcat -v threadtime | grep -iE "${1:-portcullis|$PKG}" || true
    ;;

  shell)
    need_device
    "${ADB[@]}" shell "$@"
    ;;

  tap)
    need_device
    [[ $# -ge 2 ]] || { echo "usage: device.sh tap <x> <y>" >&2; exit 2; }
    "${ADB[@]}" shell input tap "$1" "$2"
    ;;

  screencap)
    need_device
    mkdir -p "$OUT"
    file="${1:-$OUT/screen-$(date +%Y%m%d-%H%M%S).png}"
    # -p is required: without it adb's newline mangling corrupts the PNG.
    "${ADB[@]}" exec-out screencap -p >"$file"
    echo "$file"
    ;;

  test)
    need_device
    "$HERE/build.sh" :app:assembleDebug :app:assembleDebugAndroidTest >&2
    "${ADB[@]}" install -r "$HERE/../app/build/outputs/apk/debug/app-debug.apk"
    "${ADB[@]}" install -r "$HERE/../app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    # Not connectedDebugAndroidTest: it uninstalls when it finishes, taking the
    # grant with it, and an ungranted LAN probe is a timeout rather than an answer.
    "${ADB[@]}" shell pm grant "$PKG" android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null || true
    runner="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
    if [[ $# -ge 1 ]]; then
      "${ADB[@]}" shell am instrument -w -e class "$1" "$runner"
    else
      "${ADB[@]}" shell am instrument -w "$runner"
    fi
    ;;

  *)
    # The usage block is the comment header; stop at the first line that is not one.
    awk 'NR > 2 && /^#/ { sub(/^# ?/, ""); print; next } NR > 2 { exit }' "${BASH_SOURCE[0]}"
    exit 2
    ;;
esac
