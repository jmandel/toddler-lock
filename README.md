# Toddler Lock

Hand the phone to a toddler during a video call (Meet, WhatsApp, anything)
without her ending it, muting it or wandering off. While locked, every touch
and every button except power is swallowed. **Volume up, up, down, down**
within two seconds locks and unlocks.

- **Locked:** a full-screen layer swallows every touch, including the 3-button
  navigation bar. Back, volume, mute and media keys are ignored. Call and media
  volume are held where they were before the pattern and reset if anything
  changes them. The screen stays on, and Do Not Disturb is set to "alarms only"
  (blocks calls and notifications; call and media audio keep playing). A yellow
  padlock shows at the right of the status bar, where Android's mic/camera
  indicator appears.
- **Unlocked:** the padlock opens and a yellow border shows the session is still
  open. Do Not Disturb goes back to what it was. The phone works normally.
- **Unlocked buttons:** "Lock again" and "End session" at the top (or the keys to re-lock, or unpin to end).
- **Power button:** cannot be blocked, but while locked the screen is turned straight back on
  (about 0.6 s). If "Power button instantly locks" is on, the phone locks in that moment and
  comes back on the lock screen, still covered by the lock (no stray PIN taps); unlock
  Toddler Lock with the keys, then enter your PIN. With it off, the call comes straight back.
  Apps cannot change that setting (it needs a system-only permission, checked: even the
  shell is refused).
- **Option (off by default):** after the keys, also tap circles 1, 2, 3 at random
  spots to unlock. Mashing only the volume rocker at random hits the pattern
  about once every 16 presses.

- **Option (off by default): automatic pinning and 3-button navigation.**
  Locking pins whatever app is on screen (never the home screen) and switches
  to 3-button navigation; ending the session (End, or unpinning while
  unlocked) unpins and puts your navigation mode back. See below.

It is an accessibility service that asks only to filter key events
(`res/xml/lock_service.xml`). It cannot read the screen or tap anything.
If the system kills it while locked, it comes back locked (about 2 s).

## Setup on the phone

The app's own screen is a checklist that reads these settings:

1. Install `build/toddlerlock.apk`. Settings → Accessibility → Toddler Lock → on.
   If greyed out: App info → ⋮ → Allow restricted settings, then try again.
2. Grant Do Not Disturb access from the checklist.
3. **App pinning on** (Settings → Security & privacy → More → App pinning), with
   "Ask for PIN before unpinning".
4. **3-button navigation** (Settings → System → Navigation mode).
5. Turn off any accessibility shortcut on the volume keys (holding both keys
   starts TalkBack, and nothing can block that).
6. Cover the power button with a case or stand if she finds it.

Use: start the call → pin the app (Overview → icon → Pin) → volume up, up,
down, down → hand over.

## Automatic pinning and navigation (optional)

Android lets only the shell user pin another app or change navigation mode,
so Toddler Lock starts a small helper as that user through the phone's own
Wireless debugging. No computer is involved.

- **Once:** tick the option, tap *Pair with Wireless debugging*, open
  Developer options → Wireless debugging → *Pair device with pairing code*,
  pull down the notification and type the 6-digit code there. (The first time
  on a Wi-Fi network, Android also asks to allow wireless debugging on it.)
- **After each restart:** on Wi-Fi, turn on Wireless debugging and tap
  *Start helper*. You can turn Wireless debugging off again; the helper keeps
  running until the phone restarts. If Wireless debugging is already on when a
  session starts, the helper is started then.
- If the helper is not running, locking still works and a toast says to pin by hand.

The helper (`Helper.java`) listens on 127.0.0.1 only, needs a random token the
app keeps, and accepts only: ping, get/set the navigation-bar overlay
(`com.android.internal.systemui.navbar.*`), pin the app on screen, unpin, quit.

The adb side is this app's own Java, written from adb's and BoringSSL's
sources: SPAKE2 over edwards25519 with BoringSSL's quirks (`adb/Spake2.java`,
`adb/Edwards.java`), the pairing exchange over TLS 1.3 (`adb/Pairing.java`),
a self-signed certificate and adb's public-key format (`adb/AdbKey.java`), and
the CNXN/STLS/TLS handshake to run one shell command (`adb/AdbConnection.java`).

Force-stopping Toddler Lock makes Android turn its accessibility service off;
turn it back on in Accessibility settings.

## What testing showed

Run on emulators: Android 14 and Android 17 (the auto option on Android 17 only) (rootable google_apis images, keys
written to the kernel input device).

| Setup | Result |
|---|---|
| Locked, pinned, 3-button nav | Taps, long presses, edge swipes, Back/Home/mute/volume keys: no escape. Fuzz: 300 random events + 400 with volume keys, 0 escapes, 0 accidental unlocks |
| Locked, **not pinned** | Home swipe and the notification shade still work: **pinning is required** |
| Locked, pinned, **gesture nav** | Swipe up and hold unpins (the system sees it before any window), and the Back swipe still works inside the app. Fuzz escaped within ~100 events: **use 3-button nav** |
| 3-button nav, locked | Single taps on Back/Home/Overview are swallowed. Holding Back + Overview (the 3-button unpin) goes through the same window, so it should be blocked too; **not verified** (could not inject two fingers reliably) — check on the phone |
| Killed while locked | Comes back locked in ~2 s |
| Auto option, starting from gesture nav | Pairing via the notification against the real adbd; helper start; locking pins and switches to 3-button; End and unpinning restore gestures; home screen never pinned; wrong token and unknown commands refused (`test/auto-session.sh`, 20 checks). Fuzz 300 events: 0 escapes |
| Power button while locked | Screen back on within ~0.6 s, every press, including 5 quick presses; with instant lock off, straight back to the pinned app; with it on, the lock screen, which the lock covers |
| Helper lifetime | Survives Wireless debugging being turned off; ends when adbd restarts (and at reboot) |

Not testable on an emulator: the power button, and whether a particular call
app does something odd when covered. Try a real call before relying on it.

## Build and test

    ./build.sh                       # no Gradle: aapt2, javac, d8, apksigner
    test/setup-emulator.sh           # install + enable service + DND access
    test/scenario.sh                 # 25 checks; needs a rootable (google_apis) image
    test/fuzz.sh 300 1               # toddler fuzz; 2nd arg 0 = no volume keys
    test/auto-session.sh             # auto pin/nav; needs pairing done and Wireless debugging on
    javac -d /tmp/t src/com/jmandel/toddlerlock/adb/{Edwards,Bytes,Spake2}.java test/jvm/Spake2Test.java \
      && java -cp /tmp/t com.jmandel.toddlerlock.adb.Spake2Test   # curve + SPAKE2 on the host

`adb shell input keyevent` never reaches an accessibility key filter, so the
tests press keys with `sendevent` on the kernel device, which needs root.
`DebugReceiver` (shell-only) lets tests lock/unlock/dump state.
