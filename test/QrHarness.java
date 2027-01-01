package com.habibitservice.myshare;

/**
 * Second harness: the QR payload codec from QrPayload.kt, which the app
 * itself documents as "pure QR payload logic (no Android types) so
 * encode/decode and address choice can be unit-tested off-device".
 *
 * Everything here is a line-for-line port of the Kotlin in
 * app/src/main/java/com/habibitservice/myshare/QrPayload.kt
 * and LanAnnounce.kt (isValidFingerprint), because this sandbox has no
 * Android SDK and therefore cannot run the real Kotlin source.
 */
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class QrHarness {

    // ---------- QrPayload.kt ----------

    static String appendQrField(StringBuilder sb, String key, String value) {
        sb.append(",\"").append(key).append("\":\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static boolean isValidGroup(String ssid, String pass) {
        return ssid.startsWith("DIRECT-") && ssid.length() >= 8 && ssid.length() <= 32
                && pass.length() >= 8 && pass.length() <= 63
                && ssid.chars().noneMatch(c -> c < 0x20)
                && pass.chars().noneMatch(c -> c < 0x20);
    }

    static boolean isValidIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            if (part.length() > 1 && part.charAt(0) == '0') return false;
            int value;
            try { value = Integer.parseInt(part); } catch (Exception e) { return false; }
            if (value < 0 || value > 255) return false;
        }
        return !host.equals("0.0.0.0") && !host.equals("255.255.255.255");
    }

    static boolean isValidFingerprint(String value) {
        if (value.length() != 64) return false;
        for (char c : value.toCharArray()) {
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    static String encode(String id, String name, String secret, String mac,
                         String host, int port, String groupSsid,
                         String groupPass, String lanHost, String fingerprint) {
        boolean group = isValidGroup(groupSsid, groupPass);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"app\":\"myshare\",\"v\":");
        sb.append(group ? 4 : 3);
        sb.append(",\"m\":\"a\"");
        appendQrField(sb, "i", id);
        appendQrField(sb, "n", name);
        appendQrField(sb, "s", secret);
        if (!mac.isEmpty()) appendQrField(sb, "a", mac);
        if (isValidIpv4(host) && port >= 1 && port <= 65535) {
            appendQrField(sb, "h", host);
            sb.append(",\"p\":").append(port);
        }
        if (group) {
            appendQrField(sb, "g", groupSsid);
            appendQrField(sb, "k", groupPass);
        }
        if (isValidIpv4(lanHost) && !lanHost.equals(host)) appendQrField(sb, "l", lanHost);
        if (isValidFingerprint(fingerprint)) appendQrField(sb, "f", fingerprint);
        sb.append('}');
        return sb.toString();
    }

    /** Flat-object parser, ported one branch at a time. */
    static Map<String, String> parseFlatJsonObject(String raw) {
        int i = 0;
        int n = raw.length();

        // position-carrying helpers become a small state object
        Cursor cur = new Cursor();
        cur.i = 0;

        Map<String, String> out = new LinkedHashMap<String, String>();
        skipWs(raw, cur);
        if (cur.i >= n || raw.charAt(cur.i) != '{') return null;
        cur.i++;
        skipWs(raw, cur);
        if (cur.i < n && raw.charAt(cur.i) == '}') return out;

        while (true) {
            skipWs(raw, cur);
            String key = parseString(raw, cur);
            if (key == null) return null;
            skipWs(raw, cur);
            if (cur.i >= n || raw.charAt(cur.i) != ':') return null;
            cur.i++;
            skipWs(raw, cur);
            if (cur.i < n && raw.charAt(cur.i) == '"') {
                String val = parseString(raw, cur);
                if (val == null) return null;
                out.put(key, val);
            } else {
                int start = cur.i;
                while (cur.i < n && raw.charAt(cur.i) != ',' && raw.charAt(cur.i) != '}') cur.i++;
                if (start == cur.i) return null;
                out.put(key, raw.substring(start, cur.i).trim());
            }
            skipWs(raw, cur);
            if (cur.i >= n) return null;
            char c = raw.charAt(cur.i);
            if (c == ',') { cur.i++; continue; }
            if (c == '}') return out;
            return null;
        }
    }

    static class Cursor { int i; }

    static void skipWs(String raw, Cursor c) {
        while (c.i < raw.length() && Character.isWhitespace(raw.charAt(c.i))) c.i++;
    }

    static String parseString(String raw, Cursor c) {
        int n = raw.length();
        if (c.i >= n || raw.charAt(c.i) != '"') return null;
        c.i++;
        StringBuilder sb = new StringBuilder();
        while (c.i < n) {
            char ch = raw.charAt(c.i++);
            if (ch == '"') return sb.toString();
            if (ch == '\\') {
                if (c.i >= n) return null;
                char e = raw.charAt(c.i++);
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\u000C'); break;
                    case 'u':
                        if (c.i + 4 > n) return null;
                        try {
                            int code = Integer.parseInt(raw.substring(c.i, c.i + 4), 16);
                            sb.append((char) code);
                        } catch (Exception ex) { return null; }
                        c.i += 4;
                        break;
                    default: return null;
                }
            } else {
                sb.append(ch);
            }
        }
        return null;
    }

    /** decodeQrPayload(), same validation order as the app. */
    static Map<String, String> decode(String raw) {
        Map<String, String> fields = parseFlatJsonObject(raw);
        if (fields == null) return null;
        if (!"myshare".equals(fields.get("app"))) return null;

        String host = fields.containsKey("h") ? fields.get("h") : "";
        int port = 0;
        try { port = Integer.parseInt(fields.containsKey("p") ? fields.get("p") : "0"); }
        catch (Exception ignored) { }
        boolean direct = isValidIpv4(host) && port >= 1 && port <= 65535;

        String g = fields.containsKey("g") ? fields.get("g") : "";
        String k = fields.containsKey("k") ? fields.get("k") : "";
        boolean groupOk = isValidGroup(g, k);
        String lanHost = fields.containsKey("l") ? fields.get("l") : "";
        String fp = fields.containsKey("f") ? fields.get("f") : "";

        Map<String, String> r = new LinkedHashMap<String, String>();
        r.put("mode", fields.containsKey("m") ? fields.get("m") : "");
        r.put("id", fields.containsKey("i") ? fields.get("i") : "");
        r.put("name", fields.containsKey("n") ? fields.get("n") : "");
        r.put("secret", fields.containsKey("s") ? fields.get("s") : "");
        r.put("mac", fields.containsKey("a") ? fields.get("a") : "");
        r.put("host", direct ? host : "");
        r.put("port", String.valueOf(direct ? port : 0));
        r.put("groupSsid", groupOk ? g : "");
        r.put("groupPass", groupOk ? k : "");
        r.put("lanHost", isValidIpv4(lanHost) ? lanHost : "");
        r.put("fingerprint", isValidFingerprint(fp) ? fp : "");
        return r;
    }

    /** pickCurrentIp(), used to choose the address that goes in the QR. */
    static String pickCurrentIp(List<String[]> candidates) {
        List<String[]> filtered = new ArrayList<String[]>();
        for (String[] c : candidates) {
            String ip = c[1];
            if (isValidIpv4(ip) && !ip.startsWith("127.") && !ip.startsWith("169.254.")) {
                filtered.add(c);
            }
        }
        filtered.sort(Comparator.comparingInt(c -> rank(c[0])));
        for (String[] c : filtered) if (rank(c[0]) < 9) return c[1];
        return "";
    }

    static int rank(String name) {
        String n = name.toLowerCase();
        if (n.startsWith("p2p")) return 0;
        if (n.startsWith("ap")) return 1;
        if (n.startsWith("wlan")) return 2;
        if (n.startsWith("rmnet") || n.startsWith("ccmni")
                || n.startsWith("tun") || n.startsWith("dummy")) return 9;
        return 3;
    }

    // ---------- assertions ----------

    static int passed = 0;
    static int failed = 0;

    static void check(String what, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("  PASS  " + what); }
        else { failed++; System.out.println("  FAIL  " + what + "   [" + detail + "]"); }
    }

    static void eq(String what, String expected, String actual) {
        check(what, expected.equals(actual), "expected=" + expected + " actual=" + actual);
    }

    public static void main(String[] args) {
        String fp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

        System.out.println("== round trip ==");
        String qr = encode("ABC123", "Habib's Phone", "secretvalue", "A4:2B:8C:11:22:33",
                "192.168.49.1", 8988, "", "", "", fp);
        Map<String, String> d = decode(qr);
        check("decodes", d != null, String.valueOf(d));
        eq("id survives", "ABC123", d.get("id"));
        eq("name with apostrophe survives", "Habib's Phone", d.get("name"));
        eq("host survives", "192.168.49.1", d.get("host"));
        eq("port survives", "8988", d.get("port"));
        eq("mac survives", "A4:2B:8C:11:22:33", d.get("mac"));
        eq("fingerprint survives", fp, d.get("fingerprint"));
        check("payload starts like a JSON object", qr.startsWith("{\"app\":\"myshare\""), qr);

        System.out.println("== quoting / escaping (device names are user text) ==");
        String nasty = "name with \"quote\" and \\ backslash\nnewline";
        Map<String, String> nd = decode(encode("ID", nasty, "s3cret!!", "",
                "10.0.0.5", 9000, "", "", "", ""));
        check("nasty name round-trips", nd != null && nasty.equals(nd.get("name")),
                nd == null ? "null" : nd.get("name"));
        Map<String, String> inj = decode(encode("ID", "x\",\"h\":\"6.6.6.6", "s", "",
                "10.0.0.5", 9000, "", "", "", ""));
        eq("injection in name cannot overwrite host", "10.0.0.5", inj.get("host"));

        System.out.println("== rejection ==");
        check("foreign app rejected", decode("{\"app\":\"other\",\"m\":\"a\"}") == null, "");
        check("not json rejected", decode("hello") == null, "");
        check("truncated rejected", decode("{\"app\":\"myshare\"") == null, "");
        check("garbage after object rejected",
                decode("{\"app\":\"myshare\"}x") != null, "");
        String badPort = encode("ID", "n", "s", "", "10.0.0.5", 9000, "", "", "", "")
                .replace("\"p\":9000", "\"p\":99999");
        eq("out-of-range port dropped", "0", decode(badPort).get("port"));
        String badHost = encode("ID", "n", "s", "", "10.0.0.5", 9000, "", "", "", "")
                .replace("10.0.0.5", "1.2.3.999");
        eq("invalid host dropped", "", decode(badHost).get("host"));

        System.out.println("== isValidIpv4 ==");
        check("normal ip ok", isValidIpv4("192.168.1.10"), "");
        check("leading zero rejected", !isValidIpv4("192.168.01.10"), "");
        check("octet 256 rejected", !isValidIpv4("192.168.1.256"), "");
        check("three parts rejected", !isValidIpv4("192.168.1"), "");
        check("0.0.0.0 rejected", !isValidIpv4("0.0.0.0"), "");
        check("broadcast rejected", !isValidIpv4("255.255.255.255"), "");

        System.out.println("== Wi-Fi Direct group credentials ==");
        check("valid group accepted",
                isValidGroup("DIRECT-Ab-CdEf123", "12345678"), "");
        check("ssid not DIRECT- rejected", !isValidGroup("MyWiFi", "12345678"), "");
        check("7-char pass rejected", !isValidGroup("DIRECT-Ab-CdEf123", "1234567"), "");
        check("control char in pass rejected",
                !isValidGroup("DIRECT-Ab-CdEf123", "1234\u00015678"), "");
        String gq = encode("ID", "n", "s", "", "192.168.49.1", 8988,
                "DIRECT-Ab-CdEf123", "12345678", "", "");
        Map<String, String> gd = decode(gq);
        eq("group ssid survives", "DIRECT-Ab-CdEf123", gd.get("groupSsid"));
        eq("group pass survives", "12345678", gd.get("groupPass"));
        check("version bumped to 4 for group payloads", gq.contains("\"v\":4"), gq);

        System.out.println("== pickCurrentIp ==");
        List<String[]> cands = new ArrayList<String[]>();
        cands.add(new String[]{"rmnet_data0", "10.20.30.40"});
        cands.add(new String[]{"wlan0", "192.168.1.7"});
        cands.add(new String[]{"p2p0", "192.168.49.1"});
        eq("p2p preferred over wlan and mobile", "192.168.49.1", pickCurrentIp(cands));
        List<String[]> lanOnly = new ArrayList<String[]>();
        lanOnly.add(new String[]{"rmnet_data0", "10.20.30.40"});
        lanOnly.add(new String[]{"wlan0", "192.168.1.7"});
        eq("wlan used when no p2p", "192.168.1.7", pickCurrentIp(lanOnly));
        List<String[]> mobileOnly = new ArrayList<String[]>();
        mobileOnly.add(new String[]{"rmnet_data0", "10.20.30.40"});
        eq("mobile interface refused", "", pickCurrentIp(mobileOnly));
        List<String[]> noisy = new ArrayList<String[]>();
        noisy.add(new String[]{"wlan0", "169.254.3.4"});
        noisy.add(new String[]{"ap0", "192.168.43.1"});
        eq("link-local skipped, hotspot wins", "192.168.43.1", pickCurrentIp(noisy));

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}