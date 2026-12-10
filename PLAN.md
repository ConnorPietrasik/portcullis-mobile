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

All of Portcullis, Servitor, Armarium etc have the same reverse proxy shape. So we can have Authelia session management and credential vaulting and LAN DNS resolution override in one place. The client never holds a service edge key — Traefik injects those, so the only credential the vault needs is the Authelia session.

Packaging them together creates no privilege problem — authorization is enforced at the edge, so a non-admin hitting a privileged section gets a 403 from Traefik regardless — and no crash blast radius, because the “different services” are navigation, not processes. The usual reasons for one app per service don’t apply: one household, sideloaded, and the UI ships on the server so we release when the servers deploy.

### Gradle modules so we can split later

```
:app              shell, nav, DI — the only thing that builds an APK
:core-network     OkHttp client + custom Dns override, LAN reachability probe
:core-auth        Authelia login flow, session persistence, biometric unlock
:core-ui          theme, nav scaffold, offline/error screens
:feature-*        one module per service surface
```

Rules to avoid a “god app”:

- `:core-*` modules must never know which product they’re serving
- `:feature-*` modules never touch credentials directly, only via `:core-auth`

So we can lift any feature into a standalone APK just by swapping out `:app`.

### Native UI, not a WebView wrapper

What the WebView can’t do is the Servitor-specific features: background service, resumable chunked uploads, byte metering and notifications for the background service. That’s the most valuable Servitor mobile feature and needs a lot of glue code.

WebView is a large attack surface and you need to fight it to persist Authelia session state. It’s not a good match for a codebase that’s this deliberate about attack surface (no docker.sock mounted anywhere).

The one thing that looked like it forced a WebView — the noVNC panel — turns out not to. See below.

What we accept by doing native UI: duplicating the API contract which is in `types.ts` and `api.ts` in both projects (about 2000 lines total). The native client is a fourth copy of this API spec with nothing enforcing agreement.

### The VNC panel doesn’t need a WebView

Servitor’s viewer endpoint is raw RFB bytes tunneled over a WebSocket, not a proprietary protocol:

```
app/api/app.py:44    WS /api/v1/sessions/{id}/browser/ws  (RFB bytes to the slot’s x11vnc)
app/iso/browser.py   viewer rides the app’s own port as a proxied websocket
```

That matters, because the transport is then just a WebSocket — which OkHttp handles, and therefore gets the DNS override for free. A WebView would not: it uses system DNS, `okhttp3.Dns` does not apply to it, and `shouldInterceptRequest` cannot intercept WebSockets. Since the likely use case (agent hits a captcha, you take over from the phone) happens on home WiFi, a WebView would fail in exactly the case it exists for.

So: OkHttp WebSocket to the RFB endpoint, decode, render into a Compose canvas.

We do not need a full RFB implementation. The client advertises its encodings and x11vnc honours that set — Raw + CopyRect plus one compressed encoding (Hextile is simplest; ZRLE if bandwidth matters) covers a console view.

Library landscape, checked December 2026 — no drop-in:

- `libvncclient` — no client-side WebSocket support (server-side only). Would need a separate WS→TCP bridge.
- `tigervnc-java-oculix` (Apr 2026, the newest option) — pure Java RFB, but GPL v2, and its headless API renders into `java.awt.image.BufferedImage`, which Android does not provide. Only the protocol layer would port.
- `shinyhut/vernacular-vnc` — MIT and pure Java, so the best fit legally and on-platform, but stagnant. Worth a short evaluation before writing anything.
- RealVNC SDK — commercial, ships a native `.so` into `jniLibs`.

Recommendation: evaluate vernacular-vnc first, otherwise write the minimal decoder.

### Dev builds have a different Android application ID

Debug builds get `top.pietrasik.portcullis.dev`. It’s a separate package (sandbox), so it installs alongside other builds and uninstalling it can’t touch them.

### Toolchain versions

Installed to `/dockerx/devkit`, outside the repo — README.md covers the layout and why. Pinned in `dev/toolchain.env`, with `dev/doctor.sh` checking those pins against the Gradle wrapper and the version catalog. Checked 2026-12-10:

