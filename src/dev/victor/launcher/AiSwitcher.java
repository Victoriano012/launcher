package dev.victor.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.Arrays;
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
    private View button;
    private LinearLayout apps;
    private String front; // the AI app in front, or null
    private String placed; // the app the button is placed for, null while hidden
    private boolean expanded;

    @Override
    protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        apps = new LinearLayout(this);
        apps.setOrientation(LinearLayout.VERTICAL);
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
    public void onAccessibilityEvent(AccessibilityEvent e) {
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
        } else {
            WindowManager.LayoutParams lp = params(dp(SIZE), 0, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, want);
            if (placed == null) windows.addView(button, lp);
            else windows.updateViewLayout(button, lp);
        }
        placed = want;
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
