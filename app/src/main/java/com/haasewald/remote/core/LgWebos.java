package com.haasewald.remote.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** LG webOS TVs (2014 and later), over the TV's own local control service. */
public final class LgWebos implements Driver {
    private final Map<String, Object> hello;
    private volatile Map<String, BlockingQueue<Map<String, Object>>> waiting = new ConcurrentHashMap<>();
    private WebSocket main, pointer;
    private int next;

    public LgWebos(String pairingJson) { hello = Json.obj(Json.parse(pairingJson)); }

    @Override public int port(Map<String, Object> d) {
        Object p = d.get("testPort");
        return p == null ? 3001 : ((Number) p).intValue();
    }

    private static String nz(Object o) { return o == null || o.toString().isEmpty() ? null : o.toString(); }

    private void connect(Map<String, Object> d, boolean pairing) throws IOException, RemoteException {
        if (main != null && main.isOpen()) return;
        close();
        String key = pairing ? null : nz(d.get("clientKey"));
        if (key == null && !pairing) throw new RemoteException("Pair this TV first.", true);
        final BlockingQueue<Map<String, Object>> reg = new LinkedBlockingQueue<>(), hi = new LinkedBlockingQueue<>();
        // Each connection has its own list, so an old one closing can't disturb a new one.
        final Map<String, BlockingQueue<Map<String, Object>>> mine = new ConcurrentHashMap<>();
        waiting = mine;
        waiting.put("register", reg);
        waiting.put("hello", hi);
        WebSocket ws;
        try {
            ws = new WebSocket("wss://" + d.get("ip") + ":" + port(d) + "/", pairing ? null : nz(d.get("cert")), new WebSocket.Listener() {
                @Override public void onText(String t) {
                    Map<String, Object> m;
                    try { m = Json.obj(Json.parse(t)); } catch (RuntimeException e) { return; }
                    BlockingQueue<Map<String, Object>> q = mine.get(Json.str(m.get("id")));
                    if (q != null) q.add(m);
                }
                @Override public void onClosed() {
                    for (BlockingQueue<Map<String, Object>> q : mine.values()) q.add(Json.map("type", "closed"));
                }
            });
        } catch (WebSocket.CertChanged e) {
            throw new RemoteException("The TV’s security certificate changed, which can happen after a TV update. If this is your TV, pair it again.", true);
        }
        boolean ok = false;
        try {
            // Newer TVs want a greeting and a system-info request before they accept pairing.
            ws.send(Json.write(Json.map("type", "hello", "id", "hello", "payload", Json.map())));
            poll(hi, 3000);
            ws.send(Json.write(Json.map("type", "request", "id", "hello", "uri", "ssap://system/getSystemInfo", "payload", Json.map())));
            poll(hi, 3000);
            boolean signed = !Boolean.TRUE.equals(d.get("unsigned")), prompted = false;
            ws.send(registration(key, signed));
            long end = System.currentTimeMillis() + (pairing ? 130000 : 10000);
            while (true) {
                Map<String, Object> m = poll(reg, end - System.currentTimeMillis());
                if (m == null) throw new RemoteException(pairing ? "Nobody accepted on the TV in time. Try again and choose Accept on the TV screen."
                    : "The TV is asking for permission again. Pair it again.", true);
                String type = Json.str(m.get("type"));
                if (type.equals("response")) { prompted = true; continue; }
                if (type.equals("registered")) {
                    String k = nz(Json.obj(m.get("payload")).get("client-key"));
                    if (k != null) d.put("clientKey", k);
                    d.put("unsigned", !signed);
                    d.put("cert", ws.fingerprint);
                    d.put("paired", true);
                    break;
                }
                if (type.equals("closed")) throw new IOException("TV closed the connection");
                if (type.equals("error") && signed && !prompted) {
                    // LG updates from 2026 reject the old signed request outright. The same request without the signature works.
                    signed = false;
                    ws.send(registration(key, false));
                    continue;
                }
                if (type.equals("error")) throw new RemoteException("The TV said no: " + Json.str(m.get("error")) + ". Pair it again.", true);
            }
            main = ws;
            ok = true;
        } finally {
            waiting.remove("register");
            waiting.remove("hello");
            if (!ok) ws.close();
        }
    }

    private String registration(String key, boolean signed) {
        Map<String, Object> p = Json.obj(Json.parse(Json.write(hello)));
        if (!signed) {
            Map<String, Object> m = Json.obj(p.get("manifest"));
            m.remove("signatures");
            java.util.TreeSet<Object> all = new java.util.TreeSet<>(Json.arr(m.get("permissions")));
            all.addAll(Json.arr(Json.obj(m.remove("signed")).get("permissions")));
            m.put("permissions", new ArrayList<>(all));
        }
        if (key != null) p.put("client-key", key);
        return Json.write(Json.map("type", "register", "id", "register", "payload", p));
    }

