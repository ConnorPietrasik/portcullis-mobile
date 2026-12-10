# Portcullis Mobile
An Android app for Portcullis, Servitor and Armarium - our self-hosted services, all served behind one reverse proxy. See PLAN.md for the design, decisions and the phased approach to building it.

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
dev/build.sh test --tests '*Scaffold*'     extra arguments can be passed after the shortcut
```

### dev/device.sh
Wirelessly adb-connect to your phone, and install, log, tap and screencap the APK - using the toolchain in `$DEVKIT`.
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

### dev/doctor.sh
Ensures the toolchain in `$DEVKIT` matches what is pinned, and that the pinned versions are consistent between `dev/toolchain.env`, `gradle/wrapper/gradle-wrapper.properties` and `gradle/libs.versions.toml`. Not called by the other scripts (yet), but exits nonzero if there is a problem.

### dev/env.sh
Sourced by the other dev/ scripts, this is how JAVA_HOME, ANDROID_HOME and GRADLE_USER_HOME are made available to the environment - and why local.properties is never committed. It also symlinks `$HOME/.android` into `$DEVKIT`: the container's `$HOME` is ephemeral, so without that the phone would need re-pairing in every new container.

## The app
The Android app builds to `top.pietrasik.portcullis.dev` (so it doesn't overwrite a prod app on the phone), and supports API 37+, compiled against 37.1. We only test on a Galaxy S24+, Android 17 & OneUI 9.

The Gradle modules are listed in PLAN.md.

Note that they all repeat some boilerplate `android { ... }` config in their build.gradle files. We should move to a `build-logic` gradle module with convention plugins, but it's not a priority for this few modules.
