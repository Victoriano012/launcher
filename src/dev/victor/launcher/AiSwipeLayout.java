package dev.victor.launcher;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.ActivityOptions;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Root of the home screen. The last-used AI app is a second page to the left of it: dragging right pulls that page
 * (the app's last frame, or without Shizuku its icon on black) in like a pager, and settling on it opens the app.
 * A swipe down opens the notifications.
 */
public class AiSwipeLayout extends FrameLayout {
    public static final String[] PACKAGES = {"com.anthropic.claude", "com.openai.chatgpt", "com.google.android.apps.bard"};

    public boolean swipeEnabled = true;

    private final FrameLayout panel;
    private final ImageView panelIcon, panelScreen;
    private View home; // the home screen: the XML child
    private final VelocityTracker velocity = VelocityTracker.obtain();
    private final int slop;
    private String lastUsed; // null when none is installed
    private final Map<String, Bitmap> screens = new HashMap<>(); // each AI app's last frame
    private float downX, downY;
    private boolean dragging, launched, pulled, screenLight, barsLight;
    private final DecelerateInterpolator ease = new DecelerateInterpolator();

    public AiSwipeLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        panel = new FrameLayout(context);
        panel.setBackgroundColor(Color.BLACK);
        panelIcon = new ImageView(context);
        panel.addView(panelIcon, new FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER));
        panelScreen = new ImageView(context);
        panelScreen.setScaleType(ImageView.ScaleType.FIT_XY); // the frame is the whole screen, scaled down
        panel.addView(panelScreen, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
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
                settle(Math.abs(v) > dp(400) ? v > 0 : ev.getX() - downX > getWidth() / 2f, v);
                break;
            case MotionEvent.ACTION_CANCEL:
                settle(false, 0);
                break;
        }
        return true;
    }

    private boolean tryStart(MotionEvent ev) {
        if (ev.getActionMasked() != MotionEvent.ACTION_MOVE || !swipeEnabled || launched || lastUsed == null) {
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
        drag(ev);
        panel.setVisibility(VISIBLE);
        return true;
    }

    /** A swipe down opens the notification shade, as on the stock launcher. */
    private boolean tryPull(MotionEvent ev) {
        if (pulled) return true;
        if (ev.getActionMasked() != MotionEvent.ACTION_MOVE || !swipeEnabled) return false;
        float dx = ev.getX() - downX, dy = ev.getY() - downY;
        // A deliberate pull, and well past the slop so a scrolling child (the widget's list) claims its gesture first.
        if (dy <= dp(64) || dy <= 2 * Math.abs(dx)) return false;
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
        lightBars(x > getWidth() / 2f);
    }

    /**
     * The pages finish the move at the finger's speed (a slow release still takes at most 200 ms), easing out, and
     * only then the app opens: over its own last frame with no animation, so it simply takes the frame's place.
     */
    private void settle(boolean open, float v) {
        dragging = false;
        launched = open; // blocks new drags until the window is hidden
        float to = open ? getWidth() : 0;
        long ms = (long) Math.max(60, Math.min(200, 1000 * Math.abs(to - home.getTranslationX()) / Math.max(Math.abs(v), 1)));
        lightBars(open);
        home.animate().translationX(to).setDuration(ms).setInterpolator(ease);
        panel.animate().translationX(to - getWidth()).setDuration(ms).setInterpolator(ease)
                .withEndAction(open ? this::launch : () -> panel.setVisibility(INVISIBLE));
    }

    private void launch() {
        Bitmap frame = screens.get(lastUsed);
        if (!open(getContext(), lastUsed, frame != null)) reset();
        else if (frame != null && AiSwitcher.running != null) AiSwitcher.running.cover(lastUsed, frame);
    }

    /** Dark status and navigation bar icons while a light app frame fills most of the screen, as the app has them. */
    private void lightBars(boolean appShows) {
        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        boolean light = appShows && screenLight && panelScreen.getVisibility() == VISIBLE;
        if (light != barsLight && getWindowInsetsController() != null) {
            getWindowInsetsController().setSystemBarsAppearance(light ? mask : 0, mask);
            barsLight = light;
        }
    }

    static boolean open(Context context, String pkg) {
        return open(context, pkg, false);
    }

    /** Opens an AI app, fading in or (instant) with no animation at all, and remembers it as the last used. */
    private static boolean open(Context context, String pkg, boolean instant) {
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent == null) return false;
        remember(context, pkg);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (instant) context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        else context.startActivity(intent, ActivityOptions.makeCustomAnimation(context, android.R.anim.fade_in, 0).toBundle());
        return true;
    }

    /** Marks an AI app as the last used, for when usage stats don't see it (Gemini shows in the Google app). */
    static void remember(Context context, String pkg) {
        prefs(context).edit().putString("pkg", pkg).putLong("time", System.currentTimeMillis()).apply();
    }

    /**
     * An AI app's last frame (through Shizuku), shown on the page instead of its icon and kept until a newer one
     * comes; null when the app is not running any more.
     */
    void setScreen(String pkg, Bitmap frame) {
        if (frame == null) screens.remove(pkg);
        else screens.put(pkg, frame);
        if (!dragging && !launched) showPage();
    }

    private void showPage() {
        Bitmap frame = lastUsed == null ? null : screens.get(lastUsed);
        panelScreen.setImageBitmap(frame);
        panelScreen.setVisibility(frame != null ? VISIBLE : GONE);
        // The app's status bar area, as the system's icons will sit on it.
        screenLight = frame != null && Color.luminance(frame.getPixel(frame.getWidth() / 2, frame.getHeight() / 100)) > 0.5f;
    }

    private void reset() {
        panel.animate().cancel();
        panel.setVisibility(INVISIBLE);
        home.animate().cancel();
        home.setTranslationX(0);
        dragging = launched = false;
        lightBars(false);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("ai_swipe", Context.MODE_PRIVATE);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Finds the AI app used last, off the main thread. */
    private void refresh() {
        Context context = getContext();
        new Thread(() -> {
            String last = lastUsed(context);
            Drawable icon = null;
            try {
                if (last != null) icon = context.getPackageManager().getApplicationIcon(last);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            Drawable found = icon;
            post(() -> {
                if (dragging || launched) return;
                lastUsed = last;
                panelIcon.setImageDrawable(found);
                showPage();
            });
        }).start();
    }

    private static boolean switcherOn(Context context) {
        ComponentName me = new ComponentName(context, AiSwitcher.class);
        for (AccessibilityServiceInfo s : context.getSystemService(AccessibilityManager.class)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (me.equals(ComponentName.unflattenFromString(s.getId()))) return true;
        }
        return false;
    }

    /** The installed AI apps, in PACKAGES order. */
    static List<String> installed(Context context) {
        List<String> found = new ArrayList<>();
        for (String pkg : PACKAGES) {
            if (context.getPackageManager().getLaunchIntentForPackage(pkg) != null) found.add(pkg);
        }
        return found;
    }

    /** The installed AI app used last (usage stats, or opened from here), null if none is installed. */
    static String lastUsed(Context context) {
        long now = System.currentTimeMillis();
        // Empty when usage access has not been granted.
        Map<String, UsageStats> stats = context.getSystemService(UsageStatsManager.class)
                .queryAndAggregateUsageStats(now - 30 * 86_400_000L, now);
        String savedPkg = prefs(context).getString("pkg", null);
        long savedTime = prefs(context).getLong("time", 0);
        // The AI switcher sees every AI app come to front, Gemini included: with it on, its record is exact.
        if (savedPkg != null && switcherOn(context) && installed(context).contains(savedPkg)) return savedPkg;
        String last = null;
        long lastTime = -1;
        for (String pkg : installed(context)) {
            UsageStats s = stats.get(pkg);
            long t = Math.max(s == null ? 0 : s.getLastTimeUsed(), pkg.equals(savedPkg) ? savedTime : 0);
            if (t > lastTime) { // strict: with no data the first installed app wins
                lastTime = t;
                last = pkg;
            }
        }
        return last;
    }
}
