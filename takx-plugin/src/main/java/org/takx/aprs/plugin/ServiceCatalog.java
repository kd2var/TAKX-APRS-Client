package org.takx.aprs.plugin;

import java.util.List;
import java.util.Set;

final class ServiceCatalog {
    record Service(String name, String destination, String description, String commands, List<String> examples,
                   String registration, String restrictions, String documentation) {
        @Override public String toString() { return name + " (" + destination + ")"; }

        String help() {
            return description + "\n\n" + commands + "\n\n" + registration + "\n" + restrictions
                    + "\nRequests use RF. An external iGate must provide a path to the service.";
        }
    }

    static final List<Service> SERVICES = List.of(
            new Service("Weather", "WXBOT", "US National Weather Service forecasts and current conditions.",
                    "Use brief, full, current, metar, cwop or help. You can add a location and forecast time.",
                    List.of("Boston,MA Saturday full", "KSFO metar", "current", "help"),
                    "No account. Beacon your position or specify a location.",
                    "Outside US forecast coverage, use METAR or CWOP.",
                    "https://sites.google.com/site/ki6wjp/wxbot"),
            new Service("Callsign lookup", "WHOIS", "KP4MSR's callsign directory lookup.",
                    "Send a callsign as the entire message.", List.of("W1AW"),
                    "The operator listing does not specify a registration requirement.",
                    "Lookup coverage depends on the service's license database.",
                    "https://services.aprslive.com/services"),
            new Service("SMS gateway", "SMS", "NA7Q's APRS-to-SMS gateway.",
                    "Use @number followed by a space and your message. Include the country code for international numbers.",
                    List.of("@2025550142 Meet at the trailhead."),
                    "The recipient's phone number must opt in on the operator's site.",
                    "APRS SMS is available in the US, Puerto Rico, Canada, Australia and the UK. Replace the example number.",
                    "https://aprs.wiki/"),
            new Service("Winlink APRSLink", "WLNK-1", "Read and send short Winlink email.",
                    "H or ? shows help. L lists up to five waiting emails. R2 reads item 2. "
                            + "SP starts an email. Send each body line separately, then /EX. P plays back the draft. "
                            + "SMS address text sends one-line email. I shows gateway information, G lists the closest RMS, and BYE logs out.",
                    List.of("H", "?L", "L", "R2", "SP operator@example.org Field report", "Arrived at the site.",
                            "P", "/EX", "SMS operator@example.org Field report", "I", "G", "BYE"),
                    "Create a Winlink account and send an APRS position beacon first. Any text initiates login. "
                            + "Follow the operator's six-character challenge-response instructions.",
                    "Keep emails short. APRSLink limits the number of reply packets for long messages.",
                    "https://winlink.org/APRSLink"),
            new Service("Repeater lookup", "REPEAT", "Find repeaters near your last APRS position.",
                    "Send n or nearest, optionally followed by the result count, band and capability filters.",
                    List.of("n", "n 2 70cm", "n 5 2m +ares"),
                    "No account is listed. Beacon your position first.", "Up to 10 matches per query.",
                    "https://aprsdashboard.hemna.com/repeat#help"),
            new Service("Weather, satellite and position tools", "MPAD", "Multi-Purpose APRS Daemon.",
                    "Use whereami, whereis CALL, repeater, satpass NAME, help or a location forecast query.",
                    List.of("whereami", "whereis W1AW", "satpass iss", "repeater", "help"),
                    "No account is listed. Position-based commands can require a recent beacon.",
                    "Consult the operator's command guide for coverage and command-specific options.",
                    "https://github.com/joergschultzelutter/mpad/blob/master/docs/EXAMPLES.md"),
            new Service("Announcement server", "ANSRVR", "Join server-hosted groups and relay announcements to members.",
                    "? lists active groups. ? GROUP shows the member count. L lists your memberships. "
                            + "D lists group descriptions. J GROUP joins quietly. K GROUP renews quietly "
                            + "(space-separated groups are allowed). U GROUP leaves. CQ GROUP text joins and announces.",
                    List.of("?", "? HOTG", "L", "D", "J HOTG", "K HOTG", "U HOTG", "CQ HOTG Checking in from my station"),
                    "Membership expires after 12 hours of inactivity. Send a renewal yourself.",
                    "These memberships are managed by ANSRVR. Edit GROUP and message text before sending.",
                    "https://aprsisce.wikidot.com/doc:ansrvr"),
            new Service("Station last heard", "FIND", "Look up when an APRS station was last heard.",
                    "Send just the callsign, including the SSID when the station uses one. For example, KD2VAR-9.", List.of("KD2VAR-9"),
                    "Replace the example callsign and SSID with the station you want to look up.",
                    "Replies can include the last-heard time, relaying iGate, speed, distance and grid square when available.",
                    "https://aprs.wiki/find/"));

    static boolean reserved(String name) {
        return Set.of("WHO-IS", "WHO-15", "SMSGTE", "EMAIL", "EMAIL-2", "WLNK", "MAIL").contains(name)
                || SERVICES.stream().anyMatch(service -> service.destination().equals(name));
    }

    private ServiceCatalog() {}
}
