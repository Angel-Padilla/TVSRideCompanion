# Tests

JUnit 4, pure JVM, no device or emulator. Runs in CI before the APK is built.

- Mirror the main package path: a test for `protocol/Foo.kt` goes in
  `java/dev/tvsopen/protocol/`.
- Protocol tests assert whole frames byte for byte, not just the field under
  test.
- A test that pins existing behaviour (including behaviour that looks wrong)
  says so in its name or a one-line comment, so nobody "fixes" the test.
- Test the real function. Do not copy production logic into the test and
  assert against the copy.
- `android.jar` stubs throw. Keep code under test free of Android types, or
  put the Android call behind a small interface.
