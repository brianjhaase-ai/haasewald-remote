package com.haasewald.remote.core;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

public final class Net {
    private Net() {}

    public static boolean reachable(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (IOException e) { return false; }
    }

    public static boolean isPrivateIp(String ip) {
        if (ip == null || !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] p = ip.split("\\.");
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) { n[i] = Integer.parseInt(p[i]); if (n[i] > 255) return false; }
        return n[0] == 10 || n[0] == 127 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] >= 16 && n[1] <= 31);
    }

    public static byte[] magicPacket(String mac) {
        String hex = mac.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) throw new IllegalArgumentException("bad MAC");
        byte[] m = new byte[6];
        for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        byte[] p = new byte[102];
        for (int i = 0; i < 6; i++) p[i] = (byte) 0xff;
        for (int i = 6; i < 102; i++) p[i] = m[i % 6];
        return p;
    }

    /** Sends "wake up" packets; macs may hold several addresses (wired and Wi-Fi) separated by commas. */
    public static void wake(String macs, String ip) throws IOException {
        String subnet = ip.substring(0, ip.lastIndexOf('.')) + ".255";
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            IOException last = null;
            boolean sent = false;
            for (String mac : macs.split(",")) {
                byte[] p = magicPacket(mac);
                for (String to : new String[] {"255.255.255.255", subnet, ip}) {
                    try {
                        s.send(new DatagramPacket(p, p.length, InetAddress.getByName(to), 9));
                        sent = true;
                    } catch (IOException e) { last = e; }
                }
            }
            if (!sent && last != null) throw last;
        }
    }
}
