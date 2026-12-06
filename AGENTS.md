# Development instructions

- Work in this repository. Treat `../aprsdroid-atak-plugin` as read-only reference material. Do not modify it, `../TAKX-SmokeTest` or `../TAKX-MapTest`.
- Use Java 17 and Gradle. Keep the core independently buildable and testable without Android, APRSdroid, ATAK or TAK-X. Future transport and platform integrations belong outside the parser.
- Preserve and extract working code where practical. Inspect the original source before porting behavior. Cover compatibility and intentional bug fixes with regression tests and document behavior changes.
- Keep APRS and ordinary TAK CoT identities, settings and traffic separate. Do not add automatic forwarding between networks. Sending a TAK marker as an APRS object requires explicit operator action. Keep Direwolf digipeater beaconing independent.
- Preserve the 0.4.1 source archive and JAR in releases/0.4.1 and the original output in takx-plugin/build. Phase 4.2 permits only explicitly configured station position beacons over the existing AGWPE connection. Keep TAK-X dependencies compile-only in the plugin and out of the core. Obtain separate approval before installation, Phase 4.3 objects/items or Phase 4.4 messaging. Do not add KISS, APRS-IS or automatic CoT forwarding.
- Use published AX.25 and APRS wire specifications. Keep raw input accessible for diagnostics and distinguish malformed packets from unsupported formats. Test new formats against published or independently decoded fixtures before reporting support.
- Use `./gradlew clean build` with a JDK 17 to verify the project. See REQUIREMENTS.md for the intended client features.
