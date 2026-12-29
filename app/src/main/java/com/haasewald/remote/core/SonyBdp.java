package com.haasewald.remote.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sony network Blu-ray players, tested by others against the UBP-X700.
 * Protocol notes and button codes: github.com/kevinclark/sony-bdp-ip (MIT, see THIRD_PARTY.md).
 */
public final class SonyBdp implements Driver {
    public static final int IRCC = 50001, CERS = 50002;
    private static final Map<String, Integer> KEYS = new HashMap<>();
    static {
        Object[] k = {"Confirm", 0x3D, "Up", 0x39, "Down", 0x3A, "Right", 0x3C, "Left", 0x3B, "Home", 0x42,
            "Options", 0x3F, "Return", 0x43, "Num1", 0, "Num2", 1, "Num3", 2, "Num4", 3, "Num5", 4, "Num6", 5,
            "Num7", 6, "Num8", 7, "Num9", 8, "Num0", 9, "Power", 0x15, "Display", 0x41, "Audio", 0x64,
            "SubTitle", 0x63, "Favorites", 0x5E, "Yellow", 0x69, "Blue", 0x66, "Red", 0x67, "Green", 0x68,
            "Play", 0x1A, "Stop", 0x18, "Pause", 0x19, "Rewind", 0x1B, "Forward", 0x1C, "Prev", 0x57,
            "Next", 0x56, "Replay", 0x76, "Advance", 0x75, "TopMenu", 0x2C, "PopUpMenu", 0x29, "Eject", 0x16};
        for (int i = 0; i < k.length; i += 2) KEYS.put((String) k[i], (Integer) k[i + 1]);
    }

    static String code(String key) throws RemoteException {
        Integer c = KEYS.get(key);
        if (c == null) throw new RemoteException("This player has no “" + key + "” button.");
        byte[] b = {0, 0, 0, 3, 0, 0, 0x1C, 0x5A, 0, 0, 0, (byte) (int) c, 3};
        return Base64.getEncoder().encodeToString(b);
    }

    private static int[] ports(Map<String, Object> d) {
        // Tests run a pretend player on other ports.
        Object o = d.get("testPorts");
        if (o == null) return new int[] {IRCC, CERS};
        List<Object> l = Json.arr(o);
        return new int[] {((Number) l.get(0)).intValue(), ((Number) l.get(1)).intValue()};
    }

    @Override public int port(Map<String, Object> d) { return ports(d)[0]; }

    private static final class Reply { int status; String body; }

    private static Reply http(Map<String, Object> d, int port, String path, String pin, String action, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + d.get("ip") + ":" + port + path).openConnection(java.net.Proxy.NO_PROXY);
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("X-CERS-DEVICE-ID", Json.str(d.get("clientId")));
            c.setRequestProperty("X-CERS-DEVICE-INFO", Json.str(d.get("clientId")));
            if (pin != null) c.setRequestProperty("Authorization", "Basic "
                + Base64.getEncoder().encodeToString((":" + pin).getBytes(StandardCharsets.UTF_8)));
            if (body != null) {
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
                c.setRequestProperty("SOAPACTION", "\"" + action + "\"");
                c.setDoOutput(true);
                c.getOutputStream().write(b);
            }
            Reply r = new Reply();
            r.status = c.getResponseCode();
            InputStream in = r.status >= 400 ? c.getErrorStream() : c.getInputStream();
            r.body = in == null ? "" : read(in);
            return r;
        } finally { c.disconnect(); }
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream x = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = x.read(b)) > 0 && o.size() < 1 << 20; ) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    private static String register(Map<String, Object> d) {
        return "/register?name=Haasewald%20Remote&registrationType=initial&deviceId=" + d.get("clientId") + "&wolSupport=true";
    }

    @Override public String pairStart(Map<String, Object> d) throws IOException, RemoteException {
        if (Json.str(d.get("clientId")).isEmpty()) d.put("clientId", "HaasewaldRemote-" + Long.toHexString(new java.security.SecureRandom().nextLong()));
        learnMac(d);
        Reply r = http(d, ports(d)[1], register(d), null, null, null);
        if (r.status == 401) return "pin";
        if (r.status == 200) { d.put("pin", Json.str(d.get("pin"))); d.put("paired", true); return "done"; }
        throw new RemoteException("The player refused pairing (" + r.status + "). On the player, open Setup > Network Settings and turn on Remote Start and Auto Home Network Access Permission, then try again.");
    }

    @Override public void pairFinish(Map<String, Object> d, String pin) throws IOException, RemoteException {
        pin = pin.trim();
        Reply r = http(d, ports(d)[1], register(d), pin, null, null);
        if (r.status != 200) throw new RemoteException("The player didn’t accept that code. Start pairing again to get a new one.");
        d.put("pin", pin);
        d.put("paired", true);
        learnMac(d);
    }

    private static final Pattern MAC = Pattern.compile("(?i)field=\"MAC\"[^>]*value=\"([0-9a-f]{2}(?:[-:][0-9a-f]{2}){5})\"");

    private static void learnMac(Map<String, Object> d) {
        try {
            Matcher m = MAC.matcher(http(d, ports(d)[1], "/getSystemInformation", null, null, null).body);
            if (m.find()) d.put("mac", m.group(1).replace('-', ':').toLowerCase());
        } catch (IOException ignored) { /* only needed for turning on from standby */ }
    }

    @Override public void press(Map<String, Object> d, String key) throws IOException, RemoteException {
        if (!Boolean.TRUE.equals(d.get("paired"))) throw new RemoteException("Pair this player first.", true);
        String svc = "urn:schemas-sony-com:service:IRCC:1";
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
            + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:X_SendIRCC xmlns:u=\"" + svc + "\"><IRCCCode>"
            + code(key) + "</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>";
        Reply r = http(d, ports(d)[0], "/upnp/control/IRCC", Json.str(d.get("pin")), svc + "#X_SendIRCC", body);
        if (r.status == 401 || r.status == 403) throw new RemoteException("The player forgot this phone. Pair it again.", true);
        if (r.status != 200) throw new RemoteException("The player can’t do “" + key + "” right now (" + r.status + ").");
    }

    @Override public void powerOff(Map<String, Object> d) throws IOException, RemoteException { press(d, "Power"); }
    @Override public List<Object> list(Map<String, Object> d, String what) { return new ArrayList<>(); }
    @Override public void open(Map<String, Object> d, String what, String id) throws RemoteException { throw new RemoteException("Not available on this player."); }
    @Override public void close() {}
}
