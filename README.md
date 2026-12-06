# TAK-X APRS Client

Version 0.7.0 for TAK-X CIV 5.8.0

## Overview

TAK-X APRS Client brings the Amateur Radio Automatic Packet Reporting System (APRS) into TAK-X. View APRS stations and objects on the map, send position beacons and messages, and publish selected map points as APRS objects.

The plugin uses its own APRS callsign and settings. It never sends ordinary TAK Cursor on Target (CoT) traffic over APRS or automatically relays packets between radio and APRS-IS.

**Contents** · [Setup](#download-and-installation) · [Connections](#connection-options) · [Beaconing](#beaconing) · [Messaging](#aprs-messaging) · [Objects](#aprs-objects) · [Troubleshooting](#troubleshooting) · [Build](#building-from-source)

## Features

- Display APRS stations, objects, and items on the TAK-X map.
- Use one radio (RF) connection through AGWPE, KISS TCP, or Bluetooth KISS. Run APRS-IS alongside RF or on its own.
- Send manual or scheduled station beacons and explicitly publish map points as APRS objects.
- Exchange APRS messages over RF, with conversation history, acknowledgments, and retries.
- Inspect recent packets and connection activity in Packet Monitor.

## Compatibility and Requirements

- **TAK-X CIV 5.8.0.** The plugin has been tested on Linux. Windows has yet to be tested.
- **RF** requires a reachable AGWPE or KISS TCP service such as Direwolf, or a compatible Bluetooth KISS TNC.
- **Bluetooth KISS** requires Linux, a Bluetooth Classic adapter, BlueZ with `bluetoothctl`, and `python3` with Linux RFCOMM socket support on the TAK-X process's PATH. The TNC must expose a Classic Bluetooth Serial Port Profile (SPP/RFCOMM) KISS stream. BLE-only devices are unsupported.
- **APRS-IS** requires Internet access and a valid APRS callsign and filter center. A passcode is required only for transmission.

## Download and Installation

1. Find version **0.7.0** on [GitHub Releases](https://github.com/kd2var/TAKX-APRS-Client/releases). Download `plugin.aprsclient-0.7.0.jar` and, if you want APRS icons in Point Dropper, `iconset_aprs.zip`.
2. Close TAK-X completely. If upgrading, move any existing APRS Client JARs out of the active TAK-X `plugins/` directory.
3. Copy the new JAR into that directory. Keep only one APRS Client JAR there.
4. Restart TAK-X and open the **APRS Client** dock. Check **App Info** for version **0.7.0**.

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

Open **APRS Client → Connection Settings**. The **RF** tab lets you select one radio transport. The **APRS-IS** tab manages a separate Internet connection that can stay active alongside any RF connection, including when RF disconnects. Use **Connect** and **Disconnect** to control the current session. Use **Connect Automatically** and **Apply** to set startup behavior.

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

Only station beacons and your explicitly published APRS objects can be sent to APRS-IS. Object updates, repeats, and kills use the same permission. If both connections are available and APRS-IS is authorized, the plugin submits to both and reports the results separately. Outgoing APRS messages and acknowledgments use RF only.

## Beaconing

Open **Beacon Configuration** to set the beacon interval (default 600 seconds), select a symbol and optional alternate-table overlay, set the RF digipeater path, and enter an optional comment of up to 43 printable ASCII characters.

Beacons use the current TAK-X self position. The APRS-IS filter's fallback coordinates are only for the receive filter. To send on a schedule, select **Enable automatic beaconing** and click **Apply settings**. For a one-time beacon, click **Send Beacon Now** in the APRS Client header. Manual beacons work with automatic beaconing off. Both require a valid self position and either connected RF or authorized APRS-IS.

## APRS Messaging

Open the **APRS Messages** dock and choose **New APRS Message**, or select **APRS Message** from a station's information panel. Enter the recipient's callsign and optional SSID, type your message, and select **Send APRS Message**. The recipient can be absent from the station list.

Incoming text for your callsign appears in the sender's conversation, including text received for another SSID of your base callsign. The plugin acknowledges numbered messages received over RF only when they match your exact callsign and SSID. Text can also arrive through APRS-IS. An APRS-IS copy triggers no RF acknowledgment, and APRS-IS acknowledgments do not complete RF message attempts.

Use **Retry Settings** to adjust retries. **Message Actions** lets you retry a failed message, cancel pending retries, or manage local history. **Acknowledged** means the plugin received a matching APRS acknowledgment.

## APRS Objects

1. Place a point with **Home → Point Dropper**, or select an existing positioned TAK point.
2. Choose **Publish Selected Point as APRS Object** in the APRS Client header or **Publish as APRS Object** in the map point's context menu.
3. Review the name (up to nine characters), coordinates, symbol, and optional comment. Confirm publication. The RF destination and path come from **Beacon Configuration**.

Select an entry under **My Published Objects** and choose **Manage Selected Object**. **Update Object** changes the published details under the original source and name. To move an object, you can use the coordinates of the currently selected TAK point. **Transmit Now** repeats the report. For scheduled repeats, enable automatic retransmission in **Object Settings** and enable it for the individual object.

**Kill Object** stops repeats and sends an APRS kill report requesting removal by receiving clients. If submission fails, use **Submit Kill Again**. **Delete Locally** removes the local publication record and stops its repeats without sending a kill. **Received Objects** lists objects and items heard from other stations.

## Station List and Packet Monitor

- **Stations** lists heard stations and plots stations with positions. Sort by callsign, distance, last heard, or last position, and adjust how long stale stations stay visible. Select a station or choose **APRS Info** from its map marker to see position, last-heard time, and available weather or other report details.
- **Packet Monitor** shows recent received packets and transmit submissions, including their transport. Select a row to inspect details, use **Copy raw** or **Copy packet hex**, and turn off **Auto-scroll** to inspect earlier rows while reception continues. A submission confirms a local write to the transport. Over-the-air transmission and delivery are unconfirmed.

## Troubleshooting

- **Plugin missing or reported twice:** Check that the active `plugins/` directory contains exactly one APRS Client JAR. Restart TAK-X.
- **RF fails to connect or shows no packets:** Check that the TNC or Direwolf service is running and that the selected protocol, host, and port match its settings. For KISS, verify the radio port. For Bluetooth, verify OS pairing, KISS mode, and the RFCOMM channel.
- **APRS-IS fails to connect or transmit:** Check the filtered server, your APRS identity, and the filter center. For sending, verify that **Enable APRS-IS Transmit** is selected and the session shows **Authorized**.
- **Beacon unavailable:** Check the TAK-X self position and confirm that RF is connected or APRS-IS is authorized.
- **Message missing or awaiting acknowledgment:** Check the full recipient callsign and SSID and verify the RF connection. Enable **Detailed receive diagnostics in Packet Monitor** under **Connection Settings → RF** to inspect incoming packets and how the plugin handled them.
- **APRS icons missing from Point Dropper:** Check that the intact ZIP is under `resources/tak-assets/iconsets/` and restart TAK-X.

## Building from Source

Use a **JDK 17**, the included Gradle wrapper, and a **TAK-X CIV 5.8.0** installation with its libraries. The first build may need Internet access to download Gradle and test dependencies. From the repository root, replace the example path with your TAK-X installation directory and run the build.

```bash
./gradlew clean build -PtakxHome="/path/to/TAKX"
```

The build writes the plugin JAR to `takx-plugin/build-0.7.0/libs/` and the icon ZIP to `takx-plugin/build-0.7.0/distributions/`. Install the files using the steps above.

## License and Credits

Copyright 2026 KD2VAR. Project code is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE).

- APRSImport provided the original parser reference and the bundled icon files. The original artwork authorship and license could not be verified from the upstream project. [APRSImport source](https://github.com/kd2var/aprsdroid-atak-plugin)
- Thanks to the APRS Working Group for the APRS protocol reference and to the Direwolf project for its software TNC and protocol references. [TAPR APRS Protocol Reference](https://www.aprs.org/doc/APRS101.PDF) · [Direwolf](https://github.com/wb2osz/direwolf)
