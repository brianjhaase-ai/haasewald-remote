package com.haasewald.remote.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Minimal text WebSocket client. LG TVs use a certificate they made themselves, which no phone
 * trusts, so instead of the usual check the TV's certificate is remembered when it is paired
 * and every later connection must show the same one.
 */
public final class WebSocket {
    public interface Listener { void onText(String text); void onClosed(); }
    public static final class CertChanged extends IOException { CertChanged() { super("certificate changed"); } }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();
    private volatile boolean open = true;
    public final String fingerprint;

    /** pin: the remembered certificate, or null to accept (and report) whatever is shown. */
    public WebSocket(String url, final String pin, final Listener l) throws IOException {
        URI u = URI.create(url);
        boolean tls = "wss".equals(u.getScheme());
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        final String[] seen = {""};
        Socket raw = new Socket();
        Socket s = raw;
        try {
            raw.connect(new InetSocketAddress(u.getHost(), port), 3000);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(8000);
            if (tls) {
                SSLContext c = SSLContext.getInstance("TLS");
                c.init(null, new TrustManager[] {new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] ch, String a) throws CertificateException { throw new CertificateException(); }
                    @Override public void checkServerTrusted(X509Certificate[] ch, String a) throws CertificateException {
                        try {
                            byte[] h = MessageDigest.getInstance("SHA-256").digest(ch[0].getEncoded());
                            seen[0] = Base64.getEncoder().encodeToString(h);
                        } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
                    }
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }}, null);
                SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(raw, u.getHost(), port, true);
                s = t;
                t.startHandshake();
                if (pin != null && !pin.equals(seen[0])) throw new CertChanged();
            }
            in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out = s.getOutputStream();
            byte[] k = new byte[16];
            random.nextBytes(k);
            String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            if (u.getRawQuery() != null) path += "?" + u.getRawQuery();
            out.write(("GET " + path + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                + Base64.getEncoder().encodeToString(k) + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            StringBuilder head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                int b = in.read();
                if (b < 0 || head.length() > 16384) throw new IOException("no websocket reply");
                head.append((char) b);
            }
            if (!head.toString().startsWith("HTTP/1.1 101")) throw new IOException("websocket refused");
            s.setSoTimeout(0);
        } catch (java.security.GeneralSecurityException e) {
            close(s, raw);
            throw new IOException(e);
        } catch (IOException | RuntimeException e) {
            close(s, raw);
            throw e;
        }
        socket = s;
        fingerprint = seen[0];
        Thread t = new Thread(() -> {
            try { readLoop(l); } catch (Exception ignored) { /* closed */ }
            close();
            l.onClosed();
        }, "tv-socket");
        t.setDaemon(true);
        t.start();
    }

    private static void close(Socket a, Socket b) {
        try { a.close(); } catch (IOException ignored) { }
        try { b.close(); } catch (IOException ignored) { }
    }

    private void readLoop(Listener l) throws IOException {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        while (open) {
            int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte(), op = b0 & 15;
            long n = b1 & 127;
            if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
            if (n < 0 || n + msg.size() > 8 << 20) throw new IOException("message too big");
            byte[] mask = new byte[4];
            if ((b1 & 128) != 0) in.readFully(mask);
            byte[] p = new byte[(int) n];
            in.readFully(p);
            if ((b1 & 128) != 0) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
            if (op == 8) throw new EOFException();
            if (op == 9) { frame(10, p); continue; }
            if (op == 10) continue;
            msg.write(p, 0, p.length);
            if ((b0 & 128) != 0) {
                String t = msg.toString("UTF-8");
                msg.reset();
                l.onText(t);
            }
        }
    }

    private synchronized void frame(int op, byte[] p) throws IOException {
        if (!open) throw new IOException("closed");
        ByteArrayOutputStream o = new ByteArrayOutputStream(p.length + 14);
        o.write(128 | op);
        if (p.length < 126) o.write(128 | p.length);
        else if (p.length < 65536) { o.write(128 | 126); o.write(p.length >> 8); o.write(p.length); }
        else { o.write(128 | 127); for (int i = 56; i >= 0; i -= 8) o.write((int) ((long) p.length >> i)); }
        byte[] m = new byte[4];
        random.nextBytes(m);
        o.write(m, 0, 4);
        for (int i = 0; i < p.length; i++) o.write(p[i] ^ m[i & 3]);
        try { out.write(o.toByteArray()); out.flush(); }
        catch (IOException e) { close(); throw e; }
    }

    public void send(String text) throws IOException { frame(1, text.getBytes(StandardCharsets.UTF_8)); }
    public boolean isOpen() { return open; }
    public void close() { open = false; try { socket.close(); } catch (IOException ignored) { } }
}
