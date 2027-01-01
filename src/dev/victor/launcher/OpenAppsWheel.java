package dev.victor.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The open apps as the rim of a wheel whose axle is beyond the right edge: the icon at the centre is the largest,
 * the others shrink and dim towards the top and the bottom. Drag to turn, tap to open, swipe right to close.
 */
public class OpenAppsWheel extends View {
    private static final float STEP = (float) Math.PI / 6; // between neighbours: five fit on the visible half turn
    private static final int TAP = 0, TURN = 1, SWIPE = 2;

    Consumer<HomeActivity.App> onOpen, onClose;

    private final List<HomeActivity.App> apps = new ArrayList<>();
    private final List<Bitmap> icons = new ArrayList<>(); // one per app
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private final VelocityTracker velocity = VelocityTracker.obtain();
    private final int slop;
    private ValueAnimator anim = new ValueAnimator();
    private float pos;          // index at the centre; fractional while turning
    private int gapAt;          // where an app was closed: the apps from here on are still `gap` slots further down
    private float gap;
    private Bitmap ghost;       // the closed app while it flies off, `ghostAt` slots from the centre
    private float ghostAt;
    private int held = -1;      // index under the finger
    private float dragX;        // how far right the held app (or the ghost) has moved
    private float lastX, lastY;
    private int mode;

    public OpenAppsWheel(Context context, AttributeSet attrs) {
        super(context, attrs);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    /** Most recent first: it starts at the centre. */
    void setApps(List<HomeActivity.App> list) {
        anim.cancel();
        apps.clear();
        apps.addAll(list);
        icons.clear();
        int size = dp(52);
        for (HomeActivity.App a : list) { // bitmaps: the drawables are shared with the other views
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Rect bounds = a.icon.copyBounds();
            a.icon.setBounds(0, 0, size, size);
            a.icon.draw(new Canvas(b));
            a.icon.setBounds(bounds);
            icons.add(b);
        }
        pos = gap = dragX = 0;
        held = -1;
        ghost = null;
        setVisibility(list.isEmpty() ? GONE : VISIBLE);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        for (int i = 0; i < icons.size(); i++) {
            if (place(slot(i), i == held ? dragX : 0)) canvas.drawBitmap(icons.get(i), null, box, paint);
        }
        if (ghost != null && place(ghostAt, dragX)) canvas.drawBitmap(ghost, null, box, paint);
    }

    /** Slots from the centre, downwards. */
    private float slot(int i) {
        return i - pos + (i >= gapAt ? gap : 0);
    }

    /** Sets `box` and the paint for an icon in that slot, moved dx to the right; false = behind the wheel. */
    private boolean place(float slot, float dx) {
        float angle = slot * STEP;
        if (Math.abs(angle) >= Math.PI / 2) return false;
        float cos = (float) Math.cos(angle), half = dp(26) * cos;
        // Flatter than a circle, or the second neighbours would already be off screen.
        float x = getWidth() - dp(62) + dp(60) * (1 - cos) + dx;
        float y = getHeight() / 2f + radius() * (float) Math.sin(angle);
        box.set(x - half, y - half, x + half, y + half);
        paint.setAlpha((int) (255 * Math.pow(cos, 1.5)));
        return true;
    }

    private float radius() {
        return Math.min(dp(130), getHeight() / 2f);
    }

    /** Pixels between the centre and its neighbours. */
    private float pitch() {
        return radius() * (float) Math.sin(STEP);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            int hit = -1;
            for (int i = 0; i < apps.size(); i++) {
                if (!place(slot(i), 0)) continue;
                box.inset(-dp(4), -dp(4));
                if (box.contains(ev.getX(), ev.getY())) hit = i;
            }
            if (hit < 0) return false; // not on an icon: the rest of the column stays with the root's swipes
            getParent().requestDisallowInterceptTouchEvent(true); // or the root would take right and down drags
            anim.cancel();
            ghost = null;
            dragX = 0;
            held = hit;
            mode = TAP;
            velocity.clear();
        }
        if (held < 0) return false; // the list changed under the finger
        velocity.addMovement(ev);
        float dx = ev.getX() - lastX, dy = ev.getY() - lastY;
        switch (action) {
            case MotionEvent.ACTION_MOVE:
                if (mode == TAP) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) <= slop) return true;
                    mode = Math.abs(dx) > Math.abs(dy) ? SWIPE : TURN;
                } else if (mode == TURN) {
                    pos = Math.max(-0.4f, Math.min(apps.size() - 0.6f, pos - dy / pitch())); // some give at the ends
                } else {
                    dragX = Math.max(0, dragX + dx);
                }
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
                velocity.computeCurrentVelocity(1000);
                if (mode == TAP) {
                    onOpen.accept(apps.get(held));
                } else if (mode == SWIPE && (dragX > dp(20) || velocity.getXVelocity() > dp(400))) {
                    close();
                    return true;
                }
                // 0.15 s of the release speed: what the 300 ms deceleration of glide() covers
                glide(mode == TURN ? pos - 0.15f * velocity.getYVelocity() / pitch() : pos, 0);
                return true;
            case MotionEvent.ACTION_CANCEL:
                glide(pos, 0);
                return true;
        }
        lastX = ev.getX();
        lastY = ev.getY();
        return true;
    }

    /** The held app flies off to the right while the ones below it move up. */
    private void close() {
        ghostAt = slot(held);
        HomeActivity.App a = apps.remove(held);
        ghost = icons.remove(held);
        gapAt = held;
        gap = 1;
        held = -1;
        glide(pos, getWidth());
        onClose.accept(a);
    }

    /** Eases the wheel to the app nearest to `to` and the dragged icon to x, closing the gap. */
    private void glide(float to, float x) {
        float pos0 = pos, x0 = dragX, gap0 = gap, pos1 = Math.max(0, Math.min(apps.size() - 1, Math.round(to)));
        anim = ValueAnimator.ofFloat(1, 0).setDuration(300);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float left = (float) a.getAnimatedValue();
            pos = pos1 + (pos0 - pos1) * left;
            dragX = x + (x0 - x) * left;
            gap = gap0 * left;
            if (left == 0 && apps.isEmpty()) setVisibility(GONE); // the last one has flown off
            invalidate();
        });
        anim.start();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
