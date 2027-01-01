package dev.victor.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * While Claude, ChatGPT or Gemini is in front, shows a small button at the bottom right; tapping it unfolds the
 * three apps above it to switch between them. An accessibility service, as that is the only way to see which app is
 * in front as it changes and to draw over it. Hidden while the keyboard is up, so it never covers keys.
 * The button and the apps are separate windows, so unfolding never resizes (and jolts) the button's.
 */
public class AiSwitcher extends AccessibilityService {
    private static final int SIZE = 36, GAP = 10; // dp

    private final Map<ComponentName, Boolean> isActivity = new HashMap<>(); // window classes seen so far
    private WindowManager windows;
    private View button, edge;
    private LinearLayout apps;
    private String front; // the AI app in front, or null
    private String placed; // the app the button is placed for, null while hidden
    private boolean expanded;

    static AiSwitcher running; // the connected service; null while it is off
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable uncover = this::uncover;
    private ImageView cover;
    private String covered; // the app being opened under the cover, or null
    private long coverDeadline;

    @Override
    protected void onServiceConnected() {
        running = this;
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.MATRIX);
        windows = getSystemService(WindowManager.class);
        apps = new LinearLayout(this);
        apps.setOrientation(LinearLayout.VERTICAL);
        // The middle of the right edge, where the system's back gesture gives way: swiping left from it goes home.
        edge = new View(this);
        edge.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                v.setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t))));
        edge.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private boolean gone;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downX = e.getRawX();
                    gone = false;
                } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && !gone && downX - e.getRawX() > dp(40)) {
                    gone = true;
                    home();
                }
                return true;
            }
        });
        button = new SwapButton();
        button.setOnClickListener(v -> {
            if (expanded) collapse();
            else expand();
        });
        button.setOnTouchListener((v, e) -> {
            // A touch elsewhere folds the apps away. Touches on the apps above come with coordinates (our own
            // window); on other apps without (0, 0).
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                    && !(e.getY() < 0 && e.getX() >= 0 && e.getX() < v.getWidth())) {
                collapse();
            }
            return false;
        });
    }

    @Override
    public boolean onUnbind(Intent intent) {
        running = null;
        return super.onUnbind(intent);
    }

    /**
     * Holds an app's last frame over it while it opens, so a screen it rebuilds (blank, then fading in) never shows:
     * lifted 250 ms after the app last drew (at most 1.5 s), fading into the live app. Between the system bars, whose
     * icons stay on top; touches pass through.
     */
    void cover(String pkg, Bitmap frame) {
        Insets bars = windows.getCurrentWindowMetrics().getWindowInsets().getInsets(WindowInsets.Type.systemBars());
        Rect screen = windows.getMaximumWindowMetrics().getBounds();
        Matrix m = new Matrix();
        m.setScale((float) screen.width() / frame.getWidth(), (float) screen.height() / frame.getHeight());
        m.postTranslate(0, -bars.top);
        cover.animate().cancel();
        cover.setAlpha(1f);
        cover.setImageBitmap(frame);
        cover.setImageMatrix(m);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
                screen.height() - bars.top - bars.bottom, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.y = bars.top;
        lp.windowAnimations = 0;
        if (cover.getParent() == null) windows.addView(cover, lp);
        else windows.updateViewLayout(cover, lp);
        covered = pkg;
        coverDeadline = SystemClock.uptimeMillis() + 1500;
        handler.removeCallbacks(uncover);
        handler.postAtTime(uncover, coverDeadline);
        watchDrawing(true);
    }

    private void uncover() {
        covered = null;
        watchDrawing(false);
        cover.animate().alpha(0).setDuration(120).withEndAction(() -> {
            if (cover.getParent() != null) windows.removeView(cover);
        });
    }

    /** Content changes are only wanted while a cover waits for the app to finish drawing. */
    private void watchDrawing(boolean on) {
        AccessibilityServiceInfo info = getServiceInfo();
        int type = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        info.eventTypes = on ? info.eventTypes | type : info.eventTypes & ~type;
        setServiceInfo(info);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (covered != null && e.getPackageName() != null) {
            String pkg = e.getPackageName().toString();
            if (pkg.equals(covered) || pkg.equals("com.google.android.googlequicksearchbox")) { // Gemini draws in it
                handler.removeCallbacks(uncover);
                handler.postAtTime(uncover, Math.min(SystemClock.uptimeMillis() + 250, coverDeadline));
            }
        }
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && e.getPackageName() != null && e.getClassName() != null) {
            String pkg = e.getPackageName().toString(), cls = e.getClassName().toString();
            // Only activities change what is in front; dialogs, toasts and system panels don't.
            if (activity(new ComponentName(pkg, cls))) {
                // The Gemini app only hands over to its screen inside the Google app.
                if (pkg.equals("com.google.android.googlequicksearchbox") && cls.contains(".robin.")) {
                    pkg = "com.google.android.apps.bard";
                }
                String was = front;
                front = Arrays.asList(AiSwipeLayout.PACKAGES).contains(pkg) ? pkg : null;
                // However it was opened: the home screen's swipe goes back to it.
                if (front != null && !front.equals(was)) AiSwipeLayout.remember(this, front);
            }
        }
        String want = front != null && !keyboardUp() ? front : null;
        if (Objects.equals(want, placed)) return;
        collapse();
        if (want == null) {
            windows.removeView(button);
            windows.removeView(edge);
        } else {
            WindowManager.LayoutParams lp = params(dp(SIZE), 0, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, want);
            if (placed != null) {
                windows.updateViewLayout(button, lp);
            } else {
                windows.addView(button, lp);
                WindowManager.LayoutParams ep = new WindowManager.LayoutParams(dp(24), dp(200),
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                ep.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                ep.windowAnimations = 0;
                windows.addView(edge, ep);
            }
        }
        placed = want;
    }

    /** Home slides in from the right and the AI app out to the left: the home screen is the page right of it. */
    private void home() {
        collapse();
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeCustomAnimation(this, R.anim.from_right, R.anim.to_left).toBundle());
    }

    @Override
    public void onInterrupt() {
    }

    /**
     * A window at the app's spot, raised by `above` dp. The spot (dp from the screen's bottom right to the button's
     * edge) makes the button one more in Claude's and ChatGPT's tab bars; Gemini has none, so it goes below the end
     * of its message bar.
     */
    private WindowManager.LayoutParams params(int size, int above, int flags, String app) {
        int[] spot = app.equals("com.anthropic.claude") ? new int[]{12, 38}
                : app.equals("com.openai.chatgpt") ? new int[]{12, 27} : new int[]{4, 12};
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | flags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.x = dp(spot[0]);
        lp.y = dp(spot[1] + above);
        lp.windowAnimations = 0;
        return lp;
    }

    private boolean activity(ComponentName c) {
        Boolean known = isActivity.get(c);
        if (known != null) return known;
        boolean is;
        try {
            getPackageManager().getActivityInfo(c, 0);
            is = true;
        } catch (PackageManager.NameNotFoundException e) {
            is = false;
        }
        isActivity.put(c, is);
        return is;
    }

    private boolean keyboardUp() {
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
        }
        return false;
    }

    /** One icon per installed AI app above the button; the one in front is dimmed. */
    private void expand() {
        apps.removeAllViews();
        for (String pkg : AiSwipeLayout.installed(this)) {
            ImageView icon = new ImageView(this);
            try {
                icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
            } catch (PackageManager.NameNotFoundException e) {
                continue;
            }
            icon.setAlpha(pkg.equals(front) ? 0.4f : 1f);
            icon.setOnClickListener(v -> {
                collapse();
                if (!pkg.equals(front)) AiSwipeLayout.open(this, pkg);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(SIZE), dp(SIZE));
            lp.bottomMargin = dp(GAP);
            apps.addView(icon, lp);
        }
        WindowManager.LayoutParams lp = params(WindowManager.LayoutParams.WRAP_CONTENT, SIZE, 0, front);
        windows.addView(apps, lp);
        expanded = true;
    }

    private void collapse() {
        if (!expanded) return;
        windows.removeView(apps);
        expanded = false;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** A dark round button with two swap arrows drawn at its centre. */
    private class SwapButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrows = new Path();

        SwapButton() {
            super(AiSwitcher.this);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            float c = w / 2f, d = dp(1);
            arrows.reset();
            arrows.moveTo(c - 7 * d, c - 4 * d); // → above the centre
            arrows.lineTo(c + 7 * d, c - 4 * d);
            arrows.moveTo(c + 3 * d, c - 8 * d);
            arrows.lineTo(c + 7 * d, c - 4 * d);
            arrows.lineTo(c + 3 * d, c);
            arrows.moveTo(c + 7 * d, c + 4 * d); // ← below it
            arrows.lineTo(c - 7 * d, c + 4 * d);
            arrows.moveTo(c - 3 * d, c);
            arrows.lineTo(c - 7 * d, c + 4 * d);
            arrows.lineTo(c - 3 * d, c + 8 * d);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float c = getWidth() / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xCC303134);
            canvas.drawCircle(c, c, c, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            canvas.drawPath(arrows, paint);
        }
    }
}
