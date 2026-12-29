package com.haasewald.remote.core;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * One kind of device. To support something new: write a Driver, add it to Drivers.create(),
 * teach Discovery how to spot it, and add its button layout to LAYOUTS in assets/app.js.
 *
 * "d" is the device's saved record (id, type, name, ip, mac, plus whatever the driver stores).
 * Changes a driver makes to it are saved by Hub after each call.
 */
public interface Driver {
    /** Starts pairing. Returns "pin" if the person must type a code, or "done". */
    String pairStart(Map<String, Object> d) throws IOException, RemoteException;
    void pairFinish(Map<String, Object> d, String pin) throws IOException, RemoteException;
    void press(Map<String, Object> d, String key) throws IOException, RemoteException;
    /** The port that is open whenever the device is on. */
    int port(Map<String, Object> d);
    void powerOff(Map<String, Object> d) throws IOException, RemoteException;
    /** Lists of things to pick from: "inputs" or "apps". */
    List<Object> list(Map<String, Object> d, String what) throws IOException, RemoteException;
    void open(Map<String, Object> d, String what, String id) throws IOException, RemoteException;
    /** Drops any open connection (after an edit or removal). */
    void close();
}
