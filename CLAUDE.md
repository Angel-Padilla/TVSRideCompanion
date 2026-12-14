# CLAUDE.md

@AGENTS.md

`AGENTS.md` (imported above) is the source of truth for build, device, log and
release rules. This file adds only what a first read of the tree does not show.

## Orientation

Single Gradle module `:app`, package `dev.tvsopen`, Kotlin + Compose.
Sources: `app/src/main/java/dev/tvsopen/`; JVM tests: `app/src/test/java/dev/tvsopen/`.

Data flows one way: `transport/` (BLE) → `protocol/` (decode) → `session/`
(state the UI observes) → `ui/`. Outbound: `nav/` → `protocol/` (build) →
`transport/` (write).

Packages with their own rules have a `CLAUDE.md` next to the code; it loads
when you work there. Read it before editing that package.

## Rules that apply everywhere

- **Bytes on the wire are frozen.** The protocol is reverse-engineered and the
  scooter is unavailable. A refactor must leave every built frame identical;
  the tests in `app/src/test/java/dev/tvsopen/protocol/` are the proof.
- **Pin behaviour with a test before changing the code under it.**
- **Known bugs that need hardware or an owner decision** are listed in
  `docs/KNOWN_ISSUES.md`. Do not fix them in passing.
- Test and build: `./gradlew :app:testDebugUnitTest :app:assembleDebug`, with
  the flags and the where-to-run rules from `AGENTS.md`.
