## Context
Two self-hosted projects on one home server, behind the same Traefik + Authelia reverse proxy, in separate git repos checked out side by side. They share the shape of their API and their security model:

### Portcullis

The home server management panel: AMD Radiance GPU management for chat LLMs and media generation, plus whitelisted privileged host actions.

The frontend is a React SPA built to static files and served by nginx in the `panel-web` container at `panel.pietrasik.top/`. FastAPI is a separate thing: `panel-api`, a host service bound to `172.17.0.1:8010` and reached at `panel.pietrasik.top/api` — a host-only bind, deliberately not routed by Traefik. Privileged actions are run by a Go executable (`panel-do`) that can only be called as `sudo -n panel-do`, which checks an allowlist of actions and arguments.

### Servitor

A home assistant with coding capabilities: a phone-usable webapp driving a `pi` agent inside a KVM guest. What matters for the Android app:

- Servitor authenticates no user by design; the reverse proxy is the only gate. Authelia authenticates the user and Traefik injects an edge credential the app re-verifies on every request.
- Uploads are resumable (chunks to offset X; a resume that would splice two different files is rejected), metered — we're on a metered link — and cancellable.
- Sessions are long-running (`pi` RPC over SSE) with a human watching, steering and aborting. Dropping a connection never cancels the stream; aborting is explicit.
- The KVM session's browser is viewable over noVNC (`ui/src/components/Browser.tsx`): one websocket, alive exactly as long as the panel is open (a dropped viewer is a dropped SSE).

## Decisions already made (and why)

### Single app for all services

Portcullis and Servitor have the same reverse proxy shape, so Authelia session management, credential vaulting and the LAN DNS override live in one place. The client never holds a service edge key — Traefik injects those, so the only credential the vault needs is the Authelia session.

Packaging them together creates no privilege problem — authorization is enforced at the edge, so a non-admin hitting a privileged section gets a 403 from Traefik regardless — and no crash blast radius, because the "different services" are navigation, not processes. The usual reasons for one app per service don't apply: one household, sideloaded, and the UI ships on the server, so we release when the servers deploy.

### Gradle modules so we can split later

```
:app                shell, nav, DI — the only thing that builds an APK
:core-network       OkHttp client + custom Dns override, LAN reachability probe
:core-auth          Authelia login flow, session persistence, biometric unlock
:core-ui            theme, nav scaffold, offline/error screens
:feature-panel      Portcullis, generated from panel-api's schema
:feature-servitor   Servitor, generated from its schema
```

Rules to avoid a "god app":

- `:core-*` modules must never know which product they're serving
- `:feature-*` modules never touch credentials directly, only via `:core-auth`

So any feature can be lifted into a standalone APK by swapping out `:app`, and a later service is a new `:feature-*` module plus its vendored spec — nothing in `:core-*` changes to admit it.

### Native UI, not a WebView wrapper

What the WebView can't do is the Servitor-specific features: background service, resumable chunked uploads, byte metering and notifications — the most valuable part of the app.

WebView is also a large attack surface, and you fight it to persist Authelia session state — a poor match for a codebase this deliberate about attack surface (no docker.sock mounted anywhere).

The one thing that looked like it forced a WebView — the noVNC panel — turns out not to. See below.

What native UI costs is that glue code, not the API surface: the client is generated from the exported schema, so there is no fourth hand-written copy of the contract to drift.

### The VNC panel doesn't need a WebView

Servitor's viewer endpoint is raw RFB bytes tunneled over a WebSocket, not a proprietary protocol:

```
app/api/app.py:44    WS /api/v1/sessions/{id}/browser/ws  (RFB bytes to the slot's x11vnc)
app/iso/browser.py   viewer rides the app's own port as a proxied websocket
```

The transport is then just a WebSocket, which OkHttp handles and therefore gets the DNS override for free. A WebView would not: it uses system DNS, `okhttp3.Dns` does not apply, and `shouldInterceptRequest` cannot intercept WebSockets. The likely use case — the agent hits a captcha and you take over from the phone — happens on home WiFi, so a WebView would fail in exactly the case it exists for.

