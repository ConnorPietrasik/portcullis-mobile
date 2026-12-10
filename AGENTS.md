# Portcullis Mobile

An Android app to allow Portcullis (and everything behind it) to be able to conveniently be used on a phone.

## Target

- Samsung Galaxy S24+ with Android 17 & OneUI 9
- Always prefer more up-to-date methods / tools; it is currently the end of 2026.
- Anything version-specific gets checked against the artifact or a source before it's written down

## Comments / Docs
- Write for a reader who has the file but not the conversation that produced it. Anything that only makes sense to someone who was here gets deleted.
- Comments / docs must be terse and only where really needed.
- Avoid restating code, mentioning history, or guarding against anything that isn't extremely likely to occur.
- State the rule, not the argument for it. A rejected alternative is worth keeping only if a future reader would otherwise propose it.
- Closing an open question means replacing it with the answer, not appending what you tried, what came back, or what you ruled out on the way.

## Definition of Done
Must pass:
- dev/build.sh lint
- dev/build.sh test
- Sweep your changes to make sure no verbose comments / docs slipped by, and that nothing left behind only makes sense to someone who was here
