package com.jmandel.toddlerlock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Pairing needs the 6-digit code from a Settings dialog that closes if you
 * leave it, so the code is typed into a notification reply instead: open the
 * dialog, pull down the shade, type the code. This receiver gets the reply,
 * pairs in the background and updates the notification.
 */
public class PairingReceiver extends BroadcastReceiver {
    static final String CHANNEL = "pairing", KEY_CODE = "code";
    static final int ID = 1;

    static void showPrompt(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH));
        Intent i = new Intent(c, PairingReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        RemoteInput input = new RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build();
        Notification.Action action = new Notification.Action.Builder(null, "Enter pairing code", pi)
            .addRemoteInput(input).build();
        nm.notify(ID, new Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Toddler Lock: pair with Wireless debugging")
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .addAction(action)
            .setOnlyAlertOnce(true)
            .build());
    }

    static void showResult(Context c, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.notify(ID, new Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build());
    }

    @Override public void onReceive(Context c, Intent intent) {
        Bundle r = RemoteInput.getResultsFromIntent(intent);
        CharSequence code = r == null ? null : r.getCharSequence(KEY_CODE);
        if (code == null || !code.toString().trim().matches("\\d{6}")) {
            showPrompt(c, "That was not a 6-digit code. Try again with the code in the Settings dialog.");
            return;
        }
        Context app = c.getApplicationContext();
        PendingResult pending = goAsync();
        showResult(app, "Pairing…", "Talking to Wireless debugging.");
        new Thread(() -> {
            try {
                ShellHelper.pair(app, code.toString().trim());
                showResult(app, "Paired", "Toddler Lock can now start its helper whenever Wireless debugging is on.");
            } catch (Exception e) {
                showPrompt(app, "Pairing failed: " + e.getMessage() + " Get a new code and try again.");
            } finally {
                pending.finish();
            }
        }).start();
    }
}