So: OkHttp WebSocket to the RFB endpoint, decode, render into a Compose canvas.

No full RFB implementation is needed. The client advertises its encodings and x11vnc honours that set — Raw + CopyRect plus one compressed encoding (Hextile is simplest; ZRLE if bandwidth matters) covers a console view.

Library landscape, checked December 2026 — no drop-in:

- `libvncclient` — no client-side WebSocket support (server-side only), so a separate WS→TCP bridge.
- `tigervnc-java-oculix` (Apr 2026, the newest option) — pure Java RFB, but GPL v2, and its headless API renders into `java.awt.image.BufferedImage`, which Android does not provide. Only the protocol layer would port.
- `shinyhut/vernacular-vnc` — MIT and pure Java, so the best fit legally and on-platform, but stagnant. Worth a short evaluation before writing anything.
- RealVNC SDK — commercial, ships a native `.so` into `jniLibs`.

Evaluate vernacular-vnc first, otherwise write the minimal decoder.

### Dev builds have a different Android application ID

Debug builds get `top.pietrasik.portcullis.dev`. It is a separate package, so it installs alongside other builds and uninstalling it can't touch them.

### Toolchain versions

Installed to `/dockerx/devkit`, outside the repo — README.md covers the layout and why. Pinned in `dev/toolchain.env`, with `dev/doctor.sh` checking those pins against the Gradle wrapper and the version catalog. Checked 2026-12-10:

| | | |
|---|---|---|
| JDK | **27** | the newest GA release; only runs build tooling |
| Gradle | **9.9.4** | coupled to the JDK, see below |
| AGP | **9.5.3** | current stable; max API 37 |
| Kotlin | **2.5.0** | pinned by the compose-compiler plugin — AGP 9 has built-in Kotlin, no `kotlin-android` |
| Compose BOM | **2026.12.00** | Compose 1.13.1 |
| compileSdk | **37.1** | minor level; the BOM's AAR metadata requires ≥ 37.1 |
| minSdk / targetSdk | **37** | cannot carry a minor level |
| build-tools | **37.0.0** | AGP defaults to 36.0.0 and installs it quietly unless pinned |
| okhttp | **5.5.1** | |
| kotlinx-serialization | **1.13.0** | the generated models are `@Serializable` |
| coroutines | **1.11.0** | the `-android` flavor, so a consumer never hits a missing Main dispatcher |
| JUnit | **6.1.3** | Jupiter, via `useJUnitPlatform()` |
| navigation3 | **1.2.2** | the newest stable; 1.3.0 is alpha |

OpenAPI Generator (**7.28.0**) generates the models, and is pinned in `dev/toolchain.env` beside the other build tools rather than in the catalog: it is run by hand, not on every build.

Gradle can only run on JVM 27 from 9.8.0, so AGP 9.5.3's default Gradle 9.6.0 cannot run on the current JDK; AGP sets no JDK ceiling, so current Gradle is the pair that admits it. Fallback if it misbehaves: 9.8.x + JDK 27, then 9.6.0 + JDK 25.

JDK 27 is the ceiling, not a lag: JDK 28 is in rampdown with GA in March 2027, and Gradle 9.9.4 states that JVM 28 and later cannot run it. Everything else in the table is the newest stable — the newer things that exist are alphas, RCS and milestones (AGP 9.6.0-alpha09, activity-compose 1.14.0-alpha03, lifecycle 2.12.0-alpha07, JUnit 6.2.0-M1), which is what "nothing to bump" looks like here rather than a stale pin. The one that was stale — Gradle 9.9.3 against 9.9.4, released the day after the pins were checked — is now current.

`compileSdk` takes a minor level, in every module:

```kotlin
compileSdk {
    version = release(37) { minorApiLevel = 1 }
}
```

Plain `compileSdk = 37` means 37.0 and fails `checkDebugAarMetadata`. The phone is on 37.0, and lint fails the build on any 37.1-only API — which is what the Definition of Done already requires.

`sdkmanager` is deprecated in favour of a new `android` CLI; bootstrap keeps the old one because it works.

### SDK floor is the device, not a compromise

