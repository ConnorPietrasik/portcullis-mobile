# Servitor

The build order, and the wire facts it rests on. `AGENTS.md` carries the constraints.

## The wire

`spec/servitor.openapi.json` is the server's own document copied verbatim, which `dev/openapi.sh --check` holds it to. What the order below rests on, beyond that: a `gap` frame means the position is gone, so the fetch happens again and the stream is re-opened rather than resumed: the reader's cursor only ever moves forward, so resuming it names the same gone position and an idle session gaps again on every reconnect. The ask on screen is compared entry by entry against the one the snapshot and the stream were opened with: an entry they do not carry re-fetches `messages`, since a snapshot never holds a body it was not asked for; an ask that moved otherwise re-opens the stream. Closing a `think:` entry does neither — a frame names no message. A file's sha filling in needs no re-list; it rides `files_changed`.

## The order

1. `ServitorApi` + `SERVITOR_API`, and the sessions screen. The host is `servitor.$DOMAIN`, and unlike `PANEL_API` the base carries no `/api/`, so paths read `api/v1/...`. The list is fetched on open.
2. SSE reader in `:core-network` — `ApiClient.sse` — and its unit tests. The one stage with no screen, and the frames come back as the wire spelled them, so what a `gap` means stays `:feature-servitor`'s. What the later stages build on: the cursor only moves forward inside one collection, so re-attaching after a `gap` means opening a new one; `Failed(Refused(404))` is a released session and leaves the screen; and `silentTimeoutMillis` has no default, because what counts as silence is the server's heartbeat cadence and the caller is the only one who knows it.
3. Sessions list on `/api/v1/events`, a "something changed, refetch" notifier that carries no body a card renders. The first connect opens `?head=1` and the list is read after it, because the head snapshots the newest event and a read before that would miss what arrived in between. Every connect after it drops the head and rides `Last-Event-ID`, because asking for the head again skips whatever the outage carried in silence. A frame opens a window rather than a fetch, so a burst costs one fetch and a session that never stops talking costs one per window. The listing revalidates, so a refetch nothing prompted costs headers rather than rows. `?kinds=` stays unused: a view would save event bytes and cost a refetch per kind forgotten, and the kind that clears `busy` is `agent_settled`, not `agent_end` — `agent_end` closes the low-level run, and a tool-using run goes on after it.
4. Session detail: messages then the live tail, prompt / steer / follow-up / abort / release. The opening `?want=` is not a fixed choice but the two body settings read against `NetworkMetering`: a kind is asked for on Always, withheld on Never, and on Auto follows the link. The settings themselves are built here and phase 9 only puts them on a screen.
5. Extension dialogs, and the browser handoff badge.
6. Files: list, download, thumbs, keep / lib, one-shot upload.
7. Session controls: model, stable, fork, presets, learnings queue.
8. Browser: ensure / stop / wipe, and watch frames into a canvas. The WS viewer is NOTES.md's, still unplanned.
9. Settings: frames on or off, and the screen for the two body settings phase 4 stores — tool bodies and reasoning, each Auto / Always / Never, and both Auto until the human says otherwise.

## Detail

What an ask buys, since the two settings and the per-entry asks are different things: the category is the opening subscription, and `tool:<id>` / `think:<id>` buy one entry whatever the setting says. Never therefore means click-to-fetch, never no bodies at all. `compaction` rides the reasoning setting — `think:` names a message's reasoning and there is no ask for a marker's summary, so a withheld one is its size and nothing else. A tool output's pictures ride its body, one switch covering both.

The tail opens at the snapshot's `cursor`. That route takes no `head`, and a connect carrying neither `?after=` nor `Last-Event-ID` starts at the top of the ring and replays it — the snapshot is the only thing that keeps "the stream is the live tail" true.

`running` is seeded from the row's `busy` at attach, because the `agent_start` of a run already in flight fired before the cursor and will not be redelivered; `agent_start` and `agent_settled` own it from there. A send clears `running` never: the `Disposition` is pi's vocabulary passed through a bare string, and `handled` and `idle_no_transcript` are the two that started nothing — everything else queued a run, and the frames correct the answer if the answer was wrong.

The composer is the web UI's, which is the one part of it worth copying whole: one field, and the primary button reading whichever write the next tap is. `abort` is on the screen beside it rather than in it. A refused send puts the text back, so a retry is a tap and not a retype. `agent_settled` re-reads the snapshot once, which is what retires the row a send opened and settles the bodies an expand bought.

The composer sits above the keyboard rather than behind it. `safeDrawing` is `systemBars ∪ ime ∪ displayCutout`, so the inset is the whole correction; the activity declares `adjustResize` because that is what makes the IME arrive as one.

The list feed keeps its window behind the detail screen: the two streams do not compete, and the list's refetches revalidate.

## Bytes

Thumbs answer `Cache-Control: private, no-cache` with an ETag naming the bytes; frames answer `no-store`. Coil 3 reads neither — it writes on the status code alone — so the request carries the identity instead.

Store the ETag the server last sent and return it as `If-None-Match`; never build the version name yourself — reproducing the server's `size-mtime` string means matching Python's float formatting, for no gain. The thumb route validates both names and answers a 304 with the current one, so the sha landing costs nothing. Frame requests turn the disk cache off. OkHttp sends no `If-None-Match` of its own, so revalidating is the caller's: it holds the validator, and the body a 304 leaves standing.

The shared `ImageLoader` caches every response because a Panel artifact is immutable. A Servitor outbox file is not — the agent rewrites it, and it can vanish between the gate and the read — so there the version key is what makes caching safe, and it says nothing about a released session, whose bytes no wire frame will mark stale. Drop the cache on release.

Uploads are the one-shot `POST sessions/{sid}/files/upload`, and a picture goes as picked: Servitor has no size gate, so nothing forces a re-encode, and the agent reads screenshots and text. Shrinking is the human's choice per upload, never a default. The server also has staged resumable upload (`POST sessions/{sid}/staged`, `PUT sessions/{sid}/staged/{upload_id}/chunk`); the phone does not.

## Rendering

Only assistant text is markdown. A tool call's arguments are JSON and a tool result is whatever the tool produced, so both are monospace behind a collapse, never parsed. A part folds to its own label — a reasoning block, and a call with its arguments and output as one — and a shut part keeps the body it holds, so reading past one costs no request. `com.mikepenz:multiplatform-markdown-renderer` with `-m3` renders the text: native Compose, and it brings no OkHttp or okio, so the one client stays the only one. Markwon is the other name in this space and its last release was in 2021.

Whole rows go through its plain `Markdown(content = …)`. Its `rememberStreamingMarkdownState` is append-only — `append` is the only way in and there is no reset — so it belongs to a feed of deltas rather than to a row a snapshot can replace mid-write, and a row is what the fold holds. Syntax highlighting is a separate `-code` artifact, and waits for a reason.

## Sessions

A capability set is a create-time choice and never moves afterwards, so the phone offers a saved preset or nothing and leaves the atom-level picker for later. `release` sits on the detail screen beside `abort`, behind a confirm: the server reaps for itself, and this is the only cleanup path a human has. Nothing aborts and waits first, because the server kills a live run itself. Its answer carries `released`, `quarantined`, `errors` and `config_pruned`, and a quarantined release is retryable rather than done — the row stays draining, so the screen shows the `errors` and stays put instead of leaving. The slot pool is 16.
