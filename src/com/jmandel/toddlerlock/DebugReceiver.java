package com.jmandel.toddlerlock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Test hook; only the shell can send to it (the manifest requires DUMP). */
public class DebugReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        LockService s = LockService.instance;
        String a = String.valueOf(i.getAction());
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