| | | |
|---|---|---|
| JDK | **27** | current feature release; only runs build tooling |
| Gradle | **9.9.3** | coupled to the JDK, see below |
| AGP | **9.5.3** | current stable; max API 37 |
| Kotlin | **2.5.0** | pinned by the compose-compiler plugin — AGP 9 has built-in Kotlin, no `kotlin-android` |
| Compose BOM | **2026.12.00** | Compose 1.13.1 |
| compileSdk | **37.1** | minor level; the BOM's AAR metadata requires ≥ 37.1 |
| minSdk / targetSdk | **37** | cannot carry a minor level |
| build-tools | **37.0.0** | AGP defaults to 36.0.0 and installs it quietly unless pinned |
| okhttp | **5.5.1** | |
| JUnit | **6.1.3** | Jupiter, via `useJUnitPlatform()` |

Gradle can only run on JVM 27 from 9.8.0, so AGP 9.5.3's default Gradle 9.6.0 cannot run on the current JDK; AGP sets no JDK ceiling, so current Gradle is the pair that admits it. Fallback if it misbehaves: 9.8.x + JDK 27, then 9.6.0 + JDK 25.

`compileSdk` takes a minor level, in every module:

```kotlin
compileSdk {
    version = release(37) { minorApiLevel = 1 }
}
```

Plain `compileSdk = 37` means 37.0 and fails `checkDebugAarMetadata`. The phone is on 37.0; lint fails the build on any 37.1-only API, which is what the Definition of Done already requires.

`sdkmanager` is deprecated in favour of a new `android` CLI; bootstrap keeps the old one because it works.

### SDK floor is the device, not a compromise

The target device is a Galaxy S24+ (`e2q`), Android 17, OneUI 9, patch 2026-11-05, `sdk_full` 37.0 — so the floor is API 37 and nothing older installs. For a single-device sideloaded app that removes a lot of work: no `Build.VERSION.SDK_INT` branches, no legacy biometric fallbacks or storage paths, and foreground service rules are the current ones rather than the current ones plus three historical variants.

### Development loop, and why no emulator

Builds run from this dev container, which has direct LAN access (10.0.0.11/24, `br0`) and can ARP neighbours, so wireless `adb pair` / `adb connect` work unrooted. `dev/device.sh` covers install, logcat, screencap, tap and instrumented tests — see README.md.

No emulator, because most of this is JVM-testable: the `Dns` override, the reachability probe, and everything else in `:core-*`. What genuinely needs the phone is Keystore-backed secrets and biometrics, notifications for the background service, real DNS on real WiFi, and judging whether the first-run Authelia TOTP and biometric setup look right.

Gotchas:

- adb's identity key lives in `$HOME/.android`, which is on the container's ephemeral overlay; `/dockerx` is the host disk. `dev/env.sh` symlinks it into `$DEVKIT`, so pairing the phone once is enough. Without that link every new container is a stranger and needs a fresh code from the phone's screen.
- An explicit `adb connect` plus the phone's mDNS advertisement are two transports for one phone. `device.sh` resolves a serial and prefers mDNS, falling back to the last endpoint that worked.
- `connectedDebugAndroidTest` uninstalls the app when it finishes.
- `dev/device.sh install` always builds. Guessing whether the APK on disk is stale installs last week's code.

### Don’t worry about bricking the phone

We can’t brick the phone with `adb install`, `adb push`, `adb logcat` and Gradle debug builds.

Storage is a real risk and the server has an even bigger blast radius!

Servitor can spawn root agents in a KVM guest (with a content addressed blobstore on `/var/lib/servitor`), so if the client code has a bug that fills the disk it takes down running sessions.

We should write test fixtures to `context.cacheDir` (OS can evict on storage pressure), never external storage, and have a hard byte limit in the test harness.

The services have no caps by design; a test harness is where a cap belongs.

Test on stubs first where feasible. There is no local Servitor to fall back on — it drives `pi` in a KVM guest, the image is a multi-GB root build, and the dev container has no `/dev/kvm` — so stubs carry the intricate parts (chunked uploads, metering, SSE reconnect on `Last-Event-ID`) and the real server gets a careful manual pass.

## Open questions and risks

### We own every repo in the workspace

Portcullis, Servitor, Armarium and the edge config are ours. “The server would need to change” is therefore not a constraint on this app — it is a to-do in a repo next door. Where a question below resolves to “the server should expose X”, exposing X is the fix, and because the repos are adjacent both sides can move together.

