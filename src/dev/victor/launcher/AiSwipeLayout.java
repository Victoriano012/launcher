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
import android.graphics.Rect;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Root of the home screen. The AI apps are a second page to the left of it: dragging right pulls that page in
 * like a pager, and settling on it opens the selected app. A swipe down opens the notifications.
 */
public class AiSwipeLayout extends FrameLayout {
    public static final String[] PACKAGES = {"com.anthropic.claude", "com.openai.chatgpt", "com.google.android.apps.bard"};

    public boolean swipeEnabled = true;

    private final LinearLayout panel;
    private View home; // the home screen: the XML child
    private final VelocityTracker velocity = VelocityTracker.obtain();
    private final int slop;
    private List<String> installed = new ArrayList<>(); // one panel row per entry
    private String lastUsed;
    private float downX, downY;
    private int startIndex, index;
    private boolean dragging, launched, pulled;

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
        if (child != panel) { // XML children are added after the constructor
            home = child;
            panel.bringToFront();
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // The swipe starts at the left edge, where the system's back gesture lives: claim the most it allows
        // (200dp of height), around the middle.
        int mid = (b - t) / 2;
        setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, mid - dp(100), dp(40), mid + dp(100))));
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
            pulled = false;
        }
        return tryStart(ev) || tryPull(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!dragging && !tryStart(ev)) {
            tryPull(ev);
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
                float v = velocity.getXVelocity();
                // A fling decides by its direction, a slow release by which page shows more.
                settle(Math.abs(v) > dp(400) ? v > 0 : ev.getX() - downX > getWidth() / 2f);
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
        if (dx <= slop || dx <= 2 * Math.abs(dy)) return false; // only rightwards: the page is on the left
        panel.animate().cancel();
        home.animate().cancel();
        downX = ev.getX(); // the pages start moving from here, without a jump
        cancelLongPress();
        setPressed(false);
        velocity.clear();
        dragging = true;
        startIndex = Math.max(0, installed.indexOf(lastUsed));
        index = -1;
        drag(ev);
        panel.setVisibility(VISIBLE);
        return true;
    }

    /** A swipe down opens the notification shade, as on the stock launcher. */
    private boolean tryPull(MotionEvent ev) {
        if (pulled) return true;
        if (ev.getActionMasked() != MotionEvent.ACTION_MOVE || !swipeEnabled) return false;
        float dx = ev.getX() - downX, dy = ev.getY() - downY;
        // Twice the slop, so a scrolling child (the widget's list) claims its gesture first.
        if (dy <= 2 * slop || dy <= 2 * Math.abs(dx)) return false;
        pulled = true;
        try { // not in the public SDK; without it the swipe does nothing
            Object bar = getContext().getSystemService("statusbar");
            bar.getClass().getMethod("expandNotificationsPanel").invoke(bar);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return true;
    }

    private void drag(MotionEvent ev) {
        float x = Math.max(0, Math.min(getWidth(), ev.getX() - downX));
        home.setTranslationX(x);
        panel.setTranslationX(x - getWidth());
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
        home.animate().translationX(open ? getWidth() : 0).setDuration(200);
        panel.animate().translationX(open ? 0 : -getWidth()).setDuration(200)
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
        home.animate().cancel();
        home.setTranslationX(0);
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
