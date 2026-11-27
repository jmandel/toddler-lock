package com.jmandel.toddlerlock;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;

/**
 * The lock. A session starts with the first lock and has two states:
 * LOCKED (a full-screen layer eats every touch, every key is swallowed, the
 * volume is held where it was and Do Not Disturb is on) and UNLOCKED (a
 * yellow border shows the session is still open; the phone works normally).
 * Volume up, up, down, down within two seconds switches between them. The
 * session ends from the border's End button, or when the pinned app is
 * unpinned while unlocked.
 *
 * The state is saved, so if the system restarts the service it comes back
 * locked rather than open.
 */
public class LockService extends AccessibilityService {
    static final String TAG = "ToddlerLock";
    static final boolean DEBUG_KEYS = false;
    enum State { OFF, LOCKED, UNLOCKED }

    private static final int[] PATTERN = {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN };
    private static final long PATTERN_MS = 2000;
    private static final long HOLD_MS = 250;
    /** Streams a call or video plays on; their levels and mute are held while locked. */
    private static final int[] STREAMS = { AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_MUSIC };
    private static final int BORDER = 0xFFFFC400;

    /** Option, off by default: unlocking also needs circles 1, 2, 3 tapped on screen. */
    static final String TAP_TO_UNLOCK = "tapToUnlock";
    /** Option, off by default: a session pins the app and switches to 3-button navigation (needs the helper). */
    static final String AUTO_SESSION = "autoSession";

    static volatile LockService instance;
    /** Last state, readable by the checklist even when the service is off. */
    static volatile State state = State.OFF;

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Helper requests, in order, off the main thread. */
    private final java.util.concurrent.ExecutorService helperQueue = java.util.concurrent.Executors.newSingleThreadExecutor();
    /** True while lock() is re-applying a saved state after a restart (not a new session). */
    private boolean restoring;
    private final int[] keys = new int[PATTERN.length];
    private final long[] times = new long[PATTERN.length];
    private final int[][] keyVolumes = new int[PATTERN.length][];
    private int keyCount;
    /** The pattern's last key, whose release is swallowed too. */
    private int swallowUp;

    private WindowManager wm;
    private AudioManager audio;
    private NotificationManager notifications;
    private SharedPreferences prefs;
    private View blocker, border, endButton;
    private final int[] heldVolume = new int[STREAMS.length];
    private final boolean[] heldMute = new boolean[STREAMS.length];
    private boolean heldMic;
    /** DND filter before we changed it, or 0 if we did not change it. */
    private int savedFilter;
    /** Whether an app was pinned at some point this session. */
    private boolean sawPinned;

