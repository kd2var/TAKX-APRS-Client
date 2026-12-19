# TAK-X APRS Client v0.9.0 — Public Beta

This public beta targets TAK-X CIV 5.8.0 and supersedes
the previous public release, v0.7.0.

## What's new since v0.7.0

- APRS group messaging, bulletins and announcements.
- Configurable group subscriptions.
- APRS bot and service command assistance, including ANSRVR.
- Native Linux desktop notifications with configurable preferences.
- Messaging, object management and user interface improvements.
- Transport, resource management, performance and lifecycle improvements.
- Improved Stations table column sizing to accommodate complete local timestamps.

The intermediate v0.8.x development improvements are included.
See [v0.8.3 stability improvements](RELEASE-0.8.3.md)
for additional technical details and remaining validation.

## Testing

- Built on LMDE 7 using Java 17.
- All 185 automated tests passed.
- Stations layout, timestamps, settings persistence,
  automatic AGWPE connection and incoming APRS packets verified.

This is a public beta. Additional physical transport and
notification testing remains ongoing.

## APRS TOCALL

The existing APRS TOCALL remains in use pending APTAKX approval.
