# Changelog

Highlights only. Protocol evidence and open questions live in
[docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/NAVIGATION.md](docs/NAVIGATION.md)
and [docs/CAPTURE.md](docs/CAPTURE.md).

## v4.0.3 — 2026-12-14 (versionCode 50)

- Dark-mode switch no longer ends in-app navigation: `uiMode` (and
  `density`) added to MainActivity's handled config changes. Without
  `uiMode`, a night-mode flip recreated the activity, wiping the
  navigation session held in Compose state (route, destination,
  banner) — reproduced on API 37 with activity relaunch logs and no
  touch input (Discussion #8).

## v4.0.2 — 2026-12-14 (versionCode 49)

- Privacy: the Home “Last Parked” card no longer shows the raw parked
  latitude/longitude on the main screen. It shows a neutral subtitle
  instead (the ago/away info and tap-to-open behaviour are unchanged).

## v4.0.1 — 2026-12-14 (versionCode 48)

- Boot/presence/sticky-started processes now register protocol drivers:
  `Nucleus.init()` ran only in the activity, so a process started by the
  boot receiver, companion presence or sticky restart resolved every
  model to the generic driver — connected, but decoding nothing.
  `RideService.onCreate` now registers too (idempotent).
- Voice guidance no longer writes the spoken instruction (street
  names) to the log, and exported logs redact announce lines left by
  older builds.

## v4.0.0 — 2026-12-14 (versionCode 47)

Major release: in-app navigation graduates, and the 0.3.x hardening
series ships as one stable line.

- **In-app navigation (OpenStreetMap)**: keyless tiles, Nominatim
  search with recent destinations, OSRM routing with alternatives,
  spoken turn guidance at real distances, automatic rerouting, and
  screen-off guidance. The map is full-bleed with floating overlays
  (search pill, maneuver banner, Start/Stop, remaining/ETA pill,
  zoom/recenter rail); Follow, Steps and route-alternatives live in a
  Menu. Everything mirrors to the cluster over the same HUD as
  provider-notification navigation — no Google account, no API key,
  no TVS contact.
- **Google Maps mirroring** end-to-end including screen-off, with the
  pictogram/readout fixes from the 0.3.x line.
- **Reliability**: GATT writes time out instead of wedging the link
  forever; boot resume falls back correctly when the location
  foreground-service type is refused from the background; sticky
  restart and companion-presence auto-connect actually reconnect
  (manifest feature declaration added); declining a caller-ID
  permission now turns the switch off instead of leaving it
  apparently on.
- **Guidance correctness**: follow mode cancels only on a genuine
  pan, voice guidance announces actual distances, progress tracking
  is hinted to the rider's along-route position, and the engine
  ticks on time so a stationary off-route rider still reroutes.

## v0.3.27 — 2026-12-13 (versionCode 46)

- Extra-apps picker: suggestions no longer re-offer packages that are
  already in “Added” (Maps appeared in both lists with a no-op Add
  button). The suggestion pool refreshes on add/remove.

## v0.3.26 — 2026-12-13 (versionCode 45)

- Presence auto-connect can now actually associate: the manifest was
  missing `android.software.companion_device_setup`, so every
  `CompanionDeviceManager.associate()` call was refused while the More
  switch happily read On. Declared (not required) alongside the existing
  companion permissions/service.
- Extra-apps picker: manually added package names are now validated
  against the installed-apps list. A typo previously persisted forever
  as a dead entry in “Added” (verified on device with a bogus package);
  duplicates and this app’s own package are rejected too, with an inline
  error.

## v0.3.25 — 2026-12-13 (versionCode 44)

- Boot resume fixed: starting the ride service from the boot receiver
  failed on Android 14+ because the `location` foreground-service type is
  refused from the background without background-location eligibility —
  the service stopped itself (blaming Bluetooth in the log) and never
  connected. Startup now falls back to a `connectedDevice`-only
  foreground entry and widens to the location type once the app is
  foregrounded again.

## v0.3.24 — 2026-12-13 (versionCode 43)

- Scan: Back with a device row expanded (the model picker) now collapses
  the row instead of closing the whole scan screen and stopping the scan.
  A second Back closes Scan as before.

## v0.3.23 — 2026-12-13 (versionCode 42)

- More → Alerts: declining a caller-ID permission (phone state, contacts
  or call log) now actually turns "Phone & app calls" off. The switch and
  its preference previously stayed On after a denial — at first run and
  via the toggle's re-ask alike — claiming caller display was active with
  no permission behind it. The preference reverts on denial and the
  switch re-reads it on resume; toggling on again re-asks only what is
  still missing.

## v0.3.22 — 2026-12-13 (versionCode 41)

- In-app navigation: the guidance engine now also ticks once a second
  while navigating, not only on new GPS fixes. A rider stopped off-route
  (or a provider repeating an identical fix) previously never triggered
  the reroute timer, because an unchanged position does not relaunch the
  effect that evaluates it.

## v0.3.21 — 2026-12-13 (versionCode 40)

- In-app navigation: the map is now full-bleed with floating overlays
  instead of stacked panels that squeezed it to a strip (in landscape the
  map was ~100 px tall). Search lives behind a pill, Follow/Steps/
  route-alternatives/Stop moved into a Menu (Steps open as a dialog),
  Start/Stop sits bottom-left, remaining/ETA bottom-center, and zoom/
  recenter on the right rail.
- Follow mode can no longer switch itself off: the map's initial
  programmatic centring sometimes fires its scroll event >500 ms late,
  which looked exactly like a user pan. Follow now cancels only on a
  genuine single-finger pan past touch slop (pinch/taps never cancel it),
  and the map returns to north-up when follow is off instead of staying
  at the last heading.
- Voice guidance announces the actual distance to the turn; starting a
  navigation already 100 m from the turn no longer says "350 meters".
- Progress tracking is biased to the rider's last along-route position, so
  loop/parallel geometry cannot snap progress across the route; the
  keyboard search key now submits a search; a missing GPS fix says so
  instead of leaving Start silently disabled; a reroute finishing after
  Stop no longer resurrects the route.

## v0.3.20 — 2026-12-13 (versionCode 39)

- BLE transport: a GATT write that the stack never answers no longer wedges
  the write lock forever (it silently killed keepalive, navigation frames
  and rider-name updates on 2026-12-13). Writes now time out after 3 s, the
  link is closed, and the existing reconnect backoff takes over.

## v0.3.19 — 2026-12-13 (versionCode 38)

- In-app navigation: rotating the device no longer loses the navigation
  session (the activity now handles orientation config changes instead of
  recreating), and follow mode no longer cancels itself on the map's
  initial centering.

## v0.3.18 — 2026-12-13 (versionCode 37)

- In-app navigation: follow mode no longer cancels itself — programmatic
  centering is timestamp-guarded so only a genuine user pan turns follow
  off. Dropped pins are no longer recorded as recent destinations.

## v0.3.17 — 2026-12-13 (versionCode 36)

- In-app navigation: fix the follow-cancel listener signatures
  (`MapListener.onScroll(ScrollEvent)`) so the build passes and panning
  the map reliably turns follow off.

## v0.3.16 — 2026-12-13 (versionCode 35)

- In-app navigation: the destination search block collapses while
  navigating (map gets the space), and the follow camera no longer fights
  the rider — it only drives while navigating, panning the map turns
  follow off, and the recenter button brings it back. The map can finally
  be explored freely.

## v0.3.15 — 2026-12-13 (versionCode 34)

- In-app navigation: pinch-to-zoom now works (osmdroid's multitouch
  controller is off by default and must be enabled explicitly), and the
  map view receives proper resume/pause lifecycle forwarding.

## v0.3.14 — 2026-12-13 (versionCode 33)

- In-app navigation: clip the heading-rotated map to its layout bounds so
  it no longer draws over the maneuver banner and controls.

## v0.3.13 — 2026-12-13 (versionCode 32)

- In-app navigation map tiles: standard OpenStreetMap tiles in both themes.
  The CARTO dark basemap now requires an API key (tiles come back
  watermarked), so the app chrome follows the theme while the map stays
  keyless.

## v0.3.12 — 2026-12-13 (versionCode 31)

- In-app navigation is now full-featured: large next-turn banner with arrow
  and distance, remaining-distance/ETA/speed bar, spoken turn guidance
  (on-device TTS at 350/150/60 m), route alternatives to choose from,
  automatic rerouting when well off-route, follow-me camera with
  heading-up rotation, zoom/recenter controls, tap-the-map destination drop,
  multi-result place search with recent destinations, a turn-by-turn steps
  list, and theme-aware map tiles (dark CARTO basemap in dark mode).

## v0.3.11 — 2026-12-13 (versionCode 30)

- In-app navigation now keeps updating with the screen off: the ride
  service enters foreground with the `location` type (only when a location
  permission is granted), so GPS delivery continues in the background
  instead of freezing the HUD at its last instruction. Verified on a
  tablet against the cluster simulator with a mock-GPS ride, screen off.

## v0.3.10 — 2026-12-13 (versionCode 29)

- In-app navigation (keyless): new **In-app navigation (OSM)** screen with an
  OpenStreetMap view, Nominatim place search and OSRM routing — its own
  maneuver engine publishes into the same HUD/session pipeline as provider
  notifications, so turn-by-turn reaches the cluster with no other maps app
  involved. Network access (`INTERNET`) is used only by this feature, against
  fixed OSM/OSRM/Nominatim hosts; CI continues to assert the exact merged
  permission set.
- Verified end-to-end on a tablet against the laptop cluster simulator with
  a mock-GPS ride: Google Maps navigation (including with the screen off)
  and in-app navigation both mirror distance, ETA and pictogram updates.

## v0.3.9 — 2026-12-11 (versionCode 28)

Full-codebase review release. Highlights:

- Navigation: roundabout ordinal exits resolve correctly ("second exit at
  the roundabout" is exit 2, not 1; Spanish `segunda`/`tercera salida`
  likewise); destination/exit/fork phrases beat generic left/right; unknown
  pictograms fall back to straight, not left. The TVS provider's trip-metrics
  string is no longer mistaken for a street (line 2 stays clean and its
  rolling window no longer resets every repost). Clock-only ETAs with a
  trailing "ETA" word and 24-hour clocks parse. The Google Maps arrow
  classifier now handles dark (non-white) arrows and 3px shafts, and the
  icon is only rendered when text resolution found no pictogram. The bridge
  caches the Jupiter pictogram-by-name frame only after a successful write
  and advances rolling windows only on successful sends.
- Protocol: inbound frames must have the fixed 20-byte shape, terminator and
  (for layouts) an accepted start byte — short/bad frames no longer refresh
  telemetry freshness. Keepalive bytes follow the per-model layouts
  (Jupiter byte 5 = 0, network code at byte 11, unknown ambient no longer
  claims a fabricated 25 °C). UTF-8 truncation no longer mangles astral
  characters. Frame-table fixes (calibration reserved field, Wi-Fi password
  field overlap, SM3 end byte). Dead builders/catalogues removed; the
  superseded zero-clock keepalive is renamed `mobileDataLegacyNoClock`.
  Capability flags made truthful (Ntorq caller/text on, calibration/Wi-Fi
  off, find-my off for the 125 Race).
- Transport/session/log: `START_STICKY` restarts now actually resume the
  last connection (null intent was a no-op). GATT connects time out after
  15 s instead of hanging forever; async service-discovery failures retry
  and then fail the link loudly instead of sitting "connected" with no
  write path. The reconnect loop can no longer wedge on a stuck CONNECTING
  state. Bridge keepalive/navigation stop on disconnect; an alert that
  arrived while disconnected is replayed on reconnect. HUD/scanner state
  updates are atomic; scanner merges preserve device identity signals and
  a failed scan no longer leaves a timeout armed for the next scan.
  "WARMED UP" can fire again after a connect reset, and a ride retained
  across process death keeps its distance. Log exports now mask caller,
  navigation and media text frames (not just rider name/SMS), and Clear
  truncates the log files so the next export matches the screen.
- UI/build: Home cards are now derived from driver capabilities (models
  with the generic driver are no longer offered navigation/find-my they
  cannot perform). The phantom `INTERNET` permission and unused osmdroid
  dependency are removed, along with every embedded-maps claim that
  described code which never shipped; CI now asserts the exact merged
  permission set. First-run asks for location on Android 12+ too (Last
  Parked was dead there), caller-ID permissions can be re-asked from More,
  permanently-denied Bluetooth shows a path to system settings, and
  rotation no longer loses the scan screen or the pending permission
  operation. Find-My persists and re-syncs on connect; companion
  association can be retried after transient failure or an explicit
  toggle. Release notes are generated from this changelog, and the bump
  script refuses a release with no changelog section or a duplicate tag.
- Tools: `decode-snoop` tags frames by ATT opcode/value offset (and its
  fixture now builds real ATT Write Commands), `jupiter-bench` decodes
  keepalive time and calibration from the correct bytes, and
  `ntorq-bridge` now ticks its physics decay with ignition off.

## v0.3.8 — 2026-12-09 (versionCode 27)

- Back now closes Scan, returns to Home from any tab, and on Home asks before
  leaving: `Stop & exit` (same as More's `Exit app`) or `Keep running`. Back
  again dismisses the dialog, so repeated Back presses cannot stop the service.
- Navigation (Jupiter 110/125): send the pictogram-by-name frame (`0x5B 0x50`)
  the Jupiter driver already built but the bridge never sent, use the full
  17-character rows instead of the Ntorq 10/12 widths, and treat a
  `navigation` channel id as a live route for the stale-step watchdog (Maps
  often leaves the notification category null), so text no longer vanishes
  after ~60 s of quiet. Unverified on Jupiter hardware.


## v0.3.7 — 2026-12-02 (versionCode 26)

- Navigation: read Google Maps' turn arrow from the navigation notification's
  large icon (`Notification.getLargeIcon()`) and map it to a cluster pictogram,
  so Maps now produces real turn-by-turn instead of only "GO" + street. Text
  keyword resolution still wins when a provider supplies an instruction.
- The arrow grid is logged on change for calibration; JVM tests pin right/left/
  straight classification. This is verified against Google Maps' own icon,
  not against hardware.

## v0.3.6 — 2026-12-02 (versionCode 25)

- Navigation: fixed a regression in v0.3.5 where clearing `activeNavPackage`
  on notification removal weakened the stale-step watchdog. Google Maps
  cancels and reposts its nav notification ~9–13 s apart; removal no longer
  blinds the watchdog, the pending-clear re-checks liveness, and
  `activeNavPackage` is cleared only on a real clear.

## v0.3.5 — 2026-12-01 (versionCode 24)

- Navigation: after a BLE reconnect, the live navigation notification is
  replayed. Turns posted while the link was down were previously discarded and
  never recovered when the maps app went quiet — regardless of whether that app
  was in the foreground or the screen was locked.

## v0.3.4 — 2026-12-01 (versionCode 23)

- Navigation: the 60 s stale-step watchdog no longer blanks the cluster when
  Maps stops reposting because the rider opened the camera or another app. A
  quiet route keeps its last turn while the ongoing navigation notification is
  still present; a listener that is temporarily unbound also no longer clears.
  The policy is covered by JVM tests.
- Home: a **Start navigation** button under Mirror navigation opens a picker of
  installed maps apps (including rider-added ones, with an "Other apps…"
  chooser). Our app stays connected and keeps mirroring while the chosen app is
  in the foreground.

## v0.3.1–v0.3.3 — 2026-11-28/29 (versionCodes 20–22)

- v0.3.1: log-follow re-anchoring when the level filter changes; telemetry
  and log collection scoped to small composables.
- v0.3.2: permission and reconnect edge-case fixes.
- v0.3.3: scanner timeout preserved across filter changes (stale scan
  results pruned on stop; a changed filter no longer cancels the new
  scan's timeout); first-launch defaults test aligned to the Ntorq 125
  default model.

## v0.3.0 — 2026-11-28 (versionCode 19)

[Release](https://github.com/athulkrishna2015/TVSRideCompanion/releases/tag/v0.3.0).
First release carrying the v0.2.x work below.

- Navigation: any maps app via notification listener; extra maps, message and
  call apps selectable in More. Two-line cluster layout — maneuver on the
  10-character line 1, place/ETA rolling on the 12-character line 2.
- Spanish instructions parsed from notification content (not a UI locale
  switch); roundabout exits 1–7 and street-name road-word abbreviations.
- Alerts: notification-repost dedup, 60 s stale-nav watchdog, and a More-tab
  notification-access state that reflects the real listener bind.
- Telemetry/UI: low-fuel and engine warm-up/hot labels computed phone-side from
  telemetry (never sent to the cluster), model-aware Home cards configurable in
  More, `Exit app` stops the background service and companion observation,
  `Keep screen on` is foreground-scoped.
- Log/export: `Export…` uses the system Create Document picker (SAF); the
  app-scoped `adb pull` route still works. Log and JSON exports are redacted
  (MAC, nav text, call/message details, rider name, coordinates).
- Development: `tools/ntorq-bridge.py` is a local Ntorq bridge on
  `ws://127.0.0.1:8766` (`TVSBT800450`, no service UUID) — an app-level aid,
  not hardware verification. Outbound nav byte order remains UNVERIFIED.
- No TVS account/server; `INTERNET` is only for fixed-host map tiles, search and
  routing.

## v0.2.x — earlier releases (v0.2.0 … v0.2.15)

- v0.2.15: SAF log export, alert dedup / stale-nav watchdog / progress
  distance, low-fuel and engine warm-up/hot labels, listener bind state,
  tolerance of all-zero connect frames, documented outbound byte-order gap.
- v0.2.14: Spanish/content-driven navigation and roundabout rules, place-name
  fitting and rolling, route replay, ride-flow fixes, explicit `Exit app` action.
- v0.2.13: exported-log privacy fixes, media command constants, telemetry
  formatting fixes.
- v0.2.0–v0.2.12: protocol/simulator work and per-model drivers; see
  `git log v0.2.0..v0.2.12` for the individual changes.
