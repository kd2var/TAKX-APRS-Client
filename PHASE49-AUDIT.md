# TAK-X APRS Client 0.4.9 stabilization audit

Target host is TAK-X CIV 5.8.0. The build uses Java 17 and a separate
`takx-plugin/build-0.4.9/` output. The installed host and plugin were used
read-only. The release remains an AGWPE APRS client with its own history,
identity and UI. Native TAK Chats and CoT use their existing TAK transport.

## ACK and REJ investigation

The installed APRS history contains WXBOT text replies with no APRS message
number and recent outgoing requests with numbers 6 and 7 in the canceled
state. Earlier numbered requests had expired. The saved text replies establish
that the receive path worked for those packets. They cannot establish whether
WXBOT sent a separate ACK, whether Direwolf received one, or whether any ACK
carried different addressing or a different number. The original AGWPE or
radio capture from the reported exchange was unavailable.

The receive path runs from Direwolf's AGWPE raw `K` record through TNC-prefix
removal and AX.25 UI/PID decoding. The APRS receiver classifies a direct message
or unwraps a single third-party header before parsing the nine-character
addressee and payload. MessageService uses the decoded sender, including inner
source for a wrapped packet, exact local addressee and the message number to
resolve one pending outbound entry. The result is saved to APRS history and
displayed on the next UI refresh. The retry scheduler only processes pending
entries.

Version 0.4.8 classified bare `ack` and `rej` plus a valid ID, including its
existing trailing-brace compatibility form. Its parser missed a documented
legacy echo of a reply-ACK token such as `ack10}09`. Version 0.4.9 matches
that packet against ID `10`, preserving pending ID `09`. This differs from
a numbered text reply using `{MM}AA`, where only the explicit `AA` field
acknowledges an outbound message. A plain bot reply leaves the pending entry
untouched. ACK, REJ and embedded reply-ACK resolution require the exact local
SSID and destination peer. Text for another local SSID may be displayed, with
both outbound ACK and embedded reply-ACK handling suppressed.

The old service also counted a reserved send attempt as submitted before the
transport checked whether the write could proceed. Matching now requires
a previously submitted message or a current write that passed the transport
gate. A fast response can resolve the write without a later completion
overwriting the status. The existing ACK status, retry cancellation, deletion
and persistent conversation format are preserved.

Optional **Detailed receive diagnostics in Packet Monitor** reports outer and
inner addressing, classification, numbers and the decision, including a wrong
addressee, reply from the wrong peer, unmatched number, message no longer
pending, or a message whose write has not started. Detailed raw bytes and text are confined to
the packet monitor. Routine logs omit message bodies.

APRSdroid's service unwraps a third-party message before dispatch and uses the
effective source and message number for ACK/REJ against its outgoing message
store. It checks the exact local addressee for receipt-control packets and
accepts chat text without a station position. It displays text for another
SSID of its local base call without acknowledging it. YAAC's Java architecture
separates AX.25 frames from APRS payload handling, but the SourceForge SVN
source and the distributed archive could not be retrieved here. YAAC's
ACK parsing and bot-specific behavior remain unverified. No source from
either implementation was incorporated.

