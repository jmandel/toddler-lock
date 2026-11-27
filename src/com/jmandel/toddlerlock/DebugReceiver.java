package com.jmandel.toddlerlock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Test hook; only the shell can send to it (the manifest requires DUMP). */
public class DebugReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = String.valueOf(i.getAction());
        if (a.equals("pair") || a.equals("helper-start") || a.equals("helper")) {
            // Network work: answer asynchronously; the result shows in the broadcast's data.
            PendingResult r = goAsync();
            Context app = c.getApplicationContext();
            new Thread(() -> {
                String out;
                try {
                    if (a.equals("pair")) out = "paired " + ShellHelper.pair(app, i.getStringExtra("code"));
                    else if (a.equals("helper-start")) { ShellHelper.start(app); out = "started"; }
                    else out = String.valueOf(ShellHelper.request(app, i.getStringExtra("cmd")));
                } catch (Exception e) {
                    out = "error " + e;
                    Log.w(LockService.TAG, a, e);
                }
                Log.i(LockService.TAG, a + ": " + out);
                r.setResultData(out);
                r.finish();
            }).start();
            return;
        }
        if (a.equals("auto-on") || a.equals("auto-off")) {
            c.getSharedPreferences("lock", Context.MODE_PRIVATE).edit()
                .putBoolean(LockService.AUTO_SESSION, a.equals("auto-on")).commit();
            setResultData(a);
            return;
        }
        LockService s = LockService.instance;
        if (s == null) { Log.i(LockService.TAG, "dump: service not running"); setResultData("service not running"); return; }
        switch (a) {
            case "lock": s.lock(null); break;
            case "unlock": s.unlock(); break;
            case "challenge": s.challenge(); break;
            case "tap-on": case "tap-off":
                c.getSharedPreferences("lock", Context.MODE_PRIVATE).edit()
                    .putBoolean(LockService.TAP_TO_UNLOCK, a.equals("tap-on")).commit();
                break;
            case "end": s.end(); break;
        }
        String d = s.describe();
        Log.i(LockService.TAG, "dump: " + d);
        setResultData(d);
    }
}
