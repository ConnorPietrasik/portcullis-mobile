# Portcullis Mobile
An Android app for Portcullis and Servitor - our self-hosted services, both served behind one reverse proxy. AGENTS.md carries the constraints and the rejected alternatives; NOTES.md what the unbuilt pieces need; PLAN-servitor.md the Servitor build order.

## Toolchain
The Android toolchain consists of lots of moving parts (JDK, Gradle, Android SDK, AGP, Kotlin compiler) that don't work with each other and change often. The `dev/` scripts pin them to compatible versions, and install them to `$DEVKIT`, so we don't commit about 4GB of third party software.

## Quickstart
```
dev/bootstrap.sh   install the toolchain (one time)
dev/build.sh       build the APK
dev/device.sh      install on the device
```

## The dev scripts

### dev/bootstrap.sh
Install JDK, Gradle and Android SDK into the `$DEVKIT` directory, creating it if necessary. Run after changing `dev/toolchain.env` - it compares the toolchain installed in $DEVKIT against the pinned versions and only downloads the missing or mismatched ones.

### dev/build.sh
Runs Gradle to build the APK, using the toolchain in `$DEVKIT`. Extra args are passed to gradle as-is. Also supports:
```
dev/build.sh                 default: assembleDebug
dev/build.sh test            unit tests (most of the app is testable via JVM unit tests - no emulator needed)
dev/build.sh lint            lintDebug
dev/build.sh :core-network:testDebugUnitTest --tests '*LanDns*'     any other Gradle invocation
DEV_UNLOCK=0 dev/build.sh    the same, with the biometric prompt back - see "Dev mode" below
```

A `--tests` filter needs a module-scoped task: the aggregate `test` task takes no such option, and at the root a filter fails in whichever module has no match.

### dev/device.sh
Wirelessly adb-connect to your phone, and install, log, tap and screencap the APK - using the toolchain in `$DEVKIT`.
`test` takes a fully-qualified class name: `dev/device.sh test top.pietrasik.portcullis.LanProbeDeviceTest`.
```
dev/device.sh status                      # what adb can see right now
dev/device.sh pair <ip:port> <code>       # wireless debugging pairing code, once per phone reboot
dev/device.sh connect [ip:port]           # connect; no arg = the only advertised device
dev/device.sh info                        # model and SDK properties of the phone - how to find the phone's minor SDK level
dev/device.sh install [apk]               # build (unless NO_BUILD=1), then install -r
dev/device.sh run                         # install then launch
dev/device.sh launch
dev/device.sh logcat [grep-pattern]
dev/device.sh shell <cmd...>
dev/device.sh tap <x> <y>                 # touch the screen at the given x,y
dev/device.sh screencap [out.png]         # write a png under dev/.out/ (gitignored), and show the path - open it or read it with an agent
dev/device.sh test [class]                # instrumented tests; grants the LAN permission first
```

`test` does not use `connectedDebugAndroidTest`: that uninstalls the app when it finishes, and with it the `ACCESS_LOCAL_NETWORK` grant the LAN probe needs.
Wireless debugging is off after every reboot and both ports change each time the dialog opens, so after a reboot: `status`, `pair`, `connect`.
A screencap of a secure surface - the biometric prompt - is black. That is the platform excluding it, not a crash: `dumpsys window` shows `BiometricPromptRoot` focused when the prompt is up.

### dev/openapi.sh
Regenerates the API models in `:feature-panel` and `:feature-servitor` from the copies in `spec/`, then repairs what the generator gets wrong - the reasons are in the script's own comments, above `repair()`.
```
dev/openapi.sh                regenerate both
dev/openapi.sh --check        fail if spec/ differs from the sibling checkouts, or the committed models are stale
```

### dev/doctor.sh
Ensures the toolchain in `$DEVKIT` matches what is pinned, and that every pin in `dev/toolchain.env` agrees with `gradle/wrapper/gradle-wrapper.properties`, `gradle/libs.versions.toml` and what is installed. Not called by the other scripts (yet), but exits nonzero if there is a problem.

### dev/env.sh
Sourced by the other dev/ scripts, this is how JAVA_HOME, ANDROID_HOME and GRADLE_USER_HOME are made available to the environment - and why local.properties is never committed. It also symlinks `$HOME/.android` into `$DEVKIT`: the container's `$HOME` is ephemeral, so without that the phone would need re-pairing in every new container.

## The app
The Android app builds to `top.pietrasik.portcullis.dev` (so it doesn't overwrite a prod app on the phone), and supports API 37+, compiled against 37.1. We only test on a Galaxy S24+, Android 17 & OneUI 9.

The modules:

```
:app                shell, nav, DI - the only thing that builds an APK
:core-network       OkHttp client + custom Dns override, LAN reachability probe
:core-auth          Authelia login flow, session persistence, biometric unlock
:core-ui            theme, nav scaffold, offline/error screens, section folds, on-screen effects
:core-images        picture probe, shrink and create-gate prep
:feature-panel      Panel and Gen, generated from panel-api's schema
:feature-images     Shrink, the local picture tool
:feature-servitor   Servitor, generated from its schema
```

### Dev mode

A debug APK stores the session ungated, so nothing asks for a fingerprint or PIN before the app can use it. That is the default, because an agent driving `dev/device.sh` cannot answer a biometric prompt; `DEV_UNLOCK=0` puts it back. Sign-in is still Authelia's, so the first launch costs a password and TOTP - and flipping the variable either way leaves the old session undecryptable, which reads as signed out.

Note that they all repeat some boilerplate `android { ... }` config in their build.gradle files. We should move to a `build-logic` gradle module with convention plugins, but it's not a priority for this few modules.
