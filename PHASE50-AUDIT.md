# TAK-X APRS Client 0.5.0 audit

## Baseline

The workspace started with the 0.4.10 rollback source. The authoritative
reference for this release was the installed and archived 0.4.9 JAR. The
checkout has no usable Git history or separate 0.4.9 source archive. The
0.4.9 source implementation was restored from the known changes and checked
against the released JAR. The complete normalized Java disassemblies of
`AprsMessage`, `MessageService`, `Ax25Decoder` and `AprsReceiver` match the
installed 0.4.9 JAR. The same 23 messaging and preservation tests passed
against the installed 0.4.9 and the new 0.5.0 JARs separately.

The 0.4.10 parser and retry rollback are excluded. The 0.4.9 response regex,
exact peer/SSID/message number comparisons, send-state tracking, restart
behavior, and message diagnostics are retained. This includes 0.4.9 handling
for conventional numbered ACKs inside third-party packets. The KISS integration
test uses a synthetic WXBOT ACK of that form, delivered through the common
receive path. No raw bytes from the reported live WXBOT exchange were
available to replay.

## Transport design

The existing AGWPE client still subscribes to raw frame delivery, extracts
AX.25 and uses AGWPE writes for transmission. An adapter exposes it as an
independent `RfTransport`. The same interface is implemented by the KISS TCP
client. Each instance owns its connection status, connected-session identity,
write synchronization, lifecycle, and inbound callback. The selected desktop
profile controls the current RF connection. The transport API contains no
global selection and imposes no one-connection restriction.

KISS framing operates independently of the TCP client. It decodes FEND
boundaries, FESC sequences, and the command and radio-port nibbles. It handles
TCP fragmentation and concatenation, including contiguous frames sharing a
FEND. Oversized or malformed frames are dropped through the next delimiter.
The client uses command zero and the configured radio port for both receive
and transmit. Other commands and ports do not reach the APRS engine.
The decoder's bounded buffer limits allocation on malformed streams.
KISS envelope diagnostics are reconstructed from valid port/command and
payload bytes, omitting redundant delimiters.

Both transports produce `RfFrame` data with AX.25 bytes and optional monitor
envelope context. A single session entry point feeds the existing APRS
receiver, message service, station and entity stores, and packet monitor.
Beacons, APRS messages and acknowledgments, and objects use existing AX.25
encoders and call the selected transport's raw-frame send method. The AX.25
digipeater path remains part of the frame. The plugin performs no digipeating,
iGate functions, software modulation, forwarding, or TAK CoT integration.
Bluetooth KISS and APRS-IS remain future work.

The existing `connection.properties` supplies and preserves the AGWPE
profile. `rf-transport.properties` saves active selection and KISS settings.
The first startup selects AGWPE when the RF settings file is absent.
The KISS defaults are localhost, TCP 8001, radio port 0, five-second connect
timeout and reconnect delay. The connection UI shows active protocol, state,
and connection errors. A TCP write is shown as a submission with queue
acceptance and RF delivery unconfirmed.

- [Chepponis and Karn KISS framing specification](https://www.ka9q.net/papers/kiss.html)
- [Direwolf KISS TCP implementation and radio-port behavior](https://raw.githubusercontent.com/wb2osz/direwolf/dev/src/kissnet.c)

## Files changed

- Main transport code includes new `transport/RfFrame.java`,
  `transport/RfTransport.java`, `agwpe/AgwpeTransport.java`,
  `kiss/KissCodec.java`, and `kiss/KissTcpClient.java` under
  `src/main/java/org/takx/aprs`. `AgwpeClient.java` now exposes its
  connection error for the shared UI. `AprsMessage.java` restores the
  0.4.9 parser from the workspace rollback.
- Plugin changes under `takx-plugin/src/main/java/org/takx/aprs/plugin`
  include `RfSettings.java`, `PluginSession.java`, `PacketMonitor.java`,
  `AprsPanel.java`, `AprsClientPlugin.java`, `AprsMessagesPanel.java`,
  `BeaconScheduler.java`, and `ObjectEditor.java`. `MessageService.java`
  restores the 0.4.9 service from the workspace rollback.
- Core tests add `KissCodecTest.java` and `KissTcpClientTest.java`.
  Plugin tests add `KissTransportIntegrationTest.java`, restore the
  0.4.9 ACK cases in `Release049Test.java`, replace the rollback-specific
  assertions with `MessagingCompatibilityTest.java`, and update
  `TakxPluginTest.java` for the new version.
- Both Gradle build files, `.gitignore`, `README.md`, and this audit
  reflect the 0.5.0 release.

## Tests and artifacts

Direct JUnit ran **126 tests**, with **123 passing**, **3 failing at socket
creation**, and **0 skipped**. The two existing AGWPE socket tests and the
new KISS real-loopback test received `Operation not permitted` before their
protocol assertions ran. Stream-backed tests passed for connect timeout,
connection and reconnection, fragmented and concatenated input, port and
command handling, malformed frame recovery, cancellation at the write gate,
and lossless transmission of beacon, message, and object frames. The plugin
integration tests passed for AGWPE profile preservation and KISS packet
delivery to the shared APRS engine, including a wrapped WXBOT ACK and
unnumbered reply.

The Gradle wrapper was attempted with Java 17. Its file-lock service could
not determine a usable wildcard IP, so compilation, packaging and JUnit
ran directly under Java 17 against the installed TAK-X CIV 5.8.0 API JARs.
The JAR and ZIP passed integrity checks. All 134 packaged classes use
Java 17 bytecode. The manifest and plugin annotation report 0.5.0, and the
annotation contains the requested App Info description. The icon ZIP is
byte-identical to the 0.4.9 archive, and all 36 pre-build hashes for prior
release and installed files matched.

- `takx-plugin/build-0.5.0/libs/plugin.aprsclient-0.5.0.jar`
- `takx-plugin/build-0.5.0/distributions/iconset_aprs.zip`
- `takx-plugin/build-0.5.0/junit-results.txt`

## Installation and field checks

TAK-X registers the APRS Client as `org.takx.aprs/AprsClient` across versions.
Previous host logs recorded redefinition warnings when multiple release JARs
were present. Close TAK-X, move any previous APRS Client JARs out of the
active plugins directory, and copy only the new JAR into
`/opt/TAKX/plugins/` on this Linux installation. If needed, copy the icon
archive into `/opt/TAKX/resources/tak-assets/iconsets/`. Restart TAK-X and
confirm 0.5.0 in App Info. The README has the transport settings and profile
selection steps.

The installed plugin was left untouched. The restricted environment
prevented a connection to a real Direwolf KISS TCP interface. Live KISS
socket receive/transmit, radio-port configuration, reconnect, and RF
delivery remain field checks. Existing stations and objects can be inspected
and published from the same APRS views after the operator selects the
transport.