    @Override protected void onServiceConnected() {
        instance = this;
        android.accessibilityservice.AccessibilityServiceInfo info = getServiceInfo();
        Log.i(TAG, "service flags=" + Integer.toHexString(info.flags) + " caps=" + info.getCapabilities());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        prefs = getSharedPreferences("lock", MODE_PRIVATE);
        savedFilter = prefs.getInt("savedFilter", 0);
        sawPinned = prefs.getBoolean("sawPinned", false);
        State saved = State.valueOf(prefs.getString("state", State.OFF.name()));
        Log.i(TAG, "connected, restoring " + saved);
        restoring = true;
        if (saved == State.LOCKED) lock(null);
        else if (saved == State.UNLOCKED) unlock();
        else state = State.OFF;
        restoring = false;
        main.post(watch);
        registerReceiver(screenOff, new android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF));
    }

    /**
     * The power button cannot be blocked, but while locked the screen is turned
     * straight back on: by a wake lock that wakes the device and, if the helper
     * is running, by a WAKEUP key from the shell as well.
     */
    private final android.content.BroadcastReceiver screenOff = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) {
            if (state != State.LOCKED) return;
            Log.i(TAG, "screen off while locked: waking");
            wake();
        }
    };

    @SuppressWarnings("deprecation")
    private void wake() {
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
            | android.os.PowerManager.ON_AFTER_RELEASE, "toddlerlock:wake").acquire(3000);
        helperQueue.execute(() -> {
            if (!getSystemService(android.os.PowerManager.class).isInteractive()) ShellHelper.request(this, "wake");
        });
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        // Turned off in Settings: leave the phone usable, and forget the session.
        removeViews();
        restoreDnd();
        setState(State.OFF);
        instance = null;
        main.removeCallbacksAndMessages(null);
        return false;
    }

    @Override public void onDestroy() {
        try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) {}
        removeViews();
        instance = null;
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}

    @Override protected boolean onKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (DEBUG_KEYS) Log.d(TAG, "key " + e);
        if (code == swallowUp && e.getAction() == KeyEvent.ACTION_UP) {
            swallowUp = 0;
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0
                && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (recordKey(code, e.getEventTime())) {
                // Swallow the last press, and when locking, hold the volume from
                // before the pattern (its first presses moved it while unlocked).
                int[] before = keyVolumes[0];
                swallowUp = code;
                main.post(() -> {
                    if (state != State.LOCKED) lock(before);
                    else if (prefs.getBoolean(TAP_TO_UNLOCK, false)) challenge();
                    else unlock();
                });
                return true;
            }
        }
        // Locked: nothing gets through, including Back, media and volume keys.
        // (Power and the Home/Overview gestures never reach this filter.)
        return state == State.LOCKED;
    }

    /** Adds a key to the last-four window; true when the window is the pattern. */
    private boolean recordKey(int code, long time) {
        System.arraycopy(keys, 1, keys, 0, keys.length - 1);
        System.arraycopy(times, 1, times, 0, times.length - 1);
        System.arraycopy(keyVolumes, 1, keyVolumes, 0, keyVolumes.length - 1);
        keys[keys.length - 1] = code;
        times[times.length - 1] = time;
        // Read before the key is applied: this filter runs ahead of the volume change.
        keyVolumes[keyVolumes.length - 1] = volumes();
        keyCount = Math.min(keyCount + 1, keys.length);
        if (keyCount < keys.length) return false;
        for (int i = 0; i < keys.length; i++) if (keys[i] != PATTERN[i]) return false;
        if (times[times.length - 1] - times[0] > PATTERN_MS) return false;
        keyCount = 0;
        return true;
    }

    private int[] volumes() {
        int[] v = new int[STREAMS.length];
        for (int i = 0; i < STREAMS.length; i++) v[i] = audio.getStreamVolume(STREAMS[i]);
        return v;
    }

    /** @param volumes levels to put back before holding them, or null for the current ones */
    void lock(int[] volumes) {
        Log.i(TAG, "lock");
        boolean newSession = state == State.OFF && !restoring;
        removeViews();
        if (volumes != null)
            for (int i = 0; i < STREAMS.length; i++) audio.setStreamVolume(STREAMS[i], volumes[i], 0);
        holdAudio();
        quiet();
        blocker = new Blocker(this, this::unlock);
        wm.addView(blocker, fullScreen(false));
        setState(State.LOCKED);
        if (pinned()) setSawPinned(true);
        if (newSession) startAutoSession();
    }

    /** The key pattern while locked, with the tap-to-unlock option on. */
    void challenge() {
        if (blocker instanceof Blocker) ((Blocker) blocker).startChallenge();
    }

    void unlock() {
        Log.i(TAG, "unlock");
        removeViews();
        restoreDnd();
        border = new Border(this);
        wm.addView(border, fullScreen(true));
        endButton = endButton();
        WindowManager.LayoutParams lp = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, false);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(56);
        wm.addView(endButton, lp);
        setState(State.UNLOCKED);
    }

    void end() {
        Log.i(TAG, "end");
        removeViews();
        restoreDnd();
        endAutoSession();
        setSawPinned(false);
        setState(State.OFF);
    }

    /**
     * With the option on: switch to 3-button navigation (remembering the
     * current mode) and pin the app on screen, through the helper. Starts the
     * helper first if Wireless debugging happens to be on. The lock is already
     * up while this runs; if it fails, a toast says why and pinning is manual.
     */
    private void startAutoSession() {
        if (!prefs.getBoolean(AUTO_SESSION, false)) return;
        helperQueue.execute(() -> {
            try {
                if (!ShellHelper.running(this)) ShellHelper.start(this);
                String nav = ShellHelper.request(this, "nav-get");
                if (nav != null && nav.startsWith("ok ") && !nav.equals("ok " + ShellHelper.THREE_BUTTON)
                        && !nav.equals("ok none")) {
                    prefs.edit().putString("savedNav", nav.substring(3)).apply();
                    ShellHelper.request(this, "nav-set " + ShellHelper.THREE_BUTTON);
                }
                if (!pinned()) {
                    String r = ShellHelper.request(this, "pin");
                    if (r != null && r.startsWith("ok")) prefs.edit().putBoolean("autoPinned", true).apply();
                    else toast("Could not pin: " + r);
                }
            } catch (Exception e) {
                Log.w(TAG, "auto session", e);
                toast("Pin it yourself: " + e.getMessage());
            }
        });
    }

    /** Puts back what startAutoSession changed. */
    private void endAutoSession() {
        String nav = prefs.getString("savedNav", null);
        boolean unpin = prefs.getBoolean("autoPinned", false);
        prefs.edit().remove("savedNav").remove("autoPinned").apply();
        if (nav == null && !unpin) return;
        helperQueue.execute(() -> {
            if (unpin && pinned()) ShellHelper.request(this, "unpin");
            if (nav != null) ShellHelper.request(this, "nav-set " + nav);
        });
    }

    private void toast(String s) {
        main.post(() -> android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show());
    }

    /** Once a second: hold the volume while locked; end the session once unpinned while unlocked. */
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (state == State.LOCKED) {
                enforceAudio();
                if (!sawPinned && pinned()) setSawPinned(true);
            } else if (state == State.UNLOCKED && sawPinned && !pinned()) {
                end();
            }
            main.postDelayed(this, state == State.LOCKED ? HOLD_MS : 1000);
        }
    };

    private void holdAudio() {
        for (int i = 0; i < STREAMS.length; i++) {
            heldVolume[i] = audio.getStreamVolume(STREAMS[i]);
            heldMute[i] = audio.isStreamMute(STREAMS[i]);
        }
        heldMic = audio.isMicrophoneMute();
    }

    private void enforceAudio() {
        for (int i = 0; i < STREAMS.length; i++) {
            int s = STREAMS[i];
            if (audio.isStreamMute(s) != heldMute[i]) {
                Log.i(TAG, "restoring mute on stream " + s);
                audio.adjustStreamVolume(s, heldMute[i] ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            }
            if (!heldMute[i] && audio.getStreamVolume(s) != heldVolume[i]) {
                Log.i(TAG, "restoring volume on stream " + s + " to " + heldVolume[i]);
                audio.setStreamVolume(s, heldVolume[i], 0);
            }
        }
        if (!heldMic && audio.isMicrophoneMute()) audio.setMicrophoneMute(false);
    }

    /** Do Not Disturb to "alarms only": blocks calls and notifications but not media or call audio. */
    private void quiet() {
        if (!notifications.isNotificationPolicyAccessGranted()) return;
        int current = notifications.getCurrentInterruptionFilter();
        if (savedFilter == 0) {
            savedFilter = current;
            prefs.edit().putInt("savedFilter", savedFilter).apply();
        }
        if (current != NotificationManager.INTERRUPTION_FILTER_ALARMS)
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS);
    }

    private void restoreDnd() {
        if (savedFilter != 0 && notifications != null && notifications.isNotificationPolicyAccessGranted())
            notifications.setInterruptionFilter(savedFilter);
        savedFilter = 0;
        if (prefs != null) prefs.edit().remove("savedFilter").apply();
    }

    boolean pinned() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        return am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
    }

    private void setState(State s) {
        state = s;
        if (prefs != null) prefs.edit().putString("state", s.name()).apply();
        MainActivity.refreshIfShowing();
    }

    private void setSawPinned(boolean v) {
        sawPinned = v;
        prefs.edit().putBoolean("sawPinned", v).apply();
    }

    private void removeViews() {
        for (View v : new View[] { blocker, border, endButton }) {
            if (v != null) try { wm.removeView(v); } catch (RuntimeException ignored) {}
        }
        blocker = border = endButton = null;
    }

    String describe() {
        String targets = "";
        if (blocker instanceof Blocker && ((Blocker) blocker).challenging())
            for (int i = 0; i < Blocker.TARGETS; i++) {
                float[] t = ((Blocker) blocker).target(i);
                targets += " t" + (i + 1) + "=" + Math.round(t[0]) + "," + Math.round(t[1]);
            }
        return "state=" + state + " pinned=" + pinned() + " sawPinned=" + sawPinned
            + " savedFilter=" + savedFilter
            + " voice=" + audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            + " music=" + audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            + " musicMuted=" + audio.isStreamMute(AudioManager.STREAM_MUSIC)
            + " dnd=" + notifications.getCurrentInterruptionFilter() + targets;
    }

    private WindowManager.LayoutParams fullScreen(boolean passThrough) {
        WindowManager.LayoutParams lp = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, passThrough);
        lp.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!passThrough) lp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        return lp;
    }

    private WindowManager.LayoutParams overlayParams(int w, int h, boolean passThrough) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | (passThrough ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0),
            PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setTitle("ToddlerLock");
        return lp;
    }

    /** While unlocked: "Lock again" (filled) and "End session" (outlined), side by side. */
    private View endButton() {
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.addView(pill("Lock again", true, v -> lock(null)));
        View gap = new View(this);
        row.addView(gap, new android.widget.LinearLayout.LayoutParams(dp(12), 1));
        row.addView(pill("End session", false, v -> end()));
        return row;
    }

    private TextView pill(String text, boolean filled, View.OnClickListener click) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(18);
        b.setTextColor(filled ? Color.BLACK : BORDER);
        b.setPadding(dp(20), dp(12), dp(20), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(filled ? BORDER : 0xE6000000);
        if (!filled) bg.setStroke(dp(2), BORDER);
        bg.setCornerRadius(dp(24));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /**
     * Eats every touch. Draws only the lock badge in the status bar. During an unlock challenge it shows circles 1, 2, 3 at random
     * spots; tapping them in order unlocks, any other tap or a timeout cancels.
     * (Off by default. Random rocker mashing hits the key pattern about once
     * every 16 presses; random taps essentially never hit three small targets
     * in order.)
     */
    static class Blocker extends View {
        static final int TARGETS = 3;
        static final long CHALLENGE_MS = 6000;
        private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable onUnlock;
        private final java.util.Random random = new java.util.Random();
        private final float[] xs = new float[TARGETS], ys = new float[TARGETS];
        private final float d;
        /** Next target to tap, or -1 when no challenge is showing. */
        private int next = -1;
        private final Runnable cancel = this::cancelChallenge;

        Blocker(Context c, Runnable onUnlock) {
            super(c);
            this.onUnlock = onUnlock;
            d = c.getResources().getDisplayMetrics().density;
            circle.setColor(BORDER);
            label.setColor(Color.BLACK);
            label.setTextSize(28 * d);
            label.setTextAlign(Paint.Align.CENTER);
            label.setFakeBoldText(true);
            hint.setColor(Color.WHITE);
            hint.setTextSize(18 * d);
            hint.setTextAlign(Paint.Align.CENTER);
            hint.setShadowLayer(6, 0, 0, Color.BLACK);
        }

        float radius() { return 32 * d; }

        void startChallenge() {
            float r = radius(), margin = r + 48 * d;
            int w = getWidth(), h = getHeight();
            for (int i = 0; i < TARGETS; i++) {
                // Spread out: each circle at least three radii from the others.
                for (int tries = 0; tries < 100; tries++) {
                    xs[i] = margin + random.nextFloat() * (w - 2 * margin);
                    ys[i] = margin + random.nextFloat() * (h - 2 * margin);
                    boolean ok = true;
                    for (int j = 0; j < i; j++)
                        if (Math.hypot(xs[i] - xs[j], ys[i] - ys[j]) < 3 * r) ok = false;
                    if (ok) break;
                }
            }
            next = 0;
            removeCallbacks(cancel);
            postDelayed(cancel, CHALLENGE_MS);
            Log.i(TAG, "challenge");
            invalidate();
        }

        void cancelChallenge() {
            if (next < 0) return;
            Log.i(TAG, "challenge cancelled");
            next = -1;
            removeCallbacks(cancel);
            invalidate();
        }

        /** Where target i is, for the debug hook. */
        float[] target(int i) { return new float[] { xs[i], ys[i] }; }
        boolean challenging() { return next >= 0; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (next < 0) return true;
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_POINTER_DOWN) { cancelChallenge(); return true; }
            if (a != MotionEvent.ACTION_DOWN) return true;
            if (Math.hypot(e.getX() - xs[next], e.getY() - ys[next]) > radius() * 1.25f) {
                cancelChallenge();
                return true;
            }
            next++;
            invalidate();
            if (next == TARGETS) {
                next = -1;
                removeCallbacks(cancel);
                onUnlock.run();
            }
            return true;
        }
        @Override public boolean onGenericMotionEvent(MotionEvent e) { return true; }
        @Override public boolean onHoverEvent(MotionEvent e) { return true; }

        @Override protected void onDraw(Canvas c) {
            drawBadge(this, c, true);
            if (next < 0) return;
            c.drawText("Tap 1, 2, 3 to unlock", getWidth() / 2f, 96 * d, hint);
            for (int i = next; i < TARGETS; i++) {
                c.drawCircle(xs[i], ys[i], radius(), circle);
                c.drawText(String.valueOf(i + 1), xs[i], ys[i] + 10 * d, label);
            }
        }
    }

    /**
     * A small yellow pill with a padlock at the right end of the status bar, where
     * Android shows its camera and microphone indicator: closed when locked, open
     * when a session is unlocked. Moved left of a camera cutout if one is there.
     */
    static void drawBadge(View v, Canvas c, boolean locked) {
        float d = v.getResources().getDisplayMetrics().density;
        android.view.WindowInsets wi = v.getRootWindowInsets();
        // An overlay that ignores insets is not always told the bar's height; the
        // system dimension is, so take the larger.
        float barH = 32 * d;
        int res = v.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (res != 0) barH = Math.max(barH, v.getResources().getDimensionPixelSize(res));
        float right = v.getWidth() - 14 * d;
        if (wi != null) {
            barH = Math.max(barH, wi.getInsets(android.view.WindowInsets.Type.statusBars()).top);
            android.view.DisplayCutout cut = wi.getDisplayCutout();
            if (cut != null)
                for (android.graphics.Rect r : cut.getBoundingRects())
                    if (r.top < barH && r.right > right - 48 * d && r.left < right) right = r.left - 8 * d;
        }
        float h = Math.min(24 * d, barH - 6 * d), w = 42 * d;
        float cy = barH / 2, left = right - w;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(BORDER);
        p.setShadowLayer(3 * d, 0, d, 0x66000000);
        c.drawRoundRect(left, cy - h / 2, right, cy + h / 2, h / 2, h / 2, p);
        // Padlock: a rounded body and a shackle, which lifts and swings open when unlocked.
        float cx = (left + right) / 2, bw = 13 * d, bh = 10 * d, by = cy - 1 * d;
        p.clearShadowLayer();
        p.setColor(0xFF2A2200);
        c.drawRoundRect(cx - bw / 2, by, cx + bw / 2, by + bh, 2.5f * d, 2.5f * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f * d);
        p.setStrokeCap(Paint.Cap.ROUND);
        float sr = 4 * d;
        float sx = locked ? cx : cx + 5 * d, sy = locked ? by : by - 1.5f * d;
        c.drawArc(sx - sr, sy - 2 * sr + 1 * d, sx + sr, sy + 1 * d, 180, 180, false, p);
        c.drawLine(sx + sr, sy - sr + 1 * d, sx + sr, by, p);
        c.drawLine(sx - sr, sy - sr + 1 * d, sx - sr, locked ? by : sy + 0.5f * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(BORDER);
        c.drawCircle(cx, by + bh * 0.45f, 1.6f * d, p);
    }

    /** Yellow frame while a session is open but unlocked. Touches pass through it. */
    static class Border extends View {
        private final Paint paint = new Paint();
        Border(Context c) {
            super(c);
            paint.setColor(BORDER);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(8 * c.getResources().getDisplayMetrics().density);
        }
        @Override protected void onDraw(Canvas c) {
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
            drawBadge(this, c, false);
        }
    }
}
