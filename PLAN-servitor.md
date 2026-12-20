# Servitor

Remaining build order. `AGENTS.md` carries the constraints.

## Order

6. Files: list, download, thumbs, keep / lib, one-shot upload.
7. Session controls: model, stable, fork, presets, learnings queue.
8. Browser, view only: status read, and watch frames into a canvas.
9. Settings: frames on or off, and the screen for the two body settings phase 4 stores — tool bodies and reasoning, each Auto / Always / Never, both Auto by default.
10. Browser control: ensure / stop / wipe, and hand back (view + clear the handoff). The WS viewer is NOTES.md's, still unplanned.

## Bytes

- Thumbs answer `Cache-Control: private, no-cache` with an ETag naming the bytes; frames answer `no-store`. Coil 3 reads neither — it writes on the status code alone — so the request carries the identity instead.
- Store the ETag the server last sent and return it as `If-None-Match`; never build the version name yourself. OkHttp sends no `If-None-Match` of its own, so the caller holds the validator. The thumb route validates both names and answers a 304 with the current one, so a sha landing costs nothing.
- Frame requests turn the disk cache off.
- The shared `ImageLoader` caches every response because a Panel artifact is immutable. A Servitor outbox file is not — the agent rewrites it, and it can vanish between the gate and the read — so there the version key is what makes caching safe. Drop the cache on release: a released session's bytes no wire frame will mark stale.
- A file's sha filling in needs no re-list; it rides `files_changed`.
- Uploads are the one-shot `POST sessions/{sid}/files/upload`, picture as picked: Servitor has no size gate, so nothing forces a re-encode, and the agent reads screenshots and text. Shrinking is the human's choice per upload, never a default. The staged resumable upload (`POST sessions/{sid}/staged`, `PUT sessions/{sid}/staged/{upload_id}/chunk`) is not used.

## Rendering

- Syntax highlighting is the separate `-code` artifact, and waits for a reason. Markwon is the other name in this space; its last release was in 2021.

## Sessions

A capability set is a create-time choice and never moves afterwards: offer a saved preset or nothing; the atom-level picker is for later.