The target device is a Galaxy S24+ (`e2q`), Android 17, OneUI 9, patch 2026-11-05, `sdk_full` 37.0 — so the floor is API 37 and nothing older installs. A single-device sideloaded app skips a lot of work: no `Build.VERSION.SDK_INT` branches, no legacy biometric fallbacks or storage paths, and current foreground service rules rather than the current ones plus three historical variants.

### Development loop, and why no emulator

Builds run from this dev container, which has direct LAN access (10.0.0.11/24, `br0`) and can ARP neighbours, so wireless `adb pair` / `adb connect` work unrooted. `dev/device.sh` covers install, logcat, screencap, tap and instrumented tests — see README.md.

No emulator, because most of this is JVM-testable: the `Dns` override, the reachability probe, everything else in `:core-*`. What genuinely needs the phone is Keystore-backed secrets and biometrics, notifications for the background service, real DNS on real WiFi, and judging whether the first-run Authelia TOTP and biometric setup look right.

Gotchas:

- adb's identity key lives in `$HOME/.android`, on the container's ephemeral overlay; `/dockerx` is the host disk. `dev/env.sh` symlinks it into `$DEVKIT`, so pairing once is enough — without that link every new container is a stranger needing a fresh code from the phone's screen.
- An explicit `adb connect` plus the phone's mDNS advertisement are two transports for one phone. `device.sh` resolves a serial and prefers mDNS, falling back to the last endpoint that worked.
- `connectedDebugAndroidTest` uninstalls the app when it finishes.
- `dev/device.sh install` always builds. Guessing whether the APK on disk is stale installs last week's code.

### Don't worry about bricking the phone

`adb install`, `adb push`, `adb logcat` and Gradle debug builds cannot brick the phone.

Storage is a real risk, and the server has an even bigger blast radius: Servitor spawns root agents in a KVM guest with a content-addressed blobstore on `/var/lib/servitor`, so a client bug that fills the disk takes down running sessions.

Write test fixtures to `context.cacheDir` (the OS evicts it under storage pressure), never external storage, with a hard byte limit in the harness — the services have no caps by design, and the harness is where a cap belongs.

Test on stubs first where feasible. There is no local Servitor to fall back on — it drives `pi` in a KVM guest, the image is a multi-GB root build, and the dev container has no `/dev/kvm` — so stubs carry the intricate parts (chunked uploads, metering, SSE reconnect on `Last-Event-ID`) and the real server gets a careful manual pass.

## Open questions and risks

### We own every repo in the workspace

Portcullis, Servitor and the edge config are ours. "The server would need to change" is therefore not a constraint on this app — it is a to-do in a repo next door. Where a question below resolves to "the server should expose X", exposing X is the fix, and because the repos are adjacent both sides can move together.

One of those fixes is still worth naming:

- Authelia is ours too. If the built-in portal proves undrivable from OkHttp, adding an `identity_providers:` section is a config change on a service we run — cheaper than the WebView exception, and worth trying before conceding it.

### The contract is exported, both halves

Both services export their schema with `make openapi`, committed next to the service:

```
portcullis/panel-api/openapi.json    32 paths, 39 operations, 74 schemas
servitor/openapi.json                55 paths, 62 operations, 91 schemas
```

The app generates from its own copies in `spec/`, so a lone checkout still builds; `dev/openapi.sh --check` fails when a copy differs from the checkout it came from, or when the committed models are stale against `spec/`.

Responses are described by one model per body — `panel-api/schemas.py`, `app/api/models.py` — attached through `responses=` and never `response_model=`, so a model can neither drop an unlisted key nor turn an odd reading into a 500. Describing the wire without owning it puts the burden on each server's suite: `extra="forbid"` against real producer output, a route census in both directions, and a staleness gate (`make test` for panel-api, `make check` for servitor) that fails the build rather than lying quietly.

36 of 39 panel-api operations and 55 of 62 servitor operations answer a model; the rest answer a media type — SSE streams, a JPEG frame, zip archives, artifact and file bytes. Servitor's websocket viewer has no OpenAPI medium at all, and a test pins that absence, so phase 8's RFB endpoint is hand-written whatever else is generated.

