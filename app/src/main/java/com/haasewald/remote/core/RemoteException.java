package com.haasewald.remote.core;

/** A problem with a message meant for the person holding the phone. */
public class RemoteException extends Exception {
    public final boolean needsPairing;
    public RemoteException(String message) { this(message, false); }
    public RemoteException(String message, boolean needsPairing) { super(message); this.needsPairing = needsPairing; }
}
