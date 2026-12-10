# TAK-X APRS Client v0.8.0 release candidate

## Changes

- **Bulletins** adds a sortable receive board and an RF composer for general bulletins, announcements and named group bulletins. The board merges duplicate transport copies and updates a sender's existing line when its text changes.
- **Outgoing RF** stores bulletin definitions and intervals and supports one-shot sends, manual retransmission and operator-enabled session repeats. Transmission status and the last successful submission time survive restart. The scheduler is off on restart.
- **Group Messages** adds locally configured tactical destinations and persistent group conversations. Group reception is individually selectable. Group traffic uses unnumbered RF sends and no automatic replies.
- **APRS Services & Bots** supplies editable examples and offline help for WXBOT, WHOIS, SMS, WLNK-1, REPEAT and MPAD. Direct-message acknowledgments and retries continue to apply to service requests.
- **Packet Monitor** displays bulletin and tactical message types, retaining the raw receive envelope, and shows RF submissions for the two new features.

See the [user guide](README.md) and [protocol audit and service sources](PROTOCOL-0.8.0.md).

## Compatibility and persistence

The public v0.7.0 implementation is commit `b4b7080ec87643b0add7a32f55b322e09655c05d`. Work started on the clean `main` commit `cbc6d47f2fb7e49690c502f02d29fb399f596fde`, whose only change from the public release source was the README. The baseline built its test classes on Java 17 against TAK-X CIV 5.8.0 and passed 63 core and 76 plugin tests.

The new `broadcasts.properties` uses the plugin's existing atomic file replacement helper. It stores the bulletin board and subscriptions, outgoing definitions, group subscriptions and group history. The board retains the newest 1,000 entries and defaults to 30 days from the most recent copy. The retention range is 1–365 days. At most 100 group subscriptions, 100 named bulletin subscriptions, 100 outgoing definitions and 5,000 group messages are retained. The group history limit drops the oldest stored entry on append. A removed or renamed group keeps its old conversation as an archive. Version 0.7.0 message files, station files and connection preferences need no conversion.

Transport implementations and automatic connect behavior, beacon and object logic, station and marker logic, icon assets, TAK CoT behavior, and the personal message store and retry engine retain their existing behavior. The APRS-IS client now reports the new software version in its login. Its existing authentication, filtering and publication permissions apply. Only authorized beacon and object traffic can be sent through APRS-IS. All message and bulletin transmission uses the active RF link.

Four existing test files have intentional fixture changes. Two expect the current version. Two keep the unsupported-format checks and swap the supported `BLN1` test input for the unsupported `BLNAWX` form. New protocol tests use published APRS101 fixtures and independently assert wire padding, source, destination, path and body bytes.

## Native Java 17 build

```bash
cd ~/Projects/TAKX-APRS-Client
export JAVA_HOME=/usr/lib/jvm/temurin-17-jdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew --no-daemon clean build -PtakxHome=/opt/TAKX
```

The restricted shell could not open the standard Gradle wrapper lock under `~/.gradle/wrapper/dists` because the filesystem was read-only. The baseline and verification commands used approved native execution. They used separate project caches under `/tmp` and the existing JDK, Gradle and TAK-X libraries.

## Automated verification and artifacts

The complete Java 17 Gradle `clean build` passed against `/opt/TAKX`. Gradle reported 153 passing tests, with zero failures, errors or skips. The added APRS-IS loopback fixture initially timed out because its simulated server omitted the required greeting. The fixture now sends the greeting and passes the verified login and receive-only-for-messages assertions.

| Suite | v0.7.0 baseline | v0.8.0 candidate |
| --- | ---: | ---: |
| Core | 63 | 68 |
| TAK-X plugin | 76 | 85 |
| Total | 139 | 153 |

The 14 new tests cover APRS101 wire fixtures, field widths and validation, wrapped packets, retention and restart, four receive-transport labels, distinct senders, replacement and deduplication, group filtering and storage, periodic start/edit/stop/reconnect/removal, local deletion, KISS RF-only submission, verified APRS-IS transport isolation, editable service examples and WXBOT compatibility. Existing suites exercise transport framing and reconnection, personal messages, station and settings storage, beacons, APRS objects and plugin lifecycle. The actual socket tests run on loopback or use simulated channels. No test uses an installed plugin, real radio connection or service request.

| Artifact | SHA-256 |
| --- | --- |
| [plugin.aprsclient-0.8.0.jar](releases/0.8.0/plugin.aprsclient-0.8.0.jar) | `6d259ec3c2f4603308971700e23eb35401d0be1953da59e15a9c0dededc4c101` |
| [iconset_aprs.zip](releases/0.8.0/iconset_aprs.zip) | `94861733169e7b733fdef903126c2c91e827927be3346ab67a75a55d514ca7c8` |