panel-api serves no schema over HTTP — `docs_url`/`redoc_url`/`openapi_url` are off — so its export builds the app in-process. Servitor's defaults leave `/openapi.json` and `/docs` up behind the edge credential, but for both the committed file is the review surface for an API change.

Two gaps a generated client inherits:

- **Streams.** An SSE frame is a media type and an example, so the resume contract (`Last-Event-ID`, the `gap` frame, the `?want=` filter) lives in a docstring rather than a schema.
- **Auth.** Neither document declares a `securitySchemes` entry, because the session is the edge's.

Refusals are no longer one of them: both documents name a model for every one — `Detail` on all 157 of panel-api's — and servitor adds `ServerError` on a 500, `499 → UploadResumable` on both upload routes and `409 → StagedOffset` on the splice. The ten `304`s carry no body by design.

Generating the Kotlin models from these files is what retires the fourth copy: `types.ts` and `api.ts` stay the browser's mirror and the app reads generated types.

### Generated models, a hand-written client

OpenAPI Generator 7.28.0, `kotlin` generator, models only. `dev/openapi.sh` runs it and repairs the output. Sources are committed rather than generated at build time, so the diff is the review surface, as `openapi.json` is on each server — which is also why the repair is part of that command and not a step to remember: regenerated sources without it do not compile.

Free-form values are the generator's weak spot, in three shapes, none of which survives contact with kotlinx-serialization:

- `Map<String, Any>` crashes the plugin's IR backend rather than failing to compile
- `additionalProperties: true` on an object that also declares properties emits a `HashMap<String, Any>` supertype call that is not valid Kotlin
- a bare `Any` needs the same treatment as the first

`JsonElement` is the same wire shape and serialises natively, so the repair retypes all three. The extra keys the dropped supertype would have carried are unreadable anyway: `apiJson` ignores unknown keys. The `@Contextual` the generator sets is only load-bearing beside an untyped `number` — the one type this `Json` cannot resolve at compile time — so the repair strips it everywhere else, where the plugin ignores it but the model would lean on fallback behaviour; a guard fails the repair on any `@Contextual` shape it does not recognise, so a generator change surfaces there rather than at runtime. Nullable fields also arrive without a default, and a blanket one would make an absent field and a null field the same thing; the spec's `required` list is what separates them, so only a field the document marks optional gets `= null` — a payload that drops a required-nullable key fails to decode, because that is a contract violation and not a reading. The same pass drops the imports the generator stamps into every file but the file never names.

A union is a fourth weak spot, of a different kind: the generator merges an `anyOf` — named or not — into one class whose required fields are every member's required fields, so no member's payload decodes. Servitor's panel-action route answers one of four disjoint shapes, and its document describes them as one flattened model, `PanelActionResult`, every field optional, which each of the four decodes as.

The fifth is the only one that compiles, so only a payload catches it: an object whose `additionalProperties` is a string enum arrives as its value type, the map dropped. `LlmSettings.status` is an object of instance names to up/down/unknown and generated as the enum alone, which decodes nothing at all. The generated shape looks well formed, so the repair asks the spec which fields those are rather than guessing from the output; both `LlmSettings` and `LlmSettingsSaved` carry it and panel-api is the only document that does.

`packageName` must not end in `.models` — the generator appends it. There is no tag filter: `FILTER=tag:…` is an allowlist that marks non-matching operations `x-internal`, and it prunes models not at all, so on a models-only run it is inert.

Models land in the feature module that owns the service, since `:core-*` must not know which product it serves. Hand-written code for a feature lives beside — never inside — the generated `models/` package, which is the only thing `dev/openapi.sh` wipes.

No generated API classes. The generated `ApiClient` routes a 304 into its `ServerError` branch, and the gen endpoints answer 304 on every idle tick, so the overview screen would throw on its first idle poll. `:app` assembles one client that already carries the DNS override and the session cookie jar; the generated one takes a bare `Call.Factory` and wants neither. Requests, the 304 rule and error mapping stay ours.

### The request layer

