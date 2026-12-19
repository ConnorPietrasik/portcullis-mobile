# Servitor

The build order, and the wire facts it rests on. `AGENTS.md` carries the constraints.

## The wire

`spec/servitor.openapi.json` is the server's own document copied verbatim, which `dev/openapi.sh --check` holds it to. What the order below rests on, beyond that: a `gap` frame means the position is gone, so the fetch happens again. The ask on screen is compared entry by entry against the one the snapshot and the stream were opened with: an entry they do not carry re-fetches `messages`, since a snapshot never holds a body it was not asked for; an ask that moved otherwise re-opens the stream. Closing a `think:` entry does neither — a frame names no message. A file's sha filling in needs no re-list; it rides `files_changed`.

## The order

1. `ServitorApi` + `SERVITOR_API`, and the sessions screen. The host is `servitor.$DOMAIN`, and unlike `PANEL_API` the base carries no `/api/`, so paths read `api/v1/...`. The list is fetched on open.
2. SSE reader in `:core-network` — resume, cancel, backoff — with unit tests. The one stage with no screen: it yields events and resumes, and what a `gap` frame means is `:feature-servitor`'s to decide, since `:core-*` must not know which product it serves.
3. Sessions list on `/api/v1/events`, whose `?kinds=` is comma-joined where a `?want=` takes one parameter per entry: `started`, `released`, `session_renamed`, plus the run-state kinds behind a card's state and busy (`agent_start`, `agent_end`, `interrupted`, `respawned`). A rename and an autoname are the same kind.
4. Session detail: messages then the live tail, prompt / steer / abort.
5. Extension dialogs, and the browser handoff badge.
6. Files: list, download, thumbs, keep / lib, one-shot upload.
7. Session controls: model, stable, fork, presets, learnings queue.
8. Browser: ensure / stop / wipe, and watch frames into a canvas. The WS viewer is NOTES.md's, still unplanned.
9. Settings: frames on or off, wifi vs cellular behaviour.

## Bytes

Thumbs answer `Cache-Control: private, no-cache` with an ETag naming the bytes; frames answer `no-store`. Coil 3 reads neither — it writes on the status code alone — so the request carries the identity instead.

Store the ETag the server last sent and return it as `If-None-Match`; never build the version name yourself — reproducing the server's `size-mtime` string means matching Python's float formatting, for no gain. The thumb route validates both names and answers a 304 with the current one, so the sha landing costs nothing. Frame requests turn the disk cache off.

The shared `ImageLoader` caches every response because a Panel artifact is immutable. A Servitor outbox file is not — the agent rewrites it, and it can vanish between the gate and the read — so there the version key is what makes caching safe, and it says nothing about a released session, whose bytes no wire frame will mark stale. Drop the cache on release.

Uploads are the one-shot `POST sessions/{sid}/files/upload`, and a picture goes as picked: Servitor has no size gate, so nothing forces a re-encode, and the agent reads screenshots and text. Shrinking is the human's choice per upload, never a default. The server also has staged resumable upload (`POST sessions/{sid}/staged`, `PUT sessions/{sid}/staged/{upload_id}/chunk`); the phone does not.

## Sessions

A capability set is a create-time choice and never moves afterwards, so the phone offers a saved preset or nothing and leaves the atom-level picker for later. `release` is in the UI from the start: the server reaps for itself, and this is the only cleanup path a human has. The slot pool is 16.
