package com.jmandel.toddlerlock;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Setup checklist and instructions. The lock itself lives in {@link LockService}. */
public class MainActivity extends Activity {
    private static final int BODY = 0xFFDDDDDD;
    private static volatile MainActivity showing;
    private LinearLayout list;

    static void refreshIfShowing() {
        MainActivity a = showing;
        if (a != null) a.runOnUiThread(a::render);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), dp(24), dp(20), dp(48));
        scroll.addView(list);
        scroll.setFitsSystemWindows(true);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        showing = this;
        render();
    }

    @Override protected void onPause() {
        showing = null;
        super.onPause();
    }

    private void render() {
        list.removeAllViews();
        heading("Toddler Lock");
        para("Lock or unlock: press volume up, up, down, down within two seconds.");
        para("Now: " + stateText());

        heading("Checklist");
        boolean service = serviceEnabled();
        row(service, "Lock service is on",
            service ? null : "Settings → Accessibility → Toddler Lock. If it is greyed out: "
                + "App info → ⋮ → Allow restricted settings, then try again.",
            "Open accessibility settings", () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean dnd = nm.isNotificationPolicyAccessGranted();
        row(dnd, "Do Not Disturb access",
            dnd ? "Locking turns on \"alarms only\": no calls or notifications; call and media sound keep playing."
                : "Lets locking block incoming calls and notifications.",
            dnd ? null : "Grant access", () -> open(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));

        boolean autoOn = getSharedPreferences("lock", MODE_PRIVATE).getBoolean(LockService.AUTO_SESSION, false);
        String autoNote = !autoOn ? "" : helperUp
            ? "\nHandled automatically: the helper is running."
            : "\nAutomatic pinning is on but the helper is not running (see Options).";
        Integer pinning = system("lock_to_app_enabled");
        row(autoOn && helperUp ? Boolean.TRUE : pinning == null ? null : pinning == 1, "App pinning is on",
            "Settings → Security & privacy → More security & privacy → App pinning. "
                + "Needed: without pinning, the Home swipe and pulling down the notification shade "
                + "still work while locked." + autoNote,
            "Open security settings", () -> open(new Intent(Settings.ACTION_SECURITY_SETTINGS)));

        Integer exitLocked = secure("lock_to_app_exit_locked");
        row(exitLocked == null ? null : exitLocked == 1, "Ask for PIN before unpinning",
            "On the same App pinning page. A backstop: if she ever unpins, she lands on the lock screen "
                + "instead of your home screen.", null, null);

        String shortcut = secureString("accessibility_shortcut_target_service");
        Boolean shortcutOff = shortcut == UNREADABLE ? null : (shortcut == null || shortcut.isEmpty());
        row(shortcutOff, "Volume-key accessibility shortcut is off",
            "Holding both volume keys can start TalkBack, and nothing can block that. "
                + "Settings → Accessibility → turn off every \"shortcut\" that uses the volume keys."
                + (shortcutOff == Boolean.FALSE ? "\nCurrently set to: " + shortcut : ""),
            "Open accessibility settings", () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        Integer nav = secure("navigation_mode");
        row(autoOn && helperUp ? Boolean.TRUE : nav == null ? null : nav == 0, "3-button navigation",
            "With gesture navigation the system handles swipes before the lock sees them: "
                + "swipe up and hold unpins, and the Back swipe still works inside the app. "
                + "With 3 buttons the lock covers the buttons. "
                + "Settings → System → Navigation mode." + autoNote,
            null, null);

        row(null, "Power button",
            "Nothing can block it, but while locked Toddler Lock turns the screen straight back on. "
                + "With \"Power button instantly locks\" on (Settings → Security → Screen lock), the phone locks "
                + "in that moment and comes back on the lock screen: unlock Toddler Lock with the keys, then your PIN. "
                + "With it off, the call comes straight back. Apps cannot change that setting for you. "
                + "A case that covers the button avoids all of this.",
            null, null);

        heading("Options");
        android.content.SharedPreferences prefs = getSharedPreferences("lock", MODE_PRIVATE);
        android.widget.CheckBox tap = new android.widget.CheckBox(this);
        tap.setText("Also tap 1, 2, 3 on screen to unlock");
        tap.setTextSize(17);
        tap.setTextColor(Color.WHITE);
        tap.setChecked(prefs.getBoolean(LockService.TAP_TO_UNLOCK, false));
        tap.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(LockService.TAP_TO_UNLOCK, on).apply());
        list.addView(tap);
        para("Off: the volume keys alone unlock. Mashing only the volume rocker at random hits up, up, down, down "
            + "about once every 16 presses, so turn this on if she plays with the buttons.");

        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText("Pin the app and switch to 3-button navigation automatically");
        auto.setTextSize(17);
        auto.setTextColor(Color.WHITE);
        auto.setChecked(prefs.getBoolean(LockService.AUTO_SESSION, false));
        auto.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean(LockService.AUTO_SESSION, on).apply();
            render();
        });
        list.addView(auto);
        para("Locking then pins whatever app is on screen and switches to 3-button navigation; ending the "
            + "session unpins and puts your navigation back. Android only lets the shell do this, so Toddler Lock "
            + "starts a small helper through Wireless debugging (on this phone, no computer). "
            + "Pair once; after each restart, be on Wi-Fi, turn on Wireless debugging and tap Start helper "
            + "(you can turn Wireless debugging off again after).");
        if (auto.isChecked()) helperRows();

        heading("Using it");
        para("1. Start the call (or video) in its app and get it how you want.");
        para("2. Pin that app: Overview → the app's icon → Pin. (With the automatic option and the helper "
            + "running, skip this: locking pins it and switches to 3-button navigation.)");
        para("3. Volume up, up, down, down. A yellow padlock appears at the top right. Hand over the phone.");
        para("4. Same keys to unlock: the padlock opens and a yellow border shows the session is still open. "
            + "Re-lock with the same keys or \"Lock again\" at the top.");
        para("5. Finish: tap \"End session\" at the top, or unpin.");
        para("While locked: every touch is swallowed (including the 3-button bar), every button except power is ignored, "
            + "call and media volume are held where they were, the screen stays on, and Do Not Disturb "
            + "is set to alarms only. Unlocking puts Do Not Disturb back.");
        para("Toddler Lock can only see key presses. It cannot read the screen or tap anything "
            + "(see the permissions it declares in res/xml/lock_service.xml).");
    }

    private TextView helperStatus;
    /** Last known helper state, so the checklist can count pinning and navigation as handled. */
    private static volatile boolean helperUp;

    private void helperRows() {
        helperStatus = new TextView(this);
        helperStatus.setTextSize(16);
        helperStatus.setTextColor(Color.WHITE);
        helperStatus.setPadding(dp(8), dp(8), 0, dp(4));
        helperStatus.setText("Helper: checking…");
        list.addView(helperStatus);
        refreshHelper();

        Button pair = new Button(this);
        pair.setText("Pair with Wireless debugging (once)");
        pair.setAllCaps(false);
        pair.setOnClickListener(v -> startPairing());
        list.addView(pair);
        Button start = new Button(this);
        start.setText("Start helper");
        start.setAllCaps(false);
        start.setOnClickListener(v -> {
            helperStatus.setText("Helper: starting…");
            new Thread(() -> {
                String msg;
                try { ShellHelper.start(this); msg = null; }
                catch (Exception e) { msg = e.getMessage(); }
                String m = msg;
                runOnUiThread(() -> { if (m != null) helperStatus.setText("Helper: not running. " + m); else refreshHelper(); });
            }).start();
        });
        list.addView(start);
    }

    private void refreshHelper() {
        TextView status = helperStatus;
        new Thread(() -> {
            boolean on = ShellHelper.running(this);
            boolean changed = on != helperUp;
            helperUp = on;
            runOnUiThread(() -> {
                if (changed) render();
                else status.setText(on ? "✓  Helper running" : "✗  Helper not running");
            });
        }).start();
    }

    private void startPairing() {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 1);
            return;
        }
        PairingReceiver.showPrompt(this, "In Developer options → Wireless debugging, tap \"Pair device with pairing code\". "
            + "Keep that dialog open, pull down this notification and type the 6-digit code.");
        open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == 1 && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) startPairing();
    }

    private String stateText() {
        if (!serviceEnabled()) return "off (service not enabled)";
        switch (LockService.state) {
            case LOCKED: return "locked";
            case UNLOCKED: return "unlocked, session open";
            default: return "no session";
        }
    }

    private boolean serviceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (LockService.instance != null) return true;
        ComponentName me = new ComponentName(this, LockService.class);
        if (enabled == null) return false;
        for (String s : enabled.split(":")) if (me.equals(ComponentName.unflattenFromString(s))) return true;
        return false;
    }

    private static final String UNREADABLE = new String("unreadable");

    private Integer secure(String key) {
        try { return Settings.Secure.getInt(getContentResolver(), key); }
        catch (Settings.SettingNotFoundException e) { return 0; }
        catch (SecurityException e) { return null; }
    }

    private Integer system(String key) {
        try { return Settings.System.getInt(getContentResolver(), key); }
        catch (Settings.SettingNotFoundException e) { return 0; }
        catch (SecurityException e) { return null; }
    }

    private String secureString(String key) {
        try { return Settings.Secure.getString(getContentResolver(), key); }
        catch (SecurityException e) { return UNREADABLE; }
    }

    /** One checklist line. ok == null means "check yourself". */
    private void row(Boolean ok, String title, String detail, String action, Runnable onAction) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(12), 0, dp(12));
        TextView t = new TextView(this);
        String mark = ok == null ? "?  " : ok ? "✓  " : "✗  ";
        t.setText(mark + title);
        t.setTextSize(18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        // Shape and lightness, not hue, carry the status.
        t.setTextColor(ok == null ? BODY : ok ? Color.WHITE : 0xFFFFC400);
        r.addView(t);
        if (detail != null) {
            TextView d = new TextView(this);
            d.setText(detail);
            d.setTextSize(15);
            d.setTextColor(BODY);
            d.setPadding(dp(28), dp(4), 0, 0);
            r.addView(d);
        }
        if (action != null && (ok == null || !ok)) {
            Button b = new Button(this);
            b.setText(action);
            b.setAllCaps(false);
            b.setOnClickListener(v -> onAction.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(20);
            r.addView(b, lp);
        }
        list.addView(r);
    }

    private void heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(24);
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(8));
        list.addView(t);
    }

    private void para(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setTextColor(BODY);
        t.setPadding(0, dp(4), 0, dp(4));
        list.addView(t);
    }

    private void open(Intent i) {
        try { startActivity(i); }
        catch (RuntimeException e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
