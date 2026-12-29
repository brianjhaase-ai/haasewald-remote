package com.haasewald.remote.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Everything the screen can ask for. Holds the saved devices and keeps each one's commands in order. */
public final class Hub {
    public interface Store { String load(); void save(String json); }
    public interface Reply { void send(String json); }
    public interface Phone { /** Such as "192.168.1.20/24", or "". */ String wifiIp(); }

    private final Store store;
    private final Phone phone;
    private final String lgPairing;
    private final Map<String, Object> state;
    private final Map<String, Driver> drivers = new HashMap<>();
    private final Map<String, ExecutorService> lanes = new HashMap<>();
    int wakeSeconds = 45;

    public Hub(Store store, Phone phone, String lgPairing) {
        this.store = store;
        this.phone = phone;
        this.lgPairing = lgPairing;
        String saved = store.load();
        // Never silently replace data that can't be read: fail loudly instead, so nothing gets overwritten.
        state = saved == null || saved.isEmpty() ? Json.map("version", 1L, "devices", new ArrayList<>(), "movie", Json.map()) : Json.obj(Json.parse(saved));
        if (!(state.get("devices") instanceof List)) state.put("devices", new ArrayList<>());
        if (!(state.get("movie") instanceof Map)) state.put("movie", Json.map());
    }

    private synchronized void save() { store.save(Json.write(state)); }

    private synchronized Map<String, Object> device(String id) throws RemoteException {
        for (Object o : Json.arr(state.get("devices"))) if (id.equals(Json.obj(o).get("id"))) return Json.obj(o);
        throw new RemoteException("That device isn’t set up any more.");
    }

    private synchronized Driver driver(Map<String, Object> d) throws RemoteException {
        String id = Json.str(d.get("id"));
        Driver x = drivers.get(id);
        if (x == null) drivers.put(id, x = Drivers.create(Json.str(d.get("type")), lgPairing));
        return x;
    }

