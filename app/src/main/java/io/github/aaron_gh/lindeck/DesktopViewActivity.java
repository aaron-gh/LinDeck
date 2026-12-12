package io.github.aaron_gh.lindeck;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

/**
 * The Linux desktop on the phone's screen: Xvnc's (through its private Unix socket), or the display of
 * LinDeck's seat, on which Wayland desktops run ({@link VirtualSeat}); with touch as a touchpad or
 * as direct pointing, and a connected mouse. In View mode touches stay with the Android
 * screen reader; in the other modes LinDeck Keyboard passes them through to this view.
 */
public class DesktopViewActivity extends AppCompatActivity implements RfbClient.Listener, VirtualSeat.Listener {
    enum Mode { VIEW, TOUCHPAD, DIRECT }

    static volatile DesktopViewActivity showing;

    private RfbClient rfb;
    /** Showing the seat's display instead of Xvnc's. */
    private boolean seat;
    private Screen screen;
    private Button modeButton;
    private Mode mode = Mode.VIEW;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        modeButton = new Button(this);
        modeButton.setAllCaps(false);
        modeButton.setOnClickListener(v -> setMode(Mode.values()[(mode.ordinal() + 1) % Mode.values().length]));
        Button close = new Button(this);
        close.setAllCaps(false);
        close.setText(R.string.close);
        close.setOnClickListener(v -> finish());
        bar.addView(modeButton, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2));
        bar.addView(close, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        screen = new Screen(this);
        root.addView(bar);
        root.addView(screen, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        root.setFitsSystemWindows(true);
        setContentView(root);
        try {
            mode = Mode.valueOf(Settings.prefs(this).getString("view_mode", "VIEW"));
        } catch (IllegalArgumentException ignored) {
        }
        setMode(mode);
    }

    private void setMode(Mode m) {
        mode = m;
        Settings.prefs(this).edit().putString("view_mode", m.name()).apply();
        int label = m == Mode.VIEW ? R.string.view_mode_view : m == Mode.TOUCHPAD ? R.string.view_mode_touchpad
                : R.string.view_mode_direct;
        modeButton.setText(getString(R.string.view_mode, getString(label)));
        screen.setContentDescription(getString(R.string.desktop_view_description, getString(label)));
        screen.invalidate();
        updateRegion();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = this;
        seat = VirtualSeat.active();
        if (seat) {
            screen.resize(VirtualSeat.width(), VirtualSeat.height());
            VirtualSeat.setListener(this);
        } else {
            rfb = new RfbClient(new Paths(this).vncSocket, this);
            rfb.start();
        }
        screen.post(this::updateRegion);
    }

    @Override
    protected void onPause() {
        showing = null;
        updateRegion();
        if (seat) VirtualSeat.setListener(null);
        if (rfb != null) rfb.stop();
        rfb = null;
        super.onPause();
    }

    private void updateRegion() {
        KeyForwardService s = KeyForwardService.instance();
        if (s != null) s.applyRegion();
    }

    /** The view's area on screen while touches go to it (Touchpad, Direct), else null. */
    Rect touchArea() {
        if (showing != this || mode == Mode.VIEW || !screen.isAttachedToWindow()) return null;
        int[] loc = new int[2];
        screen.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + screen.getWidth(), loc[1] + screen.getHeight());
    }

    /** Game controllers, where LinDeck Keyboard doesn't take their motion (before Android 14). */
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        return Gamepads.motion(e) || super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return Gamepads.key(e) || super.dispatchKeyEvent(e);
    }

    @Override
    public void onResize(int width, int height) {
        main.post(() -> screen.resize(width, height));
    }

    @Override
    public void onUpdate() {
        main.post(screen::refresh);
    }

    /** A frame of the seat's display. */
    @Override
    public void onFrame() {
        // At most one waiting: the newest frame is drawn.
        main.removeCallbacks(screen.refreshTask);
        main.post(screen.refreshTask);
    }

    @Override
    public void onClosed(String reason) {
        main.post(() -> {
            if (showing == this) {
                InputController.get(this).announce(getString(R.string.desktop_view_closed, reason));
            }
        });
    }

    private final class Screen extends View {
        private Bitmap bitmap;
        private final Matrix toScreen = new Matrix();
        private final Matrix toDesktop = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint cursor = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        // Pointer position on the desktop.
        private float px, py;
        private int buttons;
        // Gesture state.
        private float lastX, lastY, startX, startY, scrollAccum;
        private long downTime;
        private int maxPointers;
        private boolean moved, dragging, longPressed;
        private final Runnable longPress = this::onLongPress;
        final Runnable refreshTask = this::refresh;

        Screen(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            cursor.setStyle(Paint.Style.STROKE);
            cursor.setStrokeWidth(3 * density);
            cursor.setColor(0xFFFF3D00);
            setFocusable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void resize(int w, int h) {
            bitmap = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
            px = w / 2f;
            py = h / 2f;
            requestLayout();
            invalidate();
        }

        void refresh() {
            RfbClient c = rfb;
            if (bitmap == null) return;
            if (seat) {
                VirtualSeat.draw(bitmap);
            } else {
                if (c == null) return;
                synchronized (c) {
                    if (c.width == bitmap.getWidth() && c.height == bitmap.getHeight()) {
                        bitmap.setPixels(c.pixels, 0, c.width, 0, 0, c.width, c.height);
                    }
                }
            }
            // Debug: files/run/view-snapshot asks for the picture as files/run/test/view.png.
            File flag = new File(new Paths(getContext()).run, "view-snapshot");
            if (flag.exists() && flag.delete()) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(
                        new File(new Paths(getContext()).run, "test/view.png"))) {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                } catch (java.io.IOException ignored) {
                }
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawColor(0xFF000000);
            if (bitmap == null) return;
            float scale = Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
            float dx = (getWidth() - bitmap.getWidth() * scale) / 2, dy = (getHeight() - bitmap.getHeight() * scale) / 2;
            toScreen.setScale(scale, scale);
            toScreen.postTranslate(dx, dy);
            toScreen.invert(toDesktop);
            canvas.drawBitmap(bitmap, toScreen, paint);
            if (mode != Mode.VIEW) {
                float[] p = {px, py};
                toScreen.mapPoints(p);
                canvas.drawCircle(p[0], p[1], 8 * density, cursor);
            }
        }

        private float[] desktopPoint(float x, float y) {
            float[] p = {x, y};
            toDesktop.mapPoints(p);
            return p;
        }

        private void send() {
            if (seat) {
                VirtualSeat.pointer(buttons, Math.round(px), Math.round(py));
            } else {
                RfbClient c = rfb;
                if (c != null) c.pointer(buttons, Math.round(px), Math.round(py));
            }
            invalidate();
        }

        private void click(int mask) {
            buttons |= mask;
            send();
            buttons &= ~mask;
            send();
        }

        private void wheel(boolean up) {
            click(up ? 8 : 16);
        }

        // Connected mouse: absolute position over the view, buttons, wheel.
        @Override
        public boolean onGenericMotionEvent(MotionEvent e) {
            if (!e.isFromSource(InputDevice.SOURCE_MOUSE)) return super.onGenericMotionEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (v != 0) wheel(v > 0);
                return true;
            }
            if (e.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE) {
                float[] p = desktopPoint(e.getX(), e.getY());
                px = p[0];
                py = p[1];
                send();
                return true;
            }
            return super.onGenericMotionEvent(e);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.isFromSource(InputDevice.SOURCE_MOUSE)) {
                float[] p = desktopPoint(e.getX(), e.getY());
                px = p[0];
                py = p[1];
                int b = e.getButtonState();
                buttons = ((b & MotionEvent.BUTTON_PRIMARY) != 0 ? 1 : 0)
                        | ((b & MotionEvent.BUTTON_TERTIARY) != 0 ? 2 : 0)
                        | ((b & MotionEvent.BUTTON_SECONDARY) != 0 ? 4 : 0);
                send();
                return true;
            }
            if (mode == Mode.VIEW) return false;
            int action = e.getActionMasked();
            float x = e.getX(), y = e.getY();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    startX = lastX = x;
                    startY = lastY = y;
                    downTime = e.getEventTime();
                    maxPointers = 1;
                    moved = dragging = longPressed = false;
                    scrollAccum = 0;
                    if (mode == Mode.DIRECT) {
                        float[] p = desktopPoint(x, y);
                        px = p[0];
                        py = p[1];
                        send();
                    }
                    postDelayed(longPress, 500);
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    maxPointers = Math.max(maxPointers, e.getPointerCount());
                    removeCallbacks(longPress);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float mx = x - lastX, my = y - lastY;
                    if (!moved && Math.hypot(x - startX, y - startY) > 10 * density) {
                        moved = true;
                        removeCallbacks(longPress);
                    }
                    if (!moved) return true;
                    if (maxPointers >= 2) {
                        scrollAccum += my;
                        while (Math.abs(scrollAccum) > 24 * density) {
                            wheel(scrollAccum > 0);
                            scrollAccum -= Math.signum(scrollAccum) * 24 * density;
                        }
                    } else if (mode == Mode.TOUCHPAD) {
                        float scale = bitmap == null ? 1 : bitmap.getWidth() / (float) getWidth();
                        px += mx * scale * 1.5f;
                        py += my * scale * 1.5f;
                        clampPointer();
                        send();
                    } else {
                        if (!dragging) {
                            dragging = true;
                            buttons |= 1;
                        }
                        float[] p = desktopPoint(x, y);
                        px = p[0];
                        py = p[1];
                        send();
                    }
                    lastX = x;
                    lastY = y;
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    if (dragging || (buttons & 1) != 0) {
                        buttons &= ~1;
                        send();
                    } else if (!moved && !longPressed && action == MotionEvent.ACTION_UP
                            && e.getEventTime() - downTime < 400) {
                        click(maxPointers >= 2 ? 4 : 1);
                    }
                    return true;
                default:
                    return true;
            }
        }

        private void onLongPress() {
            longPressed = true;
            if (mode == Mode.DIRECT) {
                click(4);
            } else {
                // Touchpad: hold the left button for a drag.
                buttons |= 1;
                dragging = true;
                send();
            }
        }

        private void clampPointer() {
            if (bitmap == null) return;
            px = Math.max(0, Math.min(bitmap.getWidth() - 1, px));
            py = Math.max(0, Math.min(bitmap.getHeight() - 1, py));
        }
    }
}