That makes two of them cheaper than they read:

- The contract can be fixed by exporting the OpenAPI schema FastAPI already builds and generating both clients from it, instead of tolerating a fourth hand-written copy.
- Authelia is ours too. If the built-in portal proves undrivable from OkHttp, adding an `identity_providers:` section is a config change on a service we run — cheaper than the WebView exception, and worth trying before conceding it.

### The API contract isn’t machine readable

There’s no OpenAPI/Swagger in the workspace. The contract is TypeScript:

```
portcullis/compose/panel-frontend/src/types.ts    520 lines
portcullis/compose/panel-frontend/src/api.ts       71 lines
servitor/ui/src/types.ts                          432 lines
servitor/ui/src/api.ts                            970 lines
```

There are already hand-written mirrors, e.g. `SRC_MAX_BYTES` in `panel-frontend/src/gen.ts` with the comment “The per-picture/mask input cap (`gen_jobs.EDIT_INPUT_MAX_BYTES`)”.

The structural fix: FastAPI already exposes an OpenAPI schema at runtime but we don’t export it. We can generate both the TypeScript and Kotlin clients from it.

### LAN DNS override: match the domain, not a hostname list

Every routed hostname is `*.pietrasik.top` or the bare domain, so the override is a suffix match: anything ending `.pietrasik.top` resolves to the LAN address when the probe says home, everything else goes to system DNS. No list to bake, fetch or keep in sync, and a new subdomain works with no client change.

Public DNS never returns the LAN address — `*.pietrasik.top` CNAMEs to the apex, which is the WAN address — so system DNS yields the public address on every network and the override is never redundant at home. (The dev container resolves `10.0.0.187` only because `tools/panel-hosts.sh` pins its `/etc/hosts`, so it cannot answer this.)

It is the client encoding the server’s own rule — `access_control` ends in `*.pietrasik.top → two_factor`, and a new subdomain is private-by-default. `portcullis/compose/traefik/dynamic/*.yml` is still the truth about what is routed (`auth. llm. panel. search. searx. servitor. tp2. tp2-1. tp2-2. tp4. writer. www`), and `portcullis/tools/panel-hosts.sh` still pins `/etc/hosts` from a checkout because the router won’t hairpin NAT — but neither constrains the app.

### LAN resolution: probe, don’t identify

No VPN. The in-app DNS override is the whole mechanism, so the only real question is when to apply it.

Don’t try to determine *am I on the home network*. Determine *can I reach the server at its LAN address*. Only the second one matters, and it is the one we can actually test.

**Layer 1 — probe on network change, and probe first.** On `NetworkCallback.onAvailable`, probe the LAN IP asynchronously with a ~1.5s timeout and cache the verdict against that `Network`. Requests use the override iff the cache says yes for the current network.

The probe is a bare TCP connect to `10.0.0.187:443` and nothing more. It does not need to verify *which* machine answered, because that address is a static lease set in the router — the thing at that IP is always the server. A successful connect also happens to mean Traefik's listener is up, which is the other thing worth knowing.

**`ACCESS_LOCAL_NETWORK` gates the probe.** Android 17 blocks local network TCP for anything targeting SDK 37, behind a runtime permission in the Nearby devices group. It applies to every networking API, OkHttp included, and a blocked connect surfaces as a **timeout** — the same shape as a dead server. Without the permission the probe therefore always answers “not home”, and the app still works off-home, so the failure only shows up at home and looks like a wrong diagnosis rather than a missing grant. Check the permission before believing a negative verdict; ask for it on first run with a rationale, since Android 17's reset-counter strategy allows a re-prompt once the app has explained itself.

**Layer 2 — cold start waits for the probe.** Requests made before the probe returns wait for it, bounded by the same ~1.5s. Going to the public address first would cost a TCP timeout at home to learn what the probe already knows.

A TLS error or a 5xx means we reached something — never read those as “not home”.

**Layer 3 — manual.** Auto / LAN-only / Public-only, showing the current verdict and the IP it settled on, so a wrong decision is visible without attaching logcat.

