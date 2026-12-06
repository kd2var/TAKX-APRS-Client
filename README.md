# TAK-X APRS Client

The Java 17 library decodes AX.25 APRS UI frames and position-bearing APRS reports. It also includes the Phase 1 metadata parser for textual APRS packets in `SOURCE>DEST[,PATH]:information` format. Run `./gradlew clean build` with JDK 17 (`gradlew.bat clean build` on Windows). On a fresh machine the wrapper and test dependencies require a download. The library has no runtime dependencies beyond Java.

Use `AprsPacketParser.parse(packet)` to extract a comment from the packet. Use `parse(packet, comment, symbolHint)` when a caller supplies a comment or fallback symbol. A supplied empty comment explicitly overrides the packet tail. `ParsedData.symbol` contains the normalized table and code, `ParsedData.overlay` carries an optional overlay ID, and `getAprsSymbol(packet)` returns the raw pair.

## Extraction from APRSImport

- `AprsPacketParser.PacketType` and the original `ParsedData` fields retain their names and types. `getPacketType` retains the original data type identifiers. Classification requires a monitor-style header and can still classify a packet with an incomplete payload.
- `parse` retains symbol precedence, course and speed, wind, temperature, humidity, barometer, altitude, the three rain totals and comment cleanup. Values remain strings in the original fields. PHG, RNG, DFS and luminosity are removed from their recognized metadata positions without exposing new fields.
- `getAprsSymbol` still uses the uncompressed position layout for all four position identifiers. It checks field structure before extracting a pair, avoiding the original false symbols for long malformed or compressed payloads. `normalizeAprsSymbol` retains the base-table mapping and default `/>`. Valid uppercase and numeric overlays are preserved separately. Invalid table IDs use the default symbol.
- `extractComment(Intent, String)` became string-only overloads. They use the first header boundary and extract the complete tail after an uncompressed position, including timestamped positions and embedded altitude. The old extractor lost comments around `/A=` and ignored timestamped positions. Positionless weather payloads are also available.
- The original weather patterns matched anywhere and stripped fragments such as `t123` or `L200` out of ordinary prose. Weather fields now require weather context and a contiguous prefix. The original wind/gust promotion remains. Primary weather symbols and the standard positionless wind prefix are recognized. Altitude matching rejects overlong numbers.
- `getCallsign(Intent)` and broadcast fields were excluded. `getSourceCallsign` instead reads the source from the text header, and `normalizeCallsign` adapts the original trim-and-uppercase convention using a locale-independent conversion. The SSID is preserved.
- The caller's `cleanAprsComment` punctuation-only filter was excluded because it discards valid comments. The icon index/path helpers were tied to ATAK's icon store and were excluded along with station state, Android coordinates and handlers, persistence, map and CoT code, and the messaging bridge.

