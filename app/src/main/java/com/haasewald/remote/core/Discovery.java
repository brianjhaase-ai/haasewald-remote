package com.haasewald.remote.core;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Finds devices by asking the network (SSDP) and by trying each address's control port. */
final class Discovery {
    private Discovery() {}
    private static final String SONY = "urn:schemas-sony-com:service:IRCC:1", LG = "urn:lge-com:service:webos-second-screen:1";

    static List<Object> scan(String myIp) {
        final Map<String, String> found = new java.util.concurrent.ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(48);
        pool.execute(() -> ssdp(found));
        if (Net.isPrivateIp(myIp)) {
            String base = myIp.substring(0, myIp.lastIndexOf('.') + 1);
            for (int i = 1; i < 255; i++) {
                final String ip = base + i;
                if (ip.equals(myIp)) continue;
                pool.execute(() -> {
                    if (Net.reachable(ip, SonyBdp.CERS, 700) && Net.reachable(ip, SonyBdp.IRCC, 700)) found.put(ip, "sony-bdp");
                    else if (Net.reachable(ip, 3001, 700) && Net.reachable(ip, 3000, 700)) found.putIfAbsent(ip, "lg-webos");
                });
            }
        }
        pool.shutdown();
        try { pool.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        pool.shutdownNow();
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, String> e : new TreeMap<>(found).entrySet()) out.add(Json.map("ip", e.getKey(), "type", e.getValue()));
        return out;
    }

    private static void ssdp(Map<String, String> found) {
        try (DatagramSocket s = new DatagramSocket()) {
            for (int n = 0; n < 2; n++) for (String st : new String[] {SONY, LG}) {
                byte[] m = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                s.send(new DatagramPacket(m, m.length, InetAddress.getByName("239.255.255.250"), 1900));
            }
            s.setSoTimeout(500);
            long end = System.currentTimeMillis() + 4000;
            byte[] b = new byte[4096];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(b, b.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                String t = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                String ip = p.getAddress().getHostAddress();
                if (t.contains(SONY)) found.put(ip, "sony-bdp"); else if (t.contains(LG)) found.put(ip, "lg-webos");
            }
        } catch (java.io.IOException ignored) { /* the port check still runs */ }
    }
}