- [APRSdroid packet dispatch](https://github.com/ge0rg/aprsdroid/blob/master/src/AprsService.scala)
- [APRSdroid message and acknowledgment processing](https://github.com/ge0rg/aprsdroid/blob/master/src/MessageService.scala)
- [APRS reply-ACK message and echoed acknowledgment specification](https://www.aprs.org/aprs11/replyacks.txt)
- [YAAC architecture](https://files.tapr.org/meetings/DCC_2012/DCC2012-YetAnotherAPRS-client_KA2DDO.pdf)
- [YAAC source distribution](https://sourceforge.net/p/yetanotheraprsc/wiki/Building%20and%20Modifying%20YAAC/)

## Published and received objects

**My Published Objects** contains the local publication history. Selecting a
record shows its source, name, coordinates, symbol and overlay, comment,
creation time, last TCP submission, next scheduled time, interval and status.
Creation time is captured when a new publication is first submitted. Older
publication records may have no known creation time. An object may override
the global interval in minutes and clear that override to inherit the global
schedule. Both the ten-minute default and the global and individual automatic
retransmission gates remain in effect. Only published records are schedulable.
The existing explicit Point Dropper publication, update, manual submission
and independently editable shared beacon destination and path are retained.
This release publishes APRS Objects. APRS Items remain available on reception.

**Received Objects** alongside **Stations** shows received objects and items,
origin, position, symbol, Last Heard and stale status. Selecting a row opens
its details. **Center Map** uses the existing supported globe API and reports
when a map view is unavailable. Stale thresholds, list and map visibility, and
retention come from the station settings. Last Heard stays the wire reception
instant in the existing entity snapshot format. The receive store preserves
APRS101's remote same-name ownership replacement. The local source/name
namespace keeps a same-name remote report separate from a tracked publication
and its optional map suppression.

**Delete Locally** removes the persistent publication record, clears its
cached local echo, and stops scheduling. It sends no wire packet. A socket
write already underway cannot be recalled. **Kill Object** first saves the
killed state and stops scheduling, then attempts the explicitly confirmed
RF kill submission. When disconnected or a submission fails, the operator
sees the local killed state and that RF kill delivery is unconfirmed. The
operator can select **Submit Kill Again** after reconnecting. Packet Monitor
continues to separate TCP submission from received evidence.

[APRS101 object and item replacement rules](https://www.aprs.org/doc/APRS101.PDF#page=67)

## Message selection

Click a message or use **Ctrl+Up** and **Ctrl+Down** to move selection by
message. The selected range is highlighted across its visual rows, including
wrapped lines. The menu binds actions to the message selected when it opens.
A status refresh keeps that selection and position when the message survives.
Deleting a message clears its selection and keeps its conversation.

## TAK-X and local time

The installed TAK-X 5.8.0 user manual, section 5.2, locates **Settings →
Display Preferences**. It lists common display options. Inspection of the
installed 5.8.0 classes confirmed a **Display Local Time** checkbox in the
**Main Window** section of that page, backed by the `displayLocalTime` user
preference. Enable that checkbox for TAK-X views that use its current-time
formatter. The installed default user preferences set `TimeZone` to `UTC`,
and the standard formatter switches to the captured local zone when local
display is enabled.

`BareProgramEnvironment` captures the JVM's startup system zone. During
launch, `ApplicationLauncher` sets the JVM default to UTC. Consequently,
`ZoneId.systemDefault()` inside a running TAK-X plugin sees UTC even when
Linux has a local IANA zone. Native chat views use
`StandardTimeFormatting` and react to the local-time preference. The native
System Messages view uses a separate `SimpleDateFormat` based on the JVM
default and has no corresponding preference branch. The checkbox applies to views wired to the host formatter.

The supported `IProgramEnvironment.getLocalTimeZone()` API supplies the
startup system zone to APRS Client. APRS displays local time in station
lists and details, packet views, conversations and object views regardless of
the native display checkbox. Packet timestamps encoded by APRS are shown
as wire fields when applicable. Persisted instants, sorting, retry deadlines,
stale age, and expiration remain UTC-based. Neither the Linux timezone nor
the host JVM timezone is modified by the plugin.

## Verification and field checks

The installed APIs were inspected directly from the TAK-X 5.8.0 CIV client and
platform JARs. Full build initialization with the Gradle wrapper was blocked
by the sandbox's lack of a usable wildcard IP for its file-lock service.
Java 17 compilation and direct JUnit were used to verify and package the
release in the requested output directory. The two loopback integration tests
fail at socket creation under this restriction and require a socket-enabled
environment.

- Direct JUnit ran **113 tests**, with **111 passing**, **2 failing at sandboxed loopback socket creation**, and **0 skipped**. Both socket failures occurred before the protocol assertions ran.
- ZIP and CRC checks passed for the plugin JAR and icon set. The Java 17 `jar --validate` implementation stopped on record components, so ZIP integrity was verified independently with `unzip -t` and the Python ZIP reader. The manifest and plugin annotation both identify 0.4.9. All 121 packaged classes have Java 17 major version 61.
- SHA-256 verification passed for all 32 prior release and installed-plugin files included in the pre-change snapshot, including the original 0.4.1 JAR and source archive and the installed 0.4.8 JAR. The distributed icon ZIP is byte-identical to the 0.4.8 ZIP.
- Direwolf's `decode_aprs` independently recognized the generated live object and the corresponding kill fixture, including alternate symbol overlay 7. The fixture has destination `APZTKX` and path `WIDE1-1,WIDE2-1`. Unit tests verify exact ACK and REJ matching, including the wrapped `ack10}09` case.

Artifacts:

- `takx-plugin/build-0.4.9/libs/plugin.aprsclient-0.4.9.jar`
- `takx-plugin/build-0.4.9/distributions/iconset_aprs.zip`
- `takx-plugin/build-0.4.9/junit-results.txt`

Field checks remain for the original WXBOT exchange with simultaneous
Direwolf or AGWPE capture, TAK-X desktop checkbox behavior, click and keyboard
appearance in the host theme, received-object centering in the running map,
RF object updates and kills, and RF confirmation in other clients. No release
was installed and no RF transmissions were initiated for this audit.
