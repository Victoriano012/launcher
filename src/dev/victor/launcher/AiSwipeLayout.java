package dev.victor.launcher;

import android.app.ActivityOptions;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Root of the home screen: a horizontal swipe fades in the AI apps and opens the selected one. */
public class AiSwipeLayout extends FrameLayout {
    public static final String[] PACKAGES = {"com.anthropic.claude", "com.openai.chatgpt", "com.google.android.apps.bard"};

    public boolean swipeEnabled = true;

    private final LinearLayout panel;
    private final VelocityTracker velocity = VelocityTracker.obtain();
    private final int slop;
    private List<String> installed = new ArrayList<>(); // one panel row per entry
    private String lastUsed;
    private float downX, downY;
    private int dir; // +1 finger moving right (panel enters from the left), -1 the opposite
    private int startIndex, index;
    private boolean dragging, launched;

    public AiSwipeLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Color.BLACK);
        panel.setClickable(true); // swallow touches instead of passing them to the home screen below
        panel.setVisibility(INVISIBLE);
        addView(panel);
    }

    @Override
    public void onViewAdded(View child) {
        super.onViewAdded(child);
        if (child != panel) panel.bringToFront(); // XML children are added after the constructor
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) refresh();
        else reset();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Back home without the window ever having been hidden (e.g. launch aborted): don't stay black.
        if (hasFocus && launched) reset();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
        }
        return tryStart(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!dragging && !tryStart(ev)) {
            super.onTouchEvent(ev);
            return true; // keep receiving the gesture when no child took it
        }
        velocity.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                drag(ev);
                break;
            case MotionEvent.ACTION_UP:
                velocity.computeCurrentVelocity(1000);
                settle(dir * (ev.getX() - downX) >= getWidth() * 0.25f
                        || dir * velocity.getXVelocity() > dp(400));
                break;
            case MotionEvent.ACTION_CANCEL:
                settle(false);
                break;
        }
        return true;
    }

    private boolean tryStart(MotionEvent ev) {
        if (ev.getActionMasked() != MotionEvent.ACTION_MOVE || !swipeEnabled || launched || installed.isEmpty()) {
            return false;
        }
        float dx = ev.getX() - downX, dy = ev.getY() - downY;
        if (Math.abs(dx) <= slop || Math.abs(dx) <= 2 * Math.abs(dy)) return false;
        panel.animate().cancel();
        cancelLongPress();
        setPressed(false);
        velocity.clear();
        dragging = true;
        dir = dx > 0 ? 1 : -1;
        startIndex = Math.max(0, installed.indexOf(lastUsed));
        index = -1;
        drag(ev);
        panel.setVisibility(VISIBLE);
        return true;
    }

    private void drag(MotionEvent ev) {
        // Fades in over the home screen (so the apps can be picked from the start) with a short slide;
        // fully black exactly when releasing would open.
        float p = Math.max(0, Math.min(1, dir * (ev.getX() - downX) / (getWidth() * 0.25f)));
        panel.setAlpha(p);
        panel.setTranslationX(dir * (p - 1) * dp(48));
        select(startIndex + Math.round((ev.getY() - downY) / dp(72)));
    }

    private void select(int i) {
        i = Math.max(0, Math.min(installed.size() - 1, i));
        if (i == index) return;
        if (index >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); // not for the initial selection
        index = i;
        for (int k = 0; k < panel.getChildCount(); k++) {
            View row = panel.getChildAt(k);
            row.setAlpha(k == i ? 1f : 0.35f);
            row.setScaleX(k == i ? 1.15f : 1f);
            row.setScaleY(k == i ? 1.15f : 1f);
        }
    }

    private void settle(boolean open) {
        dragging = false;
        launched = open; // blocks new drags until the window is hidden
        panel.animate().alpha(open ? 1 : 0).translationX(open ? 0 : -dir * dp(48)).setDuration(150)
                .withEndAction(open ? this::launch : () -> panel.setVisibility(INVISIBLE));
    }

    private void launch() {
        String pkg = installed.get(index);
        Intent intent = getContext().getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent == null) {
            reset();
            return;
        }
        prefs().edit().putString("pkg", pkg).putLong("time", System.currentTimeMillis()).apply();
        lastUsed = pkg;
        getContext().startActivity(intent,
                ActivityOptions.makeCustomAnimation(getContext(), android.R.anim.fade_in, 0).toBundle());
    }

    private void reset() {
        panel.animate().cancel();
        panel.setVisibility(INVISIBLE);
        dragging = launched = false;
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("ai_swipe", Context.MODE_PRIVATE);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Finds the installed apps and the one used last, off the main thread. */
    private void refresh() {
        Context context = getContext();
        new Thread(() -> {
            PackageManager pm = context.getPackageManager();
            long now = System.currentTimeMillis();
            // Empty when usage access has not been granted.
            Map<String, UsageStats> stats = context.getSystemService(UsageStatsManager.class)
                    .queryAndAggregateUsageStats(now - 30 * 86_400_000L, now);
            String savedPkg = prefs().getString("pkg", null);
            long savedTime = prefs().getLong("time", 0);
            List<String> found = new ArrayList<>();
            List<Drawable> icons = new ArrayList<>();
            List<CharSequence> labels = new ArrayList<>();
            String last = null;
            long lastTime = -1;
            for (String pkg : PACKAGES) {
                ApplicationInfo info;
                try {
                    info = pm.getApplicationInfo(pkg, 0);
                } catch (PackageManager.NameNotFoundException e) {
                    continue;
                }
                found.add(pkg);
                icons.add(pm.getApplicationIcon(info));
                labels.add(pm.getApplicationLabel(info));
                UsageStats s = stats.get(pkg);
                long t = Math.max(s == null ? 0 : s.getLastTimeUsed(), pkg.equals(savedPkg) ? savedTime : 0);
                if (t > lastTime) { // strict: with no data the first installed app wins
                    lastTime = t;
                    last = pkg;
                }
            }
            String lastFound = last;
            post(() -> setApps(found, icons, labels, lastFound));
        }).start();
    }

    private void setApps(List<String> found, List<Drawable> icons, List<CharSequence> labels, String last) {
        if (dragging || launched) return; // index points into the current rows
        installed = found;
        lastUsed = last;
        panel.removeAllViews();
        for (int i = 0; i < found.size(); i++) {
            Drawable icon = icons.get(i);
            icon.setBounds(0, 0, dp(72), dp(72));
            TextView row = new TextView(getContext());
            row.setCompoundDrawables(null, icon, null, null);
            row.setCompoundDrawablePadding(dp(10));
            row.setText(labels.get(i));
            row.setTextColor(Color.WHITE);
            row.setTextSize(15);
            row.setGravity(Gravity.CENTER);
            row.setPadding(0, dp(24), 0, dp(24));
            panel.addView(row);
        }
    }
}
