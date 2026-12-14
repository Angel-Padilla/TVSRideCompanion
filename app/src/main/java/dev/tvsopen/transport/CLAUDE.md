# transport/

BLE scan, GATT transport (`ScooterBleService`, which is not an Android
`Service`), the foreground `RideService`, pairing, boot and presence receivers.

- **There is no hardware to test on.** Verify against the `ntorq-console`
  simulator (`AGENTS.md`); a pass proves the phone side only.
- Do not reorder GATT callbacks, change the main-thread `Handler` timers
  (connect watchdog, discovery fallback, retry) or the write path without a
  simulator run before and after. Timing here was found by trial on a real
  cluster.
- The cluster advertises no service UUID: find it by name (`TVSBT…`), never by
  a UUID scan filter.
- BLE write APIs return an `Int` status; compare with `BluetoothGatt.GATT_SUCCESS`.
- `startForeground` needs the Bluetooth runtime permissions granted and the
  notification channel created first; either failure kills the process.
- With a remembered address, reconnect directly; never scan first.
- State in `RideService` is touched from the main thread and from IO
  coroutines. Do not add another unsynchronised field.
- Keep pure logic (backoff, parsing, policies) in plain classes with JVM tests
  in `app/src/test/java/dev/tvsopen/transport/`.
