package io.github.aaron_gh.lindeck;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen touch surface: gestures run the active gesture profile's bindings. Touches reach it
 * past the Android screen reader through LinDeck Keyboard's passthrough region (Android 11+).
 */
public class GesturePadActivity extends AppCompatActivity {
    static volatile GesturePadActivity showing;

    private Pad pad;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pad = new Pad(this);
        setContentView(pad);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = this;
        Profile p = InputController.get(this).config.active(Profile.Kind.GESTURE);
        String name = p == null ? "" : p.name;
        pad.setContentDescription(getString(R.string.gesture_pad_description, name));
        pad.post(this::updateRegion);
        if (!KeyForwardService.isRunning()) {
            InputController.get(this).announce(getString(R.string.gesture_pad_needs_service));
        }
    }

    @Override
    protected void onPause() {
        showing = null;
        updateRegion();
        pad.reset();
        super.onPause();
    }

    private void updateRegion() {
        KeyForwardService s = KeyForwardService.instance();
        if (s != null) s.applyRegion();
    }

    /** The pad's area on screen, or null while it is not shown. */
    Rect touchArea() {
        if (showing != this || pad == null || !pad.isAttachedToWindow()) return null;
        int[] loc = new int[2];
        pad.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + pad.getWidth(), loc[1] + pad.getHeight());
    }

    private static final class Pad extends View {
        private final GestureRecognizer recognizer = new GestureRecognizer();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable tick = this::tick;
        private final float density;

        Pad(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            setFocusable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            List<Touch> touches = new ArrayList<>();
            int action = e.getActionMasked();
            for (int i = 0; i < e.getPointerCount(); i++) {
                boolean up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                        || (action == MotionEvent.ACTION_POINTER_UP && i == e.getActionIndex());
                touches.add(new Touch(e.getPointerId(i), e.getX(i) / density, e.getY(i) / density, !up));
            }
            deliver(recognizer.touch(touches, e.getEventTime()));
            return true;
        }

        private void tick() {
            deliver(recognizer.tick(SystemClock.uptimeMillis()));
        }

        private void deliver(List<String> gestures) {
            InputController input = InputController.get(getContext());
            for (String g : gestures) input.gesture(g);
            handler.removeCallbacks(tick);
            Long wake = recognizer.wakeIn(SystemClock.uptimeMillis());
            if (wake != null) handler.postDelayed(tick, Math.max(1, wake));
        }

        void reset() {
            handler.removeCallbacks(tick);
            recognizer.reset();
        }
    }
}