Do not copy `tools/panel-hosts.sh` — it pins unconditionally because the machines it configures are permanently on the LAN. The phone moves. Keep this as “prefer the LAN address when reachable”, never a permanent map. Read the LAN IP from `PANEL_SERVER_IP` rather than hardcoding it — that is the env var `portcullis/tools/panel-hosts.sh:48` already uses, with `10.0.0.187` as its fallback default. That address is a static lease in the router, so it does not drift.

An APK has no environment, so `:app` injects it: `buildFeatures { buildConfig = true }` plus `androidComponents.onVariants { variant.buildConfigFields.put(...) }`, from `providers.environmentVariable("PANEL_SERVER_IP").orElse("10.0.0.187")`. It belongs in `:app` rather than `:core-network` because the address is product knowledge, and `:core-*` must not have any.


### The Authelia login flow

Two JSON POSTs and a cookie jar; no WebView. Verified against the live portal 2026-12-10.

```
POST /api/firstfactor       {username, password, targetURL, keepMeLoggedIn}  -> 200  level 1
POST /api/secondfactor/totp {token}                                          -> 200  level 2
POST /api/logout                  (no body)                                  -> 200
```

- Both calls are required. The password alone leaves `authentication_level: 1`, which Traefik’s `two_factor` policy rejects.
- The TOTP call regenerates the session cookie; the second `Set-Cookie` replaces the first.
- One cookie throughout: `authelia_session`, `domain=pietrasik.top; path=/; HttpOnly; secure; SameSite=Lax`. No CSRF token is needed on this path.
- `keepMeLoggedIn: true` is what buys the 90d cookie; without it, 30d.
- 401 means the password was wrong, a wrong code is a 403. The 403 body reuses Authelia’s generic “please retry later” string, so don’t read it as rate limiting.
- `X-Requested-With: XMLHttpRequest` is what turns a 302 into the 401 that `:core-auth` can act on.
- `GET /api/state` returns 200 with `authentication_level: 0` for anonymous callers, so a 200 is not proof of a session.
- An empty `targetURL` is accepted; the app never follows a redirect, so there is nothing to target.

### The stored session

The vault holds one thing: the `authelia_session` cookie, encrypted with a Keystore AES-GCM key and
written to `noBackupFilesDir`. `EncryptedSharedPreferences` is not an option — Jetpack Security
deprecated every API in 1.1.0 and that is its final release.

A Keystore key does not survive a restore, so an undecryptable blob means "signed out", not a crash.

Two Keystore facts the code depends on:

- It rejects a caller-supplied IV (`Caller-provided IV not permitted`), so let the provider choose
  one on encrypt and read it back with `Cipher.getIV()`.
- `Cookie.expiresAt` is milliseconds, not seconds.

### Biometric gating needs both key flags

`setUserAuthenticationRequired(true)` and `setUserAuthenticationParameters(timeout, types)` are not
redundant: the parameters say *how* a key authenticates and authorize nothing on their own. A vault
that sets only the parameters stores the session ungated, and a test that only checks a round trip
still passes — assert that the gated vault refuses instead.

Saving is a key operation like loading, so `save()` fails the same way when the window is shut.
The window is 300s from the last authentication, so one prompt covers an episode including the
login's save; prompting separately at save time was rejected as annoying, and the cost is that a
phone picked up while unlocked stays readable for five minutes.

`Locked` and `Absent` stay distinct: reporting a locked session as absent costs a password and TOTP
when a fingerprint would have been enough.

### Unlocking

`androidx.biometric:biometric:1.4.0` (stable December 2026) exposes
`registerForAuthenticationResult()` against `ComponentActivity`, so no `FragmentActivity` conversion
is needed. It is built on the Activity Result API, so the launcher is registered while the activity
is created and launched later.

## Phased approach

Phases are numbered from zero — phase 0 is the toolchain, not a warm-up before phase 1.

- [x] 0. Prove out the toolchain and wireless adb loop
- [x] 1. `:core-network` (mostly JVM unit tests)
- [x] 2. `:core-auth` — client, cookie jar, vault and unlock prompt, verified on the phone
- [ ] 3. Simple read-only overview screen
- [ ] 4. GPU controls and whitelisted actions (honour `confirm` from `panel-do --list`)
- [ ] 5. Servitor UI and background service
- [ ] 6. VNC panel — OkHttp WebSocket + minimal RFB decoder (evaluate vernacular-vnc first)
- [ ] 7. Armarium