    private static Map<String, Object> poll(BlockingQueue<Map<String, Object>> q, long ms) throws IOException {
        try { return q.poll(Math.max(1, ms), TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { throw new IOException("stopped"); }
    }

    private Map<String, Object> request(Map<String, Object> d, String uri, Map<String, Object> payload) throws IOException, RemoteException {
        for (int attempt = 0; ; attempt++) {
            boolean fresh = main == null || !main.isOpen();
            connect(d, false);
            String id = "r" + (++next);
            BlockingQueue<Map<String, Object>> q = new LinkedBlockingQueue<>();
            waiting.put(id, q);
            try {
                Map<String, Object> msg = Json.map("type", "request", "id", id, "uri", uri);
                if (payload != null) msg.put("payload", payload);
                main.send(Json.write(msg));
                Map<String, Object> r = poll(q, 5000);
                if (r == null || "closed".equals(r.get("type"))) throw new IOException("no answer");
                Map<String, Object> p = Json.obj(r.get("payload"));
                if ("error".equals(r.get("type")) || Boolean.FALSE.equals(p.get("returnValue")))
                    throw new RemoteException("The TV couldn’t do that" + (nz(r.get("error")) == null ? "." : ": " + r.get("error")));
                return p;
            } catch (IOException e) {
                // A connection left over from earlier may be dead (TV slept, Wi-Fi dropped): retry once on a new one.
                close();
                if (fresh || attempt > 0) throw e;
            } finally { waiting.remove(id); }
        }
    }

    @Override public String pairStart(Map<String, Object> d) throws IOException, RemoteException {
        close();
        connect(d, true);
        try {
            Map<String, Object> p = request(d, "ssap://com.webos.service.connectionmanager/getinfo", null);
            List<String> macs = new ArrayList<>();
            for (String k : new String[] {"wiredInfo", "wifiInfo"}) {
                String m = Json.str(Json.obj(p.get(k)).get("macAddress"));
                if (m.matches("(?i)[0-9a-f]{2}([:-][0-9a-f]{2}){5}")) macs.add(m.toLowerCase());
            }
            if (!macs.isEmpty()) d.put("mac", String.join(",", macs));
        } catch (IOException | RemoteException ignored) { /* only needed for turning on; can be typed in */ }
        return "done";
    }

    @Override public void pairFinish(Map<String, Object> d, String pin) {}

    private void pointer(Map<String, Object> d, String name) throws IOException, RemoteException {
        String msg = "type:button\nname:" + name + "\n\n";
        if (pointer != null && pointer.isOpen() && main != null && main.isOpen()) {
            try { pointer.send(msg); return; } catch (IOException e) { close(); }
        }
        String path = Json.str(request(d, "ssap://com.webos.service.networkinput/getPointerInputSocket", null).get("socketPath"));
        if (!path.startsWith("ws")) throw new RemoteException("The TV didn’t open its remote-button channel.");
        java.net.URI u = java.net.URI.create(path);
        if (!Json.str(d.get("ip")).equals(u.getHost())) throw new RemoteException("The TV sent an unexpected address.");
        if (pointer != null) pointer.close();
        pointer = new WebSocket(path, path.startsWith("wss") ? nz(d.get("cert")) : null, new WebSocket.Listener() {
            @Override public void onText(String t) {}
            @Override public void onClosed() {}
        });
        pointer.send(msg);
    }

    @Override public void press(Map<String, Object> d, String key) throws IOException, RemoteException {
        switch (key) {
            case "VolumeUp": request(d, "ssap://audio/volumeUp", null); return;
            case "VolumeDown": request(d, "ssap://audio/volumeDown", null); return;
            case "Power": powerOff(d); return;
            case "Mute":
                boolean on = Boolean.TRUE.equals(mute(request(d, "ssap://audio/getVolume", null)));
                request(d, "ssap://audio/setMute", Json.map("mute", !on));
                return;
            default:
                if (!key.matches("[A-Z0-9_]{1,20}")) throw new RemoteException("Unknown button.");
                pointer(d, key);
        }
    }

    /** Newer TVs nest this under volumeStatus, older ones don't. */
    static Object mute(Map<String, Object> p) {
        Map<String, Object> v = Json.obj(p.get("volumeStatus"));
        for (Object o : new Object[] {v.get("muteStatus"), p.get("muteStatus"), p.get("muted"), p.get("mute")}) if (o != null) return o;
        return null;
    }

    @Override public void powerOff(Map<String, Object> d) throws IOException, RemoteException {
        request(d, "ssap://system/turnOff", null);
        close();
    }

    @Override public List<Object> list(Map<String, Object> d, String what) throws IOException, RemoteException {
        List<Object> out = new ArrayList<>();
        if (what.equals("inputs")) {
            for (Object o : Json.arr(request(d, "ssap://tv/getExternalInputList", null).get("devices"))) {
                Map<String, Object> m = Json.obj(o);
                out.add(Json.map("id", m.get("id"), "name", m.get("label"), "connected", m.get("connected")));
            }
        } else {
            for (Object o : Json.arr(request(d, "ssap://com.webos.applicationManager/listLaunchPoints", null).get("launchPoints"))) {
                Map<String, Object> m = Json.obj(o);
                out.add(Json.map("id", m.get("id"), "name", m.get("title")));
            }
        }
        return out;
    }

    @Override public void open(Map<String, Object> d, String what, String id) throws IOException, RemoteException {
        if (what.equals("inputs")) request(d, "ssap://tv/switchInput", Json.map("inputId", id));
        else request(d, "ssap://system.launcher/launch", Json.map("id", id));
    }

    @Override public void close() {
        if (pointer != null) pointer.close();
        if (main != null) main.close();
        pointer = main = null;
    }
}
