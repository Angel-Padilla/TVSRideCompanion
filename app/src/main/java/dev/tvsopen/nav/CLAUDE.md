# nav/

Notification listener (any maps app), text parsing and shortening, the
`NavigationBridge` loop that writes HUD frames, and `maps/` (in-app navigation).

- **Network code lives only in `nav/maps/`.** `INTERNET` exists solely for OSM
  tiles, Nominatim search and OSRM routing; no other package opens a
  connection, and nothing contacts TVS.
- **Never log route text** (street names, destinations, instructions, contact
  names). The log is exportable; anything logged must be covered by
  `Log.redact`.
- Parsing and shortening are pure functions with tests in
  `app/src/test/java/dev/tvsopen/nav/`. Add a case there for every new phrase,
  language or maps app.
- Text sent to the cluster is ASCII and fitted to the row widths in
  `RowChars`; changing what is shown is a behaviour change, not a cleanup.
- The listener-to-bridge reference once stayed null, so no nav frame was ever
  sent while the phone UI looked right. After touching wiring, confirm frames
  in the log, not on screen.
- Compile `Regex` once at top level, not per call; the bridge ticks every 1.5 s.
