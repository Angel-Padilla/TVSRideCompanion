# log/

`Log` is the evidence base for the project: every BLE frame, timestamped, in a
4000-entry ring mirrored to a rotating file (3 files, 2 MB each).

- Writes are synchronous on purpose so a `kill -9` loses almost nothing. Do
  not move file writes to a background queue.
- A throttled republish must always publish the head. Throttle the tail only.
- Flush before reporting a file size.
- Frame dumps are paced to one per data id per second with a `(+N more)`
  count. Do not raise the rate.
- Everything exported goes through `redact`. A new log line carrying a street,
  name, number or MAC needs a redaction rule and a case in
  `app/src/test/java/dev/tvsopen/log/LogMaskTest.kt`.
- Use this logger, not `android.util.Log`, so lines reach the in-app Log tab.