One `Json` in `:core-network` serves every module, and needs exactly one serializer: an untyped `number` generates `@Contextual BigDecimal`, which compiles and then fails at runtime. The contextual one keeps the number's scale rather than round-tripping through `Double.toString()` — `63.50` stays `63.50`, though exponent form flattens (`1.7e3` goes out as `1700`). Which side owns which test follows the same rule — `:core-network` tests the `Json` configuration against fixtures it declares itself, and each `:feature-*` tests its own models against real server payloads once the screen that reads them is built.

The calls are ours, and they are coroutine-based, bridged over OkHttp's callbacks so that leaving a screen cancels the request. On a metered link that is the difference between a stopped poll and a finished download.

One sealed outcome — success, no-content, not-modified, refused — and transport failures throw. A 304 and a 401 are things a screen branches on; dead WiFi is not. No route answers a 204 today; the first that does lands as a value, not an empty-body exception. Every call carries `X-Requested-With: XMLHttpRequest`, because that is what makes Authelia answer an expired session with a 401 instead of a 302 into the portal — a redirect OkHttp would follow into a 200 of HTML. `:core-auth`'s login client already relies on the same trick.

The caller owns the ETag: `:core-network` takes `If-None-Match`, hands the current one back on a success and reports `NotModified` without reading a body, and each repository picks its own poll interval. Nothing retries a POST, because the action and GPU endpoints are not idempotent.

None of the overview's six endpoints revalidate — the `ETag`/304 in the document is on the gen endpoints — so the overview polls unconditionally and has no etag to hand back. Sending `If-None-Match` to a server that does not revalidate would cost bytes on a metered link and buy nothing.

A polled screen keeps the last body beside the last failure rather than replacing it, so the panel blipping shows an old reading labelled as old instead of a blank section; loading is the only state with nothing to show. The intervals are the web Overview's floors, which is as far below as a phone on a metered link should go — and `/api/procs` is the one that is not polled until the list is opened.

Base URLs come from the app, since neither document declares a `servers` block. Both hostnames — `panel.pietrasik.top/api` and `servitor.pietrasik.top` — already sit under the `*.pietrasik.top` suffix rule, so the LAN override reaches them with no client change.

### The home screen stays thin

Home is reachability plus navigation. The panel's own Overview polls six endpoints, the fastest every 2–3s, and reproducing it would drag the polling and ETag machinery into the first UI phase on a metered link. Stats get their own screen.

### A Compose field is not an autofill target until it says so

Autofill in Compose is opt-in per field, through a `contentType` on the modifier: `ContentType.Username` and `ContentType.Password` on the sign-in form. A field without one is invisible to the credential manager, which then fills whichever field it can reach — a password typed into the username box is what that looks like from the phone. `OutlinedSecureTextField` is not the culprit, and going back to `PasswordVisualTransformation` would not have fixed it; the missing semantic is.

The TOTP field gets no content type. `ContentType.SmsOtpCode` means an SMS code, not an authenticator one.

### The launcher icon

`res/mipmap/ic_launcher.xml` is an adaptive icon. The background is a raster fire at five densities; the foreground is one VectorDrawable holding the stone gateway and the gate. They share a layer on purpose — a launcher parallaxes the two independently, so splitting them would slide the gate out of its arch.

An adaptive layer is 108dp but only the inner 72dp survives masking; the outer 18dp is parallax bleed that launchers crop away. All geometry lives inside that window. Building across the full 108dp puts the arch in the bleed and the launcher shows two slivers of stone at the edges.

A `<path>` with `strokeColor` and no `fillColor` gets filled, so a closed stroke path paints over the arch opening. Draw such edges as even-odd rings.

The gate's uprights run up into the arch and are trimmed to the opening by a `clip-path`, which is what lets the lattice follow the curve.

`IconRenderDeviceTest` draws the real drawables on the phone and asserts pixels. Every failure above is invisible off-device — a preview renderer reads a stroke as a stroke, Android does not — so trust that test over any local rendering.

### The palette is the icon's

`PortcullisTheme` in `:core-ui` is the only source of colour. Its values are the icon's — fire `#3F0D77` over stone `#32313A`, `#0A0612` at the dark end — lifted until they work as a Material3 scheme, so an identity chosen once in the artwork is not chosen again in code.

