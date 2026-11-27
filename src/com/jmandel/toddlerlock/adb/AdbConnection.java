package com.jmandel.toddlerlock.adb;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLSocket;

/**
 * Just enough of the adb wire protocol to run one shell command over
 * Wireless debugging, as a paired client:
 *   → CNXN(version, maxdata, "host::")      ← STLS     → STLS
 *   TLS 1.3 handshake on the same socket, presenting our key
 *   ← CNXN                                   → OPEN(1, 0, "shell:<command>")
 *   ← OKAY, then WRTE…(answered with OKAY), then CLSE.
 * Messages are a 24-byte little-endian header (command, arg0, arg1, length,
 * payload byte sum, command ^ 0xffffffff) followed by the payload.
 */
public final class AdbConnection {
    private static final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
        CLSE = 0x45534c43, WRTE = 0x45545257, STLS = 0x534c5453, AUTH = 0x48545541;
    private static final int VERSION = 0x01000001, STLS_VERSION = 0x01000000, MAX_DATA = 1024 * 1024;

    private AdbConnection() {}

    /** Runs command through adbd's shell service and returns its output. */
    public static String shell(AdbKey key, String host, int port, String command) throws Exception {
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress(host, port), 5000);
            raw.setSoTimeout(15_000);
            write(raw.getOutputStream(), CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.US_ASCII));
            Message m = read(raw.getInputStream());
            if (m.command == AUTH) throw new IOException("Wireless debugging asked for RSA auth instead of TLS");
            if (m.command != STLS) throw new IOException("Expected STLS, got " + name(m.command));
            write(raw.getOutputStream(), STLS, STLS_VERSION, 0, new byte[0]);

            SSLSocket tls = (SSLSocket) key.tls().getSocketFactory().createSocket(raw, host, port, true);
            tls.setUseClientMode(true);
            tls.setEnabledProtocols(new String[] { "TLSv1.3" });
            try { tls.startHandshake(); }
            catch (IOException e) { throw new IOException("Not paired with this phone (TLS refused): " + e.getMessage()); }
            InputStream in = tls.getInputStream();
            OutputStream out = tls.getOutputStream();
            m = read(in);
            if (m.command != CNXN) throw new IOException("Expected CNXN, got " + name(m.command));

            write(out, OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            while (true) {
                m = read(in);
                if (m.command == WRTE) {
                    output.write(m.payload, 0, m.payload.length);
                    write(out, OKAY, 1, m.arg0, new byte[0]);
                } else if (m.command == CLSE) {
                    write(out, CLSE, 1, m.arg0, new byte[0]);
                    break;
                } else if (m.command != OKAY) {
                    throw new IOException("Unexpected " + name(m.command));
                }
            }
            return output.toString("UTF-8");
        }
    }

    private static final class Message {
        int command, arg0, arg1;
        byte[] payload;
    }

    private static void write(OutputStream out, int command, int arg0, int arg1, byte[] payload) throws IOException {
        byte[] h = new byte[24];
        int sum = 0;
        for (byte b : payload) sum += b & 0xff;
        Bytes.putIntLE(h, 0, command);
        Bytes.putIntLE(h, 4, arg0);
        Bytes.putIntLE(h, 8, arg1);
        Bytes.putIntLE(h, 12, payload.length);
        Bytes.putIntLE(h, 16, sum);
        Bytes.putIntLE(h, 20, ~command);
        out.write(h);
        out.write(payload);
        out.flush();
    }

    private static Message read(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        byte[] h = new byte[24];
        in.readFully(h);
        Message m = new Message();
        m.command = Bytes.getIntLE(h, 0);
        m.arg0 = Bytes.getIntLE(h, 4);
        m.arg1 = Bytes.getIntLE(h, 8);
        int len = Bytes.getIntLE(h, 12);
        if (Bytes.getIntLE(h, 20) != ~m.command || len < 0 || len > MAX_DATA) throw new IOException("Bad adb message header");
        m.payload = new byte[len];
        in.readFully(m.payload);
        return m;
    }

    private static String name(int command) {
        return new String(new byte[] { (byte) command, (byte) (command >> 8), (byte) (command >> 16), (byte) (command >> 24) },
            StandardCharsets.US_ASCII);
    }
}
