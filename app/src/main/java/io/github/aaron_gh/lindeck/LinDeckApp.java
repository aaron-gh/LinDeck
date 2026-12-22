package io.github.aaron_gh.lindeck;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * Tracks whether a LinDeck activity is in front, for keyboard capture with Keyboard Capture in Other
 * Apps off, and passes the Android clipboard to Linux when a LinDeck window gets input focus. A
 * LorieApp: the X server's display ({@link XServer}) needs it.
 */
public class LinDeckApp extends com.termux.x11.LorieApp {
    /** Time without a resumed activity before LinDeck counts as left, so switching screens doesn't count. */
    private static final long LEAVE_DELAY_MS = 500;

    private static volatile boolean inFront;
    private static int resumed;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable leave = () -> setInFront(false);

    /** True while a LinDeck activity is resumed. */
    static boolean inFront() {
        return inFront;
    }

    /** Before the content providers, which use the installations' folders too. */
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        ArchImage.findFolder(base);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Jobs.init(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(Activity a) {
                if (a instanceof com.termux.x11.MainActivity) {
                    XServer.display = a;
                    main.postDelayed(LinDeckApp::updateRegion, 300);
                }
                resumed++;
                main.removeCallbacks(leave);
                setInFront(true);
            }

            @Override
            public void onActivityPaused(Activity a) {
                if (a == XServer.display) {
                    XServer.display = null;
                    updateRegion();
                }
                if (--resumed <= 0) {
                    resumed = 0;
                    main.postDelayed(leave, LEAVE_DELAY_MS);
                }
            }

            @Override
            public void onActivityCreated(Activity a, Bundle b) {
            }

            @Override
            public void onActivityPostCreated(Activity a, Bundle b) {
                // Android lets LinDeck read the clipboard while one of its windows has input focus.
                a.getWindow().getDecorView().getViewTreeObserver().addOnWindowFocusChangeListener(has -> {
                    if (has) ClipboardSync.fromAndroid(a);
                });
            }

            @Override
            public void onActivityStarted(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
    }

    private void setInFront(boolean front) {
        if (inFront == front) return;
        inFront = front;
        if (!front && !Settings.captureInOtherApps(this)) KeyForwardService.onCaptureChanged(false);
        SandFlyKeys.update();
    }

    /** The display activity's notification (Termux:X11's options) isn't shown. */
    @Override
    public void onActivityResumed(com.termux.x11.MainActivity activity) {
    }

    @Override
    public void onActivityPaused() {
    }

    private static void updateRegion() {
        KeyForwardService s = KeyForwardService.instance();
        if (s != null) s.applyRegion();
    }
}
