# TAK-X APRS Client 0.6.0 audit

## Baseline and preservation

The 0.5.0 source was the development baseline. The installed 0.5.0 JAR
matched the 0.5.0 build artifact. The APRS message parser and matching
service source files are unchanged. Both transports from 0.5.0 retain their
saved endpoints and reconnect settings. The installed TAK-X host is 5.8.0
CIV. The 0.6.0 build uses Java 17 and retains the existing plugin family,
type, and App Info description.

## Bluetooth investigation

The installed host runs Linux Mint Debian Edition 7 with BlueZ 5.82 and
an `hci0` controller exposed in sysfs. Java 17's TCP socket API supplies
the existing TCP transports. The Bluetooth connection uses a separate local
helper because Java's standard socket API has no RFCOMM address family
interface. Python 3 exposes Linux `AF_BLUETOOTH` and `BTPROTO_RFCOMM`.
The helper opens this socket, signals readiness to the Java client, and
copies bytes bidirectionally over stdio. It uses the ordinary TAK-X user
context and does not bind a kernel RFCOMM device or invoke a shell.

Classic SPP/RFCOMM is appropriate for devices exposing raw KISS as a
bidirectional serial stream. BlueZ can discover both Classic and
Low Energy devices. A BLE GATT transport typically needs the device's
specific service and characteristics, notification and write semantics,
and fragmentation rules. Version 0.6.0 implements Classic RFCOMM. A
Bluetooth product name or an advertisement is insufficient to identify
a usable packet-data service.

BTECH advertises a Bluetooth KISS TNC in the UV-PRO and documents
firmware-level KISS changes. A third-party captured exchange identifies
Classic RFCOMM channel 1 carrying actual KISS frames for a tested UV-PRO
configuration. The same report identifies a different channel for
companion-app control traffic. Those results establish that the interfaces
must not be treated as interchangeable. The project has no hardware
verification of the UV-PRO or a particular firmware version. No device
compatibility claim is made for this build.

- [BlueZ bluetoothctl manual](https://manpages.debian.org/trixie/bluez/bluetoothctl.1.en.html)
- [Python Linux Bluetooth socket API](https://docs.python.org/3/library/socket.html)
- [BTECH UV-PRO Bluetooth KISS product documentation](https://baofengtech.com/product/uv-pro/)
- [BTECH firmware changelog](https://baofengtech.com/uv-pro-firmware-changelog/)
- [Independent UV-PRO RFCOMM capture and analysis](https://github.com/chengmania/UVProTermBT/blob/master/docs/PROTOCOL.md)

## Implementation

**Bluetooth KISS** is a selectable RF profile alongside AGWPE and KISS TCP.
BlueZ Classic discovery runs off the desktop event thread and the results
populate a device selector. The operator can also enter the device address
directly. Linux Bluetooth settings handle bonding and pairing prompts.
RFCOMM channel, KISS radio port, startup connection, timeout, reconnect
policy and delay are configurable. The selected RF connection uses the same
connect/disconnect controls and displays both state and connection errors.

The generalized KISS stream client uses one codec and receive lifecycle
for RFCOMM and TCP. AX.25 bytes reach the original APRS receiver through the
same transport frame interface, including radio port and KISS envelope for
diagnostics. The transmit path likewise uses the existing encoders and
scheduler. APRS messages, message history, retry policy, stations, beacons,
object storage and object controls are shared across all profiles. The
desktop activates one RF profile at a time. Bluetooth address and policy
are saved separately from the existing AGWPE and KISS TCP endpoints.

The new core files are `BluetoothKissClient.java`,
`BluezDiscovery.java`, `KissStreamClient.java` and the packaged
`rfcomm.py` helper. `KissTcpClient.java` now supplies a socket-backed
stream to the shared client. The new plugin files are
`BluetoothSettings.java` and `BluetoothConnectionPanel.java`. The session,
RF profile selector, and version metadata wire in the third RF transport.
The tests add `BluetoothKissClientTest.java` and
`BluetoothTransportIntegrationTest.java`. The release adds no iGate,
digipeater, modem, forwarding or APRS-IS functionality.

## Verification and outstanding hardware checks

The Gradle wrapper was attempted with Java 17. It stopped before task
execution because its file-lock service could not determine a usable
wildcard IP in the sandbox. The fallback used Java 17 for compilation,
packaging and direct JUnit against the installed TAK-X CIV 5.8.0 libraries.

**132 tests ran.** 129 passed, 3 failed at TCP loopback socket creation
with `Operation not permitted`, and 0 were skipped. Stream-backed
Bluetooth tests exercised Classic connection/disconnect, cancellation
during connection, timeout reporting, reconnect after EOF, fragmented
and concatenated KISS input, device-list parsing, logical-port and
command filtering, and binary transmit and receive. Integration fixtures
covered restoration of all profiles and Bluetooth delivery of standard
APRS text, wrapped WXBOT ACK and reply, REJ, station position, and object
packets.

The packaged Python bridge also passed readiness, binary transmit,
fragmented and concatenated receive, and EOF checks with a Unix socketpair
substituted for the radio socket. The same 23 messaging tests passed
against the installed 0.5.0 and 0.6.0 JARs separately. The normalized
disassembly of `AprsMessage`, `MessageService`, `Ax25Decoder` and
`AprsReceiver` matched the installed 0.5.0 JAR.

The Bluetooth hardware probe reached the installed Python's RFCOMM API,
but the sandbox denied socket creation. The installed `bluetoothctl`
could report its version, but controller discovery failed in its BlueZ
D-Bus connection here. No device was paired, connected or used for RF in
this release build. BLE is outside the supported connection mode.
Production BlueZ discovery, real Classic reconnect, and UV-PRO RF
transmit/receive remain unverified. Field testing
should record the exact TNC and firmware, RFCOMM channel, pairing result,
monitor receive and transmit evidence, and any disconnect reason.

## Artifacts

- `takx-plugin/build-0.6.0/libs/plugin.aprsclient-0.6.0.jar`
- `takx-plugin/build-0.6.0/distributions/iconset_aprs.zip`
- `takx-plugin/build-0.6.0/junit-results.txt`

The JAR and ZIP passed integrity checks and all 41 prior file hashes matched.
The icon ZIP is byte-identical to the 0.5.0 distribution. The 0.6.0 release was
not installed. The README documents manual installation and Bluetooth
configuration.