    private synchronized ExecutorService lane(String name) {
        ExecutorService e = lanes.get(name);
        if (e == null) lanes.put(name, e = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "lane"); t.setDaemon(true); return t; }));
        return e;
    }

    /** Runs a request in the background and answers with {"ok":true,"value":...} or {"ok":false,"error":...}. */
    public void call(final String method, String argsJson, final Reply reply) {
        final Map<String, Object> a;
        try { a = Json.obj(Json.parse(argsJson)); }
        catch (RuntimeException e) { reply.send(Json.write(fail("Something went wrong inside the app."))); return; }
        String id = Json.str(a.get("id"));
        lane(id.isEmpty() ? "app:" + method : id).execute(() -> {
            Map<String, Object> r;
            try { r = Json.map("ok", true, "value", run(method, a)); }
            catch (RemoteException e) { r = fail(e.getMessage()); r.put("pair", e.needsPairing); }
            catch (IOException e) { r = fail("Can’t reach it. Check that it’s on. (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")"); r.put("offline", true); }
            catch (Exception e) { r = fail("Something went wrong: " + e.getClass().getSimpleName()); }
            reply.send(Json.write(r));
        });
    }

    private static Map<String, Object> fail(String m) { return Json.map("ok", false, "error", m); }

    private Object run(String method, Map<String, Object> a) throws Exception {
        String id = Json.str(a.get("id"));
        switch (method) {
            case "state": return publicState();
            case "scan": return Discovery.scan(phone.wifiIp());
            case "add": {
                String ip = Json.str(a.get("ip")).trim(), type = Json.str(a.get("type"));
                if (!Net.isPrivateIp(ip)) throw new RemoteException("That isn’t a home network address. It should look like 192.168.1.50.");
                Drivers.create(type, lgPairing);
                String nid = "d" + Long.toHexString(System.nanoTime());
                Map<String, Object> d = Json.map("id", nid, "type", type, "name", clean(a.get("name")), "ip", ip);
                for (String k : new String[] {"testPort", "testPorts"}) if (a.get(k) != null && ip.startsWith("127.")) d.put(k, a.get(k));
                synchronized (this) { Json.arr(state.get("devices")).add(d); }
                save();
                return nid;
            }
            case "edit": {
                Map<String, Object> d = device(id);
                String ip = Json.str(a.get("ip")).trim(), mac = Json.str(a.get("mac")).trim();
                if (!Net.isPrivateIp(ip)) throw new RemoteException("That isn’t a home network address. It should look like 192.168.1.50.");
                if (!mac.isEmpty()) try { for (String m : mac.split(",")) Net.magicPacket(m); }
                    catch (IllegalArgumentException e) { throw new RemoteException("A MAC address looks like a1:b2:c3:d4:e5:f6."); }
                synchronized (this) { d.put("name", clean(a.get("name"))); d.put("ip", ip); d.put("mac", mac); }
                driver(d).close();
                save();
                return null;
            }
            case "remove": {
                Map<String, Object> d = device(id);
                driver(d).close();
                synchronized (this) { Json.arr(state.get("devices")).remove(d); drivers.remove(id); }
                save();
                return null;
            }
            case "pairStart": { Map<String, Object> d = device(id); return work(d, (x, c) -> x.pairStart(c)); }
            case "pairFinish": { Map<String, Object> d = device(id); return work(d, (x, c) -> { x.pairFinish(c, Json.str(a.get("pin"))); return null; }); }
            case "press": { Map<String, Object> d = device(id); return work(d, (x, c) -> { x.press(c, Json.str(a.get("key"))); return null; }); }
            case "power": {
                Map<String, Object> d = device(id);
                if (Net.reachable(Json.str(d.get("ip")), driver(d).port(d), 1200)) return work(d, (x, c) -> { x.press(c, "Power"); return "sent"; });
                wake(d);
                return "waking";
            }
            case "list": { Map<String, Object> d = device(id); return work(d, (x, c) -> x.list(c, Json.str(a.get("what")))); }
            case "open": { Map<String, Object> d = device(id); return work(d, (x, c) -> { x.open(c, Json.str(a.get("what")), Json.str(a.get("item"))); return null; }); }
            case "setMovie": synchronized (this) { state.put("movie", Json.map("tv", a.get("tv"), "player", a.get("player"), "input", a.get("input"))); } save(); return null;
            case "movieOn": return movieOn();
            case "allOff": return allOff();
            default: throw new RemoteException("Unknown request.");
        }
    }

    private static String clean(Object o) throws RemoteException {
        String n = Json.str(o).trim();
        if (n.isEmpty()) throw new RemoteException("Give it a name.");
        return n.length() > 40 ? n.substring(0, 40) : n;
    }

    private static void wake(Map<String, Object> d) throws IOException, RemoteException {
        String mac = Json.str(d.get("mac"));
        if (mac.isEmpty()) throw new RemoteException(d.get("name") + " is off, and the app doesn’t know its MAC address yet. Turn it on once by hand and pair it again.");
        Net.wake(mac, Json.str(d.get("ip")));
    }

    /** What the screen may see: never the pairing secrets. */
    private synchronized Object publicState() {
        List<Object> l = new ArrayList<>();
        for (Object o : Json.arr(state.get("devices"))) {
            Map<String, Object> d = Json.obj(o), p = Json.map();
            for (String k : new String[] {"id", "type", "name", "ip", "mac", "paired"}) p.put(k, d.get(k));
            l.add(p);
        }
        return Json.map("devices", l, "movie", state.get("movie"));
    }

    private void ensureOn(Map<String, Object> d) throws Exception {
        String ip = Json.str(d.get("ip"));
        int port = driver(d).port(d);
        if (Net.reachable(ip, port, 1200)) return;
        long end = System.currentTimeMillis() + wakeSeconds * 1000L;
        while (System.currentTimeMillis() < end) {
            wake(d);
            for (int i = 0; i < 3; i++) if (Net.reachable(ip, port, 1200)) { Thread.sleep(1500); return; } else Thread.sleep(500);
        }
        throw new RemoteException(d.get("name") + " didn’t turn on.");
    }

    private interface Work<T> { T with(Driver x, Map<String, Object> d) throws IOException, RemoteException; }

    /** Lets a driver work on a copy of the record, then saves whatever it learned in one step. */
    private <T> T work(Map<String, Object> d, Work<T> w) throws IOException, RemoteException {
        Map<String, Object> copy;
        synchronized (this) { copy = new java.util.LinkedHashMap<>(d); }
        T r = w.with(driver(d), copy);
        synchronized (this) { if (!copy.equals(d)) { d.putAll(copy); save(); } }
        return r;
    }

    private interface Job { void run() throws Exception; }

    private Future<String> on(String id, Job j) {
        return lane(id).submit(() -> {
            try { j.run(); return ""; }
            catch (RemoteException e) { return e.getMessage(); }
            catch (Exception e) { return "Lost contact with a device."; }
        });
    }

    private Object movieOn() throws Exception {
        final Map<String, Object> m;
        synchronized (this) { m = Json.obj(state.get("movie")); }
        final String tv = Json.str(m.get("tv")), player = Json.str(m.get("player")), input = Json.str(m.get("input"));
        if (tv.isEmpty() || player.isEmpty()) throw new RemoteException("Set up Movie night first.");
        final Map<String, Object> t = device(tv), p = device(player);
        Future<String> a = on(player, () -> ensureOn(p));
        Future<String> b = on(tv, () -> {
            ensureOn(t);
            if (input.isEmpty()) return;
            Exception last = null;
            for (int i = 0; i < 6; i++) { // a TV that just woke up refuses commands for a few seconds
                try { work(t, (x, c) -> { x.open(c, "inputs", input); return null; }); return; }
                catch (IOException | RemoteException e) {
                    if (e instanceof RemoteException && ((RemoteException) e).needsPairing) throw e;
                    last = e; Thread.sleep(2000);
                }
            }
            throw last;
        });
        return problems(java.util.Arrays.asList(a, b));
    }

    private Object allOff() throws Exception {
        List<Future<String>> f = new ArrayList<>();
        List<Object> all;
        synchronized (this) { all = new ArrayList<>(Json.arr(state.get("devices"))); }
        for (Object o : all) {
            final Map<String, Object> d = Json.obj(o);
            if (Boolean.TRUE.equals(d.get("paired"))) f.add(on(Json.str(d.get("id")), () -> {
                if (Net.reachable(Json.str(d.get("ip")), driver(d).port(d), 1200)) work(d, (x, c) -> { x.powerOff(c); return null; });
            }));
        }
        return problems(f);
    }

    private static Object problems(List<Future<String>> fs) throws Exception {
        StringBuilder b = new StringBuilder();
        for (Future<String> f : fs) { String s = f.get(); if (!s.isEmpty()) b.append(b.length() > 0 ? " " : "").append(s); }
        if (b.length() > 0) throw new RemoteException(b.toString());
        return null;
    }
}
