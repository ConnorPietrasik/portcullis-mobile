## Context
This app is talking to these self-hosted projects (all in a single home server behind the same reverse proxy, Traefik and Authelia):

- [Portcullis](#portcullis)
- [Servitor](#servitor)
- [Armarium](#armarium)

These are three separate git repos, checked out next to each other in one workspace directory. They share the shape of their API and their security model.

### Portcullis

This is the home server management panel. Its functions are GPU management (AMD Radiance cards) for chat LLMs and media generation and whitelisted privileged host actions.

The frontend is a React SPA built to static files and served by nginx in the `panel-web` container at `panel.pietrasik.top/`. FastAPI is a separate thing: `panel-api`, a host service bound to `172.17.0.1:8010` and reached at `panel.pietrasik.top/api` — a host-only bind, deliberately not routed by Traefik. Privileged actions are run by a Go executable (`panel-do`) that can only be called as `sudo -n panel-do`, which checks an allowlist of actions and arguments.

### Servitor

This is a home assistant with coding capabilities. The frontend is a phone-usable webapp that drives a `pi` agent inside a KVM guest.

The most important facts about this project for the Android app are:

- The app authenticates no user by design: the reverse proxy is the only gate. It authenticates the user via Authelia and injects an edge credential that the app re-verifies on every request.
- File uploads are resumable (client uploads chunks to offset X, if resuming a file would result in the splicing of two different files then it is rejected), metered (we’re on a metered link!) and cancellable.
- Sessions are long-running (`pi` RPC streams over SSE) and a human watches/steers/aborts. There is an invariant that dropping a connection never cancels the stream but aborting is an explicit action.
- There is a panel to see the KVM session’s browser via noVNC (`ui/src/components/Browser.tsx`). The canvas element is one websocket that lives exactly as long as the panel is open (a dropped viewer is a dropped SSE).

### Armarium

This is a work in progress, self-hosted, novel scraping and translation site. The frontend is a webapp served by a FastAPI service, with the same reverse proxy contract as the other services.

## Decisions already made (and why)

### Single app for all services

All of Portcullis, Servitor, Armarium etc have the same reverse proxy shape. So we can have Authelia session management and credential vaulting, edge credential injection and refresh and LAN DNS resolution override in one place.

Packaging the three services into one app creates no privilege problem, because authorization is enforced at the edge rather than client-side — a non-admin hitting a privileged section gets a 403 from Traefik regardless.

One app doesn’t introduce a crash blast radius because the “different services” are navigation and not processes.

The reasons that normally apply for a consumer app per service don’t apply here (one household, sideloaded, UI is on the server side so we release when servers deploy).

### Gradle modules so we can split later

```
:app              shell, nav, DI — the only thing that builds an APK
:core-network     OkHttp client + custom Dns override, home/subnet detection
:core-auth        Authelia flow, Keystore credential vault, biometrics, edge-key injection
:core-ui          theme, nav scaffold, offline/error screens
:feature-*        one module per service surface
```

Rules to avoid a “god app”:

- `:core-*` modules must never know which product they’re serving
- `:feature-*` modules never touch credentials directly, only via `:core-auth`

So we can lift any feature into a standalone APK just by swapping out `:app`.

### Native UI not a WebView wrapper, with one exception

What the WebView can’t do is the Servitor-specific features: background service, resumable chunked uploads, byte metering and notifications for the background service. That’s the most valuable Servitor mobile feature and needs a lot of glue code.

WebView is a large attack surface and you need to fight it to persist Authelia session state. It’s not a good match for a codebase that’s this deliberate about attack surface (no docker.sock mounted anywhere).

One exception: we need to reuse the noVNC panel (Servitor) as there are no good RFB libraries in Java. That might be the most valuable mobile feature (Captcha and irreversible submits happen when you’re not at the desk!)

What we accept by doing native UI: duplicating the API contract which is in `types.ts` and `api.ts` in both projects (about 2000 lines total). The native client is a fourth copy of this API spec with nothing enforcing agreement.

### Dev builds have a different Android application ID

This results in `top.pietrasik.<app>.dev` for debug builds. It’s a fully separate package (sandbox), so we can install it alongside other builds and uninstalling it can’t touch the other builds.

### Toolchain installed to `/dockerx/devkit`, referenced by env variables

`/dockerx` is a real ext4 mount on its own NVMe drive, whereas the container home directory is an ephemeral overlay.

```
/dockerx/devkit/              # per-machine, not a git repo
    jdk/  gradle/  android-sdk/
    gradle-home/              # GRADLE_USER_HOME

/dockerx/portcullis-mobile/   # the repo
    dev/                      # helper scripts (committed)
    app/  core-network/  core-auth/  core-ui/  feature-portcullis/  ...
```

`ANDROID_HOME` and `GRADLE_USER_HOME` point at `/dockerx/devkit`. Since the Android Gradle Plugin reads `ANDROID_HOME`, we can avoid committing `local.properties`.

Rationale: if we’d need to re-download it then it doesn’t belong in the repo; if we’d need it on a fresh checkout it does. JDK, Gradle and the Android SDK are 3-4GB of third-party binaries which we’d want to share between all Android projects we write in the future. Helper scripts encode knowledge of this project.

We deliberately put this next to and not inside the repo as that’s this codebase’s convention (`.venv/` etc). But those are derived from something committed to the repo and project specific whereas a JDK is not. Also `GRADLE_USER_HOME` is for being shared between projects.

### Development loop

The Android build will be run from this dev container. The dev container has direct access to our LAN (10.0.0.11/24, `br0`) and can ARP neighbours, so `adb pair` and `adb connect <phone-ip>:<port>` should just work.

Loop:

1. Build debug APK with Gradle in the container
2. `adb install -r` to phone over wireless adb
3. Phone is display; `adb logcat`, `adb dumpsys`, `adb am instrument` through the same TCP connection
4. `adb exec-out screencap -p > screen.png` (an image the agent can read)
5. `adb shell input tap x y` (works without root)

We need to enter Authelia TOTP on the first run and do biometrics and judge whether it looks right.

Known papercut: wireless debugging toggle is disabled on every reboot.

### No emulator

Most of what we need to do can be tested with JVM unit tests:

- Custom `okhttp3.Dns` override and home network detection
- Authelia request flow, edge key injection and anything else in `:core-*`

The things we need the physical device for:

- Keystore / `EncryptedSharedPreferences` and biometrics
- Notifications for the background service
- Real DNS resolution on real WiFi

Also it’s worth noting that we don’t need root to do this. `adb` runs fine unrooted.

### Don’t worry about bricking the phone

We can’t brick the phone with `adb install`, `adb push`, `adb logcat` and Gradle debug builds.

Storage is a real risk and the server has an even bigger blast radius!

Servitor can spawn root agents in a KVM guest (with a content addressed blobstore on `/var/lib/servitor`), so if the client code has a bug that fills the disk it takes down running sessions.

We should write test fixtures to `context.cacheDir` (OS can evict on storage pressure), never external storage, and have a hard byte limit in the test harness.

Note that I’ve designed my services without caps but a test harness is where a cap belongs so please do add it but know that it’s not contradictory.

The dev app must never talk to the real Portcullis/Servitor instances. Servitor dev already runs loopback only and we should continue that. For Portcullis we must make sure that the dev user doesn’t have sudo access to `panel-do`.

## Open questions and risks

### The API contract isn’t machine readable

There’s no OpenAPI/Swagger in the workspace. The contract is TypeScript:

```
portcullis/compose/panel-frontend/src/types.ts    520 lines
portcullis/compose/panel-frontend/src/api.ts       71 lines
servitor/ui/src/types.ts                          432 lines
servitor/ui/src/api.ts                            970 lines
```

The Android client is the fourth copy of this contract with no enforcement. There are already hand-written mirrors, e.g. `SRC_MAX_BYTES` in `panel-frontend/src/gen.ts` with the comment “The per-picture/mask input cap (`gen_jobs.EDIT_INPUT_MAX_BYTES`)”.

The structural fix: FastAPI already exposes an OpenAPI schema at runtime but we don’t export it. We can generate both the TypeScript and Kotlin clients from it.

This is a reason to keep the mobile repo adjacent to the server repos, because the server schemas might need to be modified for the client.

### LAN DNS resolution override needs a list we can’t hardcode

We need the list of routed hostnames and the truth is in `portcullis/compose/traefik/dynamic/*.yml`. Currently: `auth. llm. panel. search. searx. servitor. tp2. tp2-1. tp2-2. tp4. writer. www. pietrasik.top`

`portcullis/tools/panel-hosts.sh` derives an `/etc/hosts` pin from a git checkout because of this. The router won’t hairpin NAT.

### How to get to the server from inside LAN

We don’t have hairpin NAT and there’s no `/etc/hosts` equivalent on Android without root.

- In-app DNS override (`okhttp3.Dns`) that maps `*.pietrasik.top` to the server IP on the home network (doesn’t need root and only applies to our HTTP client but only works on home network)

## Phased approach

1. Prove out the toolchain and wireless adb loop
2. `:core-network` (mostly JVM unit tests)
3. `:core-auth` (first phase that needs the device)
4. Simple read-only overview screen
5. GPU controls and whitelisted actions (note privileged host actions)
6. Servitor UI and background service
7. Decide to implement or omit the noVNC panel
8. Armarium