Both archives passed CRC verification and match the Gradle outputs. The icon ZIP has 195 entries and is byte-for-byte identical to the v0.7.0 ZIP. All 184 class files in the JAR have Java 17 class-file major version 61, and the JAR contains only project classes. Its manifest specifies v0.8.0, TAK-X 5.8.0 and CIV, and the plugin annotation specifies v0.8.0 and a minimum platform of 5.8. The existing v0.7.0 JAR retained SHA-256 `7eb6ad5c7892a507d7b1c50d7170404ef0b03432b0ce80bb72ff72fed10f15df`. [Packaged checksums](releases/0.8.0/SHA256SUMS)

## Source inventory

| Area | Added | Modified |
| --- | --- | --- |
| Protocol and core receive | `AprsBroadcast.java` | `AprsMessage.java`, `AprsReceiver.java`, `PacketEvent.java` |
| Plugin behavior | `BroadcastStore.java`, `BulletinSchedule.java`, `ServiceCatalog.java` | `PluginSession.java`, `PacketMonitor.java` |
| Plugin UI | `BulletinsPanel.java`, `GroupMessagesPanel.java`, `BroadcastUi.java` | `AprsPanel.java`, `AprsMessagesPanel.java` |
| Release metadata and configuration | Release JAR, icon ZIP and checksums under `releases/0.8.0/` | Root and plugin `build.gradle`, `AprsClientPlugin.java`, `AprsIsClient.java` |
| Verification | `AprsBroadcastTest.java`, `BroadcastTest.java`, `ServiceCatalogTest.java` | `AprsReceiverTest.java`, `AprsIsClientTest.java`, `Phase4DataTest.java`, `TakxPluginTest.java` |
| Documentation | `PROTOCOL-0.8.0.md`, `RELEASE-0.8.0.md` | `README.md` |

## Manual installation and live verification

1. Verify the candidate artifacts with `sha256sum -c SHA256SUMS` from `releases/0.8.0`. Close TAK-X CIV 5.8.0. Back up the current APRS Client JAR and its data directory (default `~/.takx-aprs-client`). Move the previous JAR out of the active plugin directory, then copy the verified candidate JAR into `/opt/TAKX/plugins`. For rollback, close TAK-X and restore the previous JAR. The standalone v0.8.0 broadcast data file can remain in the data directory.
2. Leave an existing APRS icon set in place. If needed, copy the intact ZIP into `/opt/TAKX/resources/tak-assets/iconsets` and restart TAK-X. Verify the plugin reports 0.8.0 and that primary and alternate icons render.
3. Verify old connection profiles, auto-connect choices, APRS identity, station history, messages, beacon and object settings. Verify **Connect** and **Disconnect** do not toggle **Connect Automatically**. Test local and remote Direwolf with AGWPE and KISS TCP, then test a Bluetooth Classic SPP KISS TNC. Run APRS-IS alongside each and confirm the configured filter, login status and expected recovery after disconnects.
4. Use a controlled RF setup and an independent APRS station or decoder. Receive general, announcement and named-group packets and receive a third-party wrapped bulletin. Verify sorting, local times, subscribed and all-groups views, update replacement, cross-transport coalescing and separate rows for distinct senders. Verify local delete and clear generate zero RF traffic and restart retains remaining entries.
5. Send one bulletin and one announcement and inspect wire padding, text, source, destination and digipeater path. Send a named bulletin. Start periodic transmission, edit the interval or text, try **Send Now**, and stop it. Disconnect across an interval and reconnect to verify no burst. Restart with a schedule enabled and verify the definition persists with periodic transmission off.
6. Subscribe to a group such as `ARES`. Receive native RF, APRS-IS and wrapped copies and check that the group history is separate. Disable reception and verify new traffic for that group is ignored. Send a group message and inspect the RF payload for no numbering, acknowledgment or retry traffic. Verify personal message acknowledgment, rejection, duplicate handling and retries as separate flows.
7. Select each service and verify its destination, editable examples, documentation link and draft preservation. Use one operator-selected permitted test against WXBOT first to confirm ordinary RF send and reply handling. Test SMS only with a consenting opted-in number and Winlink with a configured account. Verify the external RF-to-service and reply paths before relying on them. With RF disabled, confirm no bulletin, group, bot or personal transmission goes through APRS-IS, even when APRS-IS is verified.
8. Confirm station markers, filtering, stale visibility, Packet Monitor and context menu actions. Try **Send Beacon Now**, then create, update, retransmit and kill an approved test APRS object. Check authorized APRS-IS publication behavior and confirm ordinary TAK traffic generates no APRS packets. Restart again to confirm saved settings, histories and local-time display.

No live TAK-X session, physical RF, Bluetooth hardware, or real service deliveries were tested during development. The checklist requires a deliberate operator installation and transmit actions.
