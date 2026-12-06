# APRS Client 0.4.5 audit and implementation plan

## Existing implementation

- TAK-X 5.8.0 CIV registers the app by family/type and reads its Auto Start preference before falling back to the annotation. In 0.4.4 that fallback is explicitly `start`. Remove it and exercise the host-invoked start, stop and shutdown callbacks. Keep the existing Swing event-thread ownership and one PluginSession per running app.
- AprsDecoder and AprsReceiver already decode live and killed object/item reports with symbol, position, name, comment and timestamp. StationRepository can update a transmitting station's reception metadata from the same frame while keeping its position independent. StationStore v2 already preserves station history and reads v1. Leave this store and its file name in place.
- StationMarkers owns transient objects and adds menu actions through the marker controller's IDeviceMenuSpaceManager. MapObjectManager exposes the selected map object. Snapshot the selected marker's coordinates in an editor opened by an explicit APRS action. Keep ownership of any newly published APRS object in the APRS client, independent of the native marker.
- AprsReceiver identifies messages by data type but currently hands them to the position decoder. The packet monitor records all raw receive events. PositionBeacon owns AX.25 UI serialization and AgwpeClient already serializes raw K writes on the single active socket.
- APRSImport uses a destination-prefilled APRS contact workflow and a manual New APRS Message prompt. Its APRSdroid intents, GeoChat bridge, SSID-stripping receive filter, and in-memory message ID counter are specific to that implementation. Use the operator workflow and match full APRS addresses through the new APRS service.
- The installed host's Home → Chats opens the internal ChatsPanel, registered on the right. Public IUISpaceManager supports adding a right-side dock and adding a child relative to a component already in hand. It exposes no public native ChatsPanel lookup or chat tab extension. The chat service registration API participates in native dispatch. Use an APRS Messages dock alongside Chats in TAK-X's right docking area, with its own Send APRS Message command. The operator can tab-dock it next to Chats using TAK-X docking. No native chat service, contact, composer or persistence dependency is needed.

## Design and implementation order

1. Preserve existing release directories and switch build output, manifest, and app specification to 0.4.5. Remove the forced startup default.
2. Extract shared AX.25 UI encoding from PositionBeacon, with the current beacon payload and AGWPE raw framing as byte-for-byte regression fixtures. Expose a narrow APRS frame handoff and keep the single existing connection. Keep TCP work off the Swing event thread.
3. Maintain received entities by kind and case-sensitive name. Record the current source independently so APRS101 ownership changes update the same marker. Persist active records and killed tombstones in a new cache with 24-hour retention. Identical reports update reception time without creating new markers. A kill hides the matching record and stale arrivals cannot resurrect it. Preserve raw packets and independent station positions.
4. Display entities as transient APRS markers with an APRS Info action. Add an APRS Client action to open Create APRS Object for a selected native marker. Present the name, symbol, overlay, comment and coordinates in an editor. Require an explicit final transmit click for each create, update or kill. Keep the APRS source, name and last definition of locally submitted objects in separate storage, and report socket submission as unconfirmed.
5. Decode APRS direct messages, ACKs and rejections in the core. Validate the padded destination, printable text and message ID. Keep durable APRS conversations and outgoing state in separate files. Only the configured full APRS address enables receive-side ACKs. Match responses against sender, recipient and message number. Retain duplicate detection across restarts, repeat acknowledgments at reasonable intervals and bound retries and expiry. Keep retry history under the original APRS identity.
6. Use one tagged APRS conversation UI with a manual New APRS Message button and prefilled launch actions from the station list and marker context menu. Keep APRS Info. Leave native Chats and native Send under TAK-X ownership.
7. Test existing station data compatibility and lifecycle, independent wire fixtures against Dire Wolf, entity/marker identity and kills, explicit object sends, message validation and state transitions, and one-way APRS frame routing isolated from all native chat APIs. Run Java 17 Gradle clean build with TAK-X 5.8.0 CIV dependencies and inspect the isolated artifact. Host restart, live docking and RF delivery are separate from unit assertions and build checks.

## References

- [APRS Protocol Reference, chapters 11 and 14](https://web.tapr.org/software_library/aprs/aprsspec/spec/aprs101/APRS101.pdf)
- [APRS 1.1 addendum and reply-ACK notes](https://www.aprs.org/aprs11.html)
- [Dire Wolf source and decoder examples](https://github.com/wb2osz/direwolf/blob/dev/src/decode_aprs.c)

## Verification and release limits

- Java 17.0.21.1 compiled the core and plugin against the installed TAK-X 5.8.0 CIV APIs. The JAR manifest and app annotation both report 0.4.5. Every packaged class is class-file version 61. The JAR includes the APRS icons and core, with host dependencies supplied by TAK-X.
- `./gradlew clean build --offline --no-daemon` stopped before task execution. The sandbox denied the sockets used to initialize Gradle's file-lock contention service. Direct Java 17 compilation, JAR assembly and JUnit execution produced 83 tests, 81 passes, 2 failures, and 0 skipped. The failures were the two AGWPE loopback integration tests, both at server socket creation.
- Dire Wolf's standalone decoder independently recognized the generated live object, kill, direct message, and ACK, and decoded the APRS101 item example used by the regression suite.
- Hashes matched all earlier release JARs, the archived source and existing checksums. The installed plugin was left at 0.4.4. Live TAK-X docking, host restart, TCP integration and RF delivery remain unverified in this environment.
- The APRS Messages dock uses the same right-hand TAK-X workspace as Chats, with an independent composer and history. A native subtab inside Chats would require a host extension point beyond the public 5.8.0 API used by this plugin.
