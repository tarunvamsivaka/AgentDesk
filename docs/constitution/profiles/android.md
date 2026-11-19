# Profile: Android

Load for Android/Gradle work. Adds to the core; never loosens it.

## Safety

- Run `./gradlew` only from the project root. Use `adb -s <serial>` always, scoped to the target package; never `adb shell rm`, `pm clear` on other packages, or `adb uninstall` of anything else.
- Never modify signing keystores, `keystore.properties`, or release signing configs without approval (core 2.5).
- Adding `<uses-permission>`, exported components, or new intent filters requires approval.

## Release gate (unit tests are not enough)

Before calling a release build good, run and read the output of:

1. Release build with R8/minify enabled, not debug.
2. Manifest dump: confirm the exact set of permissions and exported components.
3. DEX/resource secret scan: no keys, tokens, or hardcoded endpoints that shouldn't ship.
4. `apksigner verify --verbose` on the release APK/AAB.
5. If SQLCipher or similar is used: confirm the database header is not plaintext.
6. Schema migration test: old version to new version with data, and rollback path.
7. Smoke test on a release build (missing `.so` files and R8 stripping only show up here).

Update checksums (`SHA256SUMS.txt`) only from this verified artifact.

## Quality

- Accessibility: contrast, scalable text, content descriptions, TalkBack and keyboard navigation, edge-to-edge/safe-area handling.
- Profile only on release builds on real or representative hardware.
- Handle offline, empty states, permission denial, rotation, and process death without data loss.
- No `Thread.sleep()` in tests; use virtual clocks or explicit synchronization.
- Coroutines: structured concurrency, explicit cancellation, no `GlobalScope`.
