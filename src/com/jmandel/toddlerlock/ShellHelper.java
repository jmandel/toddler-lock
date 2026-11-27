package com.jmandel.toddlerlock;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.jmandel.toddlerlock.adb.AdbConnection;
import com.jmandel.toddlerlock.adb.AdbKey;
import com.jmandel.toddlerlock.adb.Mdns;
import com.jmandel.toddlerlock.adb.Pairing;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;

/**
 * The app's side of {@link Helper}: pairing with Wireless debugging (once),
 * starting the helper through it (after each restart), and the requests a
 * session makes. All methods block; call them off the main thread.
 */
final class ShellHelper {
    static final String TAG = "ToddlerLock";
    static final int PORT = 47211;
    static final String THREE_BUTTON = Helper.NAVBAR + "threebutton";

    private ShellHelper() {}

    /** Pairs using the code shown in Settings → Wireless debugging → Pair device with pairing code. */
    static String pair(Context c, String code) throws Exception {
        AdbKey key = AdbKey.load(c.getFilesDir());
        List<Integer> ports = Mdns.ports(c, Mdns.PAIRING, 6000);
        if (ports.isEmpty()) throw new Exception("No pairing dialog found. Open Wireless debugging → Pair device with pairing code, and keep it open.");
        Exception last = null;
        for (int port : ports) {
            try {
                String guid = Pairing.pair(key, "127.0.0.1", port, code);
                Log.i(TAG, "paired with " + guid + " on port " + port);
                return guid;
            } catch (java.net.ConnectException e) {
                last = e; // another phone's dialog
            }
        }
        throw last;
    }

    /** Starts the helper if it is not answering. Needs Wireless debugging on and paired. */
    static void start(Context c) throws Exception {
        String reply = request(c, "ping");
        if (reply != null && reply.equals("ok " + Helper.VERSION)) return;
        if (reply != null) request(c, "quit"); // an older version
        AdbKey key = AdbKey.load(c.getFilesDir());
        List<Integer> ports = Mdns.ports(c, Mdns.CONNECT, 5000);
        Log.i(TAG, "wireless debugging ports: " + ports);
        if (ports.isEmpty()) throw new Exception("Wireless debugging is off (Developer options → Wireless debugging; needs Wi-Fi).");
        String apk = c.getApplicationInfo().sourceDir;
        String command = "CLASSPATH=" + apk + " setsid app_process /system/bin " + Helper.class.getName()
            + " " + PORT + " " + token(c) + " </dev/null >/data/local/tmp/toddlerlock-helper.log 2>&1 &"
            // adbd kills the shell's process group when the connection closes; stay
            // a moment so setsid has moved the helper into its own session by then.
            + " sleep 1";
        Exception last = null;
        for (int port : ports) {
            try {
                String out = AdbConnection.shell(key, "127.0.0.1", port, command);
                Log.i(TAG, "started helper via port " + port + (out.isEmpty() ? "" : ": " + out.trim()));
                last = null;
                break;
            } catch (java.net.ConnectException e) {
                last = e;
            }
        }
        if (last != null) throw last;
        for (int i = 0; i < 30; i++) {
            if (("ok " + Helper.VERSION).equals(request(c, "ping"))) return;
            Thread.sleep(100);
        }
        throw new Exception("The helper did not start (see /data/local/tmp/toddlerlock-helper.log).");
    }

    static boolean running(Context c) {
        return ("ok " + Helper.VERSION).equals(request(c, "ping"));
    }

    /** One request; null if the helper is not running. */
    static String request(Context c, String command) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 500);
            s.setSoTimeout(20_000);
            OutputStream out = s.getOutputStream();
            out.write((token(c) + " " + command + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String reply = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
            Log.i(TAG, "helper " + command + " → " + reply);
            return reply;
        } catch (Exception e) {
            return null;
        }
    }

    private static synchronized String token(Context c) {
        SharedPreferences p = c.getSharedPreferences("lock", Context.MODE_PRIVATE);
        String t = p.getString("helperToken", null);
        if (t == null) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            t = sb.toString();
            p.edit().putString("helperToken", t).commit();
        }
        return t;
    }
}
