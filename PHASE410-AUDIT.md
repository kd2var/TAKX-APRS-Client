# TAK-X APRS Client 0.4.10 messaging rollback audit

## Reference and scope

The installed 0.4.8 and 0.4.9 release JARs were the comparison references.
The repository snapshot has no accessible Git history or separate 0.4.8 source
archive. The 0.4.8 implementation was reconstructed in source and verified
against the released classes by comparing Java disassembly and replaying the
same regressions against the actual JARs. No 0.4.8 or 0.4.9 files were edited.

## Changes that affected messaging in 0.4.9

| Path | 0.4.9 change and 0.4.10 disposition |
| --- | --- |
| AGWPE envelope, AX.25 UI/PID decoding and APRS packet dispatch | The released classes were identical between 0.4.8 and 0.4.9. No repair was needed here. |
| Third-party header and station parsing | The released message unwrapping and callsign methods were identical. Both direct and iGate-wrapped messages continue to resolve the effective source and addressee before reaching MessageService. |
| ACK and REJ parsing | 0.4.9 expanded the standalone response regex and added a guard for full reply-ACK suffixes. 0.4.10 restores the 0.4.8 pattern, including its existing short trailing-brace behavior. |
| Sender, recipient and number matching | 0.4.9 retained exact sender, destination SSID and message-number comparisons but split the lookup into sequential rejection branches. It returned at the first matching address/number that failed eligibility instead of continuing the scan. The original single eligibility predicate and matching scan are restored. |
| Eligibility and retry processing | 0.4.9 replaced the attempted-send check with a requirement for `WAITING_FOR_ACK` or an exact match to the temporary `writing` entry. Its send gate populated that entry and its tick cleared it in a `finally` block. 0.4.10 restores the attempted-send check, the original history-membership cancellation gate, and the prior tick. |
| Text reception and diagnostics | 0.4.9 appended extra diagnostic results for embedded reply-ACKs and reported their number separately in Packet Monitor. The 0.4.8 decision strings and embedded reply-ACK processing are restored. Packet Monitor keeps the 0.4.9 local timestamp display. |
| Conversation UI | The 0.4.9 text-rendering changes affect local time and message highlighting. In the headless replay, both direct and wrapped unnumbered WXBOT text displayed and survived a restart on each released version. The UI improvements remain. |

## Reproduced regression and field uncertainty

A first socket write can fail or have an indeterminate result after the
attempt was recorded. The history entry stays `QUEUED` with a nonzero attempt
count. When a valid ACK arrives after the write returns, 0.4.8 accepts it.
In 0.4.9 the `writing` field has already been cleared, so the same ACK is
rejected as an entry that has not been submitted. 0.4.10 follows the 0.4.8
rule for that case. A separate replay confirms 0.4.9 reclassifies
`ack10}09` from text to an ACK and 0.4.10 restores the original classification.

A plain ACK following a successful submission also passes on the released
0.4.9 JAR under the synthetic test. Neither parser changes nor the new
eligibility gate explain a loss of ordinary unnumbered WXBOT text under the
reproduced conditions. The reported broad field failure and missing WXBOT
replies cannot be attributed to a specific packet decision without the
corresponding live AGWPE capture. This release restores the known-working
receive and retry behavior without introducing another matching rule.

## Preservation

The published and received object views, local object deletion, confirmed RF
kill workflow, stale and retention controls, object retransmission, icon
recognition, map controls, message highlighting, and captured OS timezone
handling remain from 0.4.9. The APRS transport and history stay separate from
native TAK messaging. The message history format is unchanged. This release
was not installed.

## Build and verification

Build target is Java 17 and TAK-X CIV 5.8.0. The isolated output is
`takx-plugin/build-0.4.10/`. The Gradle wrapper was attempted with
`./gradlew --no-daemon clean build -PtakxHome=/opt/TAKX`. Gradle stopped before
task execution because the sandbox did not provide a usable wildcard IP for
its file-lock service. Java 17 compilation, packaging, and direct JUnit were
used for verification. The prior distribution's icon ZIP remains available
for manual installation.

- **Full direct JUnit suite:** 115 tests, 113 passed, 2 environment failures,
  0 skipped. Both failures occurred when the sandbox denied loopback socket
  creation. The results are in `takx-plugin/build-0.4.10/junit-results.txt`.
- **Released-JAR replay:** 4/4 passed on installed 0.4.8 and 4/4 passed
  on 0.4.10. Installed 0.4.9 passed 2/4. Its failures were the ACK following
  an indeterminate write and classification of the standalone reply-ACK
  extension. Standard ACK matching and direct/wrapped WXBOT display also
  passed on installed 0.4.9 under these fixtures.
- **Code equivalence:** Complete normalized disassembly for `AprsMessage`
  and `MessageService` matches the installed 0.4.8 JAR. The session
  receive/routing methods and packet diagnostic method also match. A
  separate replay against a copy of the real APRS message cache confirmed
  an archived WXBOT reply displays in 0.4.10.
- **Artifact verification:** Manifest and plugin annotation identify 0.4.10.
  All 121 classes are Java 17 bytecode, and archive integrity checks passed.
  The 37 pre-build hashes for prior release and installed plugin files
  matched after verification.

The remaining field check is to capture and replay the actual failing exchange
with simultaneous Direwolf/AGWPE evidence while running 0.4.10. This would
locate the loss if a normal ACK or WXBOT reply still goes missing.

Artifact: `takx-plugin/build-0.4.10/libs/plugin.aprsclient-0.4.10.jar`