Dynamic colour is off. One user, and the wallpaper-derived pastel palettes are the look this app is not going for; `SystemBarStyle.auto` follows the theme rather than hardcoding light, and `values-night` exists because a light-only window theme flashes white on a cold start in dark mode.

Per-feature accents are deferred until a screen needs one. The mechanism is wrapping an entry's content in `MaterialTheme(colorScheme = ...)`, which Nav3 already scopes per destination, and a palette belongs in the `:feature-*` module that owns the product — `:core-*` never learns which is which.

### LAN DNS override: match the domain, not a hostname list

Every routed hostname is `*.pietrasik.top` or the bare domain, so the override is a suffix match: anything ending `.pietrasik.top` resolves to the LAN address when the probe says home, everything else goes to system DNS. No list to bake, fetch or keep in sync, and a new subdomain works with no client change.

Public DNS never returns the LAN address — `*.pietrasik.top` CNAMEs to the apex, which is the WAN address — so the override is never redundant at home. (The dev container resolves `10.0.0.187` only because `tools/panel-hosts.sh` pins its `/etc/hosts`, so it cannot answer this.)

It is the client encoding the server's own rule — `access_control` ends in `*.pietrasik.top → two_factor`, and a new subdomain is private-by-default. `portcullis/compose/traefik/dynamic/*.yml` is still the truth about what is routed, and `portcullis/tools/panel-hosts.sh` still pins `/etc/hosts` from a checkout because the router won't hairpin NAT — but neither constrains the app.

### LAN resolution: probe, don't identify

No VPN. The in-app DNS override is the whole mechanism, so the only real question is when to apply it.

Don't try to determine *am I on the home network*. Determine *can I reach the server at its LAN address* — only that matters, and it is the one we can test.

**Layer 1 — probe on network change, and probe first.** On `NetworkCallback.onAvailable`, probe the LAN IP asynchronously with a ~1.5s timeout and cache the verdict against that `Network`. Requests use the override iff the cache says yes for the current network.

The probe is a bare TCP connect to `10.0.0.187:443` and nothing more. It need not verify *which* machine answered: that address is a static lease in the router, so the thing at that IP is always the server. A successful connect also means Traefik's listener is up, which is the other thing worth knowing.

**`ACCESS_LOCAL_NETWORK` gates the probe.** Android 17 blocks local network TCP for anything targeting SDK 37, behind a runtime permission in the Nearby devices group, and it covers every networking API OkHttp included. A blocked connect surfaces as a **timeout** — the same shape as a dead server — so without the permission the probe always answers "not home", and only at home, where it reads as a wrong diagnosis rather than a missing grant. Check the permission before believing a negative verdict, and ask for it on first run with a rationale: Android 17's reset-counter strategy allows a re-prompt once the app has explained itself.

**Layer 2 — cold start waits for the probe.** Requests made before the probe returns wait for it, bounded by the same ~1.5s. Going to the public address first would cost a TCP timeout at home to learn what the probe already knows.

A TLS error or a 5xx means we reached something — never read those as "not home".

**Layer 3 — manual.** Auto / LAN-only / Public-only, showing the current verdict and the IP it settled on, so a wrong decision is visible without attaching logcat.

Do not copy `tools/panel-hosts.sh` — it pins unconditionally because the machines it configures are permanently on the LAN. The phone moves, so keep this as "prefer the LAN address when reachable", never a permanent map. Read the LAN IP from `PANEL_SERVER_IP` rather than hardcoding it — the env var `portcullis/tools/panel-hosts.sh:48` already uses, with `10.0.0.187` as its fallback default. That address is a static lease, so it does not drift.

An APK has no environment, so `:app` injects it: `buildFeatures { buildConfig = true }` plus `androidComponents.onVariants { variant.buildConfigFields.put(...) }`, from `providers.environmentVariable("PANEL_SERVER_IP").orElse("10.0.0.187")`. It belongs in `:app` rather than `:core-network` because the address is product knowledge, and `:core-*` must not have any.

### The Authelia login flow

Two JSON POSTs and a cookie jar; no WebView. Verified against the live portal 2026-12-10.

