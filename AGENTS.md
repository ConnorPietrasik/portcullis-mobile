# Portcullis Mobile

An Android app to allow Portcullis (and everything behind it) to be able to conveniently be used on a phone.

## Target

- Samsung Galaxy S24+ with Android 17 & OneUI 9
- Always prefer more up-to-date methods / tools; it is currently the end of 2026.
- Anything version-specific gets checked against the artifact or a source before it's written down

## Constraints

- API 37 is the floor. No legacy support / fallbacks: nothing older installs.
- The cellular link is metered. Minimize the amount of data used when on cellular.
- Portcullis, Servitor and the edge config are ours. "The server would need to change" is a to-do in a repo next door, never a constraint on this app.
- There is no emulator.
- Stub the intricate parts (chunked uploads, metering, SSE reconnect on `Last-Event-ID`) and give the real server a careful manual pass.
- Write test fixtures to `context.cacheDir`, never external storage, with a hard byte limit in the harness. Servitor's blobstore is on the server's disk and the services have no caps by design, so a client bug that fills it takes down running sessions.

## Structure

- `:core-*` must never know which product it is serving, and `:feature-*` never touches credentials directly, only via `:core-auth`. Any feature is liftable into a standalone APK by swapping out `:app`.
- One `OkHttpClient` for the whole app: the DNS override, the cookie jar and every request share it.
- DI is Hilt over KSP. `@Module`s live in `:app`; a class that only needs `@Inject constructor` wants nothing but `javax.inject` on its classpath, and a module that grows its own bindings takes the Hilt plugin and KSP with it.

## Rejected

- **A WebView**, for any screen. It uses system DNS, so `okhttp3.Dns` does not apply to it, and `shouldInterceptRequest` cannot intercept a WebSocket. If the Authelia portal ever proves undrivable from OkHttp, adding an `identity_providers:` section is a config change on a service we run, and cheaper.
- **`EncryptedSharedPreferences`**: Jetpack Security deprecated every API in 1.1.0 and that is its final release.
- **kapt**: incompatible with AGP 9's built-in Kotlin, so KSP is the only processor path.
- **`navigation-compose`**, for as long as there is one `NavDisplay`: predictive back is the known weak spot around nested graphs (b/501464529), and it is the fallback if nested graphs ever become necessary.
- **KSP's incremental processing** (`ksp.incremental=false` in `gradle.properties`): its classpath-snapshot diff throws and keeps throwing once a library module's output adds an entry to the processing classpath. The reason, the versions and the reproduction are in the comment beside that setting; it costs about a second here.

## Comments / Docs
- Write for a reader who has the file but not the conversation that produced it. Anything that only makes sense to someone who was here gets deleted.
- Comments / docs must be terse and only where really needed.
- Avoid restating code, mentioning history, or guarding against anything that isn't extremely likely to occur.
- State the rule, not the argument for it. A rejected alternative is worth keeping only if a future reader would otherwise "fix" it.
- Closing an open question means replacing it with the answer, not appending what you tried, what came back, or what you ruled out on the way.

## Dev
- Use dev/env.sh to get JDK
- Build for the phone with `dev/device.sh run`. A debug build stores the session ungated for convenience.
- Typing into the phone: `adb shell input text` takes one argument and the device shell splits it on spaces, so a literal space ends the string. Join words with `%s`, which `input` turns back into a space; a literal `%s` in the text has no escape, so split there. Read the field back with `uiautomator dump` before pressing anything.
- Where plans and reality differ, reality wins.

## Definition of Done
Must pass:
- dev/build.sh lint
- dev/build.sh test
- Sweep your changes to make sure no verbose comments / docs slipped by, and that nothing left behind only makes sense to someone who was here
- Install on the phone and visually verify that everything is good
- Sweep to make sure files you touched have trailing newlines
