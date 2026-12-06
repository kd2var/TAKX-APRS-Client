# APRS Client 0.4.6 maintenance audit

- New APRS Message calls the same destination parser as the encoder and history reader. The extra digit requirement rejects WXBOT before a conversation can open. Retain AX.25 address and SSID limits, distinguish reserved group/bulletin destinations, and use a destination dialog that keeps validation feedback beside the address field. Make the composer visibly labeled, focus it when opening a conversation and retain the existing message history, queue and rotary launch path.
- The station table opens Station Info on a left click. The separate message button shares a wrapping FlowLayout with sort and distance settings in a single-height row. It can be clipped in a narrow dock, and the info card has no message action. Give the list button a dedicated row, retain right-click and add a message action in Station Info.
- The installed PointDropperPanel registers every set returned by IconSetManager.getAllIconSets. The host lazily scans `resources/tak-assets/iconsets` under its working directory for ZIPs and has a separate built-in legacy ZIP. A standalone APRS icon ZIP can be provisioned by the operator in that resource directory and picked after a full host restart. The public IIconSetManager and installed UI expose no import or dynamic registration operation for custom icon sets. Keep the existing standalone ZIP and do not write to the host. The native selection supplies artwork and can prefill the APRS table/code when the icon URI resolves to our dedicated icon-set UID. The publication form otherwise requires an explicit symbol choice and supports an optional overlay. Build that picker from the original bundled resources and share the existing renderer.
- 0.4.5 places Create and Manage controls on the Objects and Items tab in a wrapping row. Creation starts with IMapObjectManager.getSelectedMapObject and copies only its coordinates. Provide a plainly labeled publication action at the top of the APRS dock and put the management action on the entity tab. Preserve native Point Dropper and require a final confirmation showing the fields that will be encoded and submitted via the existing AGWPE socket.
- 0.4.5 writes active objects to a separate properties file and removes the record after submitting a kill. Keep the same file and read its legacy raw-frame values. Record create, update and kill states with their last submission time. A killed record is inspectable and stays inactive after restore. Preserve the name/source key and prevent updating a killed record. No persistence work may enqueue an RF packet.
- Set the Gradle output and host annotation to 0.4.6. Verify the prior artifact hashes and original icons, exercise operator actions and stored state with regression tests, and independently decode transmitted frames. Attempt a full Java 17 Gradle build in this workspace. No installation or live RF transmission is part of verification.

Wire formatting follows [APRS101 chapters 11 and 14](https://www.aprs.org/doc/APRS101.PDF).

## Verification

- Compiled and packaged with Java 17.0.21.1 using the installed TAK-X 5.8.0 CIV API libraries. Verified 0.4.6 in the manifest and plugin annotation, class-file version 61, and all 192 original PNGs byte-for-byte against 0.4.5.
- Gradle stopped before executing tasks because the sandbox blocked its file-lock contention service. Direct JUnit ran 86 tests with 84 passes, 2 failures and 0 skipped. The two failures were the Direwolf loopback tests, both at server socket creation.
- Dire Wolf's standalone decoder confirmed the WXBOT message, object creation, movement and symbol update with overlay 7, and the corresponding kill report.
- Prior release artifacts and both installed APRS JARs matched their pre-build checksums. Live TAK-X dialog behavior, Point Dropper startup loading with the new ZIP, and 0.4.6 RF delivery were not exercised. No application files or installed plugins were changed.

## Message management follow-up

0.4.6 continues to use the same APRS Messages dock and message history path.
The new snapshot format reads the previous format and saves message deletion
fingerprints and expiration separately from visible entries. A duplicate
within the standard window cannot recreate a deleted message or its queued
ACK. Existing messages retain normal repeat-ACK behavior. A manual retry uses
a fresh APRS number so a late ACK from the old attempt cannot resolve it.
Cancellation is checked at the AGWPE socket write lock. An already-started
write may still finish, and its result cannot restore the canceled entry.

The refreshed 0.4.6 JAR was built with Java 17 against TAK-X 5.8.0 CIV.
Gradle again stopped before task execution at its file-lock contention service.
Direct JUnit ran 93 tests with 91 passes, 2 failures and 0 skipped. Both
failures were the sandbox denying loopback socket creation in the existing
AGWPE integration tests. The prior release and installed JAR hashes matched.

## Native Point Dropper verification

The host's startup/first-use icon manager lists direct children of
`resources/tak-assets/iconsets` under the application working directory.
It accepts ZIP filenames case-insensitively and separately considers
`resources/TAKX_legacy.zip`. It does not search project data or recurse into
subdirectories. The APRS ZIP has the expected root XML, unique prefixed names,
and Primary and Alternate groups matching the original resource bytes.

An isolated Linux probe staged the original ZIP under that relative path in a
temporary working directory and called the installed host manager's normal icon
lookup. It found APRS and round-tripped all 192 native icon URIs. The installed
Point Dropper icon grid created 96 buttons for each group. The probe constructed
the host components in isolation. Production uses public lookup and map-object
APIs. No host files were changed. The Windows directory convention follows the
same platform-neutral Java path resolution and remains untested on Windows.

Point Dropper records the icon-set URI on a placed marker. The publisher checks
the APRS UID and filename, maps the suffix using ASCII 33, and recognizes the
188 encodable icons. Four artwork slots (94 and 95 in each group) have no wire
symbol. Native base icons carry no overlay metadata. The in-plugin picker can
set an overlay, and the review shows the table, character and overlay. Unknown
icons require the operator to choose the existing picker or cancel.

The rebuilt JAR remains 0.4.6 with Java 17 class files. Direct JUnit ran 94 tests
with 92 passes, 2 loopback socket failures and 0 skipped. Gradle remained
blocked before task execution. Earlier and installed JAR hashes matched.
