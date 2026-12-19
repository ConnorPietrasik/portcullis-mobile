# Notes

What the unbuilt pieces need, and the research behind them. Nothing here is enforced by code yet.

## Servitor browser control

Deferred to a planning session of its own; the rest of Servitor is planned in PLAN-servitor.md. The phone needs full control eventually. What is undecided is how input reaches the slot.

`WS /api/v1/sessions/{sid}/browser/ws` is raw RFB bytes proxied to the slot's x11vnc. The document has no medium for it and a test pins that absence, so it is hand-written whatever else generates. Library landscape, checked December 2026 — no drop-in:

- `libvncclient` — no client-side WebSocket support (server-side only), so a separate WS→TCP bridge.
- `tigervnc-java-oculix` (Apr 2026, the newest option) — pure Java RFB, but GPL v2, and its headless API renders into `java.awt.image.BufferedImage`, which Android does not provide. Only the protocol layer would port.
- `shinyhut/vernacular-vnc` — MIT and pure Java, so the best fit legally and on-platform, but stagnant. Evaluate before writing anything.
- RealVNC SDK — commercial, ships a native `.so` into `jniLibs`.

No full RFB implementation is needed: the client advertises its encodings and x11vnc honours that set. Raw + CopyRect plus one compressed encoding (Hextile is simplest, ZRLE if bandwidth matters) covers a console view.

## Panel actions

`panel-do` already says which actions are dangerous: `--list` reports `confirm` per action, and the generated `Action` model carries it. Honour that flag rather than deciding in the UI which actions deserve a dialog.
