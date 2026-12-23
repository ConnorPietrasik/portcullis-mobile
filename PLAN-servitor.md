# Servitor

Remaining build order. `AGENTS.md` carries the constraints.

## Order

9. Settings. Frames on or off, default off: a `FramesPref` holder in `:feature-servitor` over the same `servitor` DataStore as `Bodies` — expose `Context.servitorStore` as `internal` and have its `Context` constructor use it; no second `preferencesDataStore`. `:app` provides it as a singleton like `Bodies`. Off on entry sends no watch ask and fetches no frames; flipping on sends `watch(true)` when on a `browser` session's screen with the tail open; flipping off while watching sends `watch(false)` and stops fetching. The screen for the two body settings `Bodies` already stores — tool bodies and reasoning, each Auto / Always / Never, both Auto by default.
10. Browser control: only for sessions with `browser` true. Ensure (`POST …/browser`, idempotent) / stop / wipe (confirm first — wipe deletes the slot's durable profile: saved logins and credentials), and hand back — view the note from `GET …/browser`'s `handoff`, clear it with an empty/null/whitespace note `POST …/browser/handoff` (only a human clears it; clearing may stop the browser if the process is gone). Re-read `GET …/browser` after each of ensure / stop / wipe / handoff-clear. Interactive input is §11.

11. Interactive browser. Only for sessions with `browser` true. Hand-written RFB over the shared `OkHttpClient` (`newWebSocket`): the route is absent from the OpenAPI, so nothing is generated and no VNC library is taken. Handshake: answer the server's `RFB 003.008` with the same version, choose security type None only (x11vnc runs `-nopw`), send ClientInit shared, then SetPixelFormat (32-bit, depth 24, big-endian flag clear, true-colour, 8-bit channels at shifts 0/8/16), SetEncodings Raw, CopyRect, Hextile, and incremental FramebufferUpdateRequests. Decode Raw and CopyRect into the framebuffer and Hextile tiles into it; `DesktopSize` resizes and re-requests, `Bell` is ignored, `ServerCutText` goes to the local clipboard. Input: pointer events (tap, drag, buttons, coordinates scaled to the framebuffer) and key events as X11 keysyms. A dropped connection re-opens while the viewer is open. Close codes: 4404 (released or no browser) and 4409 (no plan) end the viewer, 4503 means x11vnc never answered within the server's budget, 1011 is a pipe failure. While the WS viewer is open, stop fetching cast frames (§8) without sending `watch(false)`; closing the viewer resumes §8/§9 behaviour.

## Bytes

- Thumbs answer `Cache-Control: private, no-cache` with an ETag naming the bytes; frames answer `no-store`. Coil 3 reads neither — it writes on the status code alone — so the request carries the identity instead.
- Store the ETag the server last sent and return it as `If-None-Match`; never build the version name yourself. OkHttp sends no `If-None-Match` of its own, so the caller holds the validator. The thumb route validates both names and answers a 304 with the current one, so a sha landing costs nothing.
- Frame requests go through the shared `OkHttpClient` (which has no `Cache` configured), not Coil, so no disk cache is involved.
- The shared `ImageLoader` caches every response because a Panel artifact is immutable. A Servitor outbox file is not — the agent rewrites it, and it can vanish between the gate and the read — so there the version key is what makes caching safe. Drop the session's tracked keys on release (§6b: own release done, global `released`, or a session-gone 404): a released session's bytes no wire frame will mark stale.
- A file's sha filling in needs no re-list; it rides `files_changed`.
- Uploads are the staged resumable upload (`POST sessions/{sid}/staged`, `PUT sessions/{sid}/staged/{upload_id}/chunk?offset=…`, `POST …/staged/{upload_id}/complete`), 1 MiB chunks: a dropped chunk resumes from the server's size (409/499 carry it), and cancel is `DELETE …/staged/{upload_id}`. Servitor has no size gate, so nothing forces a re-encode; shrinking is the human's choice per upload, never a default.
- Listings revalidate with one `Held` per route, keyed in a map where the route varies: by `sid` for session files and the per-session model catalog, by `status` (including `null`) for `/learnings`, one each for `GET /files` and `/files/lib`. A 304 leaves the last answer standing. `Held.apply` replaces the body keeping the validator, for the `files_changed` delta: the delta-applied body stands until the next 200 (the server's ETag is a hash of the current listing, so a revalidation after a delta normally returns 200); a 304 after a delta drops the Held entry.

## Rendering

- Syntax highlighting: add `multiplatform-markdown-renderer-code` at the renderer's version and register `highlightedCodeFence` / `highlightedCodeBlock` in `markdownComponents`, alongside the table override. Theme follows dark mode.

## Sessions

A capability set is a create-time choice and never moves afterwards: offer a preset (shipped or human-saved) or a closed atom set. Show what a session launched with, read-only, from `GET sessions/{sid}/capabilities` (preset, atoms, tools, prompt, `browser` / `lib`). Presets (and `default_preset`, which may be `null`) come from `GET /capabilities`; there is no presets list endpoint.
