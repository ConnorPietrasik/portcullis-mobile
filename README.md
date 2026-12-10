# Portcullis Mobile

An Android app for Portcullis, Servitor and Armarium - our self-hosted services, all served behind one reverse proxy. See PLAN.md for the design, decisions and the phased approach to building it.

## Toolchain

JDK, Gradle and the Android SDK are installed to `$DEVKIT` and used by the Gradle build via environment variables. This means we don't commit 3.6GB of third party software.

## Quickstart

```
dev/bootstrap.sh   install the toolchain (one time)
dev/build.sh       build the APK
dev/device.sh      install on the device
```

## Details

The Android toolchain consists of lots of moving parts (JDK, Gradle, Android SDK, AGP, Kotlin compiler) that don't work with each other and change often. The `dev/` scripts pin them to compatible versions, and install them to `$DEVKIT`.

### dev/bootstrap.sh

Install JDK, Gradle and Android SDK into the `$DEVKIT` directory, creating it if necessary. Run after changing `dev/toolchain.env` - it compares the toolchain installed in $DEVKIT against the pinned versions and only downloads the missing or mismatched ones.

### dev/build.sh

Runs Gradle to build the APK, using the toolchain in `$DEVKIT`. Extra args are passed to gradle as-is. Also supports:

```
dev/build.sh                 default: assembleDebug
dev/build.sh test            unit tests (most of the app is testable via JVM unit tests - no emulator needed)
dev/build.sh lint            lintDebug
dev/build.sh test --tests '*Dns*'     extra arguments can be passed after the shortcut
```

### dev/device.sh

Wirelessly adb-connect to your phone, and install, log, tap and screencap the APK - using the toolchain in `$DEVKIT`.

```
dev/device.sh status      # is adb already connected to anything?
dev/device.sh discover    # is wireless debugging on? (only works if it is)
dev/device.sh pair ip:port code  # wireless debugging pairing code, only works if the dialog is open
dev/device.sh connect     # connect to the only device found via mDNS
dev/device.sh run         # build if needed, install, launch
dev/device.sh logcat foo  # show logcat lines matching 'foo'
dev/device.sh tap 128 133 # touch the screen at the given x,y
dev/device.sh screencap   # write a png under dev/.out/ (gitignored), and show the path - open it or read it with an agent
dev/device.sh info        # model and Android SDK properties - how to find the phone's minor SDK level
```

### dev/doctor.sh

Ensures the toolchain in `$DEVKIT` matches what is pinned, and that the pinned versions are consistent between `dev/toolchain.env`, `gradle/wrapper/gradle-wrapper.properties` and `gradle/libs.versions.toml`. Not called by the other scripts (yet), but exits nonzero if there is a problem.

### dev/env.sh

Sourced by the other dev/ scripts, this is how JAVA_HOME, ANDROID_HOME and GRADLE_USER_HOME are made available to the environment - and why local.properties is never committed.

## The app

The Android app builds to `top.pietrasik.portcullis.dev` (so it doesn't overwrite a prod app on the phone), and supports API 37+, compiled against 37.1. We only test on a Galaxy S24+, Android 17 & OneUI 9.

The Gradle modules:

- `:app` is the shell, navigation and DI container. Only this module builds an APK.
- `:core-network` is the custom DNS implementation and OkHttp wiring for it
- `:core-auth` is Authelia login, session persistence, biometric unlock
- `:core-ui` is theme, nav scaffold, offline/error screens
- `:feature-*` are feature modules, one per backend service.

Note that these all repeat some boilerplate `android { ... }` config in their build.gradle files. We should move to a `build-logic` gradle module with convention plugins, but it's not a priority for this few modules.

See PLAN.md for current state and the phased approach.
