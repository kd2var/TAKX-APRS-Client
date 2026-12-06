# TAK-X APRS Client 0.7.0 audit

## Architecture

The 0.6.0 RF clients remain the source for AGWPE, KISS TCP, and Bluetooth
KISS. `PluginSession` owns an independent `AprsIsClient` and a separate
writer for its packets and filter commands. The RF selection, disconnect,
and retry paths do not close APRS-IS. APRS-IS uses its own generation
through the client instance, so a callback from an old connection is ignored.

An Internet line is kept in TNC2 form and adapted to the existing APRS
payload decoder. The original TNC2 line, including q notation, is available
from Packet Monitor. Senders and destinations must fit the current station
identity model, which uses AX.25-style numeric SSIDs. Unrepresentable TNC2
addresses are reported as unsupported. Station identities and duplicate
windows remain shared. The received-object store still reads RF-only
snapshots and uses the extended format only when an Internet object is
present. Stations, objects, and map integration share the same repositories.
The parser and RF message-number matching rules remain in place.

A numbered APRS-IS text message is stored in history without an RF ACK
obligation. A matching physical RF copy can legitimately queue an RF ACK.
An APRS-IS ACK or REJ is visible in Packet Monitor without changing an
RF retry. No packet receive path submits an Internet publication. Existing
local publication records supply the only object repeat/update/kill path.

Receive opt-in, startup connection and transmit opt-in are independent.
Opt-in defaults off. Login uses the Beacon Configuration identity and a
range filter at `noam.aprs2.net:14580` by default. Optional manual coordinates
are used only when the self marker is unavailable. Movement by at least
5 km permits an in-session filter update, with a 30-second check interval.
The range is an additional server-side geographic subscription. The
baseline traffic rules of the filtered feed still apply.

The server's login reply must explicitly verify the same identity before
the transport accepts typed beacon or local object writes. Transport
guards are enforced at submission. Disabling transmit revokes authorization
without dropping the current receive connection. Separate RF and APRS-IS
attempts expose independent results and continue to support each channel
when the other is unavailable. Both can report a transport submission.
Neither reports that the packet was delivered. There is no network
bridging, iGate, digipeater or TAK CoT publishing.

APRS-IS settings are saved in a separate atomically replaced preferences
file. The Linux temporary file uses owner-only access. The passcode is
masked in the UI and excluded from logs and receive diagnostics. The
ordinary APRS-IS TCP login itself uses plaintext. Existing RF endpoint
settings are preserved. The RF `enabled` settings continue to serve as
startup preferences. The Connect and Disconnect buttons manage the
current session independently.

[APRS-IS login protocol](https://aprs-is.net/Connecting.aspx) ·
[Server verification rules](https://aprs-is.net/ServerDesign.aspx) ·
[Server-side filter syntax and baseline behavior](https://www.aprs-is.net/javAPRSFilter.aspx)

## Verification status

The Gradle wrapper was attempted against installed TAK-X CIV 5.8.0 using
its Java 17 runtime. Initialization failed before tasks ran because the
sandbox does not provide a usable wildcard IP for Gradle's file-lock handler.
The installed TAK-X Java 17 environment is a runtime without `javac`. Its
system Java 21 counterpart also lacks a compiler. The earlier temporary
Java 17 SDK is absent from this session. Until an SDK is available or
Gradle can run in a suitable local environment, the 0.7.0 JAR and source-based
regression run are pending.

The complete precompiled 0.6.0 suite ran as a baseline on the installed
Java 17 runtime. **132 tests ran, 129 passed, 3 failed at sandboxed TCP
loopback socket creation, and 0 were skipped.** These results describe
0.6.0 only. New source tests cover APRS-IS opt-in, login and authorization,
filter construction and updates, connection-independent dispatch,
shared TNC2 reception, receive-only message handling, and UI visibility.
They require a 0.7.0 build before execution. A Java PSI syntax check
reported zero parse errors across the production and test source files.
That check does not replace compilation or JUnit.

The default endpoint did not resolve in this sandbox. Live APRS-IS
receive-only login, server-side filter behavior, authorization, and
Bluetooth/RF operation were not tested on 0.7.0. No live transmission or
installation was performed. The original release artifact and installed
0.6.0 JAR passed checksum verification. The copied 0.7.0 icon ZIP is
byte-identical to 0.6.0 and passed ZIP integrity verification.
