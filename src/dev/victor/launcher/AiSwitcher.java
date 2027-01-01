package dev.victor.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * While Claude, ChatGPT or Gemini is in front, shows a small button at the bottom right; tapping it unfolds the
 * three apps to switch between them. An accessibility service, as that is the only way to see which app is in
 * front as it changes and to draw over it. Hidden while the keyboard is up, so it never covers keys.
 */
public class AiSwitcher extends AccessibilityService {
    private final Map<ComponentName, Boolean> isActivity = new HashMap<>(); // window classes seen so far
    private WindowManager windows;
    private LinearLayout view, apps;
    private String front; // the AI app in front, or null
    private boolean shown;

    @Override
    protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        apps = new LinearLayout(this);
        apps.setOrientation(LinearLayout.VERTICAL);
        apps.setVisibility(View.GONE);

        TextView button = new TextView(this);
        button.setText("⇄");
        button.setTextColor(Color.WHITE);
        button.setTextSize(18);
        button.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xCC303134);
        button.setBackground(circle);
        button.setOnClickListener(v -> {
            if (apps.getVisibility() == View.VISIBLE) collapse();
            else expand();
        });

        view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setGravity(Gravity.END);
        view.addView(apps);
        view.addView(button, new LinearLayout.LayoutParams(dp(40), dp(40)));
        view.setOnTouchListener((v, e) -> { // a tap anywhere else folds the apps away
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) collapse();
            return false;
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && e.getPackageName() != null && e.getClassName() != null) {
            String pkg = e.getPackageName().toString();
            // Only activities change what is in front; dialogs, toasts and system panels don't.
            if (activity(new ComponentName(pkg, e.getClassName().toString()))) {
                front = Arrays.asList(AiSwipeLayout.PACKAGES).contains(pkg) ? pkg : null;
            }
        }
        boolean show = front != null && !keyboardUp();
        if (show == shown) return;
        shown = show;
        if (show) {
            collapse();
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.x = dp(12);
            lp.y = dp(120); // above the apps' message bar
            windows.addView(view, lp);
        } else {
            windows.removeView(view);
        }
    }

    @Override
    public void onInterrupt() {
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
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
            lp.bottomMargin = dp(10);
            apps.addView(icon, lp);
        }
        apps.setVisibility(View.VISIBLE);
    }

    private void collapse() {
        apps.setVisibility(View.GONE);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
