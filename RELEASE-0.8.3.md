# APRS Client 0.8.3 stability candidate

For TAK-X CIV 5.8.0 and Java 17. No installation or data migration is required to build this candidate.

## Corrections

- Bluetooth cancellation can terminate the RFCOMM helper independently of serialized KISS writes. The helper gets 100 ms to exit before forced termination and a further 500 ms for verification.
- Stop detaches marker actions, isolates host cleanup failures and invalidates queued UI completions. Bluetooth discovery is canceled on disposal. Clipboard failures no longer append repeated errors.
- Station mutations, including expiration during lookup, are tracked by revision. The existing ten-second persistence cycle expires idle stations. Stale visibility and the configured retention window remain independent.

## Resource safeguards

- The desktop handoff has a five-second wait. Swing cleanup stays on the event thread. A daemon coordinates transport cancellation, a shared three-second worker verification deadline and final persistence. Off-desktop close waits up to five seconds for completion. Restart is gated on successful previous cleanup. Four outstanding retiring readers defer further connections until capacity returns.
- APRS-IS retains only the latest pending filter, separate from publication work. Broadcast management admits 64 queued or running operations independently of the 256 incoming permits. Saturated operations return a visible retry error. In-flight work can finish during stop. Queued management requests fail when the session stops.
- Desktop notification limits remain 16 requests and eight tracked helpers. Shutdown checks worker and helper exit and closes the active sound line.

## Allocation and persistence

The 500 ms timer continues map, connection, beacon and notification checks. Hidden panels skip presentation work. Unchanged station and entity views, publication lists, unread counts and icons are reused. Map ownership is rechecked at least every five seconds while rendering runs. Icon previews use normalized symbol keys and the picker has 192 fixed artwork slots.

Station and entity snapshots are written outside the session lock. A completed older save cannot mark a newer update clean. Message expiry is batched. Atomic replacement and forced synchronization remain in place. Configuration, personal message durability and local publication writes can still block on storage.

## Review and validation

Published history limits, global station limits and TAK-X internal resource management remain unchanged. Physical RF, APRS-IS, desktop integration, long-running private memory, process swap, heap and shutdown behavior still require controlled validation. This candidate makes no claim to resolve the previously observed multi-gigabyte TAK-X RSS growth.
