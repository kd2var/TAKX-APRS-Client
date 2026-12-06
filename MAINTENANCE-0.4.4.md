# APRS Client 0.4.4 maintenance audit

## Settings and cache

The installed 0.4.2 beacon properties contain destination and path keys. The save handler passes both fields to the session, which writes them atomically. The form constructor creates blank text fields and omits those two fields and the comment when restoring the saved settings. This makes valid disk settings look lost after restart and leaves the form unable to apply a valid beacon until a destination is entered again.

The station panel restores stale and retention thresholds, both visibility flags, sort, and units from the session. Sort and units save on selection. Thresholds and visibility save through Apply station settings. The installed station settings file contains all six properties. Session startup loads station preferences before restoring the cache so retention applies consistently. The cache uses the version 2 reader/writer and retains its version 1 reader.

## TAK-X startup

The installed plugin directory contains one APRS Client JAR, version 0.4.2. Its manifest targets TAK-X 5.8.0 CIV. The older registration log warnings show the host selecting the highest version under the same identity, `org.takx.aprs/AprsClient`. Cached index files also exist for the older JARs. The host looks up startup preferences by family/type in `apps/configuration`, then falls back to the app annotation. The deployed host configuration has no APRS startup entry and 0.4.2 inherits the annotation default `none`. This accounts for manual startup with the observed configuration. The available logs do not establish how automatic startup had previously been enabled or why that setting is absent now.

Use the TAK-X annotation startup mode `start`. The host retains precedence for saved startup entries. TAK-X 5.8.0 removes the preference entry when saving mode `none`, so its annotation default applies again on a subsequent launch. The existing Swing lifecycle owns a single session and connection per plugin instance. Shutdown stops the refresh timer, closes the connection, persists the session and removes the owned markers and panel.

## Station display

Uncompressed, compressed and Mic-E position decoders report station motion in knots. Station state and cache retain the decoded value, including zero when reported. The station detail card is the only station speed display. Weather already has a separate unit field for wind speed. Positioned and compressed wind can be stored in knots, and positionless wind and gusts can be stored in mph. The rotary menu action resolves the station by address through the shared detail card.

## Verification

The 0.4.4 JAR was built directly with Corretto 17.0.21.1 and the same TAK-X 5.8.0 CIV libraries declared by Gradle. Its manifest and app annotation both report 0.4.4. Archive inspection verified Java 17 class files and the bundled APRS core and icons. The existing release JARs, the 0.4.1 archive and checksums, and the installed 0.4.2 JAR matched their pre-build hashes.

Gradle stopped before task execution when its file-lock contention service could not determine a usable wildcard IP in the sandbox. A direct JUnit run executed 75 tests with 73 passes, 2 failures and 0 skipped. The two failures occurred at loopback server socket creation in the existing mock-Direwolf tests. Swing tests exercised Apply settings and session restart, distance-unit selection, and the rotary action. The lifecycle tests used mocked host services. Full TAK-X restart and live startup with just 0.4.4 installed remain unverified because the installed plugin was left in place.
