# TAK-X APRS Client

**Public beta · v0.9.0 for TAK-X CIV 5.8.0**

**Latest public beta · v0.9.0** · [GitHub release v0.9.0](https://github.com/kd2var/TAKX-APRS-Client/releases/tag/v0.9.0)

The feature descriptions below apply to v0.9.0, which supersedes the previous public release, v0.7.0.

See the [public beta release notes](RELEASE-0.9.0.md) and the [0.8.3 stability changelog](RELEASE-0.8.3.md) for resource limits and remaining validation.

## Overview

TAK-X APRS Client brings the Amateur Radio Automatic Packet Reporting System (APRS) into TAK-X. View APRS stations and objects on the map, send position beacons and messages, and publish selected map points as APRS objects.

The plugin uses its own APRS callsign and settings. It never sends ordinary TAK Cursor on Target (CoT) traffic over APRS or automatically relays packets between radio and APRS-IS.

**Contents** · [Setup](#download-and-installation) · [Connections](#connection-options) · [Beaconing](#beaconing) · [Messaging](#aprs-messaging) · [Services](#aprs-services-and-bots) · [Notifications](#notifications-and-unread-messages) · [Bulletins](#aprs-bulletins) · [Objects](#aprs-objects) · [Troubleshooting](#troubleshooting) · [Build](#building-from-source)

## Features

- Display APRS stations, objects, and items on the TAK-X map.
- Use one radio (RF) connection through AGWPE, KISS TCP, or Bluetooth KISS. Run APRS-IS alongside RF or on its own.
- Send manual or scheduled station beacons and explicitly publish map points as APRS objects.
- Exchange direct APRS messages over RF, with conversation history, acknowledgments and retries.
- Exchange native APRS group messages, receive and transmit bulletins and announcements, and prepare commands for eight APRS services.
- Keep separate unread counts for personal messages, native groups and bulletins. Configure TAK-X popups, Linux desktop notifications and sounds independently.
- Inspect recent packets and connection activity in Packet Monitor.

## Compatibility and Requirements

- **TAK-X CIV 5.8.0.** Built and regression-tested on LMDE 7 with Java 17. All 185 automated tests passed. The Stations layout, settings persistence, automatic AGWPE connection and incoming APRS packets were physically verified. Additional Bluetooth, RF and notification validation remains ongoing.
- **RF** requires a reachable AGWPE or KISS TCP service such as Direwolf, or a compatible Bluetooth KISS TNC.
- **Bluetooth KISS** requires Linux, a Bluetooth Classic adapter, BlueZ with `bluetoothctl`, and `python3` with Linux RFCOMM socket support on the TAK-X process's PATH. The TNC must expose a Classic Bluetooth Serial Port Profile (SPP/RFCOMM) KISS stream. BLE-only devices are unsupported.
- **Linux desktop alerts** require a graphical session with a FreeDesktop notification service and the optional `notify-send` utility. Desktop alerts are Linux-only.
- **APRS-IS** requires Internet access and a valid APRS callsign and filter center. A passcode is required only for transmission.

## Download and Installation

1. Download `plugin.aprsclient-0.9.0.jar` from [GitHub Releases](https://github.com/kd2var/TAKX-APRS-Client/releases/tag/v0.9.0). Use the matching `iconset_aprs.zip` if you want APRS symbols in Point Dropper. Verify downloads against their published checksums when provided.
2. Close TAK-X completely. If upgrading, back up the APRS Client data directory (default `~/.takx-aprs-client`) and move existing APRS Client JARs out of the active TAK-X `plugins/` directory.
3. Copy the new JAR into that directory. Keep only one APRS Client JAR there.
4. Restart TAK-X and open the **APRS Client** dock. Check **App Info** for the version you installed.

## APRS Icon Set Installation

The optional icon ZIP adds APRS symbols to TAK-X Point Dropper. The plugin's own symbol picker works without it.

1. Close TAK-X.
2. In the TAK-X installation, create `resources/tak-assets/iconsets/` if needed. Copy `iconset_aprs.zip` into that directory without extracting it.
3. Restart TAK-X. Open **Home → Point Dropper**, choose **APRS**, then choose an icon from **Primary** or **Alternate**.
4. Place and name the point, select it on the map, and choose **Publish Selected Point as APRS Object** in **APRS Client**. A recognized icon prefills the APRS symbol in the publication form. Choose an alternate-table overlay there if needed.

For a point with an ordinary TAK icon or an unrecognized icon, use the publication form's **Select APRS Symbol** option. Reserved icon slots cannot be transmitted.

## Initial Configuration

Open **APRS Client → Beacon Configuration**. Enter your amateur radio callsign and choose an **SSID** from 0 to 15. Use 0 for the callsign without a suffix. This identity is shared by the APRS transports and is independent of your TAK-X identity.

The default packet destination is `APZTKX` and the default digipeater path is `WIDE1-1,WIDE2-1`. These fields are shared by RF beacons, objects, and messages. Set the RF path for your local network. Leave it empty for direct transmission. Click **Apply settings**, then configure a connection. Automatic beaconing is off by default.

## Connection Options

Open **APRS Client → Connection Settings**. The **RF** tab lets you select one radio transport. The **APRS-IS** tab manages a separate Internet connection that can stay active alongside any RF connection, including when RF disconnects. Use **Connect** and **Disconnect** to control the current session. Use **Connect Automatically** and **Apply** to set startup behavior. Clicking **Connect** leaves **Connect Automatically** as configured.

| RF transport | Settings |
| --- | --- |
| **AGWPE** | Enter the server hostname or IP and TCP port. Direwolf commonly uses `8000` with `AGWPORT 8000`. The plugin transmits on AGWPE radio channel 0. |
| **KISS TCP** | Enter the server hostname or IP and TCP port. Direwolf commonly uses `8001` with `KISSPORT 8001`. Set **KISS radio port** to 0 for a single-port TNC or a dedicated per-radio socket. For a multiplexed server, select the radio's KISS port from 0 to 15. |
| **Bluetooth KISS** | Enable Bluetooth KISS on the TNC and pair it in Linux first. In the plugin, choose **Discover Devices** or enter the device address. Set the RFCOMM channel documented for your TNC (default 1) and the KISS radio port (default 0). The RFCOMM channel selects the Bluetooth service. The KISS port selects the radio within that service. |

Use `127.0.0.1` for an AGWPE or KISS TCP server running on the same computer. Use a reachable hostname or IP for a remote server. After clicking **Connect**, check the APRS Client header for the connection state.

### APRS-IS

1. Select **Enable APRS-IS**. Keep the default filtered server `noam.aprs2.net:14580` or enter another server's user-defined filtered endpoint.
2. Choose a filter radius in kilometres (default 100 km). The filter uses the TAK-X self position as its center. Enter fallback latitude and longitude if TAK-X may lack a self position. A valid center is required to connect. The filtered feed can also deliver messages and associated positions outside the radius.
3. Click **Connect**. Receive-only operation needs no passcode.

To transmit, also select **Enable APRS-IS Transmit**, enter the passcode for your base callsign, and apply the settings. Check for **Authorized** after the server verifies the session. The standard TCP login sends the passcode in plaintext.

Only station beacons and your explicitly published APRS objects can be sent to APRS-IS. Object updates, repeats, and kills use the same permission. If both connections are available and APRS-IS is authorized, the plugin submits to both and reports the results separately. Outgoing personal and group messages, service requests, acknowledgments and bulletins use RF only.

## Beaconing

Open **Beacon Configuration** to set the beacon interval (default 600 seconds), select a symbol and optional alternate-table overlay, set the RF digipeater path, and enter an optional comment of up to 43 printable ASCII characters.

Beacons use the current TAK-X self position. The APRS-IS filter's fallback coordinates are only for the receive filter. To send on a schedule, select **Enable automatic beaconing** and click **Apply settings**. For a one-time beacon, click **Send Beacon Now** in the APRS Client header. Manual beacons work with automatic beaconing off. Both require a valid self position and either connected RF or authorized APRS-IS.

## APRS Messaging

Open the **APRS Messages** dock and choose **New APRS Message**, or select **APRS Message** from a station's information panel. Enter the recipient's callsign and optional SSID, type your message, and select **Send APRS Message**. The recipient can be absent from the station list.

Incoming text for your callsign appears in the sender's conversation, including text received for another SSID of your base callsign. The plugin acknowledges numbered messages received over RF only when they match your exact callsign and SSID. Text can also arrive through APRS-IS. An APRS-IS copy triggers no RF acknowledgment, and APRS-IS acknowledgments do not complete RF message attempts.

Personal messages are numbered. By default the client can retry up to three times, at 60-second intervals. Use **Retry Settings** to change those limits. **Message Actions** lets you retry a failed message, cancel pending retries, or manage local history. **Acknowledged** means the plugin received a matching APRS acknowledgment. Marking a message read does not control whether the plugin sends an APRS acknowledgment.

### Native group messages

In **APRS Messages**, choose **Group Messages** and use **Add Group** to configure a tactical address such as `ARES` or `SKYWARN`. Choose whether to receive messages for each group. Select a group to read its conversation or send a single unnumbered RF message. Incoming group messages can arrive over RF or APRS-IS. Outgoing group messages use the configured RF digipeater path. Group messages use neither acknowledgments nor retries. Removed groups with retained history remain readable as archived conversations.

New installations subscribe to **ALL**, **CQ**, and **QST** by default. On upgrade from an older installation, a one-time migration adds missing defaults and keeps custom subscriptions and existing enabled or disabled choices. An earlier installation without deletion history may have a previously removed default added during that migration. Later deletions and disables persist. These subscriptions only control local reception and send no join or leave packets.

### APRS Services and Bots

Select a service in **APRS Services & Bots**. It fills the existing destination selector. **Service Commands** shows syntax, examples, registration details and a documentation link. **Insert Example** copies editable text into the composer and asks before replacing a draft. Select **Manual messaging** to return to your previous conversation. Select **Send APRS Message** when the command is ready.

Requests use numbered personal messages and the configured RF connection. An external iGate must provide a path to Internet-based services. Replies appear in the personal conversation and follow personal notification settings. Selecting a service or inserting an example sends nothing. Service availability can change. [APRS Service Registry](https://services.aprslive.com/services)

| Destination | Purpose | Example message bodies | Documentation |
| --- | --- | --- | --- |
| `WXBOT` | US National Weather Service forecasts and current conditions, plus aviation METAR and CWOP reports. | `Boston,MA Saturday full`, `KSFO metar`, `current` | [WxBot commands](https://sites.google.com/site/ki6wjp/wxbot) |
| `WHOIS` | Look up an amateur radio callsign in KP4MSR’s license directory. Send the callsign by itself. | `W1AW` | [APRS Service Registry entry for WHOIS](https://services.aprslive.com/services) |
| `SMS` | Send an APRS message to an opted-in mobile number in a supported region. Replace the example number with an opted-in destination. | `@2025550142 Meet at the trailhead.` | [NA7Q SMS syntax](https://aprs.wiki/howto/) · [Recipient opt-in](https://aprs.wiki/) |
| `WLNK-1` | Read and send short Winlink email. Set up a Winlink account, send a position beacon, and follow the APRSLink login challenge. | `H` for help, `L` to list mail, `R2` to read item 2. To compose, send `SP operator@example.org Field report`, the body lines as separate messages, then `/EX`. | [Winlink APRSLink](https://winlink.org/APRSLink) |
| `REPEAT` | Find repeaters near your last APRS beacon, optionally by band and capability. | `n`, `n 2 70cm`, `n 5 2m +ares` | [REPEAT protocol and filters](https://aprsdashboard.hemna.com/repeat#help) |
| `MPAD` | Query positions, weather, repeaters and satellite passes. Position-based commands may need a recent beacon. | `whereami`, `whereis W1AW`, `satpass iss`, `repeater` | [MPAD command examples](https://github.com/joergschultzelutter/mpad/blob/master/docs/EXAMPLES.md) |
| `ANSRVR` | Join server-hosted announcement groups and distribute announcements to members. | `?`, `? HOTG`, `L`, `D`, `J HOTG`, `K HOTG`, `U HOTG`, `CQ HOTG Checking in from my station` | [ANSRVR commands](https://aprsisce.wikidot.com/doc:ansrvr) |
| `FIND` | Look up a station by callsign and SSID. Replies may include last-heard time, relaying iGate, speed, distance or grid square when available. | `K7TME-9`. Replace with the desired station and SSID. | [NA7Q FIND guide](https://aprs.wiki/find/) |

Native group messages are addressed directly to the group name, and group subscriptions are stored locally. ANSRVR commands are addressed to `ANSRVR` as personal messages. The server maintains group membership and relays announcements. Use `?` to discover groups, `? GROUP` for a member count, `L` for your memberships, and `D` for descriptions. Use `J GROUP` to join quietly, `CQ GROUP text` to join and announce, and `U GROUP` to leave. Membership expires after 12 hours of inactivity. Use `K GROUP` to renew explicitly. The plugin does not schedule ANSRVR renewals. [ANSRVR announcements guide](https://aprsisce.wikidot.com/announcements)

## Notifications and Unread Messages

The **Messages** tab shows the combined unread message count. **Open APRS Messages** opens the message dock, where a summary separates personal and native group totals. The conversation selectors also show unread counts. Viewing a conversation in a visible, focused dock clears its unread flag. Hidden or minimized conversations keep their unread state. **Mark All Messages Read** clears both message types. The **Bulletins** tab has a separate unread count and **Mark All Read** action. Viewing the Received board marks visible rows read. Unread state persists across restarts, and restored history generates no alerts.

Open **APRS Client → Notifications** to choose **Sound**, **TAK-X popup** and **Linux desktop** independently for personal messages (including bot replies), native group messages, and bulletins and announcements. Save changes with **Save Notifications**.

| Category | Sound default | TAK-X popup default | Linux desktop default |
| --- | --- | --- | --- |
| Personal messages | On | Off | On |
| Native group messages | Off | Off | Off |
| Bulletins and announcements | Off | Off | Off |

Existing sound and TAK-X popup settings are retained on upgrade. Native TAK-X popups follow the global TAK-X preference. Sound and Linux desktop alerts work independently of that preference. **Test Sound** plays the notification tone. **Test Desktop Notification** sends a local preview and reports submission, failure or action feedback in settings. Neither test sends an APRS packet or creates an unread entry.

On Linux, desktop alerts use `notify-send`, available from `libnotify-bin` on Debian-based systems. A graphical session with a FreeDesktop notification service is required. Desktop notification and Do Not Disturb settings still apply. The client can show alerts with its docks closed or TAK-X in the background. Delivery leaves the current dock, conversation and keyboard focus alone. [FreeDesktop Desktop Notifications Specification](https://specifications.freedesktop.org/notification/latest-single/)

On action-capable desktops such as Cinnamon with a compatible `notify-send`, click the notification body where supported or select **Open Message**, **Open Group Message** or **Open Bulletin**. An action opens the corresponding conversation or bulletin when the item is still available in the view. The desktop may restrict window activation. Older utilities and desktops without action support show passive alerts. Windows and headless sessions lack Linux desktop alerts. Native TAK-X popups and sound remain separately configurable. A missing utility or notification service leaves those other alert methods available.

## APRS Bulletins

Open **APRS Client → Bulletins → Received** to see general bulletins, announcements and named group bulletins. General bulletins use a numeric ID, announcements use a letter ID, and named group bulletins add a group name to a numeric ID. Bulletin subscriptions are separate from native group message subscriptions. Click a header to sort. The first and latest timestamps are displayed in local time. The board combines copies by sender and full bulletin address and lists the contributing transports. A changed text replaces that row. Configure comma-separated named subscriptions under **Bulletin Settings**. **Subscribed named groups only** filters the board while general bulletins and announcements stay visible.

The board retains up to 1,000 entries for 30 days from the latest receipt by default. You can set retention from 1 to 365 days. **Delete Selected** and **Clear Received** affect the local list only. Later receptions can re-add deleted entries.

Under **Outgoing RF**, choose **New Bulletin** and enter a digit for a general or group bulletin, or an uppercase letter for an announcement. Named groups use 1–5 letters or digits. Text allows up to 67 printable ASCII characters, excluding `|` and `~`. **Save** retains the definition. **Send Now** submits it once to the selected RF connection using your APRS identity, destination and path.

**Start Periodic** requires confirmation and waits one full interval. General and named bulletins default to 20 minutes (10-minute minimum). Announcements default to 60 minutes (60-minute minimum). Automatic sends are spaced at least one minute apart across the queue. Disconnection skips missed repeats, and reconnection restarts the interval. **Stop Periodic** and **Remove** stop repeats locally. Definitions, intervals and submission status persist. Periodic transmission starts off after each restart and must be enabled again. Stop repeating when the bulletin is no longer relevant.

Bulletins, group, personal and service messages transmit through RF only. Existing authorized APRS-IS beacon and object transmission remains available.

## APRS Objects

1. Place a point with **Home → Point Dropper**, or select an existing positioned TAK point.
2. Choose **Publish Selected Point as APRS Object** in the APRS Client header or **Publish as APRS Object** in the map point's context menu.
3. Review the name (up to nine characters), coordinates, symbol, and optional comment. Confirm publication. The RF destination and path come from **Beacon Configuration**.

Select an entry under **My Published Objects** and choose **Manage Selected Object**. **Update Object** changes the published details under the original source and name. To move an object, you can use the coordinates of the currently selected TAK point. **Transmit Now** repeats the report. For scheduled repeats, enable automatic retransmission in **Object Settings** and enable it for the individual object.

**Kill Object** stops repeats and sends an APRS kill report requesting removal by receiving clients. If submission fails, use **Submit Kill Again**. **Delete Locally** removes the local publication record and stops its repeats without sending a kill. **Received Objects** lists objects and items heard from other stations.

In **Received Objects** and **My Published Objects**, the list starts at about 60% of the split height, with details below. Drag either divider to adjust it. Each tab remembers its own position across restarts, and new reports leave the divider where you set it.

## Station List and Packet Monitor

- **Stations** lists heard stations and plots stations with positions. Sort by callsign, distance, last heard, or last position. Station history persists locally, and station display settings control stale visibility and expiration. Select a station or choose **APRS Info** from its map marker to see position, last-heard time, and available weather or other report details.
- **Packet Monitor** shows recent received packets and transmit submissions, including their transport. Select a row to inspect details, use **Copy raw** or **Copy packet hex**, and turn off **Auto-scroll** to inspect earlier rows while reception continues. A submission confirms a local write to the transport. Over-the-air transmission and delivery are unconfirmed.

## Troubleshooting

- **Plugin missing or reported twice:** Check that the active `plugins/` directory contains exactly one APRS Client JAR. Restart TAK-X.
- **RF fails to connect or shows no packets:** Check that the TNC or Direwolf service is running and that the selected protocol, host, and port match its settings. For KISS, verify the radio port. For Bluetooth, verify OS pairing, KISS mode, and the RFCOMM channel.
- **APRS-IS fails to connect or transmit:** Check the filtered server, your APRS identity, and the filter center. For sending, verify that **Enable APRS-IS Transmit** is selected and the session shows **Authorized**.
- **Beacon unavailable:** Check the TAK-X self position and confirm that RF is connected or APRS-IS is authorized.
- **Message missing or awaiting acknowledgment:** Check the full recipient callsign and SSID and verify the RF connection. Enable **Detailed receive diagnostics in Packet Monitor** under **Connection Settings → RF** to inspect incoming packets and how the plugin handled them.
- **Linux desktop alert missing:** Try **Test Desktop Notification**. Check that `notify-send` is on the TAK-X process’s PATH and that the graphical session has a notification service. Check the desktop notification and Do Not Disturb settings.
- **APRS icons missing from Point Dropper:** Check that the intact ZIP is under `resources/tak-assets/iconsets/` and restart TAK-X.

## Building from Source

Use a **JDK 17**, the included Gradle wrapper, and a **TAK-X CIV 5.8.0** installation with its libraries. The first build may need Internet access to download Gradle and test dependencies. From the repository root, replace the example path with your TAK-X installation directory and run the build.

```bash
export JAVA_HOME=/usr/lib/jvm/temurin-17-jdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew --no-daemon clean build -PtakxHome=/opt/TAKX
```

The deployable JAR is `takx-plugin/build-0.9.0/libs/plugin.aprsclient-0.9.0.jar`. The icon ZIP is `takx-plugin/build-0.9.0/distributions/iconset_aprs.zip`. Use the plugin JAR for manual installation. The separate core library is for development and can be built without the TAK-X SDK using `./gradlew :build` with JDK 17.

## License and Credits

Copyright 2026 KD2VAR. Project code is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE).

- APRSImport provided the original parser reference and the bundled icon files. The original artwork authorship and license could not be verified from the upstream project. [APRSImport source](https://github.com/kd2var/aprsdroid-atak-plugin)
- Thanks to the APRS Working Group for the APRS protocol reference and to the Direwolf project for its software TNC and protocol references. [TAPR APRS Protocol Reference](https://www.aprs.org/doc/APRS101.PDF) · [Direwolf](https://github.com/wb2osz/direwolf)
