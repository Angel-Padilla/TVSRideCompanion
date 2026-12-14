# protocol/

Pure Kotlin: constants, per-model drivers, frame decoders, packet builders.
No Android imports beyond what already exists; everything here must stay
testable on the JVM.

- Frames are 20 bytes. Multi-byte fields are **big-endian** (confirmed in the
  vendor `DataParser`).
- Mask on read (`and 0xFF`); clamp before `.toByte()` on write.
- Scale a value in exactly one place. The 10x odometer bug was `decode` and
  `Session` each dividing by 10.
- Any change that scales, truncates, orders bytes or touches a builder needs a
  test in `app/src/test/java/dev/tvsopen/protocol/` asserting the full frame.
- Out-of-range inbound values are dropped, never clamped into range (the fuel
  gauge once showed full for a raw 7).
- Ntorq text rows are 10 characters on line 1 and 12 on line 2
  (`RowChars.NTORQ_LINE_1`, `NTORQ_LINE_2`); the 17-byte payload is not a
  17-character row.
- Rider name is `0x52` under `0x5B`. Do not add a second sender on that id.
- Calibration frames and ids alter the cluster. Never send or add callers for
  them without explicit owner instruction.
- Odd-looking behaviour may mirror the vendor app. Check `docs/` and
  `docs/KNOWN_ISSUES.md` before "fixing" it.