The reference source is APRSImport commit `3cb9ef29fac1cb4b53f0032e99e5b4dee8e45177`. Packet layouts were checked against the [TAPR APRS Protocol Reference](https://web.tapr.org/software_library/aprs/aprsspec/spec/aprs101/APRS101.pdf).

## Phase 1 parser limits

- The parser recognizes uncompressed position field shapes for symbol and comment extraction. It does not calculate coordinates, validate coordinate ranges or timestamps, or implement compressed, Mic-E, NMEA or third-party decoding.
- Object, item, message and status identifiers are classified. Their bodies are not decoded. Comment and symbol hints can supply metadata independently when available.
- Telemetry support consists of the original position and weather metadata fields. Dedicated telemetry reports such as `T#`, base-91 telemetry and telemetry definitions are unsupported. The weather subset does not decode all signed values, placeholders, extensions or raw weather formats.
- Weather promotion for a position is heuristic when inferred from the legacy wind/gust prefix. Field-shaped text at the beginning of a weather comment can be ambiguous. Header and callsign handling are structural and do not fully validate AX.25 addresses or paths.

## Phase 2 decoder API

- `Ax25Decoder.decode(bytes)` takes byte-aligned data starting at the destination address after HDLC deframing. Use `decodeWithFcs(bytes)` when the input includes its original two FCS octets. The decoder accepts APRS UI control with either P/F value and PID `0xF0`. It preserves up to eight ordered repeater addresses with separate H flags, and accepts up to 256 information octets. Raw bytes and information bytes are returned as defensive copies.
- `AprsDecoder.decode(frame)` decodes information using the AX.25 destination from that frame. `AprsDecoder.decode(destination, information)` accepts the destination callsign without its SSID and the information as a one-character-per-octet string. Use ISO-8859-1 when translating bytes, so embedded Mic-E control octets survive. Keep the input for diagnostics if decoding throws `PacketDecodeException`, which distinguishes malformed input from unsupported formats.
- The report distinguishes uncompressed, compressed and Mic-E formats and classifies station, object and item reports. Coordinates are signed decimal degrees. Ambiguity levels 1–4 return the centre of the ambiguity cell. Keep the ambiguity value when displaying or comparing coordinates. Timestamp strings preserve their transmitted UTC or local markers without inferring a calendar date. Motion uses knots and degrees, altitude uses metres, and compressed radio range uses miles.
- Mic-E accepts grave-accent and apostrophe identifiers, including the Kenwood D700 convention. It recognizes standard and custom message codes, optional base-91 altitude, the APRS101 Maidenhead locator and two- or five-channel hex telemetry. In two-channel telemetry the list contains channels 1 and 3. Raw information includes vendor markers and any uninterpreted extensions.

### Decoder limits

- AX.25 input must already be byte-aligned and deframed. The caller must indicate whether FCS octets are present by choosing the correct entry point. The decoder handles UI frames with PID `0xF0`. Endpoint command/response and reserved bits remain available in the raw bytes without separate fields.
- APRS position reports must begin with their data type identifier. Legacy X1J-prefixed positions, NMEA, third-party encapsulation and weather-only reports are outside the position decoder. Compressed weather wind extensions, area geometry and other unimplemented position extensions lack typed fields. The legacy metadata parser remains available for Phase 1 weather fields.
- Object and item reports, including kills, require a position. Object timestamps require a valid seven-character APRS timestamp. Partial timestamps are returned as transmitted, without calendar or timezone inference.
- Mic-E Rev 0 beta identifiers and beta binary telemetry are reported as unsupported. Apostrophe reports without the Kenwood current-data marker retain an ambiguous old-or-device-current classification. Optional Mic-E hex telemetry is recognized at the start of the tail, and altitude is recognized at the start of the remaining tail after recognized metadata. Vendor suffixes, DAO precision, base-91 comment telemetry, frequencies and embedded position overrides remain uninterpreted. Raw information retains the full payload.
- HDLC processing, transports, transmission, messaging and beaconing are outside Phase 2.

### References and fixture provenance

- AX.25 addressing, control, PID and FCS use [AX.25 Link Access Protocol v2.2](https://files.tapr.org/tech_docs/AX25/AX25.2.2.pdf), sections 3.2–3.5 and 4.3. APRS path length and position, compression, Mic-E and entity layouts use the [APRS Protocol Reference](https://web.tapr.org/software_library/aprs/aprsspec/spec/aprs101/APRS101.pdf), chapters 6–11 and appendix 6. The AX.25 fixture uses callsign characters from figure 3.4, with the shifted bytes calculated from those characters.
- Compressed position values use the APRS101 chapter 9 examples. Ambiguity values use independently calculated cell midpoints, and the Mic-E altitude fixture uses the chapter 10 example of 61 metres. The regression suite also uses captured Mic-E packets from [Dire Wolf's decoder examples](https://github.com/wb2osz/direwolf/blob/dev/src/decode_aprs.c), checked with Dire Wolf's `decode_aprs` utility.

## Phase 3 receive pipeline

`AgwpeClient` connects to a configured endpoint, sends the receive subscription, and passes raw envelopes to `AprsReceiver`. The receiver emits an immutable `PacketEvent` even when either decoder rejects the packet. Use `StationRepository.accept(event)` to merge station state. A future UI can consume the same events independently and read immutable, recency-sorted station snapshots. See [STATION-AUDIT.md](STATION-AUDIT.md) for the APRSImport comparison.

### AGWPE wire format

The 36-octet envelope uses port at offset 0, data kind at 4, PID at 6, ten-octet source and destination fields at 8 and 18, an unsigned little-endian payload length at 28, and a four-octet user field at 32. A single empty lowercase `k` command toggles raw reception on for each fresh connection. An uppercase `K` response contains one TNC prefix octet followed by the complete AX.25 frame. Older Direwolf versions put zero in that prefix. The API uses the channel from the envelope header and removes only the prefix before AX.25 decoding. Direwolf provides the AX.25 octets without HDLC flags or FCS. [AGWPE API](https://on7lds.net/42/sites/default/files/AGWPEAPI.HTM), [Direwolf server implementation](https://github.com/wb2osz/direwolf/blob/dev/src/server.c)

The client reads complete headers and payloads from the TCP stream, bounds payloads at 4096 octets and reconnects on truncated or invalid envelopes. A malformed AX.25 or APRS packet within a well-framed envelope emits an event and the reader continues. Connection status exposes connecting, connected, retry wait and disconnected. Status becomes connected after the subscription write. The command has no acknowledgement. Event callbacks run on the worker and should return promptly. An in-flight callback may complete after a disconnect request.

### Future Raspberry Pi connection

Set `AGWPORT 8000` in the Raspberry Pi's Direwolf configuration, or use the configured custom port. Once Direwolf is running, use the Pi's reachable hostname or IP as the host. For Direwolf on the same machine use `127.0.0.1`. AGWPE is plaintext and unauthenticated. Use a trusted network or a private tunnel. [Direwolf user guide, section 9.5.1](https://raw.githubusercontent.com/wb2osz/direwolf/dev/doc/User-Guide.pdf#page=91)

```java
import java.time.Clock;
import java.time.Duration;
import org.takx.aprs.agwpe.AgwpeClient;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.station.StationRepository;

// Retain the client for the lifetime of the receiving component and close it on shutdown.
var clock = Clock.systemUTC();
var stations = new StationRepository(clock, StationRepository.Config.defaults());
var receiver = new AprsReceiver(clock, event -> {
    stations.accept(event);
    // A packet monitor can also consume every event here, including duplicates and errors.
});
var client = new AgwpeClient(
        new AgwpeClient.Config("raspberrypi.local", 8000, Duration.ofSeconds(5), 5000), receiver);
client.connect();
```

### Station retention and limits

- The default one-hour stale window controls visibility. The 24-hour expiration window controls eviction. Lookups, snapshots, packet ingestion and explicit `expire()` apply expiration. A caller can adjust the stale window and poll snapshots for map changes. Persistence across restarts, distance sorting and map integration are deferred.
- The default 30-second deduplication window compares source station, destination and information bytes and ignores path and radio channel changes. It is measured from the last accepted copy. Duplicates update last-heard and the latest path, without reapplying metadata or appending history. The estimate uses at most 128 recent keys per station. Out-of-order older events remain visible to the receiver but do not alter station state.
- The defaults retain 32 accepted events and 128 changed-position points per station. Motion keeps the latest supplied course, speed and altitude separately from the latest decoded position. Weather fields use Phase 1's supported subset. The latest `T#` report is kept raw. The engine still does not interpret its telemetry definitions or values. Mic-E values are retained where Phase 2 decodes them.
- Object/item positions are available to the packet listener and do not move the transmitting station. There is no dedicated object/item repository, packet monitor UI or disk cache. AX.25 errors may preclude decoding addresses. Bad AGWPE envelopes are logged as connection errors, while well-framed payload errors appear in packet events.
- This receiver does not send APRS traffic or change Direwolf's digipeater beaconing. Phase 2 decoder limits still apply.

## Phase 4 native TAK-X plugin

Use JDK 17 with the installed TAK-X CIV 5.8.0 API libraries:

```bash
./gradlew --no-daemon clean build -PtakxHome=/opt/TAKX
```

The Gradle outputs are `takx-plugin/build/libs/plugin.aprsclient-0.4.0.jar` and
`takx-plugin/build/distributions/iconset_aprs.zip`. The root library remains independent of TAK-X.
The plugin includes the APRS core and 192 original PNGs. TAK-X and CDI libraries come from the host.
The clean build does not install either artifact. A socket-enabled environment is required for
Gradle and the existing loopback mock TCP test.

- **Connection:** Open the APRS Client dock and select Connection. Enter the Raspberry Pi's reachable hostname or IP and Direwolf's AGWPE port, usually 8000, enable the connection and apply. Use `127.0.0.1` for a local instance. Automatic reconnection and delay are configurable. The plugin starts with the connection disabled by default. Settings are persisted independently of the TAK-X user callsign.
- **Stations and persistence:** The plugin stores versioned station snapshots in `~/.takx-aprs-client/stations.bin` and connection settings beside them. Override the directory with the JVM property `takx.aprs.dataDir`. Snapshots are written atomically after changed receptions, on a ten-second checkpoint and on stop. Last-heard drives the 24-hour retention rule. Last-position time, symbol, overlay, motion, weather, raw dedicated telemetry, Mic-E values, path and bounded tracks survive restarts. The raw monitor buffer, per-station event history and short-term duplicate fingerprints are session-only. The plugin displays all retained positioned stations and removes expired or stopped markers. Track points are retained for future rendering.
- **Icons:** The plugin applies the original table and ASCII index to the bundled PNGs. It composites a centered outlined alphanumeric glyph on alternate symbols and uses that same rendered image in the list and in native map markers. The public image setter uses the host's map-icon cache. The optional native ZIP groups the original base artwork and has unique filenames. It is separate from runtime rendering and requires no plugin registration. See [PHASE4-AUDIT.md](PHASE4-AUDIT.md) for the verified archive mechanism and its limits.
- **Packet monitor:** The Packets tab keeps the latest 1,000 received events, including unsupported and malformed data. Toggle Auto-scroll to pause or resume scrolling while reception continues. Select a row to inspect it, use Copy raw for a text representation with nonprintable octets escaped, or Copy AX.25 hex for the exact bytes.
- **Scope:** The plugin displays station markers only. Object/item positions remain in the packet events. This phase adds no transmit or forwarding path. Live TAK-X CDI discovery, rendering and Raspberry Pi connectivity require a future installation and acceptance test.

## Phase 4.1 station information

Click a station row (or select it and press Enter). From the map, open an APRS marker's
native context menu and choose **APRS Info**. Both open the same live card in the APRS
Client dock. Use **Back to stations** to close it or **Center map** to pan to an available
position. [Audit and TAK-X API findings](PHASE41-AUDIT.md)

Weather includes transmitted time when available, latest weather reception, and independent
reception times for each retained reading. A reading is marked stale after one hour.
The plugin preserves old values when newer packets omit them or report placeholders.
The version 2 station snapshot reads version 1 caches and leaves missing packet metadata,
wind units and weather times unreported. The next successful checkpoint upgrades the cache.
Version 0.4.0 cannot read the upgraded file.

The Gradle plugin output is now `takx-plugin/build/libs/plugin.aprsclient-0.4.1.jar`.
The build does not install the JAR.

## Phase 4.2 stations and beaconing

The Stations tab defaults to a 30-minute stale threshold and 24-hour retention.
Hide stale map markers or list rows independently. A stale station remains saved until
the retention threshold measured from last heard. Set sort order to last heard, distance,
callsign or last position, and choose miles or kilometres. Distance uses the current
TAK-X self location, with last-heard sorting and blank distances when it is unavailable.

In Beacon Configuration, enter your APRS callsign and SSID, destination, path, symbol,
optional alternate-table overlay and a printable ASCII comment of up to 43 characters.
The factory destination is `APZTKX` and the factory path is `WIDE1-1,WIDE2-1`.
Both fields are editable. Apply settings saves them and the beacon form restores them at startup.
APZTKX is temporary while the APTAKX allocation request is pending.
The interval is 30–86400 seconds. Automatic beaconing defaults to off, and enabling it
schedules the first beacon one interval later. **Send Beacon Now** validates and saves the
form and attempts one send with the current TAK-X position, even when automation is off.
The two entry points share one pending attempt and a five-second cooldown. A successful
manual submission postpones the next automatic attempt by the configured interval.
When a scheduled slot is due without a valid position or connection, one beacon can
resume when both return. Missed sends are never queued for replay. A write error is not
automatically retried as the same beacon.

The encoder formats an uncompressed APRS `!` position and writes AX.25 UI control
`0x03` and PID `0xF0` with the configured addresses and path. AGWPE writes one uppercase
`K` frame to Direwolf radio channel 0 with a single TNC prefix byte and no AX.25 FCS.
The status distinguishes generation, local TCP submission and failure. Raw AGWPE has
no acknowledgement for individual frame queueing or rejection, and this plugin has no
independent RF confirmation. A TCP write is reported as unconfirmed submission.
The plugin does not alter Direwolf's own digipeater beacon or dispatch CoT traffic.
[APRS wire format](https://web.tapr.org/software_library/aprs/aprsspec/spec/aprs101/APRS101.pdf)
· [AX.25 wire format](https://files.tapr.org/tech_docs/AX25/AX25.2.2.pdf)
· [Direwolf AGWPE raw transmit handling](https://github.com/wb2osz/direwolf/blob/dev/src/server.c)

The new preferences are saved atomically in `station-display.properties` and
`beacon.properties` next to the existing data. The station snapshot remains version 2
and still reads version 1. The Phase 4.2 plugin output is
`takx-plugin/build-0.4.2/libs/plugin.aprsclient-0.4.2.jar`. Cleaning this version
leaves the existing 0.4.1 output directory intact. The archived source, JAR and checksums
are in `releases/0.4.1`. No plugin is installed by the build.

## Maintenance release 0.4.4

The app declares TAK-X startup mode `start` under its existing plugin identity. Station
details show motion speed in mph or km/h using the station distance-unit setting, while
weather wind and gusts retain their reported units. See [the maintenance audit](MAINTENANCE-0.4.4.md)
for the persistence diagnosis and the TAK-X startup preference behavior.

The 0.4.4 output is `takx-plugin/build-0.4.4/libs/plugin.aprsclient-0.4.4.jar`.

## APRS objects, items and messages in 0.4.5

Use the TAK-X **Plugins → Plugins** panel to start and stop APRS Client or to set
**Auto Start**. The plugin uses the host's default startup mode and creates one
APRS session for each start.

**Objects and Items** lists received APRS entities and shows their positions on
the map as labeled markers. **APRS Info** opens the live record. The cache retains
active entries and kill records for 24 hours. A killed entry leaves the map and list.
A new report with the same case-sensitive name and kind can change an entity's
source and position. The transmitting station's own position remains independent.

Select a positioned TAK marker and open **APRS Client → Objects and Items →
Create APRS Object from Selected Marker**. Enter an APRS name, choose the symbol
and overlay and review the position and comment. Confirm the RF submission.
**Manage Published APRS Objects** offers explicit Update and Kill actions for
objects submitted under the current APRS identity. Direwolf TCP submission
provides no RF delivery confirmation.

Open **APRS Messages** in the right-side TAK-X docking workspace alongside
native **Home → Chats**. Native Chats and its Send action continue to belong to
TAK-X. Use **APRS Message** from a station row or marker context menu to prefill
the full callsign and SSID. **New APRS Message** takes a manually entered
address, including stations absent from the station list. Use **Send APRS Message**
to submit over Direwolf. The APRS identity, AX.25 destination, and path come
from the APRS beacon configuration. The native TAK identity and chat transport
are independent.

APRS history retains the latest 5,000 entries, subject to capacity for pending
entries. By default a numbered message gets up to three retries at 60-second
intervals and expires after one hour. **Retry Settings** saves the limit and
interval. Numbered messages addressed to the exact configured APRS callsign and
SSID generate an APRS ACK through the same Direwolf connection. Received
messages, outgoing messages and protocol responses remain visible in the APRS
conversation or the raw receive monitor as applicable.

The 0.4.5 artifact path is `takx-plugin/build-0.4.5/libs/plugin.aprsclient-0.4.5.jar`.
See [the maintenance and API audit](PHASE45-AUDIT.md).

## Messaging and Point Dropper in 0.4.6

In **Stations**, select a station and use **APRS Message** in the dedicated row
or the station's right-click menu. A left click still opens **Station Info**,
which now also has an **APRS Message** button. **New APRS Message** in the APRS
Messages dock accepts a direct APRS address such as `WXBOT` or `N0CALL-9`.
After confirming the destination, enter text and click **Send APRS Message**.

Open **Home → Point Dropper**, place a native point and select it on the globe.
In **APRS Client**, click **Publish as APRS Object**. Give the object its own
APRS name, review its coordinates and select an APRS symbol. The picker includes
both original symbol tables and optional alternate-table overlays. Each table
has two unused artwork slots, which remain visible but cannot be encoded.
Enter an optional comment, then review and confirm the RF submission.

### Install the APRS icon set in TAK-X 5.8.0 CIV

The native Point Dropper icon set is distributed separately as
`iconset_aprs.zip`. It contains 96 **Primary** and 96 **Alternate** symbol
slots. This installation procedure has been tested on Linux.

1. Completely close TAK-X.
2. Create the `iconsets` directory if it does not exist, then copy
   `iconset_aprs.zip` into it without extracting the ZIP. Use the path for
   your installation.
   - Linux — `/opt/TAKX/resources/tak-assets/iconsets/`
   - Windows — `C:\Program Files\TAKX\resources\tak-assets\iconsets\`
3. Restart TAK-X.
4. Open **Home → Point Dropper**. Choose **APRS**, then **Primary** or
   **Alternate**.

To publish an APRS Object, choose an APRS icon, place and name the point, and
select it on the globe. Open **APRS Client → Publish as APRS Object**.
The publication form prefills the APRS table and symbol character from a
recognized icon. Review the object name and coordinates, set an optional
overlay and comment, then confirm the RF submission.

Ordinary TAK icons cannot be transmitted as APRS symbols. If the selected marker
has no valid APRS symbol, APRS Client displays a warning. Choose **Select APRS
Symbol** to open the in-plugin picker or **Cancel** to exit without transmitting.
The ZIP has its own APRS icon-set identifier. The plugin has no host icon
registration step.

Open **Objects and Items → Manage Published APRS Objects** to inspect submission
state and choose **Update** or **Kill**. Updates use the original APRS name and
source. Killed entries remain in the local publication history. Restoring any
publication record does not send a packet.

The release output is `takx-plugin/build-0.4.6/libs/plugin.aprsclient-0.4.6.jar`.
See [the 0.4.6 audit](PHASE46-AUDIT.md).

In the APRS Messages dock, click a message and open **Message Actions** or
right-click the message. Use **Delete message**, **Cancel retries**, or
**Retry message**. The menu also offers **Delete conversation** and
**Clear APRS history…**. Clear asks for confirmation. Deleting an outgoing
message or its conversation cancels any remaining automatic retries.

**Submitted to Direwolf** means the TCP write completed. **Acknowledged**
indicates receipt of the matching APRS ACK. A message with no ACK within
its retry budget becomes **Failed**. **Retry message** explicitly queues a
failed, rejected or canceled message with a fresh APRS number and retry
budget. A transmission already in progress cannot be recalled.

Canceled state and deletions survive restart. Deleted inbound messages
leave a short-lived fingerprint for the normal duplicate-detection window
so retransmissions do not recreate the entries. Canceling, retrying, or
deleting applies only to the APRS Messages dock and its own history.

## Conversation and point publishing controls in 0.4.7

**New APRS Message** saves the destination immediately. **Delete conversation**
removes an empty or populated conversation and cancels its pending retries.
In message history, click an outgoing pending message and choose **Cancel
Retries** from the toolbar or its right-click menu. It stays in the conversation
with its original content and number. **Retry message** creates a new numbered
attempt with a fresh retry budget and keeps the original record.

Select a positioned TAK map point before opening its context menu. Choose
**Publish as APRS Object** there, or use **Publish Selected Point as APRS Object**
in APRS Client. The selected point supplies its name, description and
coordinates. The editable name and comment are fitted to the APRS field limits.
An icon from the native APRS archive prefills the symbol table and character.
The native archive supplies base icons; set an alternate-table overlay in the
APRS picker if needed. The review and RF confirmation still apply.

The release JAR and standalone icon-set ZIP are in
`takx-plugin/build-0.4.7/libs` and `takx-plugin/build-0.4.7/distributions`.

APRS Client receives direct and iGate-wrapped APRS messages addressed to its
configured callsign and SSID. The original sender in an iGate wrapper determines
the conversation. The packet monitor keeps the original RF frame. Stations do
not need a position report to exchange messages. Incoming text is saved to APRS
history, and ACK and REJ responses update delivery status.

The receive log records messages saved to history at INFO. Enable DEBUG for
`org.takx.aprs.receive.AprsReceiver` and
`org.takx.aprs.plugin.MessageService` to trace AGWPE decoding, message
recognition, filters, duplicate handling and ACK/REJ matching. These diagnostics
omit message bodies.

## 0.4.8 messaging and object management

Build with a Java 17 JDK and the TAK-X 5.8.0 CIV SDK using
`./gradlew clean build`. Set `-PtakxHome=/path/to/TAKX` if needed. The plugin
JAR is written to `takx-plugin/build-0.4.8/libs/plugin.aprsclient-0.4.8.jar`.
The standalone icon set is written to
`takx-plugin/build-0.4.8/distributions/iconset_aprs.zip`. Use the APRS icon-set
installation steps above to place the ZIP under the TAK-X working directory at
`resources/tak-assets/iconsets/` and restart TAK-X. The four reserved artwork
slots are excluded from APRS transmission.

### Receiving messages

Direct and single-hop third-party APRS text can be received without a station
position. Third-party conversations use the inner source and packet addressee.
Text for another SSID of the configured base callsign is displayed and saved
without sending an ACK. The exact configured SSID is required to respond to
numbered text or resolve outgoing ACK, REJ, and reply-ACK state. The APRS
Messages panel indicates incoming text in another conversation and provides
an action to open it. Existing message history and retry controls remain
available.

Enable **Detailed receive diagnostics in Packet Monitor** in **Connection
Settings** before reproducing a receive problem. Select the incoming row for
the original AGWPE bytes, outer AX.25 endpoints and path, raw APRS information,
inner header and addressee, message number, classification, and the final
receive decision. The detailed capture is in memory. Routine logs omit chat
bodies. Packet Monitor's raw packet display includes bodies.

### Publishing and retransmitting objects

Use the native Point Dropper APRS archive or select an APRS symbol explicitly
in the publication editor. TAK-X 5.8.0 exposes Point Dropper's `IconsetPath`
metadata, the current and default icon URIs, and the displayed image. The
plugin resolves the archive icon through the icon manager or the known
archive URI. If those lookups fail, it matches unambiguous original-size image
pixels against the bundled archive. Recolored or resized copies can require
manual selection. Set overlays in the APRS picker when needed.

Open **Object Settings** to enable automatic retransmission, edit the interval
(default 10 minutes), see the last submission and next due time, or select a
local object for **Transmit Now**. Automatic retransmission also requires
enabling the individual object in **Manage Published APRS Objects**.
Publication and updates use the same source and object name. **Update Object**
can copy the coordinates of the currently selected native TAK point. All
manual object submissions require confirmation. Killing an object stops
automatic scheduling and saves the killed state before attempting a TCP
submission. Use **Submit Kill Again** if disconnected during the kill.
Each connection starts a fresh interval and automatic submissions are spaced
apart. A restart or reconnect does not replay elapsed intervals.

Objects share the editable destination and path under **Beacon Configuration**.
The defaults are `APZTKX` and `WIDE1-1,WIDE2-1`. The object interval is
separate from the beacon interval. **Hide Locally Published APRS Objects From
Map** hides only the plugin's copy of objects it published and tracks by source
and name. The native TAK point, packet monitor, object management, remote
objects, and retransmission remain available. Object display preferences are
saved in `objects.properties`. Publication history accepts the prior record
formats and persists per-object retransmission flags.

Packet Monitor shows object TX submissions with the destination, path, exact
AX.25 bytes, timestamp, name, symbol, and position. A successful TCP write
shows **submitted to Direwolf over TCP**. An AGWPE RX record supplies separate
receive evidence. An AX.25 path H bit indicates a used digipeater hop. A
changed live report for a previously observed source and object name is
labeled an update. The wire format uses the same live flag for first
publication, repeat, and update.

Station **Last Heard** fields display the computer's local time zone,
including daylight saving time. Cache timestamps, chronological sorting and
stale calculations remain based on UTC instants.

### 0.4.8 receive and wire investigation

[APRSdroid's receive service](https://github.com/ge0rg/aprsdroid/blob/master/src/AprsService.scala)
records the raw packet in its log, parses it, unwraps one third-party envelope,
then dispatches by decoded packet type. Its [message service](https://github.com/ge0rg/aprsdroid/blob/master/src/MessageService.scala)
accepts unknown sources, handles numbered and unnumbered text, and uses the
inner source for storage. It stores text addressed to another local SSID
without sending an ACK. ACK and REJ update pending transmissions separately.
Its [storage code](https://github.com/ge0rg/aprsdroid/blob/master/src/StorageDatabase.scala)
groups message history by peer independently of station data. Its
[broadcast API](https://aprsdroid.org/api/) distinguishes the raw UPDATE,
incoming text MESSAGE, and user-initiated MESSAGETX events. The 0.4.7 plugin
already accepted unknown senders and unnumbered text and unwrapped messages
before conversation assignment. Its exact-SSID filter was stricter, and
it applied a three-character minimum to station message addresses that
AX.25 itself does not impose. Version 0.4.8 adjusts these checks without
incorporating APRSdroid code.

[YAAC's architecture paper](https://files.tapr.org/meetings/DCC_2012/DCC2012-YetAnotherAPRS-client_KA2DDO.pdf)
documents separate AX.25 frame and APRS packet layers and a query-handler
subsystem. The [source distribution and SVN checkout](https://sourceforge.net/p/yetanotheraprsc/wiki/Building%20and%20Modifying%20YAAC/)
were inaccessible in the build environment. YAAC's implementation of
callsign validation, wrapper decoding, unknown senders, bot responses, and
ACK/REJ behavior remains unverified. The protocol reference is
[APRS 1.0.1](https://web.tapr.org/software_library/aprs/aprsspec/spec/aprs101/APRS101.pdf).

The installed 0.4.7 log and message cache show at least one live unnumbered
WXBOT reply saved to the configured identity. That reply reached the message
store. The exact packet from the reported incident was unavailable, so the
loss point for that incident remains undetermined. An exact-SSID mismatch
can be reproduced with a fixture, while a conversation selection can also
keep saved text outside the currently displayed history.

Direwolf's independent `decode_aprs` tool decoded a saved 0.4.7 kill frame as
a valid object on `APZTKX,WIDE1-1,WIDE2-1` with UTC timestamp, coordinates,
and APRS symbol. A saved frame provides evidence of its encoding and the
plugin's submission record. Over-the-air reception, digipeating, and
PinPoint display still require correlation with the live creation frame.

In a headless 0.4.8 session, the archived WXBOT reply loaded from a copy of the
actual 0.4.7 cache and appeared in its conversation. The isolated TAK-X 5.8.0
icon-manager probe resolved 188 encodable native URIs from the installed
archive and rejected all four reserved slots. Direwolf independently decoded
a 0.4.8 creation fixture with both default path hops and an alternate-table
overlay.

Java 17 compiled the core and plugin against TAK-X 5.8.0 CIV. Gradle could
not initialize its file-lock service in the restricted environment. Direct
JUnit ran 107 tests with 105 passing, two failing at loopback socket creation
(`Operation not permitted`), and zero skipped. Live AGWPE/RF reception and
PinPoint display remain field checks.

## 0.4.9 stabilization

**My Published Objects** and **Received Objects** now have separate views.
Published objects can inherit the global retransmission interval or set an
individual interval. **Delete Locally** removes local history and scheduling
without sending a packet. **Kill Object** saves the local killed state and
then attempts the explicitly confirmed RF submission. Received objects use
the station stale thresholds, visibility and retention settings.

In APRS Messages, click a message or use **Ctrl+Up** and **Ctrl+Down** to select
and highlight the full message. ACK and REJ resolution uses the exact peer,
addressee and message ID. An ordinary automated text response does not stop
retries. The packet monitor can show why an acknowledgment matched or was
ignored.

APRS uses the operating-system zone captured by TAK-X at startup. For native
views that support local time, enable **Settings → Display Preferences →
Main Window → Display Local Time**. See [PHASE49-AUDIT.md](PHASE49-AUDIT.md)
for the host investigation and verification.

The JAR and unchanged icon ZIP are produced under `takx-plugin/build-0.4.9/`.
The icon-set installation instructions above apply.

## 0.4.10 messaging rollback

Version 0.4.10 restores the released 0.4.8 APRS message parser, acknowledgment
matching, receive handling, and retry behavior. The object management,
highlighting, and local-time features introduced in 0.4.9 remain available.
See [PHASE410-AUDIT.md](PHASE410-AUDIT.md) for the comparison, replay, and
remaining field checks. The JAR is built under `takx-plugin/build-0.4.10/`.

## 0.5.0 RF transport configuration

Version 0.5.0 uses released 0.4.9 messaging behavior. AGWPE is selected on
upgrade and an existing AGWPE endpoint is used as saved. KISS TCP is an
additional RF transport. Both use the same APRS callsign, destination,
digipeater path, history, and packet processing.

1. In TAK-X, open **APRS Client → Connection Settings**.
2. Select **AGWPE** or **KISS TCP**. For AGWPE use the existing Direwolf TCP
   endpoint, commonly port 8000. For KISS TCP use the server's KISS port,
   normally 8001 for Direwolf. Use `127.0.0.1` for a local server or its
   reachable hostname/IP for a remote server.
3. For KISS TCP, set the **KISS radio port** to 0 for a one-port TNC. On a
   multiplexed server, choose the radio's KISS port (0–15). If Direwolf
   exposes a TCP socket dedicated to a particular radio, use port 0 in the
   KISS header and select that socket's TCP port. The radio port applies to
   both transmit and receive.
4. Select **Connect** to save and activate the selected profile, or
   **Disconnect** to stop the active connection. **Apply** saves the selected
   profile and honors its startup connection checkbox. Automatic reconnect,
   reconnect delay, and the KISS TCP connection timeout are editable.
5. Check the APRS Client header for the active transport and connection state.
   Packet Monitor identifies the transport and radio port and retains AX.25
   bytes. Enable detailed diagnostics to inspect the AGWPE or KISS envelope.

In Direwolf, enable the KISS TCP listener with the appropriate `KISSPORT`
configuration. For example, `KISSPORT 8001` enables the usual endpoint.
The APRS destination and digipeater path stay under **Beacon Configuration**.
They are encoded in the AX.25 frame for either RF transport. KISS settings
live in `rf-transport.properties` alongside the existing
`connection.properties`. The desktop chooses one RF connection at a time.
The transport interface and the KISS byte-stream codec are independent of
the desktop selection and APRS message parser.

### Install 0.5.0 manually

1. Completely close TAK-X. Move every existing `plugin.aprsclient-*.jar`
   out of the active plugins directory to a backup directory.
2. Copy `takx-plugin/build-0.5.0/libs/plugin.aprsclient-0.5.0.jar` into
   the active plugins directory, normally `/opt/TAKX/plugins/` on this
   Linux installation. Keep exactly one APRS Client JAR there. All releases
   share the `org.takx.aprs/AprsClient` identity, and multiple copies
   trigger TAK-X plug-in redefinition.
3. If the APRS Point Dropper icon set is absent, copy
   `takx-plugin/build-0.5.0/distributions/iconset_aprs.zip` unchanged into
   `/opt/TAKX/resources/tak-assets/iconsets/`. The 0.4.9 archive can also be
   used because the artwork and archive are unchanged.
4. Restart TAK-X, confirm **0.5.0** in App Info, open APRS Client, and select
   the desired RF transport.

Build with Java 17 using
`./gradlew --no-daemon clean build -PtakxHome=/opt/TAKX`. See
[PHASE50-AUDIT.md](PHASE50-AUDIT.md) for verification and field checks.

## 0.6.0 Bluetooth KISS on Linux

Bluetooth KISS adds **Classic Bluetooth Serial Port Profile (SPP/RFCOMM)** for
TNCs that expose a bidirectional KISS byte stream. AGWPE and KISS TCP
continue to use their existing settings. Bluetooth uses the same KISS
framing, APRS identity, message history, transmit rules and packet monitor as
the other RF transports.

1. On the Linux computer running TAK-X, have a working Bluetooth Classic
   adapter, the BlueZ service and `bluetoothctl`, and Python 3 with Linux
   RFCOMM socket support. The plugin runs the bundled byte-stream helper
   with `python3` from the TAK-X process's PATH and runs it as the TAK-X user.
2. Enable the TNC's Bluetooth KISS mode, make it discoverable, then pair it
   in the Linux desktop's Bluetooth settings. Follow the radio's PIN or
   confirmation prompts. The plugin uses OS pairing.
3. Open **APRS Client → Connection Settings → Bluetooth KISS**. Choose
   **Discover Devices** and select the TNC, or enter its Bluetooth address
   manually. A discovered name only identifies a Bluetooth device.
4. Enter the TNC's **RFCOMM channel**. Open the device's documentation or
   service listing to confirm which channel carries KISS. The defaults are
   RFCOMM channel **1** and KISS radio port **0**. The RFCOMM channel selects
   the Bluetooth service. The KISS port selects a logical radio inside that
   service. Set timeout and reconnect options as needed, then click
   **Connect**. Use **Disconnect** to stop the active RF connection.
5. Check for **Bluetooth KISS · Connected** in the APRS Client header.
   The default connection timeout is 15 seconds. Packet Monitor identifies
   Bluetooth frames and can display their KISS envelopes.

Bluetooth configuration is stored in `bluetooth.properties`. The profile
selection remains in `rf-transport.properties`. Only the active transport
connects through the desktop settings. The existing 0.5.0 app description and
plugin identity are retained.

**BTECH UV-PRO.** BTECH documents a built-in Bluetooth KISS TNC. A third-party
capture reports Classic RFCOMM channel 1 carrying KISS data for one tested
configuration. The channel and KISS mode depend on the device and firmware.
The UV-PRO was not tested with this plugin, so treat it as a candidate for a
controlled field test. BLE-only TNCs and device-specific BLE GATT profiles
are outside this release's supported connection mode. [BTECH UV-PRO product documentation](https://baofengtech.com/product/uv-pro/) · [Independent UV-PRO protocol capture](https://github.com/chengmania/UVProTermBT/blob/master/docs/PROTOCOL.md)

The manual installation procedure above applies with
`takx-plugin/build-0.6.0/libs/plugin.aprsclient-0.6.0.jar` and
`takx-plugin/build-0.6.0/distributions/iconset_aprs.zip`. Keep exactly one APRS
Client JAR in the active TAK-X plugin directory. See
[PHASE60-AUDIT.md](PHASE60-AUDIT.md) for the Bluetooth investigation, test
results, and remaining hardware checks.

## 0.7.0 APRS-IS

Open **APRS Client → Connection Settings → APRS-IS**. The receive opt-in is
off by default. Enable APRS-IS, check the endpoint, and click **Connect**.
The default server is `noam.aprs2.net:14580`. Use a user-defined filtered
feed when changing the endpoint. The plugin shares the callsign and SSID
configured under **Beacon Configuration**. Connect and Disconnect do not
change **Connect Automatically** on either transport.

Choose a 25, 50, 100, 200 or 500 km radius or enter a custom radius. The
default is 100 km. The APRS-IS client sends a server-side range filter
centered on the current TAK-X self position. The optional latitude and
longitude fields supply a center only when TAK-X position is unavailable.
The client requires a valid center to connect. The range controls the
additional position and object subscription. Filtered APRS-IS feeds may
also supply messages and associated positions outside the radius.

Receive-only operation needs no passcode. **Enable APRS-IS Transmit** is a
separate opt-in. It reveals the masked passcode and authorization controls.
Enter the passcode for the base callsign and apply the settings. Packets
can be transmitted after the server verifies that session. The passcode
is persisted in the plugin data directory and the standard filtered TCP
endpoint uses the APRS-IS plaintext login protocol.

**Send Beacon Now** and **Publish Selected Point as APRS Object** share
the APRS Client header. Beacons and explicitly published objects use the
selected RF connection and also use APRS-IS when it is authorized. The
two submission results are reported separately. Object updates, repeats,
and kills follow the same policy. Ordinary messages and RF acknowledgments
continue using RF. Receiving a packet never forwards it across transports.

The manual installation procedure above applies to a verified
`takx-plugin/build-0.7.0/libs/plugin.aprsclient-0.7.0.jar`. Keep only one
APRS Client plugin JAR in the active TAK-X plugins directory. The icon
archive under `takx-plugin/build-0.7.0/distributions/` is unchanged from
0.6.0. See [PHASE70-AUDIT.md](PHASE70-AUDIT.md) for verification status.
