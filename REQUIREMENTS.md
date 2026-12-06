# TAK-X APRS client requirements

## End state

Provide a native TAK-X APRS client with an independent Java APRS core. Users can receive, inspect, display and originate APRS traffic through a configured APRS connection. TAK-X supplies the user interface and access to positions or markers that the operator explicitly chooses to use for APRS.

## Connections and monitoring

- Support AGWPE over TCP and KISS over TCP, including use with an external TNC such as Direwolf.
- Support Bluetooth KISS with the BTECH UV-PRO. Verify compatibility on the actual radio before claiming support.
- Support a direct APRS-IS connection with configurable server and login settings and APRS-IS filtering.
- Show live raw received and transmitted packets, including packets the parser cannot interpret, with their connection, direction and time. Expose connection state and errors.

## Station identity and beaconing

- Configure the local APRS callsign and SSID independently of the TAK callsign and CoT identity.
- Configure beacon enablement, position source, digipeater path, interval, symbol, overlay when applicable and comment. Provide an explicit manual beacon action alongside periodic beaconing.
- Send beacons through the configured APRS connection. Direwolf's digipeater beacon schedule, identity and settings remain independent of TAK-X beaconing.

## APRS display and interaction

- Show APRS stations, objects and items in TAK-X with the appropriate primary or alternate symbol and overlay. Show reported position, callsign or name, comment, last heard time and available weather or telemetry fields. Track object and item lifecycle and stale entries.
- Let the operator explicitly select a TAK marker and publish it as an APRS object. Present the object name, position and APRS transmission settings for review before transmission.
- Support sending and receiving APRS messages addressed by APRS callsign. Handle APRS message IDs, acknowledgments, rejection, duplicate reception, retries and delivery state.

## Traffic boundaries

- Keep ordinary TAK CoT and APRS traffic strictly separate, including identities, routing and transmission controls. Display APRS data locally in TAK-X without publishing it as ordinary TAK CoT to peers or servers.
- Never automatically transmit ordinary TAK markers or CoT onto APRS. The selected-marker action creates a new APRS object only when the operator initiates it.
- Never automatically forward traffic between TAK, APRS-IS and RF transports. The client does not act as an iGate, digipeater or transparent relay.

## Phase 1 scope and acceptance

Extract the portable APRSImport text parser into a standard Gradle Java 17 project. Retain packet classification, symbol lookup and normalization, comment processing and the existing weather and position metadata fields. Support plain Java packet and optional comment strings. Regression-test the original behavior and document deliberate corrections. Build and test without Android, APRSdroid, ATAK or TAK-X dependencies.

## Phase 2 scope and acceptance

- Decode deframed AX.25 APRS UI frames with source, destination, SSIDs, ordered digipeater path, repeated flags, control, PID and information bytes. Preserve the original bytes and reject malformed address chains, invalid lengths and unsupported frames.
- Decode standard and timestamped uncompressed and compressed APRS positions, including coordinates, ambiguity, symbols and overlays, comments and applicable motion and altitude fields.
- Decode current and apostrophe Mic-E using both the AX.25 destination and information bytes. Report the Mic-E message type, motion, position ambiguity, symbol, overlay, optional altitude and supported extensions. Identify unsupported variants explicitly.
- Decode live and killed objects and items, including names, positions, applicable timestamps, symbols, overlays and comments.
- Verify Java 17 builds and regression tests with Gradle using published or independently decoded packet fixtures. Keep Phase 2 receive-only and obtain approval before starting Phase 3.

## Phase 3 scope and acceptance

- Audit the original APRSImport station logic and the `feature/tracks` and `callsign-parser-work` refs. Reuse portable merge, retention and metadata behavior.
- Receive Direwolf AGWPE raw AX.25 over TCP with configurable endpoint and reconnect delay. Keep transport independent of APRS decoding and state.
- Publish immutable RX events with reception time, raw AX.25 bytes, available addresses and path, decoded information, and separate malformed and unsupported outcomes.
- Maintain one station per source callsign/SSID, last-heard and last-known position, metadata, separate stale/expiration windows, and bounded packet and track history.
- Use mock TCP tests and retain all Phase 1 and Phase 2 tests. Phase 3 ends with verification and user review. Phase 4 requires explicit approval.

## Phase 4 scope and acceptance

- Provide a Java 17 native TAK-X CIV 5.8.0 plugin with a configurable receive-only Direwolf connection and local, transient APRS station markers.
- Restore retained station state and tracks after restart and expire records 24 hours after last heard by default. Preserve last-position time independently, including through positionless packets.
- Audit TAK-X archive compatibility and reuse APRSImport artwork and table mapping. Render alphanumeric overlays over the alternate symbol and use the same artwork in the station list and map.
- Show a bounded packet monitor with filtering, adjustable autoscrolling, raw copy, packet details and visible decoding failures.
- Package the core with the plugin but keep TAK-X libraries compile-only. Verify with Java 17 and mock data. Installation and Phase 5 require separate approval.

## Phase 4.1 station information

Provide one live station information view reachable from the station list and each owned
TAK-X marker's Station Info context action. Display identity, symbol/overlay, position and
movement, separately timed weather values, last packet and digipeater information, and
comments/metadata. Preserve version 1 cache data while upgrading to timestamped weather
and packet metadata. Phase 4.1 installation requires explicit approval.

## Phase 4.2 scope

Persist station display and expiration settings, sortable station distances from TAK-X
self position, and independent APRS beacon settings. Add explicit manual and scheduled
uncompressed station position beacons over Direwolf AGWPE. Preserve the v2 station
snapshot format and its version 1 reader. Do not change the Direwolf digipeater beacon.
A submitted AGWPE raw frame does not prove queue acceptance or RF transmission.

Phase 4.3 will add received object/item lifecycle, persistence and rendering, then an
explicit confirmed conversion of a selected TAK marker to an APRS object, including updates
and kills. Phase 4.4 will add APRS messaging, acknowledgements, retry and history.
Each future phase and installation requires approval.
