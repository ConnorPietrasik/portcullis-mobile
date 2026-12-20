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

The notes below add what the script headers do not say.

- `dev/bootstrap.sh` — install the toolchain into `$DEVKIT`. Run after changing `dev/toolchain.env`.
- `dev/build.sh` — a `--tests` filter needs a module-scoped task: the aggregate `test` task takes no such option, and at the root a filter fails in whichever module has no match.
- `dev/device.sh` — `pair` once; `dev/env.sh` keeps the adb key in `$DEVKIT`, so a reboot only needs wireless debugging on again, then `status` then `connect` (both ports change when the dialog reopens). `test` does not use `connectedDebugAndroidTest`: that uninstalls the app when it finishes, and with it the `ACCESS_LOCAL_NETWORK` grant the LAN probe needs. A screencap of a secure surface — the biometric prompt — is black; `dumpsys window` shows `BiometricPromptRoot` focused when the prompt is up.
- `dev/openapi.sh` — regenerates the API models in `:feature-panel` and `:feature-servitor` from the copies in `spec/`, then repairs what the generator gets wrong; the reasons are in the script's own comments, above `repair()`. `--check` fails if a sibling checkout is missing, if `spec/` differs from it, or if the committed models are stale.
- `dev/doctor.sh` — checks the installed toolchain in `$DEVKIT` against `dev/toolchain.env`, that the pins agree with `gradle/wrapper/gradle-wrapper.properties` and `gradle/libs.versions.toml`, and that the SDK packages, `openapi-generator` and platform are installed. Exits nonzero on any failure. Not called by the other scripts.
- `dev/env.sh` — sourced by the other dev/ scripts; sets `JAVA_HOME`, `ANDROID_HOME` and `GRADLE_USER_HOME`, and symlinks `$HOME/.android` to `$DEVKIT/android` (the container's `$HOME` is ephemeral, so without that the phone would need re-pairing in every new container). This is why `local.properties` is never committed.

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
