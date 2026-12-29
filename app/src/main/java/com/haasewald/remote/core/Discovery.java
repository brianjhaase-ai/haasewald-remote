package com.haasewald.remote.core;

import java.io.IOException;
import java.net.ConnectException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds devices by asking the network (SSDP) and by trying each address's control ports. */
final class Discovery {
    private static final String SONY = "urn:schemas-sony-com:service:IRCC:1", LG = "urn:lge-com:service:webos-second-screen:1";
    private final Map<String, String> found = new ConcurrentHashMap<>(), notes = new ConcurrentHashMap<>();

    /** me: this phone's Wi-Fi address and network size, such as "192.168.1.20/24", or "" if it has none. */
    static Map<String, Object> scan(String me) { return new Discovery().run(me); }

    private Map<String, Object> run(String me) {
        String[] parts = me.split("/");
        ExecutorService pool = Executors.newFixedThreadPool(100);
        pool.execute(this::ssdp);
        int total = 0;
        if (Net.isPrivateIp(parts[0])) {
            // Look through the whole home network, up to 1,022 addresses (some mesh routers use more than 254).
            int bits = Math.max(22, Math.min(30, parts.length > 1 ? Integer.parseInt(parts[1]) : 24));
            long ip = toLong(parts[0]), size = 1L << (32 - bits), base = ip / size * size;
            for (long a = base + 1; a < base + size - 1; a++) if (a != ip) { final String s = toIp(a); total++; pool.execute(() -> probe(s)); }
        }
        pool.shutdown();
        try { pool.awaitTermination(40, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        pool.shutdownNow();
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, String> e : new TreeMap<>(found).entrySet()) out.add(Json.map("ip", e.getKey(), "type", e.getValue()));
        StringBuilder r = new StringBuilder("Phone: " + (me.isEmpty() ? "no Wi-Fi address" : me) + "\nAddresses tried: " + total + "\nGadgets that answered: " + notes.size());
        for (Map.Entry<String, String> e : new TreeMap<>(notes).entrySet()) r.append('\n').append(e.getKey()).append(' ').append(e.getValue());
        return Json.map("devices", out, "others", notes.size(), "phone", me, "report", r.toString());
    }

    private static long toLong(String ip) { long n = 0; for (String p : ip.split("\\.")) n = n * 256 + Integer.parseInt(p); return n; }
    private static String toIp(long n) { return (n >> 24 & 255) + "." + (n >> 16 & 255) + "." + (n >> 8 & 255) + "." + (n & 255); }

    private void note(String ip, String what) { notes.merge(ip, what, (a, b) -> a.contains(b) ? a : a + ", " + b); }

    /** 1 = port open, 0 = something is there but the port is closed, -1 = no answer. */
    private static int knock(String ip, int port, int ms) {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress(ip, port), ms); return 1; }
        catch (ConnectException e) { return String.valueOf(e.getMessage()).toLowerCase().contains("refused") ? 0 : -1; }
        catch (IOException e) { return -1; }
    }

    private void probe(String ip) {
        int[] ports = {3001, SonyBdp.CERS, SonyBdp.IRCC, 52323};
        for (int p : ports) {
            int k = knock(ip, p, 900);
            if (k < 0 && p == 3001) k = knock(ip, p, 900); // a dozing Wi-Fi gadget often misses the first knock
            if (k == 0) note(ip, "here");
            if (k != 1) continue;
            note(ip, "port " + p);
            // Port 3001 is offered as an LG even if the check fails: pairing then says what went wrong.
            if (p == 3001) { String bad = checkWebos(ip); if (bad != null) note(ip, "secure link failed: " + bad); found.put(ip, "lg-webos"); }
            else if (p == 52323) { String who = describe(ip); note(ip, who); if (who.matches("(?i).*(BDP|UBP|Blu-?ray).*")) found.putIfAbsent(ip, "sony-bdp"); }
            else found.put(ip, "sony-bdp");
        }
    }

    /** Only port 3001 matters: newer LG updates close port 3000. */
    private static String checkWebos(String ip) {
        try {
            WebSocket w = new WebSocket("wss://" + ip + ":3001/", null, new WebSocket.Listener() {
                @Override public void onText(String t) {}
                @Override public void onClosed() {}
            });
            w.close();
            return null;
        } catch (IOException | RuntimeException e) { return e.getClass().getSimpleName() + " " + e.getMessage(); }
    }

    /** Sony gear describes itself on port 52323: name and model. */
    private static String describe(String ip) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://" + ip + ":52323/dmr.xml").openConnection(java.net.Proxy.NO_PROXY);
            c.setConnectTimeout(1500);
            c.setReadTimeout(3000);
            try (java.io.InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[4096];
                for (int n; (n = in.read(b)) > 0 && o.size() < 65536; ) o.write(b, 0, n);
                StringBuilder r = new StringBuilder("Sony");
                Matcher m = Pattern.compile("<(?:friendlyName|modelName)>([^<]{1,60})<").matcher(o.toString("UTF-8"));
                while (m.find()) r.append(' ').append(m.group(1));
                return r.toString();
            } finally { c.disconnect(); }
        } catch (IOException e) { return "Sony?"; }
    }

    private static final Pattern SERVER = Pattern.compile("(?im)^server:\\s*(.{1,80})");

    private void ssdp() {
        try (DatagramSocket s = new DatagramSocket()) {
            for (int n = 0; n < 2; n++) for (String st : new String[] {SONY, LG, "ssdp:all"}) {
                byte[] m = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                s.send(new DatagramPacket(m, m.length, InetAddress.getByName("239.255.255.250"), 1900));
            }
            s.setSoTimeout(500);
            long end = System.currentTimeMillis() + 6000;
            byte[] b = new byte[4096];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(b, b.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                String t = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                String ip = p.getAddress().getHostAddress();
                Matcher m = SERVER.matcher(t);
                note(ip, m.find() ? m.group(1).trim() : "answered search");
                if (t.contains(SONY)) found.putIfAbsent(ip, "sony-bdp"); else if (t.contains(LG) || t.toLowerCase().contains("webos")) found.put(ip, "lg-webos");
            }
        } catch (IOException ignored) { /* the address check still runs */ }
    }
}
