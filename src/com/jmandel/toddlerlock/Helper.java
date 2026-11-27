package com.jmandel.toddlerlock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs as the shell user, started over Wireless debugging with
 *   app_process -cp <this apk> /system/bin com.jmandel.toddlerlock.Helper PORT TOKEN
 * and keeps running until the phone restarts. It listens on 127.0.0.1 only and
 * answers one line per connection, "TOKEN COMMAND [ARG]", for a fixed set of
 * commands; anything else, or a wrong token, gets "err". It does not run
 * arbitrary commands.
 *
 *   ping         → "ok VERSION"
 *   nav-get      → the enabled navigation-bar overlay package
 *   nav-set PKG  → enable that navigation-bar overlay (com.android.internal.systemui.navbar.*)
 *   a11y-get     → the accessibility shortcut settings that a navigation switch moves
 *   a11y-set K=V…→ write them back (only those keys; "-" means unset), verified
 *   pin          → pin the app on screen (not the launcher); "ok PACKAGE"
 *   unpin        → end pinning
 *   quit         → exit (used to replace an older helper after an update)
 */
public final class Helper {
    static final int VERSION = 4;
    static final String NAVBAR = "com.android.internal.systemui.navbar.";
    /**
     * Switching to 3-button navigation makes Android move gesture shortcuts
     * (e.g. magnification on a two-finger swipe) to the accessibility button,
     * and switching back does not move them back. A session saves these
     * before and restores them after.
     */
    static final String[] A11Y_KEYS = {
        "accessibility_button_mode", "accessibility_button_targets", "accessibility_gesture_targets" };
    private static final Pattern A11Y_VALUE = Pattern.compile("[A-Za-z0-9._/:$-]*");
    private static final Pattern NAV_PKG = Pattern.compile("com\\.android\\.internal\\.systemui\\.navbar\\.[a-z_]+");

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        String token = args[1];
        ServerSocket server;
        try {
            server = new ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"));
        } catch (java.io.IOException e) {
            System.err.println("port in use; another helper is running");
            return;
        }
        System.err.println("toddlerlock helper " + VERSION + " on " + port);
        while (true) {
            try (Socket s = server.accept()) {
                s.setSoTimeout(5000);
                String line = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
                String reply = handle(token, line == null ? "" : line.trim());
                OutputStream out = s.getOutputStream();
                out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (reply.equals("ok bye")) System.exit(0);
            } catch (Exception e) {
                System.err.println("request failed: " + e);
            }
        }
    }

    static String handle(String token, String line) throws Exception {
        String[] p = line.split(" ");
        if (p.length < 2 || !constantTimeEquals(p[0], token)) return "err";
        switch (p[1]) {
            case "ping": return "ok " + VERSION;
            case "nav-get": return "ok " + currentNav();
            case "nav-set":
                if (p.length != 3 || !NAV_PKG.matcher(p[2]).matches()) return "err bad package";
                run("cmd", "overlay", "enable-exclusive", "--category", p[2]);
                return currentNav().equals(p[2]) ? "ok" : "err still " + currentNav();
            case "a11y-get": return "ok " + a11yGet();
            case "a11y-set": return a11ySet(java.util.Arrays.copyOfRange(p, 2, p.length));
            case "pin": return pin();
            case "unpin":
                run("cmd", "activity", "task", "lock", "stop");
                return "ok";
            case "quit": return "ok bye";
            default: return "err unknown";
        }
    }

    /** The navigation-bar overlay marked [x] in `cmd overlay list android`. */
    static String currentNav() throws Exception {
        for (String l : run("cmd", "overlay", "list", "android").split("\n")) {
            String t = l.trim();
            if (t.startsWith("[x]") && t.contains(NAVBAR)) return t.substring(3).trim();
        }
        return "none";
    }

    static String a11yGet() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String k : A11Y_KEYS) {
            String v = run("settings", "get", "secure", k).trim();
            if (v.isEmpty() || v.equals("null")) v = "-";
            sb.append(sb.length() == 0 ? "" : " ").append(k).append('=').append(v);
        }
        return sb.toString();
    }

    /**
     * Writes the saved values. Android rewrites these itself for a moment after
     * a navigation change, so this writes, waits, checks, and tries again.
     */
    static String a11ySet(String[] pairs) throws Exception {
        java.util.List<String> keys = java.util.Arrays.asList(A11Y_KEYS);
        StringBuilder want = new StringBuilder();
        for (String kv : pairs) {
            int eq = kv.indexOf('=');
            if (eq < 0 || !keys.contains(kv.substring(0, eq)) || !A11Y_VALUE.matcher(kv.substring(eq + 1)).matches())
                return "err bad setting " + kv;
        }
        for (int attempt = 0; attempt < 4; attempt++) {
            Thread.sleep(1500);
            for (String kv : pairs) {
                String k = kv.substring(0, kv.indexOf('=')), v = kv.substring(kv.indexOf('=') + 1);
                if (v.equals("-")) run("settings", "delete", "secure", k);
                else run("settings", "put", "secure", k, v);
            }
            Thread.sleep(1000);
            String now = a11yGet();
            boolean same = true;
            for (String kv : pairs) if (!(" " + now + " ").contains(" " + kv + " ")) same = false;
            if (same) return "ok";
        }
        return "err settings did not stick: " + a11yGet();
    }

    /** Pins the task of the resumed activity, unless that is the home screen. */
    static String pin() throws Exception {
        String dump = run("dumpsys", "activity", "activities");
        Matcher m = Pattern.compile("topResumedActivity=ActivityRecord\\{\\S+ \\S+ ([^/\\s]+)/\\S+ t(\\d+)").matcher(dump);
        if (!m.find()) return "err no app on screen";
        String pkg = m.group(1), task = m.group(2);
        String home = run("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.HOME");
        if (home.contains(pkg + "/")) return "err home screen is showing";
        run("cmd", "activity", "task", "lock", task);
        return "ok " + pkg;
    }

    static String run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = p.getInputStream().read(buf)) > 0; ) out.write(buf, 0, n);
        p.waitFor();
        return out.toString("UTF-8");
    }

    private static boolean constantTimeEquals(String a, String b) {
        return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