```
POST /api/firstfactor       {username, password, targetURL, keepMeLoggedIn}  -> 200  level 1
POST /api/secondfactor/totp {token}                                          -> 200  level 2
POST /api/logout                  (no body)                                  -> 200
```

- Both calls are required. The password alone leaves `authentication_level: 1`, which Traefik's `two_factor` policy rejects.
- The TOTP call regenerates the session cookie; the second `Set-Cookie` replaces the first.
- One cookie throughout: `authelia_session`, `domain=pietrasik.top; path=/; HttpOnly; secure; SameSite=Lax`. No CSRF token is needed on this path.
- `keepMeLoggedIn: true` is what buys the 90d cookie; without it, 30d.
- 401 means the password was wrong, a wrong code is a 403. The 403 body reuses Authelia's generic "please retry later" string, so don't read it as rate limiting.
- `X-Requested-With: XMLHttpRequest` is what turns a 302 into the 401 that `:core-auth` can act on.
- `GET /api/state` returns 200 with `authentication_level: 0` for anonymous callers, so a 200 is not proof of a session.
- An empty `targetURL` is accepted; the app never follows a redirect, so there is nothing to target.

### The stored session

The vault holds one thing: the `authelia_session` cookie, encrypted with a Keystore AES-GCM key and written to `noBackupFilesDir`. `EncryptedSharedPreferences` is not an option — Jetpack Security deprecated every API in 1.1.0 and that is its final release.

A Keystore key does not survive a restore, so an undecryptable blob means "signed out", not a crash.

Two Keystore facts the code depends on:

- It rejects a caller-supplied IV (`Caller-provided IV not permitted`), so let the provider choose one on encrypt and read it back with `Cipher.getIV()`.
- `Cookie.expiresAt` is milliseconds, not seconds.

### Biometric gating needs both key flags

`setUserAuthenticationRequired(true)` and `setUserAuthenticationParameters(timeout, types)` are not redundant: the parameters say *how* a key authenticates and authorize nothing on their own. A vault that sets only the parameters stores the session ungated, and a test that only checks a round trip still passes — assert that the gated vault refuses instead.

Saving is a key operation like loading, so `save()` fails the same way when the window is shut. The window is 300s from the last authentication, so one prompt covers an episode including the login's save; prompting separately at save time was rejected as annoying, at the cost of a phone picked up while unlocked staying readable for five minutes.

A first sign-in is the case with no earlier prompt to cover it. The cookie jar persists inside the HTTP call, so a shut window refuses the save from the middle of `firstFactor`; the sign-in screen reports that as unfinished rather than wrong, keeps the fields, and offers the prompt. A device that cannot authenticate at all gets an ungated vault, because a gated key there could never open.

**A poll inherits that boundary, and the jar absorbs it.** Authelia's session cookie is refreshed as it nears expiry — `inactivity: 30d` and `expiration: 30d` in the edge config — so an ordinary poll can answer `Set-Cookie` and reach `save()` with the window shut. The session in memory is valid and only the copy at rest is stale, so `SessionCookieJar` keeps it either way and records the refusal in `persistFailure` rather than throwing it into the call; the sign-in screen reads that same field after its own call, and nothing else has to know a save was refused.

`Locked` and `Absent` stay distinct: reporting a locked session as absent costs a password and TOTP when a fingerprint would have been enough.

The other end of the same boundary is a session the edge no longer accepts, which arrives as a 401 on a poll rather than a refusal to write. No retry brings it back, so the poll ends the session here and returns to the gate instead of leaving every section to say so — and the anonymous cookie Authelia attaches to a 401 would otherwise replace a real one in the jar. Authelia keeps sessions in SQLite, so restarting the portal does not produce a 401; one that arrives is a session that is genuinely gone.

A locked cold start prompts by itself rather than waiting to be tapped, so opening the app is the one place a prompt appears — and often not even there, because a key accepting `AUTH_DEVICE_CREDENTIAL` is satisfied by unlocking the phone. What the window never does is prompt on a timer: it is measured from the last authentication, and requests do not touch the key at all, since the jar decrypts once and serves from memory. The longer the window, the longer a phone picked up while unlocked stays readable, so 300s stays.

