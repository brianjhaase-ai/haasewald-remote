package com.haasewald.remote.core;

/** The list of device types the app knows. Add new ones here. */
final class Drivers {
    private Drivers() {}
    static Driver create(String type, String lgPairingJson) throws RemoteException {
        switch (type) {
            case "sony-bdp": return new SonyBdp();
            case "lg-webos": return new LgWebos(lgPairingJson);
            default: throw new RemoteException("This version of the app doesn’t know this kind of device. Try updating the app.");
        }
    }
}
