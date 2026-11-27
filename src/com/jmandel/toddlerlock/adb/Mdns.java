package com.jmandel.toddlerlock.adb;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Finds the ports Wireless debugging advertises over mDNS: _adb-tls-pairing
 * while the "pair with code" dialog is open, _adb-tls-connect while it is on.
 * Other phones on the network advertise the same services; callers try each
 * port on 127.0.0.1, where only this phone's adbd will answer.
 */
public final class Mdns {
    public static final String PAIRING = "_adb-tls-pairing._tcp", CONNECT = "_adb-tls-connect._tcp";

    private Mdns() {}

    /** Ports found within timeoutMs. Blocks; call off the main thread. */
    public static List<Integer> ports(Context c, String type, long timeoutMs) throws InterruptedException {
        NsdManager nsd = c.getSystemService(NsdManager.class);
        LinkedBlockingQueue<NsdServiceInfo> found = new LinkedBlockingQueue<>();
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo s) { found.add(s); }
            @Override public void onServiceLost(NsdServiceInfo s) {}
            @Override public void onDiscoveryStarted(String t) {}
            @Override public void onDiscoveryStopped(String t) {}
            @Override public void onStartDiscoveryFailed(String t, int e) {}
            @Override public void onStopDiscoveryFailed(String t, int e) {}
        };
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener);
        Set<Integer> ports = new LinkedHashSet<>();
        long end = System.currentTimeMillis() + timeoutMs;
        try {
            while (System.currentTimeMillis() < end) {
                NsdServiceInfo s = found.poll(end - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
                if (s == null) break;
                int port = resolve(nsd, s, Math.max(500, end - System.currentTimeMillis()));
                if (port > 0) {
                    ports.add(port);
                    // One answer is usually all there is; give others a moment.
                    end = Math.min(end, System.currentTimeMillis() + 700);
                }
            }
        } finally {
            try { nsd.stopServiceDiscovery(listener); } catch (RuntimeException ignored) {}
        }
        return new ArrayList<>(ports);
    }

    @SuppressWarnings("deprecation")
    private static int resolve(NsdManager nsd, NsdServiceInfo s, long timeoutMs) throws InterruptedException {
        LinkedBlockingQueue<Integer> port = new LinkedBlockingQueue<>();
        nsd.resolveService(s, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo i, int e) { port.add(-1); }
            @Override public void onServiceResolved(NsdServiceInfo i) { port.add(i.getPort()); }
        });
        Integer p = port.poll(timeoutMs, TimeUnit.MILLISECONDS);
        return p == null ? -1 : p;
    }
}
