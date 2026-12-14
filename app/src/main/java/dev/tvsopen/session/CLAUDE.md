# session/

`Session` is the process-wide store the UI observes; `RideLog`,
`ThermalSession` and the alert rules hang off it.

- Expose `StateFlow`, keep `MutableStateFlow` private, and write with
  `update {}`. Callers arrive from the main thread and from IO collectors.
- A value never received stays `null` and renders as `—`. Do not default
  telemetry to `0`.
- Do not rescale here what `protocol/` already scaled.
- No Android UI or Compose types in this package.
