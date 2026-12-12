# Notes

What the unbuilt pieces need, and the research behind them. Nothing here is enforced by code yet.

## VNC panel

Servitor's viewer is raw RFB bytes over a WebSocket (`app/api/app.py` — `WS /api/v1/sessions/{id}/browser/ws`, proxied to the slot's x11vnc), not a proprietary protocol. So the transport is an ordinary WebSocket, OkHttp reaches it and gets the LAN DNS override for free, and it renders into a Compose canvas.

Servitor's document has no OpenAPI medium for that endpoint at all, and a test pins the absence, so it is hand-written whatever else generates.

Library landscape, checked December 2026 — no drop-in:

- `libvncclient` — no client-side WebSocket support (server-side only), so a separate WS→TCP bridge.
- `tigervnc-java-oculix` (Apr 2026, the newest option) — pure Java RFB, but GPL v2, and its headless API renders into `java.awt.image.BufferedImage`, which Android does not provide. Only the protocol layer would port.
- `shinyhut/vernacular-vnc` — MIT and pure Java, so the best fit legally and on-platform, but stagnant. Evaluate before writing anything.
- RealVNC SDK — commercial, ships a native `.so` into `jniLibs`.

No full RFB implementation is needed: the client advertises its encodings and x11vnc honours that set. Raw + CopyRect plus one compressed encoding (Hextile is simplest, ZRLE if bandwidth matters) covers a console view.

## Panel actions

`panel-do` already says which actions are dangerous: `--list` reports `confirm` per action, and the generated `Action` model carries it. Honour that flag rather than deciding in the UI which actions deserve a dialog.