### `DEV_UNLOCK` drops the gate for dev builds

`DEV_UNLOCK=1 dev/build.sh` builds a debug APK whose session key is not bound to an authentication, so the stored session is readable by anything running as the app. It exists because an agent driving the phone through `dev/device.sh` cannot answer a prompt it did not know was up: the screencap of a biometric prompt is black, so the session stalls at `Locked` with nobody to tap it.

The switch is a `BuildConfig` field set only when `buildType == "debug"`, so the variable is inert in a release build. It is not a runtime preference and not a product flavor: the mode decides the key's alias at construction, and a key's authorizations are fixed, so the answer has to be known before the vault exists.

This drops the *client-side* gate only. The session is still Authelia's: the app needs a real `authelia_session` cookie, so dev mode still costs one password and TOTP, and a flip in either direction leaves the old blob undecryptable — `Unusable`, then sign in again. What it buys is that one sign-in lasting as long as the cookie (90d with `keepMeLoggedIn`) instead of a prompt every five minutes.

### Navigation 3, and the composition root in `:app`

Navigation is `androidx.navigation3`, not `navigation-compose`. Both are stable (1.2.2 and 2.10.2, checked December 2026) and about the same weight — neither drags in Fragments or Views — so the choice is about who owns the back stack. Navigation 3 hands it to the app as a list, which is the shape this app wants: the destination set is conditional (a locked vault, an empty one and a signed-in session are different apps), and long-lived entries (a session, a VNC stream) need the app to decide when one leaves the stack rather than express that as `popUpTo` options. `navigation-compose` stays the fallback if the back-handler edge cases below ever bite.

Keys are `@Serializable` because `rememberNavBackStack` saves the stack through a `PolymorphicSerializer`, and a key that is not serializable throws on the first rotation — not at navigation time, so a test that never rotates never sees it. Signing in is deliberately not a key: it is app state, and nothing behind the gate is reachable without a session.

Predictive back is the known weak spot, and mostly around *nested* `NavDisplay`s (b/501464529) — this app has exactly one `NavDisplay` and no nested graphs.

Dependency injection is a hand-written graph in `:app` — `AppGraph` builds the client, the jar, the vault and both API clients, and nothing else does. Hilt is not an option until upstream fixes it: 2.61 bundles a `kotlin-metadata-jvm` that caps at 2.4.0, so it fails against this project's Kotlin 2.5.0 (google/dagger#5415, open), and it would add KSP as another pin in `dev/toolchain.env`. The graph is under twenty bindings, which is where manual injection stops costing anything.

One `OkHttpClient`, built once: the LAN DNS override, the session cookie jar and every request share it. `LanOverride` exposes its `Dns` and stops building clients, because a second client is a second, separately unauthenticated identity.

### Unlocking

`androidx.biometric:biometric:1.4.0` (stable December 2026) exposes `registerForAuthenticationResult()` against `ComponentActivity`, so no `FragmentActivity` conversion is needed. It is built on the Activity Result API: register the launcher while the activity is created, launch it later.

## Phased approach

Phases are numbered from zero — phase 0 is the toolchain, not a warm-up before phase 1.

Phase 5 is the first screen that can fail, so the loading, empty and error treatment it needs lands in `:core-ui` rather than being invented by the feature that hits it: six polled endpoints each have a way to be down, and a treatment per screen is a treatment to retrofit six times.

- [x] 0. Prove out the toolchain and wireless adb loop
- [x] 1. `:core-network` (mostly JVM unit tests)
- [x] 2. `:core-auth` — client, cookie jar, vault and unlock prompt, verified on the phone
- [x] 3. Generated models from both `openapi.json` files, plus the `Json` config and the request layer in `:core-network`
- [x] 4. Nav scaffold, the sign-in screen and the home screen
- [x] 5. Portcullis overview screen, read-only — and a refused session persist must not fail the request that hit it
- [ ] 6. GPU controls and whitelisted actions (honour `confirm` from `panel-do --list`)
- [ ] 7. Servitor UI and background service
- [ ] 8. VNC panel — OkHttp WebSocket + minimal RFB decoder (evaluate vernacular-vnc first)
