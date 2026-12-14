# ui/

Compose screens (Home, Overview, More, Scan, Log, in-app map) and the theme.

- With no data, show `—`. A `0` means the UI is inventing a reading.
- Collect flows with `collectAsStateWithLifecycle`, in the smallest composable
  that needs the value.
- Keep logic out of composables: no prefs writes, service intents, network or
  parsing inline. Put it in a plain class and pass state and callbacks in.
- Colours come from `theme/Theme.kt` and `DESIGN.md` / `design/tokens.json`;
  no literals in screens.
- Use `AutoMirrored` icon variants; the build is warning-clean by policy.
- The activity theme must stay a `Theme.AppCompat` descendant.
- First-run, permission and reconnect behaviour is a contract described in
  `AGENTS.md` and pinned by `FirstLaunchDefaultsTest`; change both together.
- Formatting helpers are tested in `app/src/test/java/dev/tvsopen/ui/`.
